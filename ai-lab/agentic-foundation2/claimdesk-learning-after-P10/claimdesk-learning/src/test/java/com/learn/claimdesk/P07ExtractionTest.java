package com.learn.claimdesk;

import static com.learn.claimdesk.core.MockRule.rule;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.tool.ToolCallback;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.Domain.DocumentText;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.ToolChoice;
import com.learn.claimdesk.p07_extraction.ExtractionService;
import com.learn.claimdesk.p07_extraction.ExtractionService.Extraction;
import com.learn.claimdesk.p07_extraction.ExtractionValidator;
import com.learn.claimdesk.p07_extraction.Extractions.DocumentMetadata;
import com.learn.claimdesk.p07_extraction.Extractions.DocumentType;
import com.learn.claimdesk.p07_extraction.Extractions.Fault;
import com.learn.claimdesk.p07_extraction.Extractions.Invoice;
import com.learn.claimdesk.p07_extraction.Extractions.NaiveInvoice;
import com.learn.claimdesk.p07_extraction.Extractions.PoliceReport;
import com.learn.claimdesk.p07_extraction.Extractions.WorkCategory;
import com.learn.claimdesk.p07_extraction.P07Script;
import com.learn.claimdesk.p07_extraction.RetryingExtractor;
import com.learn.claimdesk.p07_extraction.RetryingExtractor.Outcome;
import com.learn.claimdesk.p07_extraction.RetryingExtractor.Status;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * P7 - Structured output and document extraction. Run alone: mvn test -Dtest=P07*
 * Good breakpoints: ExtractionService.call (the Prompt with tools + tool_choice), MockChatModel.buildResponse
 * (ToolChoice.enforce), ExtractionValidator.validate, RetryingExtractor.extract (the retry message).
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P07ExtractionTest {

    private static final ToolChoice FORCE_INVOICE = ToolChoice.tool(ExtractionService.EXTRACT_INVOICE);
    private static final ToolCallback POLICE_TOOL = ExtractionService.tool(ExtractionService.EXTRACT_POLICE_REPORT,
            "Record the data of a police report.", PoliceReport.class);
    private static final ToolCallback METADATA_TOOL = ExtractionService.tool(ExtractionService.EXTRACT_METADATA,
            "Record what kind of document this is, who issued it and when.", DocumentMetadata.class);

    private final AgentTracer tracer = new AgentTracer();
    private final MockChatModel model = new MockChatModel(P07Script.NAME, P07Script.rules(), tracer);
    private final ExtractionService plain = new ExtractionService(model, false);
    private final ExtractionService withExamples = new ExtractionService(model, true);
    private final ExtractionValidator validator = new ExtractionValidator(LocalDate.of(2026, 12, 16), 0.7);

    @Test
    void stage1_entityParsesText_toolSchemaReturnsArguments() {
        banner("STAGE 1a - Option A: ChatClient .entity(Invoice.class) on the Northgate table");
        Invoice northgate = plain.asEntity(doc("DOC-5007"), Invoice.class);
        String sent = model.lastPrompt().getUserMessage().getText();
        System.out.println("  format text added to the user message: "
                + sent.substring(sent.indexOf("Your response")).lines().findFirst().orElseThrow() + " ...");
        System.out.println("  -> " + northgate);
        assertThat(sent).contains("Here is the JSON Schema instance your output must adhere to");
        assertThat(northgate.statedTotal()).isEqualByComparingTo("2150.00");

        banner("STAGE 1b - Option A on the Hartley letter: the reply has a sentence before the JSON");
        assertThatThrownBy(() -> plain.asEntity(doc("EX-7001"), Invoice.class))
                .satisfies(e -> System.out.println("  parse failed: " + e.getClass().getSimpleName() + ": "
                        + e.getMessage().lines().findFirst().orElse("")));

        banner("STAGE 1c - Option B: the same letter through a forced extraction tool; the ARGUMENTS are the result");
        ToolCallback tool = ExtractionService.invoiceTool().get(0);
        System.out.println("  tool input schema (generated from the Invoice record): "
                + tool.getToolDefinition().inputSchema().substring(0, 160) + "...");
        Extraction extraction = plain.withTool(doc("EX-7001"), FORCE_INVOICE, ExtractionService.invoiceTool());
        Invoice hartley = extraction.as(Invoice.class);
        System.out.println("  stop_reason=" + extraction.stopReason() + " tool=" + extraction.toolName() + "\n  -> " + hartley);
        assertThat(extraction.stopReason()).isEqualTo(MockChatModel.TOOL_USE);
        assertThat(hartley.statedTotal()).isEqualByComparingTo("630.00");
    }

    @Test
    void stage2_toolChoice_autoAnyForced() {
        DocumentText report = doc("DOC-5006"); // the pipeline does not know yet that this is a police report
        List<ToolCallback> twoSchemas = List.of(ExtractionService.invoiceTool().get(0), POLICE_TOOL);

        banner("STAGE 2a - tool_choice=auto: the model MAY answer in text (SIMULATION: it describes the document)");
        Extraction auto = plain.withTool(report, ToolChoice.AUTO, twoSchemas);
        System.out.println("  tool call? " + auto.isToolCall() + " | stop_reason=" + auto.stopReason() + " | " + auto.text());
        assertThat(auto.isToolCall()).isFalse();

        banner("STAGE 2b - tool_choice=any: it MUST call one of the tools; it picks the schema that fits");
        Extraction any = plain.withTool(report, ToolChoice.ANY, twoSchemas);
        PoliceReport police = any.as(PoliceReport.class);
        System.out.println("  tool=" + any.toolName() + " -> " + police);
        assertThat(any.toolName()).isEqualTo(ExtractionService.EXTRACT_POLICE_REPORT);
        assertThat(police.fault()).isEqualTo(Fault.THIRD_PARTY);

        banner("STAGE 2c - tool_choice=tool(extract_document_metadata): a guaranteed first step, then route on it");
        List<ToolCallback> all = List.of(ExtractionService.invoiceTool().get(0), POLICE_TOOL, METADATA_TOOL);
        Extraction forced = plain.withTool(report, ToolChoice.tool(ExtractionService.EXTRACT_METADATA), all);
        DocumentMetadata metadata = forced.as(DocumentMetadata.class);
        System.out.println("  tool=" + forced.toolName() + " -> " + metadata);
        assertThat(metadata.documentType()).isEqualTo(DocumentType.POLICE_REPORT);

        banner("STAGE 2d - the mock honours tool_choice like the API: a text answer under 'any' is impossible");
        MockChatModel textOnly = new MockChatModel("text-only", List.of(rule("prose").thenAnswer("It's a report.")));
        assertThatThrownBy(() -> new ExtractionService(textOnly, false).withTool(report, ToolChoice.ANY, twoSchemas))
                .hasMessageContaining("tool_choice=any but the rule answers with text")
                .satisfies(e -> System.out.println("  " + e.getMessage()));
    }

    @Test
    void stage3_schemaDesign_nullable_otherAndDetail_unclear_formatRules() {
        banner("STAGE 3a - required vs optional fields in the generated schemas");
        List<String> good = required(ExtractionService.invoiceTool().get(0));
        List<String> naive = required(ExtractionService.tool(ExtractionService.EXTRACT_INVOICE_NAIVE, "v0", NaiveInvoice.class));
        System.out.println("  Invoice required:      " + good + "\n  NaiveInvoice required: " + naive);
        assertThat(good).contains("supplier", "category", "currency", "lineItems")
                .doesNotContain("invoiceNumber", "invoiceDate", "statedTotal", "vat");
        assertThat(naive).contains("invoiceNumber", "invoiceDate", "total");

        banner("STAGE 3b - a job sheet with no number, date or prices: naive schema (SIMULATION: invents) vs good");
        Extraction invented = plain.withTool(doc("EX-7002"), ToolChoice.tool(ExtractionService.EXTRACT_INVOICE_NAIVE),
                List.of(ExtractionService.tool(ExtractionService.EXTRACT_INVOICE_NAIVE, "Record an invoice.", NaiveInvoice.class)));
        NaiveInvoice made = invented.as(NaiveInvoice.class);
        Invoice honest = plain.withTool(doc("EX-7002"), FORCE_INVOICE, ExtractionService.invoiceTool()).as(Invoice.class);
        System.out.println("  naive: " + made + "\n  good:  " + honest);
        assertThat(made.invoiceNumber()).isEqualTo("INV-0001"); // not on the document
        assertThat(honest.invoiceNumber()).isNull();
        assertThat(honest.statedTotal()).isNull();

        banner("STAGE 3c - OTHER + detail, and UNCLEAR when the document does not decide");
        Invoice tree = plain.withTool(doc("EX-7003"), FORCE_INVOICE, ExtractionService.invoiceTool()).as(Invoice.class);
        PoliceReport carPark = plain.withTool(doc("EX-7004"), ToolChoice.tool(ExtractionService.EXTRACT_POLICE_REPORT),
                List.of(POLICE_TOOL)).as(PoliceReport.class);
        System.out.println("  " + tree.category() + " / " + tree.categoryDetail() + "\n  " + carPark.fault() + " / "
                + carPark.faultDetail());
        assertThat(tree.category()).isEqualTo(WorkCategory.OTHER);
        assertThat(tree.categoryDetail()).isEqualTo("tree surgery");
        assertThat(carPark.fault()).isEqualTo(Fault.UNCLEAR);

        banner("STAGE 3d - format rules in the prompt: '3rd December 2026' and a pound-sign amount become ISO values");
        Invoice letter = withExamples.withTool(doc("EX-7001"), FORCE_INVOICE, ExtractionService.invoiceTool()).as(Invoice.class);
        System.out.println("  date=" + letter.invoiceDate() + " currency=" + letter.currency() + " total=" + letter.statedTotal());
        assertThat(model.lastPrompt().getSystemMessage().getText()).contains("YYYY-MM-DD", "ISO 4217");
        assertThat(letter.invoiceDate()).isEqualTo(LocalDate.of(2026, 12, 3));
        assertThat(letter.currency()).isEqualTo("GBP");
    }

    @Test
    void stage4_fewShotExamples_giveConsistentOutputAcrossLayouts() {
        List<String> layouts = List.of("DOC-5003", "DOC-5007", "EX-7001"); // dotted list, table, letter
        List<Invoice> without = extractAll(plain, layouts);
        List<Invoice> with = extractAll(withExamples, layouts);

        banner("STAGE 4 - three layouts, without vs with 3 few-shot examples (SIMULATION of the inconsistency)");
        System.out.printf("  %-9s | %-38s | %-38s%n", "document", "no examples", "with examples");
        for (int i = 0; i < layouts.size(); i++) {
            System.out.printf("  %-9s | %-38s | %-38s%n", layouts.get(i), summary(without.get(i)), summary(with.get(i)));
        }
        assertThat(without).filteredOn(this::vatAsLineItem).hasSize(1);
        assertThat(without).filteredOn(inv -> inv.category() == WorkCategory.OTHER).hasSize(1);
        assertThat(with).noneMatch(this::vatAsLineItem);
        assertThat(with).noneMatch(inv -> inv.category() == WorkCategory.OTHER);
        assertThat(with).allMatch(inv -> inv.invoiceNumber() != null);
    }

    @Test
    void stage5_validateMeaning_retryWithErrors_stopWhenDataIsMissing() {
        banner("STAGE 5a - SIMULATION: the hourly rate lands in the amount field; validation + retry fixes it");
        MockChatModel sloppy = new MockChatModel(P07Script.NAME + "/sloppy", P07Script.sloppyRules(), tracer);
        Outcome fixed = new RetryingExtractor(new ExtractionService(sloppy, true), validator).extract(doc("DOC-5007"));
        String retryMessage = sloppy.lastPrompt().getUserMessage().getText();
        System.out.println("  retry message sent:\n    " + retryMessage.substring(retryMessage.indexOf("Your previous"))
                .replace("\n", "\n    "));
        System.out.println("  -> " + fixed.status() + " after " + fixed.attempts() + " attempts");
        assertThat(retryMessage).contains("<<<", "\"amount\":80.00", "printed total is 2150.00");
        assertThat(fixed.status()).isEqualTo(Status.ACCEPTED);
        assertThat(fixed.attempts()).isEqualTo(2);
        assertThat(fixed.invoice().lineItems().get(2).amount()).isEqualByComparingTo(new BigDecimal("700.00"));

        banner("STAGE 5b - the total is not on the document: no retry can find it, so stop at once");
        int callsBefore = tracer.calls().size();
        Outcome missing = new RetryingExtractor(withExamples, validator).extract(doc("EX-7002"));
        System.out.println("  -> " + missing.status() + " " + missing.issues());
        assertThat(missing.status()).isEqualTo(Status.MISSING_DATA);
        assertThat(tracer.calls().size() - callsBefore).isEqualTo(1); // one model call, no retries

        banner("STAGE 5c - valid, but the model was unsure of one field: route to a person");
        Outcome unsure = new RetryingExtractor(withExamples, validator).extract(doc("EX-7001"));
        System.out.println("  -> " + unsure.status() + " low confidence: " + unsure.lowConfidence());
        assertThat(unsure.status()).isEqualTo(Status.NEEDS_REVIEW);
        assertThat(unsure.lowConfidence()).containsExactly("invoiceNumber=0.6");
        tracer.printTotals();
    }

    // ------------------------------------------------------------------ helpers

    private List<Invoice> extractAll(ExtractionService service, List<String> ids) {
        List<Invoice> invoices = new ArrayList<>();
        for (String id : ids) {
            invoices.add(service.withTool(doc(id), FORCE_INVOICE, ExtractionService.invoiceTool()).as(Invoice.class));
        }
        return invoices;
    }

    private boolean vatAsLineItem(Invoice invoice) {
        return invoice.lineItems().stream().anyMatch(item -> item.description().contains("VAT"));
    }

    private String summary(Invoice inv) {
        String vat = vatAsLineItem(inv) ? "VAT=line item" : "vat=" + inv.vat();
        return vat + ", " + inv.category() + ", no=" + inv.invoiceNumber();
    }

    private static List<String> required(ToolCallback tool) {
        JsonNode schema = JsonMapper.builder().build().readTree(tool.getToolDefinition().inputSchema());
        List<String> names = new ArrayList<>();
        schema.path("required").forEach(node -> names.add(node.asString()));
        return names;
    }

    private static DocumentText doc(String id) {
        List<DocumentText> all = new ArrayList<>(Fixtures.documentTexts());
        all.addAll(Fixtures.load("extraction-documents.json", DocumentText[].class));
        return all.stream().filter(d -> d.documentId().equals(id)).findFirst().orElseThrow();
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
