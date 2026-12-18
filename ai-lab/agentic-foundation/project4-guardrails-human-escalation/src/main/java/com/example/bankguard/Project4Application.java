package com.example.bankguard;

import com.example.bankguard.core.*;

import java.nio.file.Path;
import java.time.Clock;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class Project4Application implements CommandLineRunner {
    public static void main(String[] args) {
        SpringApplication.run(Project4Application.class, args);
    }

    @Override
    public void run(String... args) throws Exception {
        var opts = new java.util.HashMap<String, String>();
        for (String arg : args) {
            if (arg.startsWith("--") && arg.contains("=")) {
                int i = arg.indexOf('=');
                opts.put(arg.substring(2, i), arg.substring(i + 1));
            }
        }
        var lab = new GuardrailLab(Clock.systemUTC());
        var store = new CaseStore(Path.of(opts.getOrDefault("data", ".project4-cases")));
        String id = opts.getOrDefault("case", "refund-001");
        switch (opts.getOrDefault("command", "lab")) {
            case "lab" -> {
                String stage = opts.getOrDefault("stage", "all");
                if (stage.equals("all")) {
                    for (int i = 1; i <= 13; i++) lab.stage("4." + i);
                } else lab.stage(stage);
            }
            case "start" ->
                    System.out.println(lab.start(store, id, Long.parseLong(opts.getOrDefault("cents", "25000"))));
            case "status" -> System.out.println(store.read(id));
            case "approve", "deny" -> {
                String approval = opts.get("approval");
                if (approval == null) throw new IllegalArgumentException("Pass --approval=<id from status>");
                System.out.println(lab.decide(store, id, approval, opts.get("command").equals("approve")));
            }
            case "resume" -> System.out.println(lab.resume(store, id));
            default -> throw new IllegalArgumentException("Unknown command");
        }
    }
}
