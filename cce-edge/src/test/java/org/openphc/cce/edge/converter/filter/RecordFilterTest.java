package org.openphc.cce.edge.converter.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.google.protobuf.util.JsonFormat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.opentelemetry.proto.collector.logs.v1.ExportLogsServiceRequest;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.converter.event.HandoffEvent.Direction;
import org.openphc.cce.edge.converter.filter.RecordFilter.Handoff;
import org.openphc.cce.edge.converter.filter.RecordFilter.Result;
import org.openphc.cce.edge.converter.filter.RecordFilter.Skipped;
import org.openphc.cce.edge.converter.metrics.ConverterMetrics;
import org.openphc.cce.edge.converter.record.AuditRecord;
import org.openphc.cce.edge.converter.record.AuditRecordReader;
import tools.jackson.databind.json.JsonMapper;

/**
 * The rules of section 3.2, on the records ONIX v1.9.4 sent (src/test/resources/otlp) and on records
 * made for one rule each. Facility A, {@code trial-a.example.org}, is the served facility.
 */
public class RecordFilterTest {

    static final String A = "trial-a.example.org";
    static final String B = "trial-b.example.org";
    static final List<String> HANDOFF_ACTIONS = List.of("confirm", "on_confirm", "on_status", "on_update", "cancel");

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final RecordFilter filter = filter(A, HANDOFF_ACTIONS);

    // ---------------------------------------------------------------- the captured records

    @Test
    void keepsAHandoffTheServedFacilitySent() {
        // An on_status that A, as provider, sent through its BPP caller.
        Result result = filter.apply(mixed().get(0));

        assertThat(result).isInstanceOfSatisfying(Handoff.class, h -> {
            assertThat(h.action()).isEqualTo("on_status");
            assertThat(h.direction()).isEqualTo(Direction.SENT);
            assertThat(h.body().path("context").path("bppId").asString()).isEqualTo(A);
        });
    }

    @Test
    void keepsAHandoffTheServedFacilityReceivedEvenWhenRefused() {
        // An on_confirm claimed from B that A's receiver refused, 401: still a hand-off, with outcome NACK.
        Result result = filter.apply(mixed().get(2));

        assertThat(result).isInstanceOfSatisfying(Handoff.class, h -> {
            assertThat(h.action()).isEqualTo("on_confirm");
            assertThat(h.direction()).isEqualTo(Direction.RECEIVED);
        });
    }

    @Test
    void cr3SkipsTheAnswerRecords() {
        assertSkipped(mixed().get(1), SkipReason.NOT_A_REQUEST);
        assertSkipped(confirm().get(1), SkipReason.NOT_A_REQUEST);
    }

    @Test
    void cr6SkipsSygnalTraffic() {
        assertSkipped(mixed().get(4), SkipReason.NOT_A_HANDOFF);
    }

    @Test
    void cr7SkipsAnotherFacilitysHandoff() {
        assertThat(filter(B + ".other", HANDOFF_ACTIONS).apply(confirm().get(0)))
                .isEqualTo(new Skipped(SkipReason.UNKNOWN_PARTICIPANT));
    }

    // ---------------------------------------------------------------- one rule each

    @ParameterizedTest
    @ValueSource(strings = {"not json", "[1, 2]", "\"text\"", "{}", "{\"context\": {}}",
            "{\"context\": {\"action\": 7}}", "{\"context\": {\"action\": \"\"}}", "{\"context\": \"confirm\"}"})
    void cr4SkipsABodyWithoutAnAction(String body) {
        assertSkipped(request(body, A, B), SkipReason.NOT_AN_AUDIT_RECORD);
    }

    @Test
    void cr4SkipsARecordWithoutABody() {
        assertSkipped(request(null, A, B), SkipReason.NOT_AN_AUDIT_RECORD);
    }

    @ParameterizedTest
    @ValueSource(strings = {"search", "select", "init", "status", "on_init", "sygnal/deviation/on_flag"})
    void cr6SkipsActionsThatAreNotHandoffs(String action) {
        assertSkipped(request(body(action), A, B), SkipReason.NOT_A_HANDOFF);
    }

    @Test
    void cr6TakesTheActionsFromConfiguration() {
        RecordFilter onlyConfirm = filter(A, List.of("confirm"));

        assertThat(onlyConfirm.apply(request(body("confirm"), A, B))).isInstanceOf(Handoff.class);
        assertThat(onlyConfirm.apply(request(body("on_status"), A, B)))
                .isEqualTo(new Skipped(SkipReason.NOT_A_HANDOFF));
    }

