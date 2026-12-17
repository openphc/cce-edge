package org.openphc.cce.stub.hmis;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Posts JSON and returns the answer: to this facility's ONIX callers, and to the counter-party's stub.
 * ONIX signs what it sends on, so the stub sends plain JSON.
 */
@Component
public class HttpJson {

    /** The answer to one post: an HTTP status and its body, or the reason there was none. */
    public record Answer(Integer status, String body, String error) {

        public boolean ok() {
            return status != null && status >= 200 && status <= 299;
        }

        @Override
        public String toString() {
            return status != null ? "HTTP " + status : "no answer: " + error;
        }
    }

    private final JsonMapper json;
    private final HttpClient http;
    private final StubProperties properties;

    public HttpJson(JsonMapper json, StubProperties properties) {
        this.json = json;
        this.properties = properties;
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(properties.timeout())
                .build();
    }

    public Answer post(URI url, JsonNode body) {
        HttpRequest request = HttpRequest.newBuilder(url)
                .timeout(properties.timeout())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)))
                .build();
        try {
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), response.body(), null);
        } catch (IOException e) {
            return new Answer(null, null, e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Answer(null, null, "interrupted");
        }
    }
}
