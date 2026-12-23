package org.openphc.cce.edge.sygnal.outbox;

import java.time.Duration;
import java.util.Optional;
import org.openphc.cce.edge.config.EdgeProperties;
import org.openphc.cce.edge.onix.OnixClient;
import org.openphc.cce.edge.onix.OnixResult;
import org.openphc.cce.edge.sygnal.SygnalMetrics;
import org.openphc.cce.edge.sygnal.outbox.OutboxRow.FailureReason;
import org.openphc.cce.edge.sygnal.registry.RegistryClient;
import org.openphc.cce.edge.util.ExceptionMessages;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Sends the queued flags (C-15, sygnal-exchange.md section 5). Every {@code cce.edge.outbox.interval}
 * it claims due rows one at a time, each in its own transaction, and for each:
 *
 * <ol>
 *   <li>finds the receiver's record in the network's registry and sets the flag's
 *       {@code context.receiverUri} to its url;</li>
 *   <li>posts the flag to the Sygnal caller module of the installation's ONIX, which signs it and
 *       sends it on;</li>
 *   <li>applies the result table of section 5.</li>
 * </ol>
 *
 * <p>The row stays locked while it is sent, so a second edge on the same database skips it (N-5). A
 * retry waits {@code min(maxBackoff, 2^attempts s)}. After {@code maxAttempts} the row is
 * {@code FAILED}, reason {@code GAVE_UP}. A {@code FAILED} row is final.
 */
@Component
public class OutboxSender implements SchedulingConfigurer {

    private static final Logger log = LoggerFactory.getLogger(OutboxSender.class);

    /** The most rows one run sends, so that a run ends even while flags keep being queued. */
    static final int MAX_ROWS_PER_RUN = 100;

    private final OutboxRepository outbox;
    private final RegistryClient registry;
    private final OnixClient onix;
    private final SygnalMetrics metrics;
    private final TransactionTemplate transaction;
    private final EdgeProperties.Outbox settings;

    public OutboxSender(OutboxRepository outbox, RegistryClient registry, OnixClient onix, SygnalMetrics metrics,
                        PlatformTransactionManager transactions, EdgeProperties props) {
        this.outbox = outbox;
        this.registry = registry;
        this.onix = onix;
        this.metrics = metrics;
        this.transaction = new TransactionTemplate(transactions);
        this.settings = props.outbox();
    }

    /** Runs every {@code cce.edge.outbox.interval}, the first time one interval after start. */
    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.addFixedDelayTask(new FixedDelayTask(this::run, settings.interval(), settings.interval()));
    }

    private void run() {
        try {
            sendDue();
        } catch (RuntimeException e) {
            // The database is unavailable, for example. The rows stay as they were; the next run
            // claims them again.
            log.error("The outbox sender stopped: {}", ExceptionMessages.rootMessage(e), e);
        }
    }

    /** Sends the due rows, at most {@link #MAX_ROWS_PER_RUN}, and returns how many it handled. */
    public int sendDue() {
        int handled = 0;
        while (handled < MAX_ROWS_PER_RUN && Boolean.TRUE.equals(transaction.execute(status -> sendOne()))) {
            handled++;
        }
        metrics.outboxPending(outbox.countPending());
        return handled;
    }

    /** In a transaction: claims one row and handles it. False when no row is due. */
    private boolean sendOne() {
        Optional<OutboxRow> claimed = outbox.claimNext();
        claimed.ifPresent(this::handle);
        return claimed.isPresent();
    }

    /** What became of one attempt. {@code statusCode} is ONIX's, null when no answer came. */
    private record Outcome(Kind kind, FailureReason reason, Integer statusCode, String detail) {

        enum Kind { SENT, FAILED, RETRY }

        static Outcome sent(int statusCode) {
            return new Outcome(Kind.SENT, null, statusCode, null);
        }

        static Outcome failed(FailureReason reason, Integer statusCode, String detail) {
            return new Outcome(Kind.FAILED, reason, statusCode, detail);
        }

        static Outcome retry(Integer statusCode, String detail) {
            return new Outcome(Kind.RETRY, null, statusCode, detail);
        }
    }

    private void handle(OutboxRow row) {
        JsonNode payload = row.payload().deepCopy();
        Outcome outcome;
        try {
            outcome = send(row, payload);
        } catch (RuntimeException e) {
            // A payload the edge built wrongly, for example. Retried, so that it ends as GAVE_UP rather
            // than being claimed first at every run.
            outcome = Outcome.retry(null, "cannot send: " + ExceptionMessages.rootMessage(e));
        }
        apply(row, payload, row.attempts() + 1, outcome);
    }

    private Outcome send(OutboxRow row, JsonNode payload) {
        RegistryClient.Lookup lookup = registry.find(row.receiverId());
        switch (lookup.result()) {
            case NOT_REGISTERED -> {
                return Outcome.failed(FailureReason.NOT_REGISTERED, null, lookup.detail());
            }
            case UNAVAILABLE -> {
                return Outcome.retry(null, lookup.detail());
            }
            case FOUND -> {
            }
        }
        ObjectNode context = (ObjectNode) payload.required("context");
        context.put("receiverUri", lookup.record().url());
        OnixResult result = onix.post(context.path("action").asString(), payload);
        if (result.isSuccess()) {
            return Outcome.sent(result.status());
        }
        Integer status = result.unreachable() ? null : result.status();
        if (result.isPermanentRefusal()) {
            return Outcome.failed(FailureReason.REFUSED, status, result.reason());
        }
        return Outcome.retry(status, result.reason());
    }

    private void apply(OutboxRow row, JsonNode payload, int attempts, Outcome outcome) {
        switch (outcome.kind()) {
            case SENT -> {
                outbox.sent(row.id(), payload, attempts, outcome.statusCode());
                log.info("Flag sent: {}", describe(row, payload, attempts));
            }
            case FAILED -> fail(row, payload, attempts, outcome.statusCode(), outcome.reason(), outcome.detail());
            case RETRY -> {
                if (attempts >= settings.maxAttempts()) {
                    fail(row, payload, attempts, outcome.statusCode(), FailureReason.GAVE_UP, outcome.detail());
                } else {
                    Duration wait = backoff(attempts, settings.maxBackoff());
                    outbox.retryLater(row.id(), payload, attempts, outcome.statusCode(), wait);
                    log.warn("Flag not sent, retry in {}: {}; {}", wait, outcome.detail(),
                            describe(row, payload, attempts));
                }
            }
        }
    }

    private void fail(OutboxRow row, JsonNode payload, int attempts, Integer statusCode, FailureReason reason,
                      String detail) {
        outbox.failed(row.id(), payload, attempts, statusCode, reason);
        metrics.outboxFailed(reason);
        log.warn("Flag failed, {}: {}; {}", reason, detail, describe(row, payload, attempts));
    }

    /** {@code min(maxBackoff, 2^attempts s)}. */
    static Duration backoff(int attempts, Duration maxBackoff) {
        if (attempts >= 31) {
            return maxBackoff;
        }
        Duration wait = Duration.ofSeconds(1L << attempts);
        return wait.compareTo(maxBackoff) < 0 ? wait : maxBackoff;
    }

    private static String describe(OutboxRow row, JsonNode payload, int attempts) {
        JsonNode message = payload.path("message");
        return "deviation " + row.deviationId() + ", referral " + message.path("transitionRef").asString("?")
                + ", " + message.path("reporterStatus").asString("?") + " to " + row.receiverId()
                + ", messageId " + payload.path("context").path("messageId").asString("?")
                + ", attempt " + attempts;
    }
}
