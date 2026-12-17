package org.openphc.cce.stub.hmis.beckn;

import java.net.URI;
import java.time.Clock;
import org.openphc.cce.stub.hmis.HttpJson;
import org.openphc.cce.stub.hmis.StubProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Sends a message on a referral from the side that sends it. This facility's own messages go through
 * its ONIX. The counter-party's go to the counter-party's stub ({@code POST /messages}), which sends
 * them through its own ONIX, so that each message is signed by the facility that sends it.
 */
@Component
public class Dispatcher {

    private static final Logger log = LoggerFactory.getLogger(Dispatcher.class);

    private final StubProperties properties;
    private final BecknSender sender;
    private final HttpJson http;
    private final JsonMapper json;
    private final Referrals referrals;
    private final Clock clock;

    public Dispatcher(StubProperties properties, BecknSender sender, HttpJson http, JsonMapper json,
            Referrals referrals, Clock clock) {
        this.properties = properties;
        this.sender = sender;
        this.http = http;
        this.json = json;
        this.referrals = referrals;
        this.clock = clock;
    }

    public Sent dispatch(Referral referral, Action action, String lifecycleState, String messageId) {
        if (sender.sends(referral, action)) {
            return sender.send(referral, action, lifecycleState, messageId);
        }
        URI peer = properties.counterParty().stubUrl();
        if (peer == null) {
            throw new IllegalStateException(action.beckn() + " is sent by the counter-party, and stub.counterParty.stubUrl is not set");
        }
        URI url = URI.create(StubProperties.strip(peer) + "/messages");
        HttpJson.Answer answer = http.post(url,
                json.valueToTree(new MessageRequest(referral, action.beckn(), lifecycleState, messageId)));
        Sent sent = answer.ok() ? read(answer.body()) : null;
        if (sent == null) {
            sent = new Sent(action.beckn(), lifecycleState, messageId, clock.instant().toString(),
                    properties.counterParty().id(), "counter-party stub: " + answer, false);
            log.warn("The counter-party's stub did not send {} on {}: {}", action.beckn(), referral.coordinationId(),
                    answer);
        }
        referrals.record(referral, sent);
        return sent;
    }

    private Sent read(String body) {
        try {
            return json.readValue(body, Sent.class);
        } catch (JacksonException e) {
            return null;
        }
    }
}
