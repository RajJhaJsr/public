package com.example.evaluation.ops;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("ops")
public record OpsProperties(@NotBlank String dataDir, @NotBlank String release,
        @DecimalMin("0.0") @DecimalMax("1.0") double onlineSampleRate,
        @Min(1) @Max(1000) int onlineQueueCapacity,
        @Valid @NotNull Langfuse langfuse, @Valid @NotNull Pricing generatorPricing,
        @Valid @NotNull Pricing judgePricing) {
    public record Langfuse(boolean enabled, @NotBlank String baseUrl, String publicKey,
                           String secretKey, @NotBlank String promptName,
                           @Min(1) @Max(600) int promptCacheSeconds, boolean captureContent) {}
    /** -1 means unknown. These are user supplied estimates, never provider billing data. */
    public record Pricing(@DecimalMin("-1.0") double inputUsdPerMillion,
                          @DecimalMin("-1.0") double outputUsdPerMillion) {}
}
