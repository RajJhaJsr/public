package com.example.paymentai.api;

import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler(SecurityException.class)
    ResponseEntity<?> deny(SecurityException e) { return ResponseEntity.status(403).body(Map.of("error","ACCESS_DENIED")); }
    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<?> missing(NoSuchElementException e) { return ResponseEntity.status(404).body(Map.of("error","NOT_FOUND")); }
    @ExceptionHandler({IllegalArgumentException.class,IllegalStateException.class})
    ResponseEntity<?> invalid(RuntimeException e) { return ResponseEntity.badRequest().body(Map.of("error",e.getMessage())); }
}
