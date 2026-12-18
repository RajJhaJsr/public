package com.example.tutorial;

import io.opentelemetry.api.trace.StatusCode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AnswerController {
    private final ChatClient chat;
    private final LangfuseTracing tracing;

    public AnswerController(StubChatModel model, LangfuseTracing tracing) {
        this.chat = ChatClient.create(model);
        this.tracing = tracing;
    }

    @PostMapping("/api/answer")
    public Answer answer(@Valid @RequestBody Question request) {
        var generation = tracing.startGeneration(request.prompt(), request.question());
        try {
            String reply = chat.prompt()
                    .system(request.prompt())
                    .user(request.question())
                    .call()
                    .content();
            generation.setAttribute("langfuse.observation.output", reply);
            return new Answer(reply, new Metadata(generation.getSpanContext().getTraceId()));
        } catch (RuntimeException e) {
            generation.setStatus(StatusCode.ERROR);
            throw e;
        } finally {
            generation.end();
        }
    }

    public record Question(@NotBlank String prompt, @NotBlank String question) {}
    public record Answer(String output, Metadata metadata) {}
    public record Metadata(String traceId) {}
}
