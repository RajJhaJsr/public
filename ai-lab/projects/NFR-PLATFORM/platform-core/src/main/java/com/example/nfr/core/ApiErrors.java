package com.example.nfr.core;

import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestControllerAdvice
public class ApiErrors {
  @ExceptionHandler(Types.Denied.class)
  ResponseEntity<?> denied(Types.Denied e) {
    return error(403, e.getMessage());
  }

  @ExceptionHandler(Types.Conflict.class)
  ResponseEntity<?> conflict(Types.Conflict e) {
    return error(409, e.getMessage());
  }

  @ExceptionHandler(Types.Exhausted.class)
  ResponseEntity<?> limited(Types.Exhausted e) {
    return ResponseEntity.status(429)
        .header("Retry-After", "60")
        .body(Map.of("code", e.getMessage()));
  }

  @ExceptionHandler({
    Types.Invalid.class,
    IllegalArgumentException.class,
    org.springframework.web.bind.MethodArgumentNotValidException.class
  })
  ResponseEntity<?> invalid(Exception e) {
    return error(400, e instanceof Types.Invalid ? e.getMessage() : "INVALID_REQUEST");
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<?> failure(Exception e) {
    if (e instanceof org.springframework.web.ErrorResponse response)
      return error(response.getStatusCode().value(), "HTTP_REQUEST_REJECTED");
    org.slf4j.LoggerFactory.getLogger(ApiErrors.class)
        .error(
            "Unhandled request exception type={} origin={}",
            e.getClass().getSimpleName(),
            e.getStackTrace().length == 0 ? "unknown" : e.getStackTrace()[0]);
    return error(500, "INTERNAL_FAILURE");
  }

  private ResponseEntity<?> error(int status, String code) {
    return ResponseEntity.status(status).body(Map.of("code", code));
  }
}
