package com.example.agents;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Same JAR, three processes. These are configuration choices, never LLM-supplied URLs. */
@ConfigurationProperties("lab")
public record LabProperties(String role, String mode, String publicUrl, String deliveryUrl,
        String refundUrl, long runTimeoutMs, long httpTimeoutMs, long pollMs,
        int maxStoredTasks, boolean demoFaults, String ollamaUrl, String model) {
    public LabProperties {
        if (!java.util.Set.of("coordinator", "delivery", "refund").contains(role))
            throw new IllegalArgumentException("lab.role must be coordinator, delivery or refund");
        if (!java.util.Set.of("demo", "ollama").contains(mode))
            throw new IllegalArgumentException("lab.mode must be demo or ollama");
        if (runTimeoutMs < 500 || httpTimeoutMs < 100 || pollMs < 10 || maxStoredTasks < 1)
            throw new IllegalArgumentException("Invalid lab budgets");
    }
}
