package org.openphc.cce.stub.hmis.scenario;

import java.util.List;
import java.util.NoSuchElementException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * {@code GET /scenarios}: the scenarios and their steps. {@code POST /scenarios/{id}}: starts one,
 * and answers {@code 202} with its referral and when each step is due. A continuing scenario takes
 * {@code ?referral=<coordinationId>}; a new referral may take {@code ?urgency=}.
 */
@RestController
public class ScenarioController {

    private final ScenarioRunner runner;

    public ScenarioController(ScenarioRunner runner) {
        this.runner = runner;
    }

    @GetMapping("/scenarios")
    public List<Scenario> scenarios() {
        return Scenarios.ALL;
    }

    @PostMapping("/scenarios/{id}")
    public ResponseEntity<ScenarioRunner.Run> start(@PathVariable String id,
            @RequestParam(required = false) String referral, @RequestParam(required = false) String urgency) {
        try {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(runner.start(id, referral, urgency));
        } catch (NoSuchElementException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }
}
