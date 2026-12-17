package org.openphc.cce.stub.hmis.sygnal;

import java.util.Map;
import org.openphc.cce.stub.hmis.Ack;
import org.openphc.cce.stub.hmis.Received;
import org.openphc.cce.stub.hmis.StubProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * {@code POST /sygnal/deviation/flag}: where this facility's ONIX routes the flags raised against it
 * (D-23). A flag addressed to this facility, with a deviation id, is recorded and acknowledged with
 * {@code 200} ACK; any other is refused with {@code 400} NACK (sygnal-exchange.md section 3.2).
 */
@RestController
public class FlagController {

    private static final Logger log = LoggerFactory.getLogger(FlagController.class);

    private final Received received;
    private final FlagAnswerer answerer;
    private final StubProperties properties;

    public FlagController(Received received, FlagAnswerer answerer, StubProperties properties) {
        this.received = received;
        this.answerer = answerer;
        this.properties = properties;
    }

    @PostMapping("/sygnal/deviation/flag")
    public ResponseEntity<Map<String, Object>> flag(@RequestBody JsonNode flag) {
        Received.Message message = received.add("/sygnal/deviation/flag", flag);
        String receiver = flag.path("context").path("receiverId").asString();
        String deviation = flag.path("message").path("id").asString();
        if (!properties.participantId().equals(receiver) || deviation.isBlank()) {
            log.warn("Refused flag {}: addressed to {}, deviation id '{}'", message.messageId(), receiver, deviation);
            return ResponseEntity.badRequest().body(Ack.nack(message.messageId(),
                    "not a flag addressed to " + properties.participantId() + " with a deviation id"));
        }
        boolean first = answerer.take(flag);
        log.info("Received flag {} of deviation {} from {}, reporterStatus {}{}", message.messageId(), deviation,
                message.senderId(), flag.path("message").path("reporterStatus").asString(),
                first ? "; on_flag follows" : "; an update, not answered");
        return ResponseEntity.ok(Ack.of(message.messageId()));
    }
}
