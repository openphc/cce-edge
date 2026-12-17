package org.openphc.cce.stub.hmis.beckn;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.Reader;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.openphc.cce.stub.hmis.TestProperties;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The messages carry what the converter reads, as the audit fields file lists it, and the patient data
 * of AT-9 (a) only outside it.
 */
class BecknMessagesTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path AUDIT_FIELDS = Path.of("../../docs/contracts/onix/audit-fields.yaml");
    /** Read by the converter when present; the stub's scenarios report no deviation reason. */
    private static final String REASON_CODE = "message.contract.contractAttributes.deviation.reasonCode.code";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-05T08:00:00Z"), ZoneOffset.UTC);

    private final BecknMessages messages = messages(false);
    private final Referral referral = messages.newReferral(null);

    @ParameterizedTest
    @EnumSource(Action.class)
    void carriesEveryFieldTheConverterReads(Action action) throws IOException {
        ObjectNode message = messages.build(referral, action, "BOOKING_CONFIRMED", null);

        for (String path : auditFields(action)) {
            if (!path.equals(REASON_CODE)) {
                assertThat(at(message, path).isString()).as(path).isTrue();
            }
        }
        JsonNode context = message.path("context");
        assertThat(context.path("action").asString()).isEqualTo(action.beckn());
        assertThat(context.path("bapId").asString()).isEqualTo(TestProperties.A);
        assertThat(context.path("bapUri").asString()).isEqualTo("https://onix.hmis-a.example.org/bap/receiver");
        assertThat(context.path("bppId").asString()).isEqualTo(TestProperties.B);
        assertThat(context.path("bppUri").asString()).isEqualTo("https://onix.hmis-b.example.org/bpp/receiver");
        assertThat(context.path("timestamp").asString()).isEqualTo("2026-12-05T08:00:00Z");
        assertThat(at(message, "message.contract.contractAttributes.lifecycleState").asString())
                .isEqualTo("BOOKING_CONFIRMED");
    }

    @Test
    void everyMessageOfAReferralRepeatsItsIdsAndUrgency() {
        Referral urgent = messages.newReferral("URGENT");
        List<ObjectNode> sent = List.of(
                messages.build(urgent, Action.CONFIRM, null, null),
                messages.build(urgent, Action.ON_CONFIRM, null, null),
                messages.build(urgent, Action.ON_STATUS, "ATTENDED", null));

        for (ObjectNode message : sent) {
            assertThat(at(message, "context.transactionId").asString()).isEqualTo(urgent.transactionId());
            assertThat(at(message, "message.contract.id").asString()).isEqualTo(urgent.contractId());
            assertThat(at(message, "message.contract.contractAttributes.coordinationId").asString())
                    .isEqualTo(urgent.coordinationId());
            assertThat(at(message, "message.contract.contractAttributes.clinicalUrgencyTier").asString())
                    .isEqualTo("URGENT");
        }
        assertThat(at(sent.get(0), "message.contract.contractAttributes.lifecycleState").asString())
                .isEqualTo(BecknMessages.DEFAULT_STATE);
    }

    @Test
    void anOnConfirmRepeatsItsConfirmsMessageIdAndAStatusHasItsOwn() {
        String confirm = at(messages.build(referral, Action.CONFIRM, null, null), "context.messageId").asString();
        String onConfirm = at(messages.build(referral, Action.ON_CONFIRM, null, null), "context.messageId").asString();
        String status1 = at(messages.build(referral, Action.ON_STATUS, "BOOKING_CONFIRMED", null), "context.messageId").asString();
        String status2 = at(messages.build(referral, Action.ON_STATUS, "BOOKING_CONFIRMED", null), "context.messageId").asString();

        assertThat(confirm).isEqualTo(referral.confirmMessageId());
        assertThat(onConfirm).isEqualTo(confirm);
        assertThat(status1).isNotEqualTo(confirm).isNotEqualTo(status2);
        assertThat(at(messages.build(referral, Action.ON_STATUS, null, "m-given"), "context.messageId").asString())
                .isEqualTo("m-given");
    }

    @Test
    void patientDataIsOnlyOutsideTheAuditFields() throws IOException {
        ObjectNode withPatient = messages(true).build(referral, Action.CONFIRM, null, null);
        ObjectNode without = messages.build(referral, Action.CONFIRM, null, null);

        assertThat(withPatient.toString()).contains("Zarina Qwertyson", "MRN-7Q4X-0099");
        assertThat(without.toString()).doesNotContain("Zarina Qwertyson", "MRN-7Q4X-0099");
        // What ONIX exports in selective mode: only the listed paths.
        StringBuilder exported = new StringBuilder();
        for (String path : auditFields(Action.CONFIRM)) {
            exported.append(at(withPatient, path).toString());
        }
        assertThat(exported.toString()).doesNotContain("Zarina Qwertyson", "MRN-7Q4X-0099");
    }

    // ---------------------------------------------------------------- helpers

    private static BecknMessages messages(boolean patient) {
        return new BecknMessages(TestProperties.a(URI.create("http://onix-a:8080"), null, patient), JSON, CLOCK);
    }

    @SuppressWarnings("unchecked")
    private static List<String> auditFields(Action action) throws IOException {
        try (Reader reader = Files.newBufferedReader(AUDIT_FIELDS)) {
            Map<String, Object> file = new Yaml().load(reader);
            Map<String, List<String>> selected = (Map<String, List<String>>) file.get("selectedFields");
            assertThat(selected).containsKey(action.beckn());
            return selected.get(action.beckn());
        }
    }

    private static JsonNode at(JsonNode node, String dottedPath) {
        return node.at("/" + dottedPath.replace('.', '/'));
    }
}
