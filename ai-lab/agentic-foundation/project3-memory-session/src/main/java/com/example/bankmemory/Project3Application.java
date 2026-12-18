package com.example.bankmemory;

import java.nio.file.*;
import java.time.*;
import java.util.*;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.ai.session.SessionService;
import com.example.bankmemory.core.*;

@SpringBootApplication
public class Project3Application {
    public static void main(String[] args) {
        SpringApplication.run(Project3Application.class, args).close();
    }

    @Bean
    ApplicationRunner runner(SessionService jdbc, @Value("${lab.state-dir}") String dir) {
        return args -> {
            var store = new CheckpointStore(Path.of(dir));
            var clock = Clock.systemUTC();
            int revision = Integer.parseInt(option(args, "source-version", "1"));
            var workflow = new Workflow(store, new MockBank(revision, clock), clock, Duration.ofHours(24));
            String command = option(args, "command", "demo");
            String id = option(args, "session", "case-demo");
            CaseState.validateId(id);
            switch (command) {
                case "demo" -> new MemoryLab(jdbc, store).run(option(args, "stage", "all"));
                case "start" -> {
                    store.create(CaseState.create(id, "ORD-100", "ORD-200"));
                    execute(workflow, id, args, jdbc);
                }
                case "resume" -> execute(workflow, id, args, jdbc);
                case "fork" -> {
                    var branch = workflow.fork(id, option(args, "child", "case-branch"));
                    System.out.println("Forked " + branch.id() + " from " + id + " with new conversation " + branch.conversationId());
                    System.out.println("Child uses structured baseline, not raw parent transcript. Resume child explicitly.");
                }
                case "show" -> {
                    var state = store.load(id);
                    System.out.println(state.factsBlock());
                    state.issues().values().forEach(System.out::println);
                }
                case "chat" -> {
                    var state = workflow.refresh(store.load(id), System.out::println);
                    System.out.println(MemoryClients.askCase(MemoryClients.session(StubChatModel.banking(), jdbc), state, option(args, "question", "What are the case facts?")));
                }
                case "history" -> {
                    var state = store.load(id);
                    if (jdbc.findById(state.conversationId()) == null) System.out.println("No conversation yet");
                    else
                        jdbc.getActiveMessages(state.conversationId()).forEach(m -> System.out.println(m.getMessageType() + ": " + m.getText()));
                }
                default -> throw new IllegalArgumentException("Unknown command: " + command);
            }
        };
    }

    private static void execute(Workflow w, String id, ApplicationArguments args, SessionService jdbc) throws Exception {
        var state = w.run(id, Integer.parseInt(option(args, "budget", "6")), System.out::println);
        System.out.println(state.factsBlock());
        if (state.complete())
            System.out.println(MemoryClients.askCase(MemoryClients.session(StubChatModel.banking(), jdbc), state, "Summarize case facts"));
    }

    static String option(ApplicationArguments args, String key, String fallback) {
        var values = args.getOptionValues(key);
        return values == null || values.isEmpty() ? fallback : values.getFirst();
    }
}
