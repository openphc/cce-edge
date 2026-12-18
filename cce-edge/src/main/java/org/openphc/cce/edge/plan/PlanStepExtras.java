package org.openphc.cce.edge.plan;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The edge's extensions of each stored plan's steps (C-5, plan-definition.md section 5).
 *
 * <p>A plan is read from {@code protocol_definition.definition} the first time one of its steps is
 * needed, and all its steps are kept, by protocol definition id and step id. A stored plan never
 * changes: a new version is a new row (plan-definition.md section 7). So nothing is ever refreshed.
 *
 * <p>Read with SQL rather than through a repository: the edge has two {@code ProtocolDefinitionRepository}
 * beans, the matcher's and the protocol service's, and needs only one column.
 */
@Component
public class PlanStepExtras {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JdbcClient jdbc;
    private final Map<UUID, Map<String, StepExtras>> plans = new ConcurrentHashMap<>();

    public PlanStepExtras(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * The extras of one step.
     *
     * @return empty when the plan has no step of that id
     * @throws IllegalStateException when no plan is stored under that id
     */
    public Optional<StepExtras> of(UUID protocolDefinitionId, String stepId) {
        return Optional.ofNullable(plans.computeIfAbsent(protocolDefinitionId, this::read).get(stepId));
    }

    private Map<String, StepExtras> read(UUID protocolDefinitionId) {
        String definition = jdbc.sql("SELECT definition::text FROM protocol_definition WHERE id = ?")
                .param(protocolDefinitionId)
                .query(String.class)
                .optional()
                .orElseThrow(() -> new IllegalStateException("No protocol_definition " + protocolDefinitionId));
        return steps(JSON.readTree(definition));
    }

    /** Each top-level action is a step: a plan has no nested actions (P-2). */
    static Map<String, StepExtras> steps(JsonNode plan) {
        Map<String, StepExtras> steps = new LinkedHashMap<>();
        for (JsonNode action : plan.path("action")) {
            steps.put(action.path("id").asString(), extras(action));
        }
        return Map.copyOf(steps);
    }

    private static StepExtras extras(JsonNode action) {
        String state = null;
        String deviationType = null;
        String severity = null;
        boolean terminal = false;
        for (JsonNode extension : action.path("extension")) {
            switch (extension.path("url").asString()) {
                case PlanExtensions.STATE -> state = extension.path("valueCode").asString(null);
                case PlanExtensions.DEVIATION_TYPE -> deviationType = extension.path("valueCode").asString(null);
                case PlanExtensions.SEVERITY -> severity = extension.path("valueCode").asString(null);
                case PlanExtensions.TERMINAL -> terminal = extension.path("valueBoolean").asBoolean(false);
                default -> {
                    // tolerance-days is the matcher's; any other extension is not the edge's.
                }
            }
        }
        boolean hasDeadline = !action.path("relatedAction").isEmpty();
        return new StepExtras(state, deviationType, severity, terminal, hasDeadline);
    }
}
