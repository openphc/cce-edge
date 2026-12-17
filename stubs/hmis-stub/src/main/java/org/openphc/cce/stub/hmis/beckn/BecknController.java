package org.openphc.cce.stub.hmis.beckn;

import java.util.List;
import java.util.Map;
import org.openphc.cce.stub.hmis.Ack;
import org.openphc.cce.stub.hmis.Received;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/**
 * The Beckn side of the stub.
 *
 * <ul>
 *   <li>{@code POST /beckn/{action}}: where this facility's ONIX routes the Beckn messages it receives.
 *       Recorded and acknowledged.</li>
 *   <li>{@code POST /messages}: send one message as this facility, on a referral given in full. The
 *       counter-party's stub calls it for this side's messages in a scenario.</li>
 *   <li>{@code GET /referrals}, {@code GET /referrals/{id}}: the referrals this stub sent messages on.</li>
 *   <li>{@code POST /referrals/{id}/messages}: send one more message on a referral this stub knows, from
 *       whichever side sends it, as AT-3 needs.</li>
 * </ul>
 */
@RestController
public class BecknController {

    private static final Logger log = LoggerFactory.getLogger(BecknController.class);

    private final Received received;
    private final BecknSender sender;
    private final Dispatcher dispatcher;
    private final Referrals referrals;

    public BecknController(Received received, BecknSender sender, Dispatcher dispatcher, Referrals referrals) {
        this.received = received;
        this.sender = sender;
        this.dispatcher = dispatcher;
        this.referrals = referrals;
    }

    @PostMapping("/beckn/{action}")
    public Map<String, Object> receive(@PathVariable String action, @RequestBody JsonNode body) {
        Received.Message message = received.add("/beckn/" + action, body);
        log.info("Received {} {} from {}", action, message.messageId(), message.senderId());
        return Ack.of(message.messageId());
    }

    @PostMapping("/messages")
    public Sent send(@RequestBody MessageRequest request) {
        if (request.referral() == null) {
            throw new IllegalArgumentException("referral is required");
        }
        return sender.send(request.referral(), Action.of(request.action()), request.lifecycleState(),
                request.messageId());
    }

    @GetMapping("/referrals")
    public List<Referrals.Entry> referrals() {
        return referrals.all();
    }

    @GetMapping("/referrals/{coordinationId}")
    public Referrals.Entry referral(@PathVariable String coordinationId) {
        return referrals.get(coordinationId).orElseThrow(() -> unknown(coordinationId));
    }

    @PostMapping("/referrals/{coordinationId}/messages")
    public Sent sendOn(@PathVariable String coordinationId, @RequestBody MessageRequest request) {
        Referral referral = referrals.get(coordinationId).orElseThrow(() -> unknown(coordinationId)).referral();
        return dispatcher.dispatch(referral, Action.of(request.action()), request.lifecycleState(),
                request.messageId());
    }

    private static ResponseStatusException unknown(String coordinationId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "no referral " + coordinationId);
    }
}
