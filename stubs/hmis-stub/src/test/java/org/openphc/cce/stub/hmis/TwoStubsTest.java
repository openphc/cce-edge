package org.openphc.cce.stub.hmis;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * A's stub and B's stub, each behind its own mock ONIX: A places a referral, and B's answer, asked for
 * on A's stub, goes out through B's ONIX with the referral's ids.
 */
class TwoStubsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static final MockHttp ONIX_A = new MockHttp();
    private static final MockHttp ONIX_B = new MockHttp();
    private static ConfigurableApplicationContext stubA;
    private static ConfigurableApplicationContext stubB;

    @BeforeAll
    static void start() {
        stubB = stub(TestProperties.B, ONIX_B, TestProperties.B_PUBLIC, TestProperties.A, TestProperties.A_PUBLIC, null);
        stubA = stub(TestProperties.A, ONIX_A, TestProperties.A_PUBLIC, TestProperties.B, TestProperties.B_PUBLIC,
                url(stubB));
    }

    @AfterAll
    static void stop() {
        stubA.close();
        stubB.close();
        ONIX_A.close();
        ONIX_B.close();
    }

    @Test
    void theProviderAnswersThroughItsOwnOnix() throws Exception {
        HttpResponse<String> started = post(url(stubA) + "/scenarios/AT-4", null);
        assertThat(started.statusCode()).isEqualTo(202);
        JsonNode referral = JSON.readTree(started.body()).path("referral");
        String id = referral.path("coordinationId").asString();
        JsonNode confirm = ONIX_A.await("/bap/caller/confirm", 1).getFirst().body();

        HttpResponse<String> answered = post(url(stubA) + "/referrals/" + id + "/messages", "{\"action\":\"on_confirm\"}");

        assertThat(answered.statusCode()).isEqualTo(200);
        JsonNode sent = JSON.readTree(answered.body());
        assertThat(sent.path("sentBy").asString()).isEqualTo(TestProperties.B);
        assertThat(sent.path("ok").asBoolean()).isTrue();
        List<MockHttp.Request> onConfirms = ONIX_B.requests("/bpp/caller/on_confirm");
        assertThat(onConfirms).hasSize(1);
        JsonNode onConfirm = onConfirms.getFirst().body();
        for (String path : List.of("/context/transactionId", "/context/messageId", "/context/bapId", "/context/bapUri",
                "/context/bppId", "/context/bppUri", "/message/contract/id",
                "/message/contract/contractAttributes/coordinationId",
                "/message/contract/contractAttributes/clinicalUrgencyTier")) {
            assertThat(onConfirm.at(path).asString()).as(path).isEqualTo(confirm.at(path).asString());
        }
        assertThat(onConfirm.at("/context/bppId").asString()).isEqualTo(TestProperties.B);
        assertThat(ONIX_A.requests()).hasSize(1);

        JsonNode atA = JSON.readTree(get(url(stubA) + "/referrals/" + id));
        assertThat(atA.path("messages")).hasSize(2);
        JsonNode atB = JSON.readTree(get(url(stubB) + "/referrals/" + id));
        assertThat(atB.path("messages")).hasSize(1);
    }

    @Test
    void aProviderStepNeedsAKnownReferral() throws Exception {
        assertThat(post(url(stubA) + "/referrals/ref-unknown/messages", "{\"action\":\"on_status\"}").statusCode())
                .isEqualTo(404);
        assertThat(post(url(stubA) + "/scenarios/AT-99", null).statusCode()).isEqualTo(404);
    }

    // ---------------------------------------------------------------- helpers

    private static ConfigurableApplicationContext stub(String id, MockHttp onix, URI publicUrl, String counterParty,
            URI counterPartyPublic, String counterPartyStub) {
        // Arguments, not default properties, so that they win over application.yml's server.port.
        List<String> args = new java.util.ArrayList<>(List.of(
                "--server.port=0",
                "--stub.participantId=" + id,
                "--stub.onixUrl=" + onix.url(),
                "--stub.publicOnixUrl=" + publicUrl,
                "--stub.counterParty.id=" + counterParty,
                "--stub.counterParty.publicOnixUrl=" + counterPartyPublic));
        if (counterPartyStub != null) {
            args.add("--stub.counterParty.stubUrl=" + counterPartyStub);
        }
        return new SpringApplicationBuilder(HmisStubApplication.class).run(args.toArray(String[]::new));
    }

    private static String url(ConfigurableApplicationContext context) {
        return "http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port");
    }

    private static HttpResponse<String> post(String url, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .POST(body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body))
                .build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static String get(String url) throws Exception {
        return HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString()).body();
    }
}
