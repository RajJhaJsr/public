package com.example.nfr.core;

import static com.example.nfr.core.Types.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

class NativeModelAdapterTest {
  @Test
  void nativeToolRequestIsReturnedWithoutExecutingTool() {
    ChatModel provider = mock(ChatModel.class);
    ToolCallback tool = mock(ToolCallback.class);
    when(tool.getToolDefinition())
        .thenReturn(
            ToolDefinition.builder()
                .name("paymentDetails")
                .description("Read scoped payment")
                .inputSchema("{\"type\":\"object\",\"properties\":{}}")
                .build());
    var message =
        AssistantMessage.builder()
            .content("")
            .toolCalls(
                List.of(
                    new AssistantMessage.ToolCall("call-1", "function", "paymentDetails", "{}")))
            .build();
    when(provider.call(any(Prompt.class)))
        .thenReturn(new ChatResponse(List.of(new Generation(message))));
    var input =
        new RunInput(
            "r",
            new Identity("acme", "a", Set.of("investigate")),
            "payment",
            "P123",
            "Investigate",
            "v1",
            "v1",
            List.of(),
            List.of(),
            Limits.defaults());
    var result = new SpringAiModel(provider).call(input, List.of(), List.of(tool));
    assertEquals("paymentDetails", result.calls().get(0).name());
    verify(tool, never()).call(anyString());
    var prompt = ArgumentCaptor.forClass(Prompt.class);
    verify(provider).call(prompt.capture());
    assertInstanceOf(ToolCallingChatOptions.class, prompt.getValue().getOptions());
  }
}
