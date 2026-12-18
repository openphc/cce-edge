package org.openphc.cce.edge.plan;

/**
 * The URLs of the extensions a referral plan's steps carry (plan-definition.md section 2.3). The
 * matcher reads {@link #TOLERANCE_DAYS}; the protocol service and the matcher ignore the others,
 * which only the edge reads.
 */
public final class PlanExtensions {

    public static final String BASE = "http://openphc.org/fhir/StructureDefinition/";

    /** {@code valueInteger}, 1 to 366: the grace after the due date. Read by the matcher. */
    public static final String TOLERANCE_DAYS = BASE + "tolerance-days";

    /** {@code valueCode}: the referral state the step reports, sent as expected and observed state. */
    public static final String STATE = BASE + "cce-edge-state";

    /** {@code valueCode} {@code NOT_RECEIVED} or {@code SLA_BREACH}: sent when the deadline is breached. */
    public static final String DEVIATION_TYPE = BASE + "cce-edge-deviation-type";

    /** {@code valueCode} {@code LOW}, {@code MEDIUM} or {@code HIGH}: sent with the deviation. */
    public static final String SEVERITY = BASE + "cce-edge-severity";

    /** {@code valueBoolean} {@code true}: the step ends the referral (plan-definition.md section 2.4). */
    public static final String TERMINAL = BASE + "cce-edge-terminal";

    private PlanExtensions() {
    }
}
