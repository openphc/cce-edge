package org.openphc.cce.edge.plan;

import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.openphc.cce.common.fhir.PlanDefinitionParser;
import org.openphc.cce.common.fhir.PlanDefinitionParser.RelatedStepInfo;
import org.openphc.cce.common.fhir.PlanDefinitionParser.StepMetadata;
import org.openphc.cce.edge.support.Plans;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Every plan in {@code docs/contracts/examples/plans/} against {@code plan-definition.schema.json} and
 * the edge's rules P-1 to P-12 (plan-definition.md section 4), in CI, before any is posted (R-10). The
 * edge does not check them itself (L-14). Offsets are read by the matcher's own
 * {@link PlanDefinitionParser}, as the matcher reads them when it schedules a step (P-7).
 *
 * <p>Each rule is also shown to catch a plan that breaks it.
 */
class PlanRulesTest {

    private static final Path SCHEMAS = Path.of("../docs/contracts/schemas");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Pattern STEP_ID = Pattern.compile("^[a-z][a-z0-9_]{0,63}$");
    private static final Set<String> OPERATORS = Set.of("var", "==", "!=", "and", "or", "!", "in", "if");
    /** P-7: the units accepted, in minutes. The matcher also takes mo and a, whose length varies. */
    private static final Map<String, Long> UNIT_MINUTES = Map.of("min", 1L, "h", 60L, "d", 24 * 60L, "wk", 7 * 24 * 60L);
    private static final long MAX_MINUTES = 366 * 24 * 60L;

    private static Schema planSchema;
    private static Set<String> handoffFields;
    private static PlanDefinitionParser parser;

    @BeforeAll
    static void load() throws IOException {
        try (InputStream in = Files.newInputStream(SCHEMAS.resolve("plan-definition.schema.json"))) {
            planSchema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(in);
        }
        JsonNode handoff = JSON.readTree(Files.readString(SCHEMAS.resolve("handoff-event.schema.json")));
        handoffFields = new HashSet<>(handoff.get("properties").propertyNames());
        parser = new PlanDefinitionParser(FhirContext.forR4());
    }

    static Stream<String> examples() {
        return Plans.EXAMPLES.stream();
    }

