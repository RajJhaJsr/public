package com.example.paymentai.adapters;

import org.springframework.core.io.ClassPathResource;
import java.nio.charset.StandardCharsets;

public final class Prompts {
    private Prompts() {}
    public static String version(String kind) { return kind + "-v1"; }
    public static String load(String kind) {
        try (var in = new ClassPathResource("prompts/" + version(kind) + ".txt").getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Missing versioned prompt: " + kind, e);
        }
    }
}
