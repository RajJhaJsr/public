package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.document.Document;
import org.springframework.ai.rag.advisor.RetrievalAugmentationAdvisor;
import org.springframework.ai.rag.retrieval.search.VectorStoreDocumentRetriever;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.SimpleVectorStore.EmbeddingMath;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.MockEmbeddingModel;
import com.learn.claimdesk.core.Tokens;
import com.learn.claimdesk.p06_retrieval.CoverageAnswer;
import com.learn.claimdesk.p06_retrieval.CoverageAssistant;
import com.learn.claimdesk.p06_retrieval.P06Script;
import com.learn.claimdesk.p06_retrieval.PolicyIndexer;
import com.learn.claimdesk.p06_retrieval.PolicySearchTool;

/**
 * P6 - Retrieval as a tool (RAG). Run alone: mvn test -Dtest=P06*
 * Good breakpoints: MockEmbeddingModel.vectorOf, PolicyIndexer.chunk, PolicySearchTool.search,
 * CoverageAnswer.check, and Spring AI's QuestionAnswerAdvisor.before (the augmented prompt it builds).
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P06RetrievalTest {

    // Indexing is the same for every stage, so it runs once: 24 chunks -> 24 embedding calls.
    private static final MockEmbeddingModel EMBEDDINGS = new MockEmbeddingModel();
    private static final SimpleVectorStore STORE = PolicyIndexer.buildStore(EMBEDDINGS);

    private static final String V1_DATE = "2026-11-26"; // Mei Lin's POL-H-2003 (HOME-2024-v1) is in force
    private static final String V2_DATE = "2026-12-08"; // after renewal: POL-H-2005 (HOME-2025-v2)

    private final AgentTracer tracer = new AgentTracer();

    @Test
    void stage1_embeddingsSimilarityAndChunking() {
        banner("STAGE 1a - chunking: one chunk per section, metadata kept next to the text");
        List<Document> chunks = PolicyIndexer.chunk("policy-wording-home-2025-v2.txt");
        for (Document c : chunks.subList(0, 6)) {
            System.out.println("  " + c.getId() + "  " + c.getMetadata());
        }
        System.out.println("  ... " + chunks.size() + " chunks");
        assertThat(chunks).hasSize(12);
        assertThat(chunks.get(4).getMetadata()).containsEntry(PolicyIndexer.VERSION, "HOME-2025-v2")
                .containsEntry(PolicyIndexer.IN_FORCE_FROM, "2025-03-01").containsEntry(PolicyIndexer.TITLE, "Storm and flood");

        banner("STAGE 1b - embeddings: similar MEANING -> nearby vectors, even with no shared words");
        String question = "A burst pipe soaked my kitchen floor";
        float[] q = EMBEDDINGS.embed(question);
        System.out.println("  dimensions: " + EMBEDDINGS.dimensions() + " " + MockEmbeddingModel.dimensionNames());
        System.out.println("  '" + question + "' -> " + MockEmbeddingModel.describe(q));
        double best = -1;
        String bestTitle = null;
        for (Document c : chunks) {
            double similarity = EmbeddingMath.cosineSimilarity(q, EMBEDDINGS.embed(c));
            System.out.printf(Locale.ROOT, "  %.2f  %-14s %s%n", similarity, c.getId(), c.getMetadata().get("title"));
            if (similarity > best) {
                best = similarity;
                bestTitle = (String) c.getMetadata().get("title");
            }
        }
        assertThat(bestTitle).isEqualTo("Escape of water and oil");
        // A keyword search on the title would miss it: the question and the title share no word.
        assertThat(words(question)).doesNotContainAnyElementsOf(words(bestTitle));

        float[] unknown = EMBEDDINGS.embed("koi carp in a heatwave");
        System.out.println("  'koi carp in a heatwave' -> " + MockEmbeddingModel.describe(unknown)
                + "  (SIMULATION: the mock only knows its word lists)");
        assertThat(MockEmbeddingModel.describe(unknown)).isEqualTo("other=1.00");
        assertThat(EMBEDDINGS.embed(question)).containsExactly(q); // deterministic, unlike nothing in real life
    }

    @Test
    void stage2_classicRag_retrievalAdvisorSearchesBeforeEveryCall() {
        MockChatModel model = new MockChatModel(P06Script.NAME + "/rag", P06Script.ragRules(), tracer);
        QuestionAnswerAdvisor rag = QuestionAnswerAdvisor.builder(STORE)
                .searchRequest(SearchRequest.builder().topK(2).similarityThreshold(0.35).build()).build();
        ChatClient client = ChatClient.builder(model).defaultAdvisors(rag).build();

        banner("STAGE 2a - QuestionAnswerAdvisor with no filter: both wording versions come back");
        ChatResponse mixed = client.prompt().user(P06Script.Q_RAG_FENCE).call().chatResponse();
        List<Document> retrieved = mixed.getMetadata().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
        printRetrieved(retrieved);
        System.out.println("  REPLY: " + mixed.getResult().getOutput().getText());
        assertThat(versions(retrieved)).containsExactlyInAnyOrder("HOME-2024-v1", "HOME-2025-v2");
        assertThat(mixed.getResult().getOutput().getText()).contains("1,500").contains("unless");
        // The default template pastes only chunk TEXT: the model never sees which version a paragraph is from.
        String augmented = model.lastPrompt().getUserMessage().getText();
        assertThat(augmented).contains("Context information is below").doesNotContain("HOME-2025-v2");

        banner("STAGE 2b - the same question with a metadata filter for the customer's version");
        ChatResponse filtered = client.prompt().user(P06Script.Q_RAG_FENCE)
                .advisors(a -> a.param(QuestionAnswerAdvisor.FILTER_EXPRESSION, "version == 'HOME-2025-v2'"))
                .call().chatResponse();
        List<Document> v2Only = filtered.getMetadata().get(QuestionAnswerAdvisor.RETRIEVED_DOCUMENTS);
        printRetrieved(v2Only);
        System.out.println("  REPLY: " + filtered.getResult().getOutput().getText());
        assertThat(versions(v2Only)).containsOnly("HOME-2025-v2");
        assertThat(filtered.getResult().getOutput().getText()).contains("only covered if").doesNotContain("1,500");

        banner("STAGE 2c - classic RAG retrieves on EVERY call, even for 'thanks'");
        int embeddingsBefore = EMBEDDINGS.calls();
        ChatResponse thanks = client.prompt().user(P06Script.Q_THANKS).call().chatResponse();
        System.out.println("  embedding calls for 'thanks': " + (EMBEDDINGS.calls() - embeddingsBefore)
                + " | input tokens: " + tracer.lastCall().inputTokens() + " for a " + Tokens.estimate(P06Script.Q_THANKS)
                + "-token message (the empty context template is still added)");
        assertThat(EMBEDDINGS.calls() - embeddingsBefore).isEqualTo(1);
        assertThat(thanks.getResult().getOutput().getText()).isEqualTo("You're welcome!");
        assertThat(tracer.lastCall().inputTokens()).isGreaterThan(3 * Tokens.estimate(P06Script.Q_THANKS));
    }

    @Test
    void stage3_agenticRag_searchToolUsesTheWordingInForceOnTheLossDate() {
        PolicySearchTool tool = new PolicySearchTool(STORE);
        CoverageAssistant assistant = new CoverageAssistant(
                new MockChatModel(P06Script.NAME, P06Script.rules(), tracer), tool, "PH-005");

        banner("STAGE 3a - loss on " + V1_DATE + ": two focused searches, filtered to HOME-2024-v1");
        CoverageAnswer before = assistant.ask(P06Script.Q_FENCE.formatted(V1_DATE));
        System.out.println("  filters: " + tool.filtersUsed());
        assertThat(tool.filtersUsed()).hasSize(2).allMatch(f -> f.contains("HOME-2024-v1"));
        assertThat(tracer.calls()).hasSize(3); // search, search, answer
        assertThat(before.reply()).contains("GBP 1,500.00", "within 60 days", V1_DATE, "in force from 2024-03-01");

        banner("STAGE 3b - same customer, same question, loss on " + V2_DATE + ": the renewed policy's HOME-2025-v2");
        CoverageAnswer after = assistant.ask(P06Script.Q_FENCE.formatted(V2_DATE));
        System.out.println("  filters: " + tool.filtersUsed());
        assertThat(tool.filtersUsed()).allMatch(f -> f.contains("HOME-2025-v2"));
        assertThat(after.reply()).contains("unless the main building is damaged", "within 30 days", V2_DATE)
                .doesNotContain("1,500");

        banner("STAGE 3c - the agent decides WHEN to search: no search for small talk");
        int embeddingsBefore = EMBEDDINGS.calls();
        assistant.ask(P06Script.Q_THANKS);
        assertThat(tool.filtersUsed()).isEmpty();
        assertThat(EMBEDDINGS.calls()).isEqualTo(embeddingsBefore);
        tracer.printTotals();
    }

    @Test
    void stage4_everySentenceCited_andTheNoAnswerPath() {
        PolicySearchTool tool = new PolicySearchTool(STORE);
        CoverageAssistant careful = new CoverageAssistant(
                new MockChatModel(P06Script.NAME, P06Script.rules(), tracer), tool, "PH-005");
        CoverageAssistant overconfident = new CoverageAssistant(
                new MockChatModel(P06Script.NAME + "/overconfident", P06Script.overconfidentRules(), tracer), tool, "PH-005");

        banner("STAGE 4a - a grounded answer: each sentence points at a retrieved section of the right version");
        CoverageAnswer grounded = careful.ask(P06Script.Q_FENCE.formatted(V2_DATE));
        assertThat(grounded.grounded()).isTrue();
        assertThat(grounded.statements()).allMatch(s -> s.sourceId() != null);
        assertThat(grounded.citations()).extracting(PolicySearchTool.Chunk::id)
                .containsExactly("HOME-2025-v2#s5", "HOME-2025-v2#s10");

        banner("STAGE 4b - SIMULATION: an overconfident model; the code check blocks the reply");
        CoverageAnswer blocked = overconfident.ask(P06Script.Q_FENCE.formatted(V2_DATE));
        assertThat(blocked.grounded()).isFalse();
        assertThat(blocked.problems()).hasSize(2)
                .anyMatch(p -> p.contains("HOME-2024-v1#s5") && p.contains("not retrieved"))
                .anyMatch(p -> p.startsWith("no source"));
        assertThat(blocked.replyToSend()).isEqualTo(CoverageAnswer.SAFE_REPLY);

        banner("STAGE 4c - no answer is a valid answer: the wording says nothing about pond fish");
        CoverageAnswer none = careful.ask(P06Script.Q_POND.formatted(V2_DATE));
        assertThat(none.kind()).isEqualTo(CoverageAnswer.Kind.NO_ANSWER);
        assertThat(none.grounded()).isTrue();
        assertThat(none.reply()).contains("can't confirm cover", "adjuster");

        CoverageAnswer invented = overconfident.ask(P06Script.Q_POND.formatted(V2_DATE));
        assertThat(invented.grounded()).isFalse();
        assertThat(invented.problems()).singleElement().asString().contains("claims cover");

        banner("STAGE 4d - classic RAG's no-answer path: RetrievalAugmentationAdvisor with an empty context");
        MockChatModel ragModel = new MockChatModel(P06Script.NAME + "/rag", P06Script.ragRules(), tracer);
        RetrievalAugmentationAdvisor modularRag = RetrievalAugmentationAdvisor.builder()
                .documentRetriever(VectorStoreDocumentRetriever.builder().vectorStore(STORE)
                        .similarityThreshold(PolicySearchTool.MIN_SCORE).topK(3).build())
                .build(); // default ContextualQueryAugmenter: allowEmptyContext = false
        String reply = ChatClient.builder(ragModel).defaultAdvisors(modularRag).build()
                .prompt().user(P06Script.Q_POND.formatted(V2_DATE)).call().content();
        System.out.println("  prompt the model got: " + ragModel.lastPrompt().getUserMessage().getText().trim());
        System.out.println("  REPLY: " + reply);
        assertThat(ragModel.lastPrompt().getUserMessage().getText()).contains("outside your knowledge base");
        assertThat(reply).contains("can't answer");
    }

    // ------------------------------------------------------------------ helpers

    private static void printRetrieved(List<Document> documents) {
        for (Document d : documents) {
            System.out.printf(Locale.ROOT, "  retrieved %.2f %-14s version=%s%n", d.getScore(), d.getId(),
                    d.getMetadata().get(PolicyIndexer.VERSION));
        }
    }

    private static List<Object> versions(List<Document> documents) {
        return documents.stream().map(d -> d.getMetadata().get(PolicyIndexer.VERSION)).toList();
    }

    private static Set<String> words(String text) {
        Set<String> words = new HashSet<>(Arrays.asList(text.toLowerCase(Locale.ROOT).split("\\W+")));
        words.removeAll(Set.of("a", "and", "of", "my", "the"));
        return words;
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
