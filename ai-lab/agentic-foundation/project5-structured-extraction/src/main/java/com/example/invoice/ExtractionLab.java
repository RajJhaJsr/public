package com.example.invoice;

import com.example.invoice.core.*;
import com.anthropic.models.messages.*;

import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import tools.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;

public final class ExtractionLab {
    public record Metadata(@JsonProperty(required = true) String invoiceId, @Nullable String supplier,
                           @JsonProperty(required = true) String date) {
    }

    public record RequiredShape(@JsonProperty(required = true) String invoiceId,
                                @JsonProperty(required = true) int lineCount) {
    }

    public record FieldConfidence(@JsonProperty(required = true) String field, @Nullable String value,
                                  @JsonProperty(required = true) double confidence) {
    }

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final BigDecimal FIFTY = new BigDecimal("50.00"), SIXTY = new BigDecimal("60.00");
    static final Invoice GOOD = Invoice.sample(FIFTY, FIFTY, false);
    static final Validation.Evidence STANDARD = new Validation.Evidence(false, false, false, FIFTY);
    static final Invoice MISSING = new Invoice("INV-100", null, "2026-11-20", "USD", Invoice.Category.GOODS, null, GOOD.lines(), FIFTY, FIFTY, false);
    static final Invoice WRONG = Invoice.sample(FIFTY, SIXTY, false);
    static final Invoice CONFLICT = Invoice.sample(SIXTY, FIFTY, true);
    static final String META = "{\"invoiceId\":\"INV-100\",\"supplier\":\"Acme\",\"date\":\"2026-11-20\"}";
    static final String CREDIT = "{\"creditId\":\"CN-100\",\"originalInvoiceId\":\"INV-100\",\"creditAmount\":25.00}";

    static void show(Object value) {
        System.out.println(value);
    }

    static String text(Prompt p) {
        return p.getInstructions().stream().map(m -> m.getText()).filter(Objects::nonNull).reduce("", (a, b) -> a + "\n" + b);
    }

    static <T> T entity(StubChatModel model, String instructions, String doc, Class<T> type) {
        return ChatClient.builder(model).build().prompt().system(instructions).user(Prompts.document(doc)).call().entity(type);
    }

    static String raw(String instructions, String doc, String output) {
        var m = new StubChatModel(p -> StubChatModel.answer(output));
        String result = ChatClient.builder(m).build().prompt().system(instructions).user(Prompts.document(doc)).call().content();
        show("PROMPT: " + text(m.prompts().getFirst()));
        return result;
    }

    public static Metadata typed(boolean nativeMode) {
        var model = new StubChatModel(p -> {
            if (nativeMode && (!(p.getOptions() instanceof StructuredOutputChatOptions o) || o.getOutputSchema() == null || o.getOutputSchema().isBlank()))
                throw new IllegalStateException("Native schema not attached");
            return StubChatModel.answer(META);
        });
        var request = ChatClient.builder(model).build().prompt().system(Prompts.RULES).user(Prompts.document(Prompts.STANDARD)).call();
        Metadata result = nativeMode ? request.entity(Metadata.class, s -> s.useProviderStructuredOutput()) : request.entity(Metadata.class);
        show("Native schema requested=" + nativeMode + "; observed options=" + model.prompts().getFirst().getOptions().getClass().getSimpleName());
        return result;
    }

    public enum Mode {AUTO, ANY, FORCED, NONE}

    public static ToolChoice choice(Mode mode) {
        return switch (mode) {
            case AUTO -> ToolChoice.ofAuto(ToolChoiceAuto.builder().build());
            case ANY -> ToolChoice.ofAny(ToolChoiceAny.builder().build());
            case FORCED -> ToolChoice.ofTool(ToolChoiceTool.builder().name("extract_metadata").build());
            case NONE -> ToolChoice.ofNone(ToolChoiceNone.builder().build());
        };
    }

    public record ToolOutcome(String tool, String arguments, String result) {
    }

