package com.example.tutorial;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

import static org.assertj.core.api.Assertions.assertThat;

class StubChatModelTest {
    private final ChatClient chat = ChatClient.create(new StubChatModel());

    @Test
    void springAiPassesThePromptAndQuestionToTheStub() {
        String question = "Where is my order and what about my refund?";
        assertThat(ask("Answer using the delivery status.", question))
                .isEqualTo("Your order is in transit.");
        assertThat(ask("Answer using the delivery status. Include refund status when asked.", question))
                .isEqualTo("Your order is in transit. No refund request is recorded.");
    }

    private String ask(String prompt, String question) {
        return chat.prompt().system(prompt).user(question).call().content();
    }
}
