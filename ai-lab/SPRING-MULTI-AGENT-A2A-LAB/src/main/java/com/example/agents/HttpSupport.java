package com.example.agents;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import java.util.Map;

@RestController
class HealthController {
    private final LabProperties settings;
    HealthController(LabProperties settings) { this.settings=settings; }
    @GetMapping("/health") Map<String,String> health() { return Map.of("status", "UP", "role", settings.role(), "mode", settings.mode()); }
}

@RestControllerAdvice
class HttpSupport {
    @ExceptionHandler({IllegalArgumentException.class, MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            org.springframework.web.bind.MissingRequestHeaderException.class})
    ResponseEntity<?> badInput(Exception e) { return ResponseEntity.badRequest().body(Map.of("error", "Invalid request; check the documented schema")); }
    @ExceptionHandler(Coordinator.Conflict.class)
    ResponseEntity<?> conflict(Exception e) { return ResponseEntity.status(409).body(Map.of("error", e.getMessage())); }
    @ExceptionHandler(Coordinator.Capacity.class)
    ResponseEntity<?> capacity(Exception e) { return ResponseEntity.status(503).header("Retry-After", "2").body(Map.of("error", e.getMessage())); }
    @ExceptionHandler(Coordinator.NotFound.class)
    ResponseEntity<?> missing(Exception e) { return ResponseEntity.status(404).body(Map.of("error", e.getMessage())); }
}
