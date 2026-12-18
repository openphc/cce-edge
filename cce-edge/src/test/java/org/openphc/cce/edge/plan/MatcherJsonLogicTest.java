package org.openphc.cce.edge.plan;

import static org.assertj.core.api.Assertions.assertThat;

import ca.uhn.fhir.context.FhirContext;
import org.junit.jupiter.api.Test;
import org.openphc.cce.common.fhir.FhirExpressionEvaluator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * How the matcher's evaluator, Apache Johnzon 2.0.2, reads an {@code or} (D-32). When no operand is
 * true it returns the last operand unevaluated, and an unevaluated expression counts as true. A last
 * {@code false} is returned as itself, so every {@code or} in a plan ends with one (P-8).
 *
 * <p>If a new version of the library reads {@code or} as JSON logic specifies, the first test fails:
 * the plans' trailing {@code false} can then go.
 */
class MatcherJsonLogicTest {

    private static final FhirExpressionEvaluator MATCHER = new FhirExpressionEvaluator(FhirContext.forR4());
    private static final JsonNode EVENT = JsonMapper.builder().build()
            .readTree("{\"role\":\"SEEKER\",\"action\":\"confirm\",\"urgency\":\"EMERGENCY\"}");

    /** Both operands are false, yet the or is read as true. */
    @Test
    void anOrOfFalseExpressionsIsReadAsTrue() {
        assertThat(matches("{\"or\":[{\"==\":[{\"var\":\"event.urgency\"},\"ROUTINE\"]},"
                + "{\"!\":[{\"var\":\"event.urgency\"}]}]}")).isTrue();
    }

    @Test
    void anOrEndingWithFalseIsReadAsJsonLogicSpecifies() {
        assertThat(matches("{\"or\":[{\"==\":[{\"var\":\"event.urgency\"},\"ROUTINE\"]},"
                + "{\"!\":[{\"var\":\"event.urgency\"}]},false]}")).isFalse();
        assertThat(matches("{\"or\":[{\"==\":[{\"var\":\"event.urgency\"},\"EMERGENCY\"]},"
                + "{\"!\":[{\"var\":\"event.urgency\"}]},false]}")).isTrue();
        assertThat(matches("{\"or\":[{\"==\":[{\"var\":\"event.urgency\"},\"ROUTINE\"]},"
                + "{\"!\":[{\"var\":\"event.reasonCode\"}]},false]}")).isTrue();
    }

    /** and falls back to its last operand only when every operand is true, so its result is right. */
    @Test
    void anAndIsReadAsJsonLogicSpecifies() {
        assertThat(matches("{\"and\":[{\"==\":[{\"var\":\"event.role\"},\"SEEKER\"]},"
                + "{\"==\":[{\"var\":\"event.action\"},\"cancel\"]}]}")).isFalse();
        assertThat(matches("{\"and\":[{\"==\":[{\"var\":\"event.role\"},\"SEEKER\"]},"
                + "{\"==\":[{\"var\":\"event.action\"},\"confirm\"]}]}")).isTrue();
    }

    private static boolean matches(String condition) {
        return MATCHER.evaluate("text/jsonlogic", condition, EVENT);
    }
}
