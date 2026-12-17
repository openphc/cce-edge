package org.openphc.cce.stub.hmis;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * What this facility's ONIX routed to the stub, oldest first, so that an observer can check it
 * (AT-2, AT-3, AT-15). Kept in memory; the oldest are dropped past {@link #LIMIT}.
 */
@Component
public class Received {

    static final int LIMIT = 10_000;

    /** One message: where it came in, when, its context identifiers, and the message itself. */
    public record Message(String path, String receivedAt, String action, String messageId,
            String transactionId, String senderId, JsonNode body) {
    }

    private final Clock clock;
    private final List<Message> messages = new ArrayList<>();

    public Received(Clock clock) {
        this.clock = clock;
    }

    public synchronized Message add(String path, JsonNode body) {
        JsonNode context = body.path("context");
        Message message = new Message(path, clock.instant().toString(), text(context, "action"),
                text(context, "messageId"), text(context, "transactionId"), sender(context), body);
        messages.add(message);
        if (messages.size() > LIMIT) {
            messages.removeFirst();
        }
        return message;
    }

    public synchronized List<Message> all() {
        return List.copyOf(messages);
    }

    public synchronized void clear() {
        messages.clear();
    }

    /** Sygnal names the sender; in Beckn, a request comes from the BAP and its callback from the BPP. */
    private static String sender(JsonNode context) {
        if (context.has("senderId")) {
            return text(context, "senderId");
        }
        String action = text(context, "action");
        return text(context, action != null && action.startsWith("on_") ? "bppId" : "bapId");
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : null;
    }
}
