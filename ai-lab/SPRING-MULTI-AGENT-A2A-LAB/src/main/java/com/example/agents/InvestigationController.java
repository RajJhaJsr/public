package com.example.agents;

import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import static com.example.agents.Contracts.*;

@RestController
@ConditionalOnProperty(name="lab.role", havingValue="coordinator")
@RequestMapping("/api/investigations")
public class InvestigationController {
    private final Coordinator coordinator;
    public InvestigationController(Coordinator coordinator) { this.coordinator = coordinator; }
    @PostMapping public ResponseEntity<RunView> start(@RequestHeader("X-Request-Id") String requestId,
            @Valid @RequestBody StartRequest request) {
        RunView run = coordinator.start(requestId, request);
        return ResponseEntity.accepted().header("Location", "/api/investigations/"+run.runId()).body(run);
    }
    @GetMapping("/{id}") public RunView get(@PathVariable String id) { return coordinator.get(id); }
    @PostMapping("/{id}/cancel") public RunView cancel(@PathVariable String id) { return coordinator.cancel(id); }
}