    @ParameterizedTest
    @MethodSource("examples")
    void everyExamplePlanMatchesTheSchema(String name) throws IOException {
        assertThat(planSchema.validate(Plans.example(name))).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("examples")
    void everyExamplePlanFollowsTheRules(String name) throws IOException {
        assertThat(violations(Plans.example(name))).isEmpty();
    }

    /** P-1: each plan is its own; two plans of one url would be versions of each other. */
    @Test
    void noTwoExamplePlansShareAUrl() throws IOException {
        List<String> urls = new ArrayList<>();
        for (String name : Plans.EXAMPLES) {
            urls.add(Plans.example(name).get("url").asString());
        }
        assertThat(urls).doesNotHaveDuplicates();
    }

    /** The demonstration's deadlines, as the matcher schedules them. */
    @Test
    void theMatcherReadsTheDemonstrationDeadlines() throws IOException {
        Map<String, String> deadlines = new LinkedHashMap<>();
        for (StepMetadata step : parser.extractSteps(parser.parse(Plans.example("referral-routine-demo").toString()))) {
            for (RelatedStepInfo after : step.relatedSteps()) {
                deadlines.put(step.id(), after.actionId() + " +" + after.offsetValue().toPlainString() + " " + after.offsetUnit());
            }
        }
        assertThat(deadlines).containsExactly(
                Map.entry("received", "placed +2 min"),
                Map.entry("accepted", "placed +5 min"),
                Map.entry("attended", "placed +15 min"),
                Map.entry("completed", "placed +25 min"));
    }

    static Stream<Arguments> brokenPlans() {
        return Stream.of(
                broken("P-1", "a draft", plan -> plan.put("status", "draft")),
                broken("P-1", "no version", plan -> plan.remove("version")),
                broken("P-2", "two steps with one id", plan -> step(plan, "received").put("id", "placed")),
                broken("P-2", "a step id with capitals", plan -> step(plan, "no_show").put("id", "noShow")),
                broken("P-2", "a nested action", plan -> step(plan, "no_show").putArray("action")
                        .add(step(plan, "cancelled").deepCopy())),
                broken("P-3", "two entry steps", plan -> step(plan, "received").remove("relatedAction")),
                broken("P-3", "a terminal entry step", plan -> extension(step(plan, "placed"), PlanExtensions.TERMINAL)
                        .put("valueBoolean", true)),
                broken("P-4", "a deadline from an unknown step", plan -> after(plan, "accepted").put("actionId", "nowhere")),
                broken("P-4", "two related actions", plan -> ((ArrayNode) step(plan, "accepted").get("relatedAction"))
                        .add(after(plan, "attended").deepCopy())),
                broken("P-4", "a loop", plan -> {
                    after(plan, "accepted").put("actionId", "attended");
                    after(plan, "attended").put("actionId", "accepted");
                }),
                broken("P-5", "an optional step with a deadline", plan -> {
                    step(plan, "received").put("requiredBehavior", "could");
                }),
                broken("P-7", "months", plan -> after(plan, "accepted").set("offsetDuration", offset(1, "mo"))),
                broken("P-7", "no time", plan -> after(plan, "accepted").set("offsetDuration", offset(0, "min"))),
                broken("P-7", "a part of a minute", plan -> after(plan, "accepted")
                        .set("offsetDuration", offset(1.5, "min"))),
                broken("P-7", "more than 366 days", plan -> after(plan, "accepted").set("offsetDuration", offset(53, "wk"))),
                broken("P-8", "another operator", plan -> condition(plan, "received",
                        "{\"and\":[{\"==\":[{\"var\":\"event.role\"},\"SEEKER\"]},{\"<\":[{\"var\":\"event.action\"},\"z\"]}]}")),
                broken("P-8", "a field the event does not have", plan -> condition(plan, "received",
                        "{\"and\":[{\"==\":[{\"var\":\"event.role\"},\"SEEKER\"]},{\"==\":[{\"var\":\"event.patientName\"},\"x\"]}]}")),
                broken("P-8", "a var outside the event", plan -> condition(plan, "received",
                        "{\"and\":[{\"==\":[{\"var\":\"event.role\"},\"SEEKER\"]},{\"==\":[{\"var\":\"action\"},\"x\"]}]}")),
                broken("P-8", "a condition that is not an object", plan -> condition(plan, "received", "[true]")),
                broken("P-8", "an or without a last false", plan -> condition(plan, "received",
                        "{\"and\":[{\"==\":[{\"var\":\"event.role\"},\"SEEKER\"]},"
                                + "{\"or\":[{\"==\":[{\"var\":\"event.urgency\"},\"ROUTINE\"]},{\"!\":[{\"var\":\"event.urgency\"}]}]}]}")),
                broken("P-9", "no role test first", plan -> condition(plan, "received",
                        "{\"and\":[{\"==\":[{\"var\":\"event.action\"},\"on_confirm\"]},{\"==\":[{\"var\":\"event.role\"},\"SEEKER\"]}]}")),
                broken("P-9", "two roles", plan -> condition(plan, "no_show",
                        "{\"and\":[{\"==\":[{\"var\":\"event.role\"},\"PROVIDER\"]},{\"==\":[{\"var\":\"event.action\"},\"on_status\"]}]}")),
                broken("P-10", "a deadline from a terminal step", plan -> after(plan, "attended").put("actionId", "completed")),
                broken("P-11", "a deadline without a severity", plan -> removeExtension(step(plan, "received"), PlanExtensions.SEVERITY)),
                broken("P-11", "a deviation type without a deadline", plan -> extension(step(plan, "no_show"),
                        PlanExtensions.DEVIATION_TYPE).put("valueCode", "SLA_BREACH")),
                broken("P-11", "a grace without a deadline", plan -> extension(step(plan, "no_show"),
                        PlanExtensions.TOLERANCE_DAYS).put("valueInteger", 1)),
                broken("P-12", "two steps with one state", plan -> extension(step(plan, "no_show"), PlanExtensions.STATE)
                        .put("valueCode", "ACCEPTED")));
    }

    @ParameterizedTest(name = "{0}: {1}")
    @MethodSource("brokenPlans")
    void eachRuleCatchesAPlanThatBreaksIt(String rule, String description, Consumer<ObjectNode> breakIt) throws IOException {
        ObjectNode plan = Plans.example("referral-routine-demo");
        breakIt.accept(plan);

        assertThat(violations(plan)).as(description).anyMatch(v -> v.startsWith(rule + " "));
    }

    // ---------------------------------------------------------------- the rules

    /** Every way the plan breaks rules P-1 to P-12, each starting with the rule's id. */
    static List<String> violations(JsonNode plan) {
        List<String> violations = new ArrayList<>();

        // P-1
        if (!"PlanDefinition".equals(plan.path("resourceType").asString(null))
                || !"active".equals(plan.path("status").asString(null))) {
            violations.add("P-1 not an active PlanDefinition");
        }
        if (plan.path("url").asString("").isBlank() || plan.path("version").asString("").isBlank()) {
            violations.add("P-1 url or version missing");
        }

        // P-2
        Map<String, JsonNode> steps = new LinkedHashMap<>();
        for (JsonNode action : plan.path("action")) {
            String id = action.path("id").asString("");
            if (!STEP_ID.matcher(id).matches()) {
                violations.add("P-2 step id " + id + " is not of the form " + STEP_ID);
            }
            if (action.has("action")) {
                violations.add("P-2 " + id + " has nested actions");
            }
            if (steps.put(id, action) != null) {
                violations.add("P-2 step id " + id + " is used twice");
            }
        }
        if (steps.size() < 2) {
            violations.add("P-2 fewer than two steps");
        }

        // P-3
        List<String> entries = steps.values().stream()
                .filter(s -> required(s) && s.path("relatedAction").isEmpty())
                .map(s -> s.path("id").asString())
                .toList();
        if (entries.size() != 1) {
            violations.add("P-3 entry steps " + entries + ", not exactly one");
        } else if (terminal(steps.get(entries.get(0)))) {
            violations.add("P-3 the entry step " + entries.get(0) + " is terminal");
        }

        Set<String> roles = new HashSet<>();
        Set<String> states = new HashSet<>();
        for (Map.Entry<String, JsonNode> entry : steps.entrySet()) {
            String id = entry.getKey();
            JsonNode step = entry.getValue();
            JsonNode related = step.path("relatedAction");
            boolean hasDeadline = !related.isEmpty();

            // P-4
            if (related.size() > 1) {
                violations.add("P-4 " + id + " has " + related.size() + " related actions");
            }
            String after = related.path(0).path("actionId").asString(null);
            if (hasDeadline && (after == null || after.equals(id) || !steps.containsKey(after))) {
                violations.add("P-4 " + id + " counts its deadline from " + after + ", which is not another step");
            }
            // P-5
            if (hasDeadline && !required(step)) {
                violations.add("P-5 " + id + " has a deadline but is optional");
            }
            // P-7, the form of the offset as written; its value is checked as the matcher reads it, below.
            JsonNode offset = related.path(0).path("offsetDuration");
            if (hasDeadline && !offset.path("unit").asString("").equals(offset.path("code").asString(null))) {
                violations.add("P-7 " + id + ": unit and code differ");
            }

            // P-8 and P-9
            conditionViolations(id, step, roles, violations);

            // P-10
            if (after != null && steps.containsKey(after) && terminal(steps.get(after))) {
                violations.add("P-10 " + id + " counts its deadline from the terminal step " + after);
            }
            // P-11
            for (String url : List.of(PlanExtensions.DEVIATION_TYPE, PlanExtensions.SEVERITY)) {
                if (hasDeadline != (extensionValue(step, url) != null)) {
                    violations.add("P-11 " + id + (hasDeadline ? " has a deadline without " : " has no deadline but has ") + url);
                }
            }
            if (!hasDeadline && extensionValue(step, PlanExtensions.TOLERANCE_DAYS) != null) {
                violations.add("P-11 " + id + " has no deadline but has " + PlanExtensions.TOLERANCE_DAYS);
            }
            // P-12
            JsonNode state = extensionValue(step, PlanExtensions.STATE);
            if (state != null && !states.add(state.asString())) {
                violations.add("P-12 state " + state.asString() + " is on two steps");
            }
        }
        if (roles.size() > 1) {
            violations.add("P-9 the steps name different roles: " + roles);
        }

        // P-4: no loop, and every step with a deadline is reached from the entry step.
        if (entries.size() == 1) {
            Set<String> reached = new HashSet<>(entries);
            Deque<String> frontier = new ArrayDeque<>(entries);
            while (!frontier.isEmpty()) {
                String current = frontier.pop();
                steps.forEach((id, step) -> {
                    if (current.equals(step.path("relatedAction").path(0).path("actionId").asString(null))
                            && reached.add(id)) {
                        frontier.push(id);
                    }
                });
            }
            steps.forEach((id, step) -> {
                if (!step.path("relatedAction").isEmpty() && !reached.contains(id)) {
                    violations.add("P-4 " + id + " is not reached from the entry step, or is in a loop");
                }
            });
        }

        // P-7, as the matcher's parser reads the offsets.
        try {
            for (StepMetadata step : parser.extractSteps(parser.parse(plan.toString()))) {
                for (RelatedStepInfo deadline : step.relatedSteps()) {
                    offsetViolation(step.id(), deadline.offsetValue(), deadline.offsetUnit(), violations);
                }
            }
        } catch (RuntimeException e) {
            violations.add("P-7 the matcher's parser cannot read the plan: " + e.getMessage());
        }
        return violations;
    }

    private static void offsetViolation(String id, BigDecimal value, String unit, List<String> violations) {
        Long unitMinutes = UNIT_MINUTES.get(unit);
        if (value == null || unitMinutes == null) {
            violations.add("P-7 " + id + ": unit " + unit + " is not min, h, d or wk");
        } else if (value.stripTrailingZeros().scale() > 0) {
            violations.add("P-7 " + id + ": " + value.toPlainString() + " " + unit + " is not a whole number");
        } else {
            long minutes = value.longValueExact() * unitMinutes;
            if (minutes < 1 || minutes > MAX_MINUTES) {
                violations.add("P-7 " + id + ": " + value.toPlainString() + " " + unit + " is not between 1 minute and 366 days");
            }
        }
    }

    /** P-8: the operators and fields a condition may use. P-9: it starts with the role test. */
    private static void conditionViolations(String id, JsonNode step, Set<String> roles, List<String> violations) {
        JsonNode condition;
        try {
            condition = JSON.readTree(step.path("trigger").path(0).path("condition").path("expression").asString(""));
        } catch (RuntimeException e) {
            violations.add("P-8 " + id + ": the condition is not JSON");
            return;
        }
        if (!condition.isObject()) {
            violations.add("P-8 " + id + ": the condition is not a JSON object");
            return;
        }
        Set<String> operators = new HashSet<>();
        Set<String> vars = new HashSet<>();
        List<String> ors = new ArrayList<>();
        walk(condition, operators, vars, ors);
        for (String or : ors) {
            violations.add("P-8 " + id + ": an or that does not end with false (D-32): " + or);
        }
        operators.removeAll(OPERATORS);
        if (!operators.isEmpty()) {
            violations.add("P-8 " + id + " uses the operators " + operators);
        }
        for (String var : vars) {
            if (!var.startsWith("event.") || !handoffFields.contains(var.substring("event.".length()))) {
                violations.add("P-8 " + id + " reads " + var + ", not a field of the hand-off event");
            }
        }

        JsonNode first = condition.path("and").path(0).path("==");
        if (condition.size() == 1 && condition.has("and")
                && "event.role".equals(first.path(0).path("var").asString(null))
                && Set.of("SEEKER", "PROVIDER").contains(first.path(1).asString(""))) {
            roles.add(first.path(1).asString());
        } else {
            violations.add("P-9 " + id + ": the condition is not an and starting with the role test");
        }
    }

    /** Collects the operators and vars of a condition, and each or whose last operand is not false. */
    private static void walk(JsonNode node, Set<String> operators, Set<String> vars, List<String> badOrs) {
        if (node.isArray()) {
            node.forEach(child -> walk(child, operators, vars, badOrs));
        } else if (node.isObject()) {
            for (Map.Entry<String, JsonNode> operation : node.properties()) {
                operators.add(operation.getKey());
                JsonNode arguments = operation.getValue();
                if (operation.getKey().equals("var")) {
                    vars.add(arguments.isArray() ? arguments.path(0).asString("") : arguments.asString(""));
                    continue;
                }
                if (operation.getKey().equals("or")) {
                    JsonNode last = arguments.path(arguments.size() - 1);
                    if (!arguments.isArray() || !last.isBoolean() || last.asBoolean()) {
                        badOrs.add(node.toString());
                    }
                }
                walk(arguments, operators, vars, badOrs);
            }
        }
    }

    private static boolean required(JsonNode step) {
        return "must".equals(step.path("requiredBehavior").asString(null));
    }

    private static boolean terminal(JsonNode step) {
        JsonNode value = extensionValue(step, PlanExtensions.TERMINAL);
        return value != null && value.asBoolean(false);
    }

    /** The value of a step's extension, whatever its type, or null. */
    private static JsonNode extensionValue(JsonNode step, String url) {
        for (JsonNode extension : step.path("extension")) {
            if (url.equals(extension.path("url").asString(null))) {
                for (Map.Entry<String, JsonNode> field : extension.properties()) {
                    if (field.getKey().startsWith("value")) {
                        return field.getValue();
                    }
                }
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- breaking a plan

    private static Arguments broken(String rule, String description, Consumer<ObjectNode> breakIt) {
        return Arguments.of(rule, description, breakIt);
    }

    private static ObjectNode step(ObjectNode plan, String id) {
        for (JsonNode action : plan.get("action")) {
            if (id.equals(action.get("id").asString())) {
                return (ObjectNode) action;
            }
        }
        throw new IllegalArgumentException("no step " + id);
    }

    private static ObjectNode after(ObjectNode plan, String id) {
        return (ObjectNode) step(plan, id).get("relatedAction").get(0);
    }

    /** The step's extension of that url, added if it has none. */
    private static ObjectNode extension(ObjectNode step, String url) {
        ArrayNode extensions = step.has("extension") ? (ArrayNode) step.get("extension") : step.putArray("extension");
        for (JsonNode extension : extensions) {
            if (url.equals(extension.get("url").asString())) {
                return (ObjectNode) extension;
            }
        }
        return extensions.addObject().put("url", url);
    }

    private static void removeExtension(ObjectNode step, String url) {
        ArrayNode extensions = (ArrayNode) step.get("extension");
        for (int i = extensions.size() - 1; i >= 0; i--) {
            if (url.equals(extensions.get(i).get("url").asString())) {
                extensions.remove(i);
            }
        }
    }

    private static void condition(ObjectNode plan, String id, String expression) {
        ((ObjectNode) step(plan, id).get("trigger").get(0).get("condition")).put("expression", expression);
    }

    private static ObjectNode offset(Number value, String unit) {
        ObjectNode offset = JSON.createObjectNode();
        if (value instanceof Double d) {
            offset.put("value", d);
        } else {
            offset.put("value", value.longValue());
        }
        return offset.put("unit", unit).put("system", "http://unitsofmeasure.org").put("code", unit);
    }
}
