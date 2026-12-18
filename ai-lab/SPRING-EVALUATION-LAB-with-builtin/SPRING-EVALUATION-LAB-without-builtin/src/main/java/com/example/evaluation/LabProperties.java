package com.example.evaluation;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("lab")
public record LabProperties(
        @Pattern(regexp = "demo|ollama") String mode,
        @Valid @NotNull ModelSettings generator,
        @Valid @NotNull ModelSettings judge,
        @Min(1) @Max(120) int readTimeoutSeconds,
        @Min(1) @Max(8) int maxConcurrentRuns) {

    public record ModelSettings(@NotBlank String baseUrl, @NotBlank String model) {}

    public boolean demo() { return "demo".equals(mode); }
}
