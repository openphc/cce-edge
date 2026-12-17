package org.openphc.cce.stub.hmis;

import java.util.LinkedHashMap;
import java.util.Map;

/** The stub's answer to a message its ONIX routes to it, as ONIX v1.9.4 took it in the step 0 trial. */
public final class Ack {

    private Ack() {
    }

    public static Map<String, Object> of(String messageId) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("status", "ACK");
        message.put("messageId", messageId);
        return Map.of("message", message);
    }

    public static Map<String, Object> nack(String messageId, String reason) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("status", "NACK");
        message.put("messageId", messageId);
        message.put("error", Map.of("message", reason));
        return Map.of("message", message);
    }
}
