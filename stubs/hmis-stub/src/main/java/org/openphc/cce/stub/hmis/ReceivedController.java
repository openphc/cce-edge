package org.openphc.cce.stub.hmis;

import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /received}: what this facility's ONIX routed to the stub, oldest first, optionally only
 * on one path, such as {@code /sygnal/deviation/flag}. {@code DELETE /received} forgets it.
 */
@RestController
public class ReceivedController {

    private final Received received;

    public ReceivedController(Received received) {
        this.received = received;
    }

    @GetMapping("/received")
    public List<Received.Message> received(@RequestParam(required = false) String path) {
        return received.all().stream().filter(m -> path == null || m.path().equals(path)).toList();
    }

    @DeleteMapping("/received")
    public ResponseEntity<Void> clear() {
        received.clear();
        return ResponseEntity.noContent().build();
    }
}
