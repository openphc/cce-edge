package org.openphc.cce.edge.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.openphc.cce.matcher.service.ProtocolDefinitionService;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Posts the example plans through the protocol service's API, as an operator does (R-10).
 *
 * <p>The integration tests share one database and one matcher, and every active plan matches every
 * event. So a test posts a copy of a plan under a {@code url} of its own, which no other test posts,
 * and retires it when done, so that no other test's events match it.
 */
public final class Plans {

    public static final Path DIR = Path.of("../docs/contracts/examples/plans");
    public static final List<String> EXAMPLES = List.of(
            "referral-routine", "referral-urgent", "referral-emergency", "referral-routine-demo");

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String API = "/v1/protocol/protocol-definitions";

    private final HttpClient http = HttpClient.newHttpClient();
    private final int port;
    private final ProtocolDefinitionService matcherProtocols;

    public Plans(int port, ProtocolDefinitionService matcherProtocols) {
        this.port = port;
        this.matcherProtocols = matcherProtocols;
    }

    /** An example plan, as JSON. */
    public static ObjectNode example(String name) throws IOException {
        return (ObjectNode) JSON.readTree(Files.readString(DIR.resolve(name + ".json")));
    }

    /** Posts a copy of an example plan under a url of its own; answers the stored plan's id. */
    public UUID postCopy(String name) throws Exception {
        ObjectNode plan = example(name);
        plan.put("url", plan.get("url").asString() + ":test-" + UUID.randomUUID());
        return post(plan.toString());
    }

    /** Posts a plan, and has the matcher take it up at once rather than within refresh-interval-ms. */
    public UUID post(String planJson) throws Exception {
        String body = JSON.createObjectNode().put("planDefinitionJson", planJson).toString();
        HttpResponse<String> response = send(HttpRequest.newBuilder(url(API))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
        matcherProtocols.refreshProtocolCaches();
        return UUID.fromString(JSON.readTree(response.body()).get("id").asString());
    }

    /** Retires a plan: it stays stored, and the matcher stops matching events to it. */
    public void retire(UUID id) throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(url(API + "/" + id + "/retire"))
                .POST(HttpRequest.BodyPublishers.noBody()));
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        matcherProtocols.refreshProtocolCaches();
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private URI url(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
