package org.openphc.cce.stub.hmis.beckn;

import java.time.Clock;
import org.openphc.cce.stub.hmis.HttpJson;
import org.openphc.cce.stub.hmis.StubProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.ObjectNode;

/**
 * Sends one Beckn message as this facility, through its ONIX's caller: {@code bap/caller/<action>} as
 * the seeker, {@code bpp/caller/<action>} as the provider. ONIX signs it and sends it on.
 *
 * <p>Logs name a message by its ids, never by its content, so that the AT-9 search of the logs finds
 * no patient data.
 */
@Component
public class BecknSender {

    private static final Logger log = LoggerFactory.getLogger(BecknSender.class);

    private final StubProperties properties;
    private final BecknMessages messages;
    private final HttpJson http;
    private final Referrals referrals;
    private final Clock clock;

    public BecknSender(StubProperties properties, BecknMessages messages, HttpJson http, Referrals referrals,
            Clock clock) {
        this.properties = properties;
        this.messages = messages;
        this.http = http;
        this.referrals = referrals;
        this.clock = clock;
    }

    /** Whether this facility is the side that sends the action on the referral. */
    public boolean sends(Referral referral, Action action) {
        return properties.participantId().equals(sender(referral, action));
    }

    /**
     * @throws IllegalArgumentException if the other side sends this action on this referral
     */
    public Sent send(Referral referral, Action action, String lifecycleState, String messageId) {
        if (!sends(referral, action)) {
            throw new IllegalArgumentException(action.beckn() + " on " + referral.coordinationId() + " is sent by "
                    + sender(referral, action) + ", not by this facility, " + properties.participantId());
        }
        ObjectNode message = messages.build(referral, action, lifecycleState, messageId);
        HttpJson.Answer answer = http.post(properties.caller(action.callerPath()), message);
        Sent sent = new Sent(action.beckn(),
                message.path("message").path("contract").path("contractAttributes").path("lifecycleState").asString(),
                message.path("context").path("messageId").asString(), clock.instant().toString(),
                properties.participantId(), answer.toString(), answer.ok());
        referrals.record(referral, sent);
        if (answer.ok()) {
            log.info("Sent {} {} on {} through ONIX: {}", action.beckn(), sent.messageId(), referral.coordinationId(),
                    answer);
        } else {
            log.warn("{} {} on {} not acknowledged by ONIX: {}", action.beckn(), sent.messageId(),
                    referral.coordinationId(), answer);
        }
        return sent;
    }

    private static String sender(Referral referral, Action action) {
        return action.side() == Action.Side.SEEKER ? referral.seekerId() : referral.providerId();
    }
}
