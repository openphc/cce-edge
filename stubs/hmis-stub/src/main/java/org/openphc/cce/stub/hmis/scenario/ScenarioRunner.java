package org.openphc.cce.stub.hmis.scenario;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.openphc.cce.stub.hmis.StubProperties;
import org.openphc.cce.stub.hmis.beckn.Action;
import org.openphc.cce.stub.hmis.beckn.BecknMessages;
import org.openphc.cce.stub.hmis.beckn.BecknSender;
import org.openphc.cce.stub.hmis.beckn.Dispatcher;
import org.openphc.cce.stub.hmis.beckn.Referral;
import org.openphc.cce.stub.hmis.beckn.Referrals;
import org.openphc.cce.stub.hmis.beckn.Sent;
import org.openphc.cce.stub.hmis.scenario.Scenario.Step;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Runs a scenario on the stub of the facility that places the referral, A. Its own messages go through
 * its ONIX; B's go through B's stub ({@link Dispatcher}). A run's steps go one after the other, each at
 * its time or as soon as the one before it is done, so they keep their order.
 */
@Component
public class ScenarioRunner {

    private static final Logger log = LoggerFactory.getLogger(ScenarioRunner.class);

    /** A started run: the scenario, its referral, and when each step is due. */
    public record Run(String scenario, String title, Referral referral, List<PlannedStep> steps) {
    }

    public record PlannedStep(String at, String action, String lifecycleState) {
    }

    private final BecknMessages messages;
    private final BecknSender sender;
    private final Dispatcher dispatcher;
    private final Referrals referrals;
    private final StubProperties properties;
    private final Clock clock;
    /** How much faster than written the times run: 1 but in tests. */
    private final double speed;
    private final ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(4, r -> {
        Thread thread = new Thread(r, "scenario");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public ScenarioRunner(BecknMessages messages, BecknSender sender, Dispatcher dispatcher, Referrals referrals,
            StubProperties properties, Clock clock) {
        this(messages, sender, dispatcher, referrals, properties, clock, 1);
    }

    ScenarioRunner(BecknMessages messages, BecknSender sender, Dispatcher dispatcher, Referrals referrals,
            StubProperties properties, Clock clock, double speed) {
        this.messages = messages;
        this.sender = sender;
        this.dispatcher = dispatcher;
        this.referrals = referrals;
        this.properties = properties;
        this.clock = clock;
        this.speed = speed;
    }

    /**
     * Starts a scenario.
     *
     * @param coordinationId the referral a continuing scenario goes on with; none for any other
     * @param urgency        a new referral's urgency; {@code stub.urgency} if {@code null}
     * @throws NoSuchElementException   if there is no such scenario, or no such referral
     * @throws IllegalArgumentException if the referral is missing or not wanted
     * @throws IllegalStateException    if B's messages are needed and B's stub is not configured
     */
    public Run start(String id, String coordinationId, String urgency) {
        Scenario scenario = Scenarios.find(id).orElseThrow(() -> new NoSuchElementException("no scenario " + id));
        Referral referral;
        if (scenario.continues()) {
            if (coordinationId == null) {
                throw new IllegalArgumentException(scenario.id() + " goes on with a referral: give ?referral=<coordinationId>");
            }
            referral = referrals.get(coordinationId)
                    .orElseThrow(() -> new NoSuchElementException("no referral " + coordinationId)).referral();
        } else {
            if (coordinationId != null) {
                throw new IllegalArgumentException(scenario.id() + " places a new referral; it takes no referral");
            }
            referral = messages.newReferral(urgency);
        }
        boolean needsCounterParty = scenario.steps().stream().anyMatch(s -> !sender.sends(referral, s.action()));
        if (needsCounterParty && properties.counterParty().stubUrl() == null) {
            throw new IllegalStateException(scenario.id() + " needs the counter-party's messages, and stub.counterParty.stubUrl is not set");
        }
        referrals.add(referral);

        Instant start = clock.instant();
        List<PlannedStep> planned = scenario.steps().stream()
                .map(s -> new PlannedStep(start.plus(s.at()).toString(), s.action().beckn(), s.lifecycleState()))
                .toList();
        log.info("Started {} on referral {}", scenario.id(), referral.coordinationId());
        schedule(scenario, referral, 0, System.nanoTime());
        return new Run(scenario.id(), scenario.title(), referral, planned);
    }

    /** Schedules step {@code index}, at its time from {@code startNanos}, or at once if that has passed. */
    private void schedule(Scenario scenario, Referral referral, int index, long startNanos) {
        if (index >= scenario.steps().size()) {
            log.info("Finished {} on referral {}", scenario.id(), referral.coordinationId());
            return;
        }
        Step step = scenario.steps().get(index);
        long due = startNanos + (long) (step.at().toNanos() / speed);
        long delay = Math.max(0, due - System.nanoTime());
        executor.schedule(() -> {
            run(referral, step);
            schedule(scenario, referral, index + 1, startNanos);
        }, delay, TimeUnit.NANOSECONDS);
    }

    private void run(Referral referral, Step step) {
        Action action = step.action();
        try {
            dispatcher.dispatch(referral, action, step.lifecycleState(), null);
        } catch (RuntimeException e) {
            log.warn("Step {} on {} failed: {}", action.beckn(), referral.coordinationId(), e.getMessage());
            referrals.record(referral, new Sent(action.beckn(), step.lifecycleState(), null, clock.instant().toString(),
                    null, "not sent: " + e.getMessage(), false));
        }
    }

    /** For tests: waits until every step scheduled so far has run. */
    void awaitIdle(Duration timeout) throws InterruptedException {
        long until = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < until) {
            if (executor.getQueue().isEmpty() && executor.getActiveCount() == 0) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("steps still running after " + timeout);
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
