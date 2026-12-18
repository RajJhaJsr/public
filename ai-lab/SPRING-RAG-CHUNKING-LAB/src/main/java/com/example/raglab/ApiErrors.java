package com.example.raglab;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestControllerAdvice
public class ApiErrors {
    @ExceptionHandler({IllegalArgumentException.class,MethodArgumentNotValidException.class,HttpMessageNotReadableException.class})
    public ResponseEntity<Map<String,String>> badRequest(Exception ex) {
        return ResponseEntity.badRequest().body(Map.of("error","INVALID_REQUEST","message",
                "Use a nonblank query (at most 1200 characters), topK 1-10, and mode STRUCTURAL or PARENT_CHILD."));
    }
    @ExceptionHandler(RagService.GenerationDisabledException.class)
    public ResponseEntity<Map<String,String>> disabled(RagService.GenerationDisabledException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error","GENERATION_DISABLED","message",ex.getMessage()));
    }
    @ExceptionHandler(RagService.ModelCallException.class)
    public ResponseEntity<Map<String,String>> model(RagService.ModelCallException ex) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("error","MODEL_UNAVAILABLE","message",ex.getMessage()));
    }
}