    /**
     * Emulate provider choice using the actual configured options; host verifies before executing.
     */
    public static ToolOutcome tool(Mode mode, boolean credit, boolean violation) {
        ToolCallback[] callbacks = ToolCallbacks.from(new ExtractionTools());
        var selected = choice(mode);
        var options = AnthropicChatOptions.builder().toolChoice(selected).toolCallbacks(List.of(callbacks)).build();
        var prompt = new Prompt(List.of(new SystemMessage(Prompts.RULES), new UserMessage(credit ? "Credit note CN-100 for INV-100; 25 USD" : "Invoice INV-100; supplier Acme; 20 Nov 2026")), options);
        var model = new StubChatModel(p -> {
            if (!(p.getOptions() instanceof AnthropicChatOptions a) || !selected.equals(a.getToolChoice()))
                throw new IllegalStateException("Choice option missing");
            if (!violation && (mode == Mode.NONE || mode == Mode.AUTO))
                return StubChatModel.answer("Plain text is allowed");
            String name = (credit && mode != Mode.FORCED) || violation ? "extract_credit_note" : "extract_metadata";
            if (!StubChatModel.toolNames(p).contains(name)) throw new IllegalStateException("Tool not registered");
            return StubChatModel.tools("", StubChatModel.tool("extract-1", name, name.equals("extract_metadata") ? META : CREDIT));
        });
        var response = model.call(prompt);
        var calls = response.getResult().getOutput().getToolCalls();
        if (calls.isEmpty()) {
            if (mode == Mode.ANY || mode == Mode.FORCED) throw new IllegalStateException("Required tool absent");
            return new ToolOutcome(null, null, response.getResult().getOutput().getText());
        }
        if (calls.size() != 1 || mode == Mode.NONE) throw new IllegalStateException("Unexpected tool call");
        var c = calls.getFirst();
        if (mode == Mode.FORCED && !c.name().equals("extract_metadata"))
            throw new IllegalStateException("Forced tool mismatch");
        if (Arrays.stream(callbacks).noneMatch(t -> t.getToolDefinition().name().equals(c.name())))
            throw new IllegalStateException("Unknown tool");
        var executed = ToolCallingManager.builder().build().executeToolCalls(prompt, response);
        var history = new Prompt(executed.conversationHistory(), options);
        return new ToolOutcome(c.name(), c.arguments(), StubChatModel.result(history, c.id(), c.name()));
    }

    public static RequiredShape schemaRetry() {
        AtomicInteger calls = new AtomicInteger();
        var model = new StubChatModel(p -> {
            int n = calls.incrementAndGet();
            if (n == 1) return StubChatModel.answer("{\"invoiceId\":\"INV-100\",\"lineCount\":\"wrong\"}");
            show("Retry prompt: " + text(p));
            return StubChatModel.answer("{\"invoiceId\":\"INV-100\",\"lineCount\":1}");
        });
        var shape = ChatClient.builder(model).build().prompt().user("Extract invoice metadata and count").call().entity(RequiredShape.class, s -> s.validateSchema());
        if (calls.get() != 2) throw new IllegalStateException("Expected exactly one schema retry; got " + calls);
        return shape;
    }

    public static CorrectionLoop.Outcome correction(String document, Validation.Evidence e, Invoice first, Invoice next, int limit) {
        return CorrectionLoop.run(document, e, limit, request -> {
            String feedback = request.previous() == null ? "First extraction" : "Previous extraction: " + JSON.writeValueAsString(request.previous()) + "\nValidation errors: " + JSON.writeValueAsString(request.errors());
            var model = new StubChatModel(p -> StubChatModel.answer(JSON.writeValueAsString(request.attempt() == 1 ? first : next)));
            // Use converter to map JSON; domain loop independently checks correctness.
            var converter = new BeanOutputConverter<>(Invoice.class);
            String content = ChatClient.builder(model).build().prompt().system(Prompts.RULES + "\n" + converter.getFormat()).user(Prompts.document(request.document()) + "\n" + feedback).call().content();
            show("Attempt " + request.attempt() + ": " + feedback);
            return converter.convert(content);
        });
    }

