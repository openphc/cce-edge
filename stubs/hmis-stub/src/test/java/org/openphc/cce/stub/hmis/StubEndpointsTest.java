package org.openphc.cce.stub.hmis;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The stub of facility B, behind a mock ONIX: what it does with the flags and Beckn messages its ONIX
 * routes to it, and with a request to send.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StubEndpointsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path EXAMPLES = Path.of("../../docs/contracts/examples");
    private static final String ON_FLAG = "/sygnal/caller/sygnal/deviation/on_flag";
    private static final MockHttp ONIX = new MockHttp();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("stub.participantId", () -> TestProperties.B);
        registry.add("stub.onixUrl", () -> ONIX.url().toString());
        registry.add("stub.publicOnixUrl", () -> TestProperties.B_PUBLIC.toString());
        registry.add("stub.counterParty.id", () -> TestProperties.A);
        registry.add("stub.counterParty.publicOnixUrl", () -> TestProperties.A_PUBLIC.toString());
    }

    @AfterAll
    static void stop() {
        ONIX.close();
    }

    @BeforeEach
    void clear() throws Exception {
        ONIX.clear();
        assertThat(call("DELETE", "/received", null).statusCode()).isEqualTo(204);
    }

    @Test
    void acknowledgesANewFlagAndAnswersIt() throws Exception {
        ObjectNode flag = flag("d-new");

        HttpResponse<String> response = call("POST", "/sygnal/deviation/flag", flag);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(response.body()).path("message").path("status").asString()).isEqualTo("ACK");
        List<MockHttp.Request> answers = ONIX.await(ON_FLAG, 1);
        assertThat(answers).hasSize(1);
        JsonNode answer = answers.getFirst().body();
        assertThat(answer.path("context").path("action").asString()).isEqualTo("sygnal/deviation/on_flag");
        assertThat(answer.path("context").path("messageId").asString())
                .isEqualTo(flag.path("context").path("messageId").asString());
        assertThat(answer.path("context").path("receiverUri").asString())
                .isEqualTo("https://onix.hmis-a.example.org/sygnal/receiver");
        assertThat(answer.path("message").path("id").asString()).isEqualTo("d-new");
        assertThat(answer.path("message").path("respondentStatus").asString()).isEqualTo("ACKNOWLEDGED");
    }

    @Test
    void takesALaterFlagOfTheSameDeviationAsAnUpdate() throws Exception {
        call("POST", "/sygnal/deviation/flag", flag("d-closed"));
        ONIX.await(ON_FLAG, 1);
        ObjectNode closing = flag("d-closed");
        ((ObjectNode) closing.get("message")).put("reporterStatus", "CLOSED");

        assertThat(call("POST", "/sygnal/deviation/flag", closing).statusCode()).isEqualTo(200);

        Thread.sleep(1_500);
        assertThat(ONIX.requests(ON_FLAG)).hasSize(1);
        JsonNode received = JSON.readTree(call("GET", "/received?path=/sygnal/deviation/flag", null).body());
        assertThat(received).hasSize(2);
        assertThat(received.get(1).path("body").path("message").path("reporterStatus").asString()).isEqualTo("CLOSED");
        assertThat(received.get(1).path("senderId").asString()).isEqualTo(TestProperties.A);
    }

    @Test
    void refusesAFlagForAnotherFacility() throws Exception {
        ObjectNode flag = flag("d-other");
        ((ObjectNode) flag.get("context")).put("receiverId", "hmis-c.example.org");

        HttpResponse<String> response = call("POST", "/sygnal/deviation/flag", flag);

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(JSON.readTree(response.body()).path("message").path("status").asString()).isEqualTo("NACK");
        Thread.sleep(1_500);
        assertThat(ONIX.requests(ON_FLAG)).isEmpty();
    }

    @Test
    void recordsAndAcknowledgesABecknMessage() throws Exception {
        ObjectNode confirm = JSON.createObjectNode();
        ObjectNode context = confirm.putObject("context");
        context.put("action", "confirm");
        context.put("messageId", "m-1");
        context.put("transactionId", "t-1");
        context.put("bapId", TestProperties.A);

        HttpResponse<String> response = call("POST", "/beckn/confirm", confirm);

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(response.body()).path("message").path("messageId").asString()).isEqualTo("m-1");
        JsonNode received = JSON.readTree(call("GET", "/received", null).body());
        assertThat(received).hasSize(1);
        assertThat(received.get(0).path("path").asString()).isEqualTo("/beckn/confirm");
        assertThat(received.get(0).path("senderId").asString()).isEqualTo(TestProperties.A);
    }

    @Test
    void sendsOnlyTheMessagesOfItsOwnSide() throws Exception {
        ObjectNode request = JSON.createObjectNode();
        request.set("referral", JSON.valueToTree(new org.openphc.cce.stub.hmis.beckn.Referral("ref-1", "t-1",
                "contract-t-1", "ROUTINE", "m-1", TestProperties.A, "https://onix.hmis-a.example.org/bap/receiver",
                TestProperties.B, "https://onix.hmis-b.example.org/bpp/receiver")));
        request.put("action", "on_status");
        request.put("lifecycleState", "BOOKING_CONFIRMED");

        HttpResponse<String> sent = call("POST", "/messages", request);

        assertThat(sent.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(sent.body()).path("ok").asBoolean()).isTrue();
        List<MockHttp.Request> posts = ONIX.requests("/bpp/caller/on_status");
        assertThat(posts).hasSize(1);
        assertThat(posts.getFirst().body().at("/message/contract/contractAttributes/coordinationId").asString())
                .isEqualTo("ref-1");

        // B is not the seeker: it does not send the confirm.
        request.put("action", "confirm");
        HttpResponse<String> refused = call("POST", "/messages", request);
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("sent by hmis-a.example.org");
        assertThat(ONIX.requests("/bap/caller/confirm")).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private static ObjectNode flag(String deviationId) throws IOException {
        ObjectNode flag = (ObjectNode) JSON.readTree(EXAMPLES.resolve("deviation-flag--accepted-overdue.json").toFile());
        ((ObjectNode) flag.get("message")).put("id", deviationId);
        return flag;
    }

    private HttpResponse<String> call(String method, String path, JsonNode body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json");
        request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body.toString()));
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