    @Test
    void cr7DecidesTheDirection() {
        assertThat(((Handoff) filter.apply(request(body("confirm"), A, B))).direction()).isEqualTo(Direction.SENT);
        assertThat(((Handoff) filter.apply(request(body("confirm"), B, A))).direction()).isEqualTo(Direction.RECEIVED);
        assertSkipped(request(body("confirm"), B, "c.example.org"), SkipReason.UNKNOWN_PARTICIPANT);
        assertSkipped(request(body("confirm"), null, null), SkipReason.UNKNOWN_PARTICIPANT);
    }

    // ---------------------------------------------------------------- order and counting

    @Test
    void appliesTheRulesInOrder() {
        // A record that more than one rule would skip is counted under the first.
        AuditRecord answerWithoutJson = new AuditRecord("not json", Instant.EPOCH, "response", 200, "x", "y", "p", "c");
        assertSkipped(answerWithoutJson, SkipReason.NOT_A_REQUEST);
        assertSkipped(request("{}", "x", "y"), SkipReason.NOT_AN_AUDIT_RECORD);
        assertSkipped(request(body("search"), "x", "y"), SkipReason.NOT_A_HANDOFF);
    }

    @Test
    void countsEveryRecordAndEverySkipByReason() {
        assertThat(skipped(SkipReason.NOT_A_REQUEST)).isZero();
        for (AuditRecord record : mixed()) {
            filter.apply(record);
        }
        filter.apply(request("not json", A, B));
        filter.apply(request(body("confirm"), B, "c.example.org"));

        assertThat(registry.get("cce.edge.converter.records.received").counter().count()).isEqualTo(8);
        assertThat(skipped(SkipReason.NOT_A_REQUEST)).isEqualTo(3);
        assertThat(skipped(SkipReason.NOT_AN_AUDIT_RECORD)).isEqualTo(1);
        assertThat(skipped(SkipReason.NOT_A_HANDOFF)).isEqualTo(1);
        assertThat(skipped(SkipReason.UNKNOWN_PARTICIPANT)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- helpers, also used by the event tests

    private RecordFilter filter(String participantId, List<String> actions) {
        return new RecordFilter(JsonMapper.builder().build(), new ConverterMetrics(registry),
                properties(participantId, actions));
    }

    private void assertSkipped(AuditRecord record, SkipReason reason) {
        assertThat(filter.apply(record)).isEqualTo(new Skipped(reason));
    }

    private double skipped(SkipReason reason) {
        return registry.get("cce.edge.converter.records.skipped").tag("reason", reason.name()).counter().count();
    }

    private static List<AuditRecord> mixed() {
        return records("/otlp/export-mixed.json");
    }

    private static List<AuditRecord> confirm() {
        return records("/otlp/export-confirm.json");
    }

    static AuditRecord request(String body, String sender, String receiver) {
        return new AuditRecord(body, Instant.EPOCH, "request", 200, sender, receiver, "bap:x:onix", "c");
    }

    static String body(String action) {
        return "{\"context\":{\"action\":\"" + action + "\",\"bapId\":\"" + A + "\",\"bppId\":\"" + B + "\"}}";
    }

    /** The settings of section 8 that the filter and builders read; the rest at their defaults. */
    public static EdgeProperties properties(String participantId, List<String> handoffActions) {
        return new EdgeProperties(participantId, "http://onix:8080/sygnal/caller",
                new EdgeProperties.Onix(Duration.ofSeconds(10)),
                new EdgeProperties.Network("test.example.org/test_network_registry"),
                new EdgeProperties.Registry("http://registry/dedi", Duration.ofSeconds(5), Duration.ofHours(1)),
                new EdgeProperties.Outbox(Duration.ofSeconds(5), 20, Duration.ofHours(1)),
                new EdgeProperties.Converter(4317, handoffActions, 5, Duration.ofMillis(500)));
    }

    /** The records of an OTLP export kept as JSON under src/test/resources. */
    public static List<AuditRecord> records(String resource) {
        try (InputStream in = RecordFilterTest.class.getResourceAsStream(resource)) {
            ExportLogsServiceRequest.Builder export = ExportLogsServiceRequest.newBuilder();
            JsonFormat.parser().merge(new String(in.readAllBytes(), StandardCharsets.UTF_8), export);
            return new AuditRecordReader().read(export.build());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