    public void run(int stage) throws Exception {
        show("\n=== Stage 5." + stage + " ===");
        switch (stage) {
            case 1 -> show(raw("Extract invoice information", Prompts.STANDARD, "Acme sold two cables for $50."));
            case 2 -> show(raw(Prompts.RULES + Prompts.EXAMPLES, Prompts.STANDARD, META));
            case 3 ->
                    show(raw(Prompts.RULES + Prompts.EXAMPLES, "Invoice for support package; details unclear", "{\"category\":\"UNCLEAR\"}"));
            case 4 -> {
                show(raw(Prompts.RULES, "Invoice INV-100, vendor Acme, 20/11/2026", META));
                show(raw(Prompts.RULES, "INV-100; Acme; November 20, 2026", META));
            }
            case 5 -> show(raw(Prompts.RULES + Prompts.EXAMPLES, Prompts.MISSING, JSON.writeValueAsString(MISSING)));
            case 6 -> show(typed(false));
            case 7 -> show(new BeanOutputConverter<>(Metadata.class).getJsonSchema());
            case 8 -> {
                show(typed(true));
                show(tool(Mode.FORCED, false, false));
            }
            case 9 -> {
                show(new BeanOutputConverter<>(Metadata.class).getJsonSchema());
                var m = new StubChatModel(p -> StubChatModel.answer("{\"invoiceId\":\"INV-100\",\"supplier\":null,\"date\":\"2026-11-20\"}"));
                show(entity(m, Prompts.RULES, Prompts.MISSING, Metadata.class));
            }
            case 10 -> {
                show(new BeanOutputConverter<>(Invoice.class).getJsonSchema());
                show(raw(Prompts.RULES, "Uncategorized service", "{\"category\":\"OTHER\",\"otherDetail\":\"Rental\"}"));
                show(raw(Prompts.RULES, "Unclear type", "{\"category\":\"UNCLEAR\"}"));
            }
            case 11 -> {
                for (var mode : Mode.values()) show(mode + " -> " + tool(mode, false, false));
                try {
                    tool(Mode.FORCED, true, true);
                    throw new AssertionError("Expected mismatch");
                } catch (IllegalStateException ex) {
                    show("Rejected: " + ex.getMessage());
                }
            }
            case 12 -> {
                for (var c : ToolCallbacks.from(new ExtractionTools())) show(c.getToolDefinition());
                show(tool(Mode.ANY, true, false));
                show(tool(Mode.ANY, false, false));
            }
            case 13 -> show(schemaRetry());
            case 14 -> {
                show(Validation.check(WRONG, STANDARD));
                show(Validation.check(GOOD, STANDARD));
            }
            case 15 -> show(correction(Prompts.STANDARD, STANDARD, WRONG, GOOD, 3));
            case 16 -> {
                show(correction(Prompts.STANDARD, STANDARD, WRONG, GOOD, 3));
                show(correction(Prompts.STANDARD, STANDARD, WRONG, WRONG, 2));
            }
            case 17 -> {
                show(correction(Prompts.MISSING, new Validation.Evidence(true, false, false, FIFTY), MISSING, GOOD, 3));
                show(correction(Prompts.CONFLICT, new Validation.Evidence(false, false, false, SIXTY), CONFLICT, GOOD, 3));
            }
            case 18 -> {
                Path log = Files.createTempFile("invoice-feedback-", ".tsv");
                try {
                    FeedbackLog.append(log, new FeedbackLog.Feedback("INV-100", "ARITHMETIC", false));
                    FeedbackLog.append(log, new FeedbackLog.Feedback("INV-101", "ARITHMETIC", true));
                    FeedbackLog.append(log, new FeedbackLog.Feedback("INV-102", "EMPTY_FIELD", true));
                    show(FeedbackLog.summarize(log));
                } finally {
                    Files.deleteIfExists(log);
                }
            }
            case 19 -> {
                var m = new StubChatModel(p -> StubChatModel.answer("{\"field\":\"supplier\",\"value\":\"Acme\",\"confidence\":0.96}"));
                show(entity(m, "Return field value and self-reported confidence in [0,1]", Prompts.STANDARD, FieldConfidence.class));
            }
            default -> quality(stage);
        }
    }

    static final List<Quality.Observation> CAL = Quality.synthetic("cal", 200, 42), EVAL = Quality.synthetic("eval", 200, 84);
    static final double TARGET = .90;
    static final Quality.Calibrator CALIBRATOR = Quality.fit(CAL, 20);
    static final Map<String, Double> THRESHOLDS = Quality.thresholds(CAL, TARGET, 20);

    static void quality(int stage) {
        var decisions = Quality.route(EVAL, CALIBRATOR, THRESHOLDS, TARGET);
        var strata = Quality.acceptedStrata(EVAL, decisions);
        var sample = Quality.sample(strata, .10, 2026);
        switch (stage) {
            case 20 -> {
                show("Calibration fields=" + CAL.size() + "; held-out fields=" + EVAL.size());
                show(CAL.subList(0, 4));
            }
            case 21 -> {
                show("Overall: " + Quality.metric(EVAL) + " accuracy=" + Quality.metric(EVAL).accuracy());
                Quality.metrics(EVAL, Quality.Observation::segment).forEach((k, v) -> show(k + " accuracy=" + v.accuracy() + " n=" + v.count()));
            }
            case 22 -> {
                show("Raw Brier=" + Quality.brier(EVAL) + " ECE=" + Quality.ece(EVAL));
                var calibrated = EVAL.stream().filter(o -> CALIBRATOR.score(o).isPresent()).map(o -> new Quality.Observation(o.documentId(), o.type(), o.field(), o.predicted(), o.truth(), CALIBRATOR.score(o).getAsDouble(), o.ambiguous())).toList();
                show("Calibrated Brier=" + Quality.brier(calibrated) + " ECE=" + Quality.ece(calibrated) + " coverage=" + calibrated.size() + "/" + EVAL.size());
                show(CALIBRATOR.buckets());
            }
            case 23 -> {
                show("Thresholds from calibration split only: " + THRESHOLDS);
                show("Target=" + TARGET + "; min accepted fields per segment=20");
            }
            case 24 -> {
                show("Accepted documents=" + strata.size() + "; sampled=" + sample.size());
                show(sample);
            }
            case 25 -> {
                show("Auto-eligible=" + strata.size() + "; human review=" + (decisions.size() - strata.size()));
                show(decisions.stream().limit(12).toList());
            }
            case 26 -> {
                Map<String, Boolean> audited = new TreeMap<>();
                for (String id : sample)
                    audited.put(id, EVAL.stream().filter(o -> o.documentId().equals(id)).allMatch(Quality.Observation::correct));
                show("Weighted audited document error rate=" + Quality.weightedError(strata, audited));
                show("Pause automation if audited error exceeds 5%: " + (!Double.isFinite(Quality.weightedError(strata, audited)) || Quality.weightedError(strata, audited) > .05));
            }
            default -> throw new IllegalArgumentException("Stage 5.1 through 5.26 only");
        }
    }
}
