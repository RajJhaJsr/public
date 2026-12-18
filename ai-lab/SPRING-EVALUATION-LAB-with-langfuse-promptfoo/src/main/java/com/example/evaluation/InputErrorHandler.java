package com.example.evaluation;

import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

/** Avoid putting rejected customer text or malformed JSON into response bodies or validation logs. */
@RestControllerAdvice
public class InputErrorHandler {
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    Map<String, String> invalidInput() {
        return Map.of("error", "INVALID_REQUEST", "detail", "Check required fields, enum values and input length limits.");
    }
}
