package org.openphc.cce.edge.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.common.entity.ProtocolDefinition;
import org.openphc.cce.edge.support.Plans;
import org.openphc.cce.edge.support.PostgresIT;
import org.openphc.cce.matcher.service.ProtocolDefinitionService;
import org.openphc.cce.matcher.service.ProtocolInstanceService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * C-11: one {@code ACTIVE} enrolment per referral and plan, kept by V9's partial unique index.
 *
 * <p>The converter posts an export's events at the same time (CR-13), so the first two events of a new
 * referral can be processed at once. The matcher looks for an enrolment and creates one if there is
 * none, with no lock, so both could create one. Here the race is made certain: both events wait for
 * each other before the matcher looks, so both find none and both insert. The index refuses the
 * second, the intake answers it {@code 503}, and the converter's retry then joins the first.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class EnrolmentIndexIT extends PostgresIT {

    private static final Path EXAMPLE = Path.of("../docs/contracts/examples/handoff-cloudevent--on_status-accepted.json");
    private static final String KEY = "test-intake-key";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ProtocolDefinitionService matcherProtocols;

    @MockitoSpyBean
    private ProtocolInstanceService protocolInstances;

    private final HttpClient http = HttpClient.newHttpClient();
    private Plans plans;
    private UUID plan;

    /**
     * A copy of the emergency plan: the test's events carry urgency EMERGENCY, which no plan another
     * test leaves active takes, so they enrol in this plan only.
     */
    @BeforeEach
    void postPlan() throws Exception {
        plans = new Plans(port, matcherProtocols);
        plan = plans.postCopy("referral-emergency");
    }

    @AfterEach
    void retirePlan() throws Exception {
        plans.retire(plan);
    }

    @Test
    void theIndexAllowsOneActiveEnrolmentPerReferralAndPlan() {
        String referral = "referral-" + UUID.randomUUID();
        insertEnrolment(referral, "COMPLETED");
        insertEnrolment(referral, "ACTIVE");

        assertThatThrownBy(() -> insertEnrolment(referral, "ACTIVE"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_protocol_instance_active_enrollment");
        // An ended enrolment beside the active one is allowed.
        insertEnrolment(referral, "COMPLETED");
        assertThat(enrolments(referral)).containsExactlyInAnyOrder("ACTIVE", "COMPLETED", "COMPLETED");
    }

    @Test
    void twoFirstEventsAtOnceMakeOneEnrolmentAndTheRetryJoinsIt() throws Exception {
        String referral = UUID.randomUUID().toString();
        meetBeforeLookingForTheEnrolment(referral);
        ObjectNode confirm = event(referral, "confirm", "SENT", null);
        ObjectNode onConfirm = event(referral, "on_confirm", "RECEIVED", "ACTIVE");

        CompletableFuture<HttpResponse<String>> first = postAsync(confirm);
        CompletableFuture<HttpResponse<String>> second = postAsync(onConfirm);
        List<Integer> statuses = List.of(first.get(30, TimeUnit.SECONDS).statusCode(),
                second.get(30, TimeUnit.SECONDS).statusCode());

        assertThat(statuses).containsExactlyInAnyOrder(202, 503);
        assertThat(enrolments(referral)).containsExactly("ACTIVE");

        // The converter posts the refused event again (CR-14); it now finds the enrolment.
        ObjectNode loser = statuses.get(0) == 503 ? confirm : onConfirm;
        assertThat(postAsync(loser).get(30, TimeUnit.SECONDS).statusCode()).isEqualTo(202);

        assertThat(enrolments(referral)).containsExactly("ACTIVE");
        assertThat(eventLog(confirm)).containsExactly("MATCHED");
        assertThat(eventLog(onConfirm)).containsExactly("MATCHED");
        assertThat(jdbc.queryForList("""
                        SELECT s.action_id FROM step_instance s
                        JOIN protocol_instance p ON p.id = s.protocol_instance_id
                        WHERE p.patient_id = ? AND p.protocol_definition_id = ? AND s.step_status = 'COMPLETED'""",
                String.class, referral, plan))
                .as("completed steps; the referral's steps and their history: %s", jdbc.queryForList("""
                        SELECT p.protocol_definition_id, s.action_id, s.repeat_index, s.step_status, s.created_at,
                               s.completed_at, e.cloudevents_id
                        FROM step_instance s JOIN protocol_instance p ON p.id = s.protocol_instance_id
                        LEFT JOIN matcher_event_log e ON e.id = s.matched_event_id
                        WHERE p.patient_id = ? ORDER BY s.created_at""", referral)
                        + " " + jdbc.queryForList("""
                        SELECT s.action_id, h.id, h.step_status, h.sla_status, h.changed_at
                        FROM step_instance_history h JOIN step_instance s ON s.id = h.step_instance_id
                        JOIN protocol_instance p ON p.id = s.protocol_instance_id
                        WHERE p.patient_id = ? ORDER BY h.id""", referral))
                .containsExactlyInAnyOrder("placed", "received");
    }

    /**
     * Both of the referral's first two enrolments in the test's plan wait for each other before the
     * matcher looks for an existing one. Neither has committed, so both find none.
     */
    private void meetBeforeLookingForTheEnrolment(String referral) {
        CyclicBarrier bothArrived = new CyclicBarrier(2);
        AtomicInteger arrivals = new AtomicInteger();
        doAnswer(call -> {
            ProtocolDefinition definition = call.getArgument(1);
            if (referral.equals(call.getArgument(0)) && plan.equals(definition.getId())
                    && arrivals.incrementAndGet() <= 2) {
                bothArrived.await(20, TimeUnit.SECONDS);
            }
            return call.callRealMethod();
        }).when(protocolInstances).enrollPatient(any(), any(), any());
    }

    /** The contract example as one of the referral's events, with urgency EMERGENCY. */
    private static ObjectNode event(String referral, String action, String direction, String lifecycleState)
            throws Exception {
        ObjectNode event = (ObjectNode) JSON.readTree(Files.readString(EXAMPLE));
        String messageId = UUID.randomUUID().toString();
        event.put("id", action + "/" + messageId + "/" + direction + "/ACK");
        event.put("type", "network.sygnal.handoff." + action);
        event.put("subject", referral);
        ObjectNode data = (ObjectNode) event.get("data");
        data.put("referralId", referral)
                .put("action", action)
                .put("direction", direction)
                .put("outcome", "ACK")
                .put("messageId", messageId)
                .put("urgency", "EMERGENCY");
        if (lifecycleState == null) {
            data.remove("lifecycleState");
        } else {
            data.put("lifecycleState", lifecycleState);
        }
        return event;
    }

    private CompletableFuture<HttpResponse<String>> postAsync(ObjectNode event) {
        return http.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/edge/v1/events"))
                        .header("Content-Type", "application/cloudevents+json")
                        .header("X-API-Key", KEY)
                        .POST(HttpRequest.BodyPublishers.ofString(event.toString())).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private void insertEnrolment(String referral, String status) {
        jdbc.update("""
                INSERT INTO protocol_instance (id, patient_id, protocol_definition_id, enrolled_at, status)
                VALUES (?, ?, ?, now(), ?)""", UUID.randomUUID(), referral, plan, status);
    }

    private List<String> enrolments(String referral) {
        return jdbc.queryForList(
                "SELECT status FROM protocol_instance WHERE patient_id = ? AND protocol_definition_id = ?",
                String.class, referral, plan);
    }

    private List<String> eventLog(ObjectNode event) {
        return jdbc.queryForList("SELECT processing_status FROM matcher_event_log WHERE cloudevents_id = ?",
                String.class, event.get("id").asString());
    }
}
