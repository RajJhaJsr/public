package com.example.batch;

import com.example.batch.core.*;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.nio.file.*;

import tools.jackson.databind.json.JsonMapper;

@SpringBootApplication
public class Project8Application {
    public static void main(String[] args) {
        SpringApplication.run(Project8Application.class, args);
    }

    private static String opt(ApplicationArguments a, String name, String fallback) {
        var v = a.getOptionValues(name);
        return v == null || v.isEmpty() ? fallback : v.getFirst();
    }

    @Bean
    ApplicationRunner runStages() {
        return args -> {
            String command = opt(args, "command", "offline");
            if (command.equals("offline")) {
                var lab = new BatchLab(new SpringPromptModel());
                String stage = opt(args, "stage", "all");
                if (stage.equals("all")) {
                    for (int i = 1; i <= 11; i++) lab.stage(i);
                } else if (stage.matches("8\\.([1-9]|10|11)")) lab.stage(Integer.parseInt(stage.substring(2)));
                else throw new IllegalArgumentException("Use --stage=all or 8.1 through 8.11");
                return;
            }
            if (!args.containsOption("allow-paid"))
                throw new IllegalArgumentException("Live commands require --allow-paid; offline is default");
            var client = new AnthropicBatchModelClient(System.getenv("ANTHROPIC_API_KEY"), System.getenv("ANTHROPIC_MODEL"));
            var json = JsonMapper.builder().build();
            switch (command) {
                case "live-submit" -> {
                    var manifest = Fixtures.liveSample();
                    var file = Path.of(opt(args, "manifest", "live-manifest.json"));
                    Files.writeString(file, json.writeValueAsString(manifest), StandardOpenOption.CREATE_NEW);
                    var status = client.submit(manifest);
                    System.out.println("SAVE BATCH ID: " + status.id());
                    System.out.println(status);
                }
                case "live-status" -> System.out.println(client.getStatus(opt(args, "batch", null)));
                case "live-results" -> {
                    var manifest = java.util.Arrays.asList(json.readValue(Files.readString(Path.of(opt(args, "manifest", "live-manifest.json"))), Domain.Request[].class));
                    var rows = BatchWorkflow.correlate(manifest, client.getResults(opt(args, "batch", null)));
                    var out = Path.of(opt(args, "output", "live-results.json"));
                    Files.writeString(out, json.writeValueAsString(rows), StandardOpenOption.CREATE_NEW);
                    System.out.println("Results saved: " + out);
                }
                case "live-cancel" -> System.out.println(client.cancel(opt(args, "batch", null)));
                default -> throw new IllegalArgumentException("Unknown command");
            }
        };
    }
}
