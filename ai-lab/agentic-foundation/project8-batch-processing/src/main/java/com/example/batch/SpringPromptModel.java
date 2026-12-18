package com.example.batch;

import com.example.batch.core.Fixtures;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.prompt.*;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.function.BiFunction;

/**
 * Real Spring AI synchronous call; the underlying model is scripted.
 */
public final class SpringPromptModel implements BiFunction<String, String, String> {
    @Override
    public String apply(String instructions, String document) {
        return ChatClient.builder(new Stub()).build().prompt().system(instructions).user(document).call().content();
    }

    static final class Stub implements ChatModel {
        @Override
        public ChatOptions getOptions() {
            return org.springframework.ai.model.tool.ToolCallingChatOptions.builder().build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            String system = prompt.getInstructions().stream().filter(SystemMessage.class::isInstance).map(Message::getText).findFirst().orElseThrow();
            String user = prompt.getInstructions().stream().filter(UserMessage.class::isInstance).map(Message::getText).findFirst().orElseThrow();
            return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(Fixtures.scripted(system, user)).build())));
        }

        @Override
        public Flux<ChatResponse> stream(Prompt p) {
            return Flux.defer(() -> Flux.just(call(p)));
        }
    }
}
