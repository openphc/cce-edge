package org.openphc.cce.edge.sygnal.outbox;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.onix.OnixClient;
import org.openphc.cce.edge.support.PostgresIT;
import org.openphc.cce.edge.sygnal.SygnalMetrics;
import org.openphc.cce.edge.sygnal.outbox.OutboxRow.FailureReason;
import org.openphc.cce.edge.sygnal.outbox.OutboxRow.Status;
import org.openphc.cce.edge.sygnal.registry.RegistryClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The outbox sender on PostgreSQL, against a stand-in for the installation's ONIX and for the DeDi
 * service: each row of the result table of sygnal-exchange.md section 5, the back-off, the order of a
 * deviation's flags, and two senders on one database (N-5).
 */
class OutboxSenderIT extends PostgresIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path FLAG = Path.of("..", "docs", "contracts", "examples", "deviation-flag--accepted-overdue.json");
    private static final Path REGISTRY = Path.of("src", "test", "resources", "registry", "query-test-network.json");
    private static final String NETWORK = "test.example.org/test_network_registry";
    private static final String PROVIDER = "hmis-b.example.org";
    private static final String CENTRE = "centre.example.org";
    private static final String ACK = "{\"message\":{\"status\":\"ACK\"}}";
    private static final String NACK = "{\"message\":{\"status\":\"NACK\",\"error\":{\"code\":\"30001\",\"message\":\"bad flag\"}}}";
    private static final int MAX_ATTEMPTS = 3;

    /** What a stand-in answers: a status, a body, and how long it waits first. */
    private record Answer(int status, String body, long delayMillis) {
    }

    /** A flag ONIX received: the path it was posted to, and the message. */
    private record Received(String path, JsonNode flag) {
    }

    private static final HttpServer STAND_IN;
    private static final AtomicReference<Answer> REGISTRY_ANSWER = new AtomicReference<>();
    private static final AtomicReference<Function<JsonNode, Answer>> ONIX_ANSWER = new AtomicReference<>();
    private static final List<Received> RECEIVED = new CopyOnWriteArrayList<>();

    static {
        try {
            STAND_IN = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        STAND_IN.createContext("/registry/dedi/query/" + NETWORK, exchange -> answer(exchange, REGISTRY_ANSWER.get()));
        STAND_IN.createContext("/sygnal/caller/", exchange -> {
            JsonNode flag = JSON.readTree(exchange.getRequestBody().readAllBytes());
            RECEIVED.add(new Received(exchange.getRequestURI().getRawPath(), flag));
            answer(exchange, ONIX_ANSWER.get().apply(flag));
        });
        STAND_IN.setExecutor(java.util.concurrent.Executors.newFixedThreadPool(4));
        STAND_IN.start();
    }

    @DynamicPropertySource
    static void standIns(DynamicPropertyRegistry properties) {
        String base = "http://127.0.0.1:" + STAND_IN.getAddress().getPort();
        properties.add("cce.edge.onixCallerUrl", () -> base + "/sygnal/caller");
        properties.add("cce.edge.registry.url", () -> base + "/registry/dedi");
        properties.add("cce.edge.network.id", () -> NETWORK);
        // Read the registry at every lookup, so that a test's registry answer applies at once.
        properties.add("cce.edge.registry.cacheTtl", () -> "1ms");
        properties.add("cce.edge.outbox.maxAttempts", () -> MAX_ATTEMPTS);
    }

    @Autowired
    OutboxSender sender;
    @Autowired
    OutboxRepository outbox;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void reset() throws IOException {
        jdbc.sql("DELETE FROM sygnal_outbox").update();
        RECEIVED.clear();
        REGISTRY_ANSWER.set(new Answer(200, Files.readString(REGISTRY), 0));
        ONIX_ANSWER.set(flag -> new Answer(200, ACK, 0));
    }

    @Test
    void sendsAFlagToTheReceiversRecordedUrl() {
        UUID deviation = deviation();
        JsonNode queued = flag(deviation, PROVIDER, "OPEN");
        UUID row = outbox.queue(deviation, "hmis-a.example.org", PROVIDER, queued);

        assertThat(sender.sendDue()).isEqualTo(1);

        OutboxRow sent = outbox.find(row).orElseThrow();
        assertThat(sent.status()).isEqualTo(Status.SENT);
        assertThat(sent.failureReason()).isNull();
        assertThat(sent.attempts()).isEqualTo(1);
        assertThat(sent.lastStatusCode()).isEqualTo(200);
        assertThat(sent.sentAt()).isNotNull();
        assertThat(sent.payload().path("context").path("receiverUri").asString())
                .isEqualTo("https://b.example.org/sygnal/receiver");

        assertThat(RECEIVED).singleElement().satisfies(received -> {
            assertThat(received.path()).isEqualTo("/sygnal/caller/sygnal/deviation/flag");
            assertThat(received.flag()).isEqualTo(sent.payload());
            // Only the address was filled in.
            ((ObjectNode) queued.path("context")).put("receiverUri", "https://b.example.org/sygnal/receiver");
            assertThat(received.flag()).isEqualTo(queued);
        });
        assertThat(meters.get("cce.edge.outbox.pending").gauge().value()).isZero();
    }

    @Test
    void aReceiverWithNoLiveRecordFailsAndIsNotSent() {
        UUID deviation = deviation();
        UUID absent = outbox.queue(deviation, "hmis-a.example.org", "hmis-x.example.org", flag(deviation, "hmis-x.example.org", "OPEN"));
        UUID revoked = outbox.queue(deviation, "hmis-a.example.org", "hmis-c.example.org", flag(deviation, "hmis-c.example.org", "OPEN"));
        double before = failed(FailureReason.NOT_REGISTERED);

        assertThat(sender.sendDue()).isEqualTo(2);

        for (UUID id : List.of(absent, revoked)) {
            OutboxRow row = outbox.find(id).orElseThrow();
            assertThat(row.status()).isEqualTo(Status.FAILED);
            assertThat(row.failureReason()).isEqualTo(FailureReason.NOT_REGISTERED);
            assertThat(row.lastStatusCode()).isNull();
        }
        assertThat(RECEIVED).isEmpty();
        assertThat(failed(FailureReason.NOT_REGISTERED)).isEqualTo(before + 2);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "400 | " + NACK,
            "404 | ''",
            "200 | " + NACK})
    void aRefusalIsFinal(int status, String body) {
        ONIX_ANSWER.set(flag -> new Answer(status, body, 0));
        UUID deviation = deviation();
        UUID row = outbox.queue(deviation, "hmis-a.example.org", PROVIDER, flag(deviation, PROVIDER, "OPEN"));
        double before = failed(FailureReason.REFUSED);

        sender.sendDue();
        makeDue(row);
        sender.sendDue();

        OutboxRow refused = outbox.find(row).orElseThrow();
        assertThat(refused.status()).isEqualTo(Status.FAILED);
        assertThat(refused.failureReason()).isEqualTo(FailureReason.REFUSED);
        assertThat(refused.lastStatusCode()).isEqualTo(status);
        assertThat(refused.attempts()).isEqualTo(1);
        assertThat(RECEIVED).hasSize(1);
        assertThat(failed(FailureReason.REFUSED)).isEqualTo(before + 1);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "408 | ''",
            "429 | ''",
            "500 | " + NACK,
            "503 | ''"})
    void anyOtherAnswerIsRetriedWithTheSameMessageId(int status, String body) {
        ONIX_ANSWER.set(flag -> new Answer(status, body, 0));
        UUID deviation = deviation();
        UUID row = outbox.queue(deviation, "hmis-a.example.org", PROVIDER, flag(deviation, PROVIDER, "OPEN"));

        sender.sendDue();
        OutboxRow first = outbox.find(row).orElseThrow();
        assertThat(first.status()).isEqualTo(Status.PENDING);
        assertThat(first.attempts()).isEqualTo(1);
        assertThat(first.lastStatusCode()).isEqualTo(status);
        assertThat(waitAfter(first)).isBetween(Duration.ofMillis(1500), Duration.ofMillis(2500));

        // Not due yet: nothing is sent.
        assertThat(sender.sendDue()).isZero();

        ONIX_ANSWER.set(flag -> new Answer(200, ACK, 0));
        makeDue(row);
        sender.sendDue();

        assertThat(outbox.find(row).orElseThrow().status()).isEqualTo(Status.SENT);
        assertThat(RECEIVED).hasSize(2);
        assertThat(RECEIVED.get(1).flag().path("context").path("messageId"))
                .isEqualTo(RECEIVED.get(0).flag().path("context").path("messageId"));
    }

    @Test
    void anUnreachableOnixOrRegistryIsRetried() {
        UUID deviation = deviation();
        UUID row = outbox.queue(deviation, "hmis-a.example.org", PROVIDER, flag(deviation, PROVIDER, "OPEN"));

        REGISTRY_ANSWER.set(new Answer(503, "", 0));
        sender.sendDue();
        OutboxRow afterRegistry = outbox.find(row).orElseThrow();
        assertThat(afterRegistry.status()).isEqualTo(Status.PENDING);
        assertThat(afterRegistry.lastStatusCode()).isNull();
        assertThat(RECEIVED).isEmpty();

        // ONIX's answer takes longer than the edge waits (callTimeout, PT10S, is too long for a
        // test, so the stand-in closes the exchange instead: no answer at all).
        REGISTRY_ANSWER.set(new Answer(200, readRegistry(), 0));
        ONIX_ANSWER.set(flag -> null);
        makeDue(row);
        sender.sendDue();
        OutboxRow afterOnix = outbox.find(row).orElseThrow();
        assertThat(afterOnix.status()).isEqualTo(Status.PENDING);
        assertThat(afterOnix.attempts()).isEqualTo(2);
        assertThat(afterOnix.lastStatusCode()).isNull();
        assertThat(waitAfter(afterOnix)).isBetween(Duration.ofMillis(3500), Duration.ofMillis(4500));
    }

    @Test
    void givesUpAfterMaxAttempts() {
        ONIX_ANSWER.set(flag -> new Answer(503, "", 0));
        UUID deviation = deviation();
        UUID row = outbox.queue(deviation, "hmis-a.example.org", PROVIDER, flag(deviation, PROVIDER, "OPEN"));
        double before = failed(FailureReason.GAVE_UP);

        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            makeDue(row);
            sender.sendDue();
        }
        makeDue(row);
        sender.sendDue();

        OutboxRow gaveUp = outbox.find(row).orElseThrow();
        assertThat(gaveUp.status()).isEqualTo(Status.FAILED);
        assertThat(gaveUp.failureReason()).isEqualTo(FailureReason.GAVE_UP);
        assertThat(gaveUp.attempts()).isEqualTo(MAX_ATTEMPTS);
        assertThat(gaveUp.lastStatusCode()).isEqualTo(503);
        assertThat(RECEIVED).hasSize(MAX_ATTEMPTS);
        assertThat(failed(FailureReason.GAVE_UP)).isEqualTo(before + 1);
    }

    @Test
    void backsOffTwoToTheAttemptsSecondsUpToMaxBackoff() {
        assertThat(OutboxSender.backoff(1, Duration.ofHours(1))).isEqualTo(Duration.ofSeconds(2));
        assertThat(OutboxSender.backoff(5, Duration.ofHours(1))).isEqualTo(Duration.ofSeconds(32));
        assertThat(OutboxSender.backoff(12, Duration.ofHours(1))).isEqualTo(Duration.ofHours(1));
        assertThat(OutboxSender.backoff(100, Duration.ofHours(1))).isEqualTo(Duration.ofHours(1));
    }

    /**
     * A closing flag waits while the flag it closes is retried, and is then sent after it. A flag of
     * the same deviation to another receiver does not wait.
     */
    @Test
    void aClosingFlagNeverOvertakesItsOpenFlag() {
        ONIX_ANSWER.set(flag -> PROVIDER.equals(flag.path("context").path("receiverId").asString())
                ? new Answer(503, "", 0) : new Answer(200, ACK, 0));
        UUID deviation = deviation();
        UUID open = outbox.queue(deviation, "hmis-a.example.org", PROVIDER, flag(deviation, PROVIDER, "OPEN"));
        UUID toCentre = outbox.queue(deviation, "hmis-a.example.org", CENTRE, flag(deviation, CENTRE, "OPEN"));
        UUID closing = outbox.queue(deviation, "hmis-a.example.org", PROVIDER, flag(deviation, PROVIDER, "CLOSED"));

        assertThat(sender.sendDue()).isEqualTo(2);
        assertThat(outbox.find(open).orElseThrow().status()).isEqualTo(Status.PENDING);
        assertThat(outbox.find(toCentre).orElseThrow().status()).isEqualTo(Status.SENT);
        assertThat(outbox.find(closing).orElseThrow().attempts()).isZero();
        assertThat(meters.get("cce.edge.outbox.pending").gauge().value()).isEqualTo(2);

        ONIX_ANSWER.set(flag -> new Answer(200, ACK, 0));
        makeDue(open);
        assertThat(sender.sendDue()).isEqualTo(2);

        assertThat(RECEIVED).extracting(r -> r.flag().path("context").path("receiverId").asString() + " "
                        + r.flag().path("message").path("reporterStatus").asString())
                .containsExactly(PROVIDER + " OPEN", CENTRE + " OPEN", PROVIDER + " OPEN", PROVIDER + " CLOSED");
        assertThat(outbox.find(closing).orElseThrow().status()).isEqualTo(Status.SENT);
    }

    /** N-5: two edges on one database. Each flag is sent once. */
    @Test
    void twoSendersOnOneDatabaseNeverSendAFlagTwice(@Autowired RegistryClient registry, @Autowired OnixClient onix,
                                                    @Autowired SygnalMetrics metrics,
                                                    @Autowired PlatformTransactionManager transactions,
                                                    @Autowired EdgeProperties props) throws Exception {
        ONIX_ANSWER.set(flag -> new Answer(200, ACK, 20));
        int flags = 30;
        for (int i = 0; i < flags; i++) {
            UUID deviation = deviation();
            outbox.queue(deviation, "hmis-a.example.org", PROVIDER, flag(deviation, PROVIDER, "OPEN"));
        }
        OutboxSender other = new OutboxSender(outbox, registry, onix, metrics, transactions, props);

        CountDownLatch start = new CountDownLatch(1);
        CompletableFuture<Integer> first = CompletableFuture.supplyAsync(() -> awaitThen(start, sender::sendDue));
        CompletableFuture<Integer> second = CompletableFuture.supplyAsync(() -> awaitThen(start, other::sendDue));
        start.countDown();

        assertThat(first.get() + second.get()).isEqualTo(flags);
        assertThat(RECEIVED).hasSize(flags);
        assertThat(RECEIVED.stream().map(r -> r.flag().path("context").path("messageId").asString()).distinct())
                .hasSize(flags);
        assertThat(jdbc.sql("SELECT count(*) FROM sygnal_outbox WHERE status = 'SENT' AND attempts = 1")
                .query(Long.class).single()).isEqualTo(flags);
    }

    // ---- helpers ----

    private static void answer(HttpExchange exchange, Answer answer) throws IOException {
        if (answer == null) {
            exchange.close();
            return;
        }
        try {
            Thread.sleep(answer.delayMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(answer.status(), body.length == 0 ? -1 : body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static <T> T awaitThen(CountDownLatch start, java.util.function.Supplier<T> work) {
        try {
            start.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return work.get();
    }

    private static String readRegistry() {
        try {
            return Files.readString(REGISTRY);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The contract's flag example, for this deviation and receiver, with a new messageId. */
    private static JsonNode flag(UUID deviation, String receiver, String reporterStatus) {
        try {
            ObjectNode flag = (ObjectNode) JSON.readTree(Files.readString(FLAG));
            ObjectNode context = (ObjectNode) flag.path("context");
            context.put("networkId", NETWORK);
            context.put("receiverId", receiver);
            context.remove("receiverUri");
            context.put("messageId", UUID.randomUUID().toString());
            ObjectNode message = (ObjectNode) flag.path("message");
            message.put("id", deviation.toString());
            message.put("reporterStatus", reporterStatus);
            return flag;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A sygnal_deviation row, with the plan, enrolment and step it belongs to. */
    private UUID deviation() {
        UUID plan = UUID.randomUUID();
        UUID enrolment = UUID.randomUUID();
        UUID step = UUID.randomUUID();
        UUID deviation = UUID.randomUUID();
        jdbc.sql("INSERT INTO protocol_definition (id, url, version, status, definition)"
                + " VALUES (:id, :url, '1.0.0', 'ACTIVE', '{}')").param("id", plan).param("url", "urn:test:" + plan).update();
        jdbc.sql("INSERT INTO protocol_instance (id, patient_id, protocol_definition_id, enrolled_at, status)"
                + " VALUES (:id, :referral, :plan, now(), 'ACTIVE')")
                .param("id", enrolment).param("referral", "referral-" + step).param("plan", plan).update();
        jdbc.sql("INSERT INTO step_instance (id, protocol_instance_id, action_id, step_status, required_behavior)"
                + " VALUES (:id, :enrolment, 'accepted', 'NOT_STARTED', 'must')")
                .param("id", step).param("enrolment", enrolment).update();
        jdbc.sql("""
                        INSERT INTO sygnal_deviation (id, participant_id, counterparty_id, referral_id, step_instance_id,
                                                      deviation_type, severity, expected_state, observed_state,
                                                      reporter_status, report)
                        VALUES (:id, 'hmis-a.example.org', :provider, :referral, :step,
                                'SLA_BREACH', 'MEDIUM', 'ACCEPTED', 'PLACED', 'OPEN', '{}')""")
                .param("id", deviation).param("provider", PROVIDER).param("referral", "referral-" + step)
                .param("step", step).update();
        return deviation;
    }

    private void makeDue(UUID row) {
        jdbc.sql("UPDATE sygnal_outbox SET next_attempt_at = now() WHERE id = :id").param("id", row).update();
    }

    /** How long after its last attempt a row waits. */
    private Duration waitAfter(OutboxRow row) {
        OffsetDateTime now = jdbc.sql("SELECT now()").query(OffsetDateTime.class).single();
        return Duration.between(now, row.nextAttemptAt());
    }

    private double failed(FailureReason reason) {
        return meters.get("cce.edge.outbox.failed").tag("reason", reason.name()).counter().count();
    }
}
