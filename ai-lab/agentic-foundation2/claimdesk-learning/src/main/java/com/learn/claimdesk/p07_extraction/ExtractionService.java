package com.learn.claimdesk.p07_extraction;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.function.FunctionToolCallback;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.Domain.DocumentText;
import com.learn.claimdesk.core.ToolChoice;

import tools.jackson.databind.json.JsonMapper;

/**
 * Two ways to get a record out of a document.
 * <ul>
 * <li>Option A, {@link #asEntity}: ChatClient {@code .entity(type)} adds "reply in JSON matching this schema"
 * to the prompt and parses the reply TEXT. The model can still wrap the JSON in prose, so parsing can fail.</li>
 * <li>Option B, {@link #withTool}: offer an extraction tool whose input schema IS the target type and make the
 * model call it (tool_choice). The tool-call ARGUMENTS are the result; the tool itself never runs.</li>
 * </ul>
 */
public class ExtractionService {

    public static final String EXTRACT_INVOICE = "extract_invoice";
    public static final String EXTRACT_INVOICE_NAIVE = "extract_invoice_v0";
    public static final String EXTRACT_POLICE_REPORT = "extract_police_report";
    public static final String EXTRACT_METADATA = "extract_document_metadata";

    /** What came back: either a tool call (name + JSON arguments) or plain text. */
    public record Extraction(String toolName, String argumentsJson, String text, String stopReason) {

        public boolean isToolCall() {
            return toolName != null;
        }

        /** The arguments as the record the schema was built from. Jackson 3 reads records and LocalDate. */
        public <T> T as(Class<T> type) {
            return JSON.readValue(argumentsJson, type);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ChatModel model;
    private final String systemPrompt;

    /** @param withExamples include the few-shot examples (prompts/v1/extraction-examples.txt) in the system prompt */
    public ExtractionService(ChatModel model, boolean withExamples) {
        this.model = model;
        this.systemPrompt = PromptTemplate.builder()
                .resource(new ClassPathResource("prompts/v1/extraction-system.st"))
                // The examples contain JSON braces, so they go in as a VALUE, not as template text.
                .variables(Map.of("insurer", "Kestrel Mutual", "examples", withExamples ? read("extraction-examples.txt") : ""))
                .build().render();
    }

    // ------------------------------------------------------------------ Option A

    public <T> T asEntity(DocumentText document, Class<T> type) {
        // .entity() appends BeanOutputConverter.getFormat() (the JSON schema) to the user message, then
        // parses the reply text with Jackson. A parse failure is an exception, not a retry.
        return ChatClient.create(model).prompt().system(systemPrompt).user(documentMessage(document))
                .call().entity(type);
    }

    // ------------------------------------------------------------------ Option B

    /** One direct ChatModel call: no ChatClient, so no tool loop. We only want the model's tool-call arguments. */
    public Extraction withTool(DocumentText document, ToolChoice choice, List<ToolCallback> tools) {
        return call(documentMessage(document), choice, tools);
    }

    /**
     * Retry with the document, the previous extraction and the exact errors. Each attempt is a fresh, stateless
     * request: the model needs all three to fix a mistake instead of repeating it.
     */
    public Extraction retry(DocumentText document, String previousJson, List<String> errors, ToolChoice choice,
            List<ToolCallback> tools) {
        String message = documentMessage(document) + "\n\nYour previous extraction:\n" + previousJson
                + "\n\nErrors found by validation:\n- " + String.join("\n- ", errors)
                + "\n\nCall the tool again with these errors fixed. If a value is not in the document, use null.";
        return call(message, choice, tools);
    }

    /**
     * A tool definition built from a record: Spring AI generates the JSON input schema from {@code type}.
     * The function is never called here; the schema is the point.
     */
    public static ToolCallback tool(String name, String description, Class<?> type) {
        return FunctionToolCallback.builder(name, (Object input) -> "recorded").inputType(type)
                .description(description).build();
    }

    public static List<ToolCallback> invoiceTool() {
        return List.of(tool(EXTRACT_INVOICE, "Record the data of a repair invoice, quote or job sheet.",
                Extractions.Invoice.class));
    }

    public static String json(Object value) {
        return JSON.writeValueAsString(value);
    }

    private Extraction call(String userText, ToolChoice choice, List<ToolCallback> tools) {
        Prompt prompt = new Prompt(List.of(new SystemMessage(systemPrompt), new UserMessage(userText)),
                ToolChoice.options(choice, tools));
        ChatResponse response = model.call(prompt);
        AssistantMessage reply = response.getResult().getOutput();
        String stopReason = response.getResult().getMetadata().getFinishReason();
        if (reply.getToolCalls().isEmpty()) {
            return new Extraction(null, null, reply.getText(), stopReason);
        }
        AssistantMessage.ToolCall call = reply.getToolCalls().get(0);
        return new Extraction(call.name(), call.arguments(), reply.getText(), stopReason);
    }

    // The id lets the mock recognise the document; the markers show where untrusted document text starts and ends.
    private static String documentMessage(DocumentText document) {
        return "Document " + document.documentId() + ":\n<<<\n" + document.text() + "\n>>>";
    }

    private static String read(String fileName) {
        try {
            return new ClassPathResource("prompts/v1/" + fileName).getContentAsString(StandardCharsets.UTF_8);
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
