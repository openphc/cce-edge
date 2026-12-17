package org.openphc.cce.stub.hmis.scenario;

import java.time.Duration;
import java.util.List;
import org.openphc.cce.stub.hmis.beckn.Action;

/**
 * The Beckn traffic of one acceptance scenario (requirements.md section 3).
 *
 * @param continues whether it continues a referral placed by an earlier scenario, instead of placing
 *                  one with {@code confirm}
 * @param steps     in order, each at its time from the start
 */
public record Scenario(String id, String title, boolean continues, List<Step> steps) {

    /** One message: its time from the start, its action, and the {@code lifecycleState} it reports. */
    public record Step(Duration at, Action action, String lifecycleState) {
    }
}
