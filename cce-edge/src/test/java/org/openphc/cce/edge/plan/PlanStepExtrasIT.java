package org.openphc.cce.edge.plan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.edge.support.Plans;
import org.openphc.cce.edge.support.PostgresIT;
import org.openphc.cce.matcher.service.ProtocolDefinitionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * {@link PlanStepExtras} (C-5) on the four example plans, posted through the protocol service as an
 * operator posts them. Every step's extras are those of plan-definition.md section 6.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlanStepExtrasIT extends PostgresIT {

    @LocalServerPort
    private int port;

    @Autowired
    private ProtocolDefinitionService matcherProtocols;

    @Autowired
    private PlanStepExtras extras;

    @Autowired
    private JdbcTemplate jdbc;

    private Plans plans;
    private final List<UUID> posted = new ArrayList<>();

    @BeforeEach
    void plans() {
        plans = new Plans(port, matcherProtocols);
    }

    @AfterEach
    void retire() throws Exception {
        for (UUID id : posted) {
            plans.retire(id);
        }
    }

    @Test
    void readsEveryStepOfTheFourPlansAsSection6Says() throws Exception {
        for (String name : Plans.EXAMPLES) {
            UUID id = post(name);
            Map<String, StepExtras> expected = expected(name);

            for (Map.Entry<String, StepExtras> step : expected.entrySet()) {
                assertThat(extras.of(id, step.getKey())).as("%s %s", name, step.getKey()).contains(step.getValue());
            }
            assertThat(PlanStepExtras.steps(Plans.example(name))).as(name).containsOnlyKeys(expected.keySet());
        }
    }

    @Test
    void answersEmptyForAStepThePlanDoesNotHave() throws Exception {
        assertThat(extras.of(post("referral-routine-demo"), "not_a_step")).isEmpty();
    }

    @Test
    void refusesAPlanThatIsNotStored() {
        UUID unknown = UUID.randomUUID();

        assertThatThrownBy(() -> extras.of(unknown, "placed"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(unknown.toString());
    }

    /** A stored plan never changes (plan-definition.md section 7), so the first read is kept. */
    @Test
    void readsAPlanOnceAndKeepsIt() throws Exception {
        UUID id = post("referral-routine-demo");
        assertThat(extras.of(id, "accepted")).map(StepExtras::state).contains("ACCEPTED");

        jdbc.update("""
                UPDATE protocol_definition
                SET definition = replace(definition::text, '"ACCEPTED"', '"CHANGED"')::jsonb
                WHERE id = ?""", id);

        assertThat(extras.of(id, "accepted")).map(StepExtras::state).contains("ACCEPTED");
    }

    private UUID post(String name) throws Exception {
        UUID id = plans.postCopy(name);
        posted.add(id);
        return id;
    }

    /** plan-definition.md section 6.1 (steps and states) and 6.2 (deadlines and severities). */
    private static Map<String, StepExtras> expected(String plan) {
        boolean emergency = plan.equals("referral-emergency");
        String severity = emergency ? "HIGH" : "MEDIUM";
        Map<String, StepExtras> steps = new LinkedHashMap<>();
        steps.put("placed", new StepExtras("PLACED", null, null, false, false));
        steps.put("received", new StepExtras(null, "NOT_RECEIVED", severity, false, true));
        steps.put("accepted", new StepExtras("ACCEPTED", "SLA_BREACH", severity, false, true));
        steps.put("attended", new StepExtras("ATTENDED", "SLA_BREACH", severity, false, true));
        // In the emergency plan, completed is optional and has no deadline.
        steps.put("completed", emergency
                ? new StepExtras("COMPLETED", null, null, true, false)
                : new StepExtras("COMPLETED", "SLA_BREACH", "LOW", true, true));
        steps.put("no_show", new StepExtras("NO_SHOW", null, null, false, false));
        steps.put("declined", new StepExtras("DECLINED", null, null, true, false));
        steps.put("cancelled", new StepExtras("CANCELLED", null, null, true, false));
        return steps;
    }
}
