package com.example.evaluation;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import java.io.IOException;
import java.util.List;
import static com.example.evaluation.Contracts.*;
import static com.example.evaluation.JsonSupport.JSON;

@Component
public class GoldenDataset {
    private final List<GoldenCase> cases;
    public GoldenDataset() throws IOException {
        try (var stream = new ClassPathResource("data/golden-cases.json").getInputStream()) {
            cases = List.copyOf(JSON.readValue(stream, new TypeReference<List<GoldenCase>>() {}));
        }
    }
    public List<GoldenCase> cases() { return cases; }
    public GoldenCase get(String id) {
        return cases.stream().filter(c -> c.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown lesson"));
    }
}
