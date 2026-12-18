package org.openphc.cce.edge.plan;

/**
 * What the edge reads from one step of a stored plan that the matcher has no field for
 * (plan-definition.md sections 2.3 and 5, C-5).
 *
 * @param state         {@code cce-edge-state}, or null when the step reports none
 * @param deviationType {@code cce-edge-deviation-type}; set exactly when the step has a deadline (P-11)
 * @param severity      {@code cce-edge-severity}; set exactly when the step has a deadline (P-11)
 * @param terminal      {@code cce-edge-terminal}: completing the step ends the referral (section 2.4)
 * @param hasDeadline   the step has a {@code relatedAction}, so it is due a set time after another step
 */
public record StepExtras(String state, String deviationType, String severity, boolean terminal,
                         boolean hasDeadline) {
}
