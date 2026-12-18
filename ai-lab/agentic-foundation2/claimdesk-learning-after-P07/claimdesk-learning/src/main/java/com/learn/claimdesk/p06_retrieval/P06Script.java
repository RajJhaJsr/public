package com.learn.claimdesk.p06_retrieval;

import static com.learn.claimdesk.core.MockRule.rule;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.prompt.Prompt;

import com.learn.claimdesk.core.MockRule;
import com.learn.claimdesk.core.MockRule.ToolCallSpec;
import com.learn.claimdesk.p06_retrieval.PolicySearchTool.Chunk;
import com.learn.claimdesk.p06_retrieval.PolicySearchTool.SearchResult;

import tools.jackson.databind.json.JsonMapper;

/**
 * The scripted "brain" for P6. SIMULATION spots, each a visible rule:
 * <ul>
 * <li>Writing from context: the "model" quotes the sentence of a retrieved chunk that contains the
 * key words. A real model reads and paraphrases; it can also misread, which is why code checks citations.</li>
 * <li>Blending: given two contradicting chunks without version labels, it merges them into one answer.</li>
 * <li>Overconfidence: {@link #overconfidentRules()} adds uncited "general knowledge", cites a version it
 * was never shown, and promises cover when nothing was found.</li>
 * </ul>
 */
public final class P06Script {

    public static final String NAME = "P06Script";
    public static final String SEARCH = "search_policy_wording";

    public static final String Q_FENCE = "A storm blew my garden fence down on %s. Is storm damage to my fence covered, "
            + "and how long do I have to report it?";
    public static final String Q_POND = "On %s the koi carp in my garden pond died in the heatwave. Are they covered?";
    public static final String Q_THANKS = "Thanks, that's all I needed!";
    public static final String Q_RAG_FENCE = "Is storm damage to my fence covered?";

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern ISO_DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
    private static final Pattern HOLDER = Pattern.compile("PH-\\d{3}");

    private P06Script() {
    }

    /** Agentic RAG: the "model" searches when it needs wording, once per topic, then writes a cited answer. */
    public static List<MockRule> rules() {
        return rules(false);
    }

    /** SIMULATION of a model that answers beyond its sources. The searches are the same; the answers are not. */
    public static List<MockRule> overconfidentRules() {
        return rules(true);
    }

    private static List<MockRule> rules(boolean overconfident) {
        List<MockRule> rules = new ArrayList<>();
        // Small talk needs no wording: an agent simply doesn't search (classic RAG searches anyway).
        rules.add(rule("small talk: no search").whenUserSays("thank").thenAnswer("You're welcome. Take care!"));
        rules.add(rule("fence: search cover").whenUserSays("fence")
                .thenCallToolPickedBy(p -> search(p, "storm damage to a garden fence")));
        rules.add(rule("pond: search cover").whenUserSays("pond")
                .thenCallToolPickedBy(p -> search(p, "fish in a garden pond dying in a heatwave")));
        rules.add(rule("nothing found").whenLastToolResultFrom(SEARCH).andToolResultMentions("\"found\":0")
                .thenAnswerWith(overconfident ? p -> "Yes, pond fish are covered under your contents cover."
                        : P06Script::noAnswer));
        // A second topic in the question -> a second, focused search (agentic RAG can search several times).
        rules.add(rule("fence: search 2nd topic").whenLastToolResultFrom(SEARCH).andUserAsked("report")
                .andToolCalledFewerThan(SEARCH, 2)
                .thenCallToolPickedBy(p -> search(p, "how long to report a claim")));
        rules.add(rule("fence: cited answer").whenLastToolResultFrom(SEARCH).andUserAsked("fence")
                .thenAnswerWith(overconfident ? P06Script::overconfidentFenceAnswer : P06Script::fenceAnswer));
        return rules;
    }

    /** Classic RAG: QuestionAnswerAdvisor / RetrievalAugmentationAdvisor paste chunks into the user message. */
    public static List<MockRule> ragRules() {
        return List.of(
                rule("rag: small talk").whenUserSays("thank").thenAnswer("You're welcome!"),
                rule("rag: empty context").whenUserSays("outside your knowledge base")
                        .thenAnswer("I'm sorry, I can't answer that from our policy documents. An adjuster can help."),
                // SIMULATION: two versions in the context, no labels saying which is which -> a blended answer.
                rule("rag: blends two versions").whenUserSays("up to GBP 1,500").whenUserSays("unless the main building")
                        .thenAnswer("Storm damage to your fence is covered up to GBP 1,500.00, but fences are not "
                                + "covered unless the main building is damaged at the same time."),
                rule("rag: v2 wording only").whenUserSays("unless the main building")
                        .thenAnswer("Storm damage to your fence is only covered if the main building was damaged "
                                + "at the same time."),
                rule("rag: v1 wording only").whenUserSays("up to GBP 1,500")
                        .thenAnswer("Storm damage to your fence is covered up to GBP 1,500.00 per claim."));
    }

