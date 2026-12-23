package org.openphc.cce.edge.sygnal.registry;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openphc.cce.edge.sygnal.SygnalMetrics;
import org.openphc.cce.edge.sygnal.registry.RegistryClient.Result;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link RegistryClient} against a stand-in DeDi service (D-36, sygnal-exchange.md section 5). The
 * answer, src/test/resources/registry/query-test-network.json, has the shape the demonstration
 * network's registry gave on 2026-12-22, with made-up ids and no keys.
 */
class RegistryClientTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String NETWORK = "test.example.org/test_network_registry";
    private static final Path ANSWER = Path.of("src/test/resources/registry/query-test-network.json");

    private HttpServer dedi;
    private final AtomicReference<Answer> answer = new AtomicReference<>();
    private final List<String> requested = new CopyOnWriteArrayList<>();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final MutableClock clock = new MutableClock();

    private record Answer(int status, String body, long delayMillis) {
    }

    @BeforeEach
    void startRegistry() throws IOException {
        answer.set(new Answer(200, Files.readString(ANSWER), 0));
        dedi = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        dedi.createContext("/", exchange -> {
            requested.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getRawPath());
            Answer a = answer.get();
            sleep(a.delayMillis());
            byte[] body = a.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(a.status(), body.length == 0 ? -1 : body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        dedi.start();
    }

    @AfterEach
    void stopRegistry() {
        dedi.stop(0);
    }

    private RegistryClient client(String url, Duration timeout) {
        return new RegistryClient(url, NETWORK, timeout, Duration.ofHours(1), JSON, new SygnalMetrics(meters), clock);
    }

    private RegistryClient client() {
        return client("http://127.0.0.1:" + dedi.getAddress().getPort() + "/registry/dedi/", Duration.ofSeconds(2));
    }

    @Test
    void findsTheReceiversRecordByItsSubscriberId() {
        RegistryClient.Lookup lookup = client().find("hmis-b.example.org");

        assertThat(lookup.result()).isEqualTo(Result.FOUND);
        assertThat(lookup.record()).isEqualTo(new RegistryRecord(
                "hmis-b.example.org", "https://b.example.org/sygnal/receiver", "live"));
        // The network id's slash stays a slash: DeDi addresses <namespace>/<registry>.
        assertThat(requested).containsExactly("GET /registry/dedi/query/" + NETWORK);
    }

    @ParameterizedTest
    @CsvSource({
            "hmis-x.example.org, no record in the network's registry",
            "hmis-c.example.org, 'no live record with a url, state [revoked]'",
            "hmis-d.example.org, 'no live record with a url, state [live]'"})
    void aReceiverWithNoLiveRecordIsNotRegistered(String receiver, String detail) {
        RegistryClient.Lookup lookup = client().find(receiver);

        assertThat(lookup.result()).isEqualTo(Result.NOT_REGISTERED);
        assertThat(lookup.record()).isNull();
        assertThat(lookup.detail()).isEqualTo(detail);
    }

    @Test
    void takesTheLiveRecordWhenASubscriberHasSeveral() throws IOException {
        String body = Files.readString(ANSWER).replace("\"hmis-c.example.org\"", "\"hmis-b.example.org\"");
        answer.set(new Answer(200, body, 0));

        assertThat(client().find("hmis-b.example.org").record().url()).isEqualTo("https://b.example.org/sygnal/receiver");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "503 | {\"message\":\"unavailable\"}      | registry answered HTTP 503",
            "404 | {\"message\":\"registry not found\"} | registry answered HTTP 404",
            "200 | not json                          | registry answer is not JSON",
            "200 | {\"message\":\"ok\",\"data\":{}}     | registry answer has no data.records"})
    void anAnswerThatCannotBeReadLeavesTheReceiverUnavailable(int status, String body, String detail) {
        answer.set(new Answer(status, body, 0));

        RegistryClient.Lookup lookup = client().find("hmis-b.example.org");

        assertThat(lookup.result()).isEqualTo(Result.UNAVAILABLE);
        assertThat(lookup.detail()).isEqualTo(detail);
    }

    @Test
    void aTimeoutOrAClosedPortLeavesTheReceiverUnavailable() throws IOException {
        answer.set(new Answer(200, Files.readString(ANSWER), 2_000));
        RegistryClient.Lookup slow = client(
                "http://127.0.0.1:" + dedi.getAddress().getPort() + "/registry/dedi", Duration.ofMillis(200))
                .find("hmis-b.example.org");
        assertThat(slow.result()).isEqualTo(Result.UNAVAILABLE);
        assertThat(slow.detail()).startsWith("registry unreachable: ");

        int closed;
        try (ServerSocket socket = new ServerSocket(0)) {
            closed = socket.getLocalPort();
        }
        RegistryClient.Lookup none = client("http://127.0.0.1:" + closed + "/registry/dedi", Duration.ofSeconds(2))
                .find("hmis-b.example.org");
        assertThat(none.result()).isEqualTo(Result.UNAVAILABLE);
    }

    @Test
    void keepsTheAnswerForTheCacheTtl() {
        RegistryClient client = client();

        client.find("hmis-a.example.org");
        client.find("hmis-b.example.org");
        clock.advance(Duration.ofMinutes(59));
        client.find("hmis-x.example.org");
        assertThat(requested).hasSize(1);

        clock.advance(Duration.ofMinutes(1));
        client.find("hmis-a.example.org");
        assertThat(requested).hasSize(2);
    }

    @Test
    void keepsNoAnswerThatCouldNotBeRead() throws IOException {
        RegistryClient client = client();
        answer.set(new Answer(503, "", 0));
        assertThat(client.find("hmis-b.example.org").result()).isEqualTo(Result.UNAVAILABLE);

        answer.set(new Answer(200, Files.readString(ANSWER), 0));
        assertThat(client.find("hmis-b.example.org").result()).isEqualTo(Result.FOUND);
        assertThat(requested).hasSize(2);
    }

    @Test
    void countsEachLookupByResult() {
        RegistryClient client = client();
        client.find("hmis-a.example.org");
        client.find("hmis-b.example.org");
        client.find("hmis-c.example.org");

        assertThat(lookups("found")).isEqualTo(2);
        assertThat(lookups("not_registered")).isEqualTo(1);
        assertThat(lookups("unavailable")).isZero();
    }

    private double lookups(String result) {
        return meters.get("cce.edge.registry.lookups").tag("result", result).counter().count();
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A clock the test moves on. */
    private static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-12-22T10:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }
}
