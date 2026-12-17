package org.openphc.cce.stub.hmis.sygnal;

import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.openphc.cce.stub.hmis.HttpJson;
import org.openphc.cce.stub.hmis.StubProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the counter-party's HMIS does with a flag (sygnal-exchange.md section 3.2). The first flag of a
 * deviation, by its {@code id}, is answered with {@code sygnal/deviation/on_flag} {@code ACKNOWLEDGED}
 * through this facility's ONIX's Sygnal caller. A later flag with the same {@code id}, such as its
 * closing, updates the deviation (D-12) and is not answered.
 *
 * <p>The answer goes a moment after the flag is acknowledged, so that the flag's own exchange ends
 * first.
 */
@Component
public class FlagAnswerer {

    static final String RESPONDENT_STATUS = "ACKNOWLEDGED";
    static final String ON_FLAG = "sygnal/deviation/on_flag";

    private static final Logger log = LoggerFactory.getLogger(FlagAnswerer.class);

    private final StubProperties properties;
    private final HttpJson http;
    private final Clock clock;
    private final Duration delay;
    private final Set<String> deviations = new HashSet<>();
    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "on-flag");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public FlagAnswerer(StubProperties properties, HttpJson http, Clock clock) {
        this(properties, http, clock, Duration.ofSeconds(1));
    }

    FlagAnswerer(StubProperties properties, HttpJson http, Clock clock, Duration delay) {
        this.properties = properties;
        this.http = http;
        this.clock = clock;
        this.delay = delay;
    }

    /**
     * Takes a flag addressed to this facility: answers it later if its deviation is new.
     *
     * @return whether its deviation is new
     */
    public boolean take(JsonNode flag) {
        String id = flag.path("message").path("id").asString();
        boolean first;
        synchronized (deviations) {
            first = deviations.add(id);
        }
        if (first) {
            executor.schedule(() -> send(flag), delay.toMillis(), TimeUnit.MILLISECONDS);
        }
        return first;
    }

    /**
     * The answer to a flag: the received report with {@code respondentStatus} set, and a context that
     * swaps sender and receiver, points {@code receiverUri} at the reporter's Sygnal receiver, and
     * repeats the flag's {@code messageId} and {@code transactionId}, by which Sygnal pairs the two.
     *
     * @throws IllegalArgumentException if the reporter is not the counter-party, whose address the stub
     *                                  knows
     */
    public ObjectNode answer(JsonNode flag) {
        JsonNode context = flag.path("context");
        String reporter = context.path("senderId").asString();
        if (!reporter.equals(properties.counterParty().id())) {
            throw new IllegalArgumentException("a flag from " + reporter + ", not from the counter-party "
                    + properties.counterParty().id());
        }
        ObjectNode answer = (ObjectNode) flag.deepCopy();
        ObjectNode answerContext = (ObjectNode) answer.get("context");
        answerContext.put("action", ON_FLAG);
        answerContext.put("senderId", properties.participantId());
        answerContext.put("receiverId", reporter);
        answerContext.put("receiverUri",
                StubProperties.strip(properties.counterParty().publicOnixUrl()) + "/sygnal/receiver");
        answerContext.put("timestamp", clock.instant().toString());
        ((ObjectNode) answer.get("message")).put("respondentStatus", RESPONDENT_STATUS);
        return answer;
    }

    private void send(JsonNode flag) {
        String id = flag.path("message").path("id").asString();
        try {
            ObjectNode answer = answer(flag);
            HttpJson.Answer result = http.post(properties.caller("sygnal/caller/" + ON_FLAG), answer);
            if (result.ok()) {
                log.info("Answered the flag of deviation {} with on_flag {}: {}", id, RESPONDENT_STATUS, result);
            } else {
                log.warn("Answered the flag of deviation {} with on_flag, not acknowledged: {}", id, result);
            }
        } catch (RuntimeException e) {
            log.warn("Did not answer the flag of deviation {}: {}", id, e.getMessage());
        }
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