    // ------------------------------------------------------------------ answers written from tool results

    /** SIMULATION: quote the relevant sentences of the retrieved chunks, one line each, each with its source. */
    static String fenceAnswer(Prompt prompt) {
        List<SearchResult> results = searchResults(prompt);
        SearchResult first = results.get(0);
        Quote fence = quote(results, "fence", "storm");
        List<String> lines = new ArrayList<>();
        // Dates in the answer: a later reader sees WHY two customers got different answers.
        lines.add("For a loss on " + first.lossDate() + ", your policy " + first.policyId() + " applies, with wording "
                + first.wordingVersion() + " in force from " + fence.chunk().inForceFrom() + ". " + cite(fence));
        lines.add("The wording says: \"" + fence.sentence() + "\" " + cite(fence));
        if (results.size() > 1) {
            Quote deadline = quote(results, "within", "days");
            lines.add("On reporting, it says: \"" + deadline.sentence() + "\" " + cite(deadline));
        }
        return String.join("\n", lines);
    }

    /** SIMULATION: mixes in an older version it "remembers" and some general knowledge, without sources. */
    static String overconfidentFenceAnswer(Prompt prompt) {
        return "Yes, storm damage to your fence is covered up to GBP 1,500.00. [source: HOME-2024-v1#s5]\n"
                + "Garden furniture blown over in the storm is covered too.";
    }

    static String noAnswer(Prompt prompt) {
        SearchResult result = searchResults(prompt).get(searchResults(prompt).size() - 1);
        String wording = result.wordingVersion() == null ? "your policy" : "your policy wording " + result.wordingVersion();
        return "I couldn't find anything about this in " + wording + ", so I can't confirm cover.\n"
                + "I'll refer your question to an adjuster, who will reply within 2 working days.";
    }

    // ------------------------------------------------------------------ helpers

    private record Quote(Chunk chunk, String sentence) {
    }

    private static String cite(Quote quote) {
        return "[source: " + quote.chunk().id() + "]";
    }

    /** The first sentence, in rank order, that contains all the words. */
    private static Quote quote(List<SearchResult> results, String... words) {
        for (SearchResult result : results) {
            for (Chunk chunk : result.chunks()) {
                String body = chunk.text().substring(chunk.text().indexOf(": ") + 2); // drop "Section 5 - Title: "
                for (String sentence : body.split("(?<=\\.)\\s+")) {
                    String lower = sentence.toLowerCase(Locale.ROOT);
                    boolean all = true;
                    for (String word : words) {
                        all &= lower.contains(word);
                    }
                    if (all) {
                        return new Quote(chunk, sentence);
                    }
                }
            }
        }
        throw new IllegalStateException("No retrieved sentence contains " + List.of(words));
    }

    /** The "model" fills in the tool arguments from the conversation, like a real one would. */
    private static ToolCallSpec search(Prompt prompt, String query) {
        Matcher holder = HOLDER.matcher(prompt.getSystemMessage().getText());
        Matcher date = ISO_DATE.matcher(latestUserText(prompt));
        if (!holder.find() || !date.find()) {
            throw new IllegalStateException("The script needs a PH-xxx id in the system prompt and a YYYY-MM-DD date");
        }
        String args = "{\"query\":\"" + query + "\",\"policyholderId\":\"" + holder.group() + "\",\"lossDate\":\""
                + date.group() + "\"}";
        return new ToolCallSpec(SEARCH, args);
    }

    private static List<SearchResult> searchResults(Prompt prompt) {
        List<SearchResult> results = new ArrayList<>();
        for (Message message : prompt.getInstructions()) {
            if (message instanceof ToolResponseMessage responses) {
                for (ToolResponseMessage.ToolResponse r : responses.getResponses()) {
                    if (r.name().equals(SEARCH)) {
                        results.add(JSON.readValue(r.responseData(), SearchResult.class));
                    }
                }
            }
        }
        return results;
    }

    private static String latestUserText(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getMessageType() == MessageType.USER) {
                return messages.get(i).getText();
            }
        }
        return "";
    }
}
