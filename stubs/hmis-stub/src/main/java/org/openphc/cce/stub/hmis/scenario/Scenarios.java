package org.openphc.cce.stub.hmis.scenario;

import static org.openphc.cce.stub.hmis.beckn.Action.CONFIRM;
import static org.openphc.cce.stub.hmis.beckn.Action.ON_CONFIRM;
import static org.openphc.cce.stub.hmis.beckn.Action.ON_STATUS;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.openphc.cce.stub.hmis.beckn.Action;
import org.openphc.cce.stub.hmis.scenario.Scenario.Step;

/**
 * The acceptance scenarios' Beckn traffic, as A (the seeker) and B (the provider) send it. The times
 * are well inside the demonstration plan's deadlines (plan-definition.md section 6.2: received 2 min,
 * accepted 5 min, attended 15 min, completed 25 min, from placement), so a message meant to be on time
 * is, and a breach comes only from a message left out.
 *
 * <p>What an observer does during a scenario, such as stopping B's ONIX in AT-4, is not here.
 */
public final class Scenarios {

    static final Duration ANSWER = Duration.ofSeconds(10);

    public static final List<Scenario> ALL = List.of(
            scenario("AT-1", "On time: answered, accepted, attended and closed in time",
                    step(0, CONFIRM, null), step(ANSWER, ON_CONFIRM, null),
                    step(60, ON_STATUS, "BOOKING_CONFIRMED"), step(120, ON_STATUS, "ATTENDED"),
                    step(180, ON_STATUS, "CLOSED")),
            scenario("AT-2", "Not accepted: answered, then nothing",
                    step(0, CONFIRM, null), step(ANSWER, ON_CONFIRM, null)),
            continuation("AT-3", "Late acceptance, after AT-2 (also the end of AT-15, and AT-10's message)",
                    step(0, ON_STATUS, "BOOKING_CONFIRMED")),
            scenario("AT-4", "Not received: confirm only; stop B's ONIX first",
                    step(0, CONFIRM, null)),
            scenario("AT-5", "Declined at receipt",
                    step(0, CONFIRM, null), step(ANSWER, ON_CONFIRM, "PROVIDER_CANCELLED")),
            scenario("AT-6", "Skipped acceptance: attended without an acceptance",
                    step(0, CONFIRM, null), step(ANSWER, ON_CONFIRM, null), step(60, ON_STATUS, "ATTENDED")),
            scenario("AT-7", "Repeats: the same state twice, with different message ids",
                    step(0, CONFIRM, null), step(ANSWER, ON_CONFIRM, null),
                    step(60, ON_STATUS, "BOOKING_CONFIRMED"), step(70, ON_STATUS, "BOOKING_CONFIRMED")),
            scenario("AT-13", "Edge outage: confirm and on_confirm; stop A's edge first",
                    step(0, CONFIRM, null), step(ANSWER, ON_CONFIRM, null)),
            scenario("AT-14", "Counter-party not live: confirm only; then set B's DeDi record",
                    step(0, CONFIRM, null)),
            scenario("AT-15", "Missed and escalated: as AT-2; end it with AT-3",
                    step(0, CONFIRM, null), step(ANSWER, ON_CONFIRM, null)));

    private Scenarios() {
    }

    public static Optional<Scenario> find(String id) {
        return ALL.stream().filter(s -> s.id().equalsIgnoreCase(id)).findFirst();
    }

    private static Scenario scenario(String id, String title, Step... steps) {
        return new Scenario(id, title, false, Arrays.asList(steps));
    }

    private static Scenario continuation(String id, String title, Step... steps) {
        return new Scenario(id, title, true, Arrays.asList(steps));
    }

    private static Step step(long seconds, Action action, String lifecycleState) {
        return step(Duration.ofSeconds(seconds), action, lifecycleState);
    }

    private static Step step(Duration at, Action action, String lifecycleState) {
        return new Step(at, action, lifecycleState);
    }
}
