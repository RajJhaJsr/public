package com.learn.claimdesk.p13_operations;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Overnight document extraction: nobody is waiting, so it goes through the batch API at about half price.
 * <pre>
 *   1. sample a few documents through the NORMAL API: does the prompt give parseable answers?
 *   2. batch everything, poll until ended, match results by custom_id
 *   3. resubmit ONLY the failures: transient ones as they were, "too long" ones split into parts
 *   4. merge parts back into one result per document
 * </pre>
 */
public class OvernightExtraction {

    public static final String PROMPT_V0 = "ROLE: extractor\nTell me what this document is and what it adds up to.";
    public static final String PROMPT_V1 = "ROLE: extractor\nReply exactly as: TYPE: <document type> | TOTAL: <amount or none>";
    public static final String MODEL = new ModelTierRouter(true).modelFor(ModelTierRouter.Task.EXTRACT);

    public record Doc(String documentId, String text) {}

    public record Extracted(String documentId, String type, String total) {}

    public record Round(int number, String batchId, List<String> sent, List<String> succeeded, Map<String, String> failed) {}

    public record Report(Map<String, Extracted> results, List<Round> rounds) {}

    private static final Pattern ANSWER = Pattern.compile("TYPE: (\\S+) \\| TOTAL: (\\S+)");

    private final MockBatchClient batch;
    private final ChatModel online;
    private final String systemPrompt;

    public OvernightExtraction(MockBatchClient batch, ChatModel online, String systemPrompt) {
        this.batch = batch;
        this.online = online;
        this.systemPrompt = systemPrompt;
    }

    /** Step 1. A prompt that fails here would fail on all 10,000 documents of the batch, found out tomorrow. */
    public List<String> sampleProblems(List<Doc> sample) {
        List<String> problems = new ArrayList<>();
        for (Doc doc : sample) {
            String reply = online.call(prompt(doc.documentId(), doc.text())).getResult().getOutput().getText();
            if (!ANSWER.matcher(reply).find()) problems.add(doc.documentId() + ": unparseable reply '" + reply + "'");
        }
        return problems;
    }

    public Report run(List<Doc> docs, int maxRounds) {
        Map<String, String> pending = new LinkedHashMap<>(); // custom_id -> text
        docs.forEach(d -> pending.put(d.documentId(), d.text()));
        Map<String, List<Extracted>> parts = new TreeMap<>();
        List<Round> rounds = new ArrayList<>();
        for (int n = 1; n <= maxRounds && !pending.isEmpty(); n++) {
            String id = batch.create(pending.entrySet().stream()
                    .map(e -> new MockBatchClient.Request(e.getKey(), prompt(e.getKey(), e.getValue()))).toList());
            while (!batch.status(id).equals("ended")) {
                // a real job polls every few minutes; results can take up to 24 hours
            }
            Map<String, String> retry = new LinkedHashMap<>();
            List<String> ok = new ArrayList<>();
            Map<String, String> failed = new TreeMap<>();
            for (MockBatchClient.Result r : batch.results(id)) { // any order: key by custom_id
                String text = pending.get(r.customId());
                if (r.type() == MockBatchClient.Type.SUCCEEDED) {
                    ok.add(r.customId());
                    parts.computeIfAbsent(baseId(r.customId()), k -> new ArrayList<>())
                            .add(parse(r.customId(), r.message().getResult().getOutput().getText()));
                    continue;
                }
                failed.put(r.customId(), r.error());
                if (r.error().contains("too long")) { // retrying the same request would fail again: split it
                    int cut = text.lastIndexOf('\n', text.length() / 2);
                    retry.put(r.customId() + "#1", text.substring(0, cut));
                    retry.put(r.customId() + "#2", text.substring(cut + 1));
                }
                else {
                    retry.put(r.customId(), text); // overloaded or expired: the same request is fine later
                }
            }
            rounds.add(new Round(n, id, List.copyOf(pending.keySet()), ok, failed));
            pending.clear();
            pending.putAll(retry);
        }
        Map<String, Extracted> merged = new TreeMap<>();
        parts.forEach((doc, list) -> merged.put(doc, new Extracted(doc,
                list.stream().map(Extracted::type).filter(t -> !t.equals("OTHER")).findFirst().orElse("OTHER"),
                list.stream().map(Extracted::total).filter(t -> !t.equals("none")).findFirst().orElse("none"))));
        return new Report(merged, rounds);
    }

    private Prompt prompt(String customId, String text) {
        return new Prompt(List.of(new SystemMessage(systemPrompt), new UserMessage("DOCUMENT " + customId + ":\n" + text)),
                ChatOptions.builder().model(MODEL).maxTokens(100).build());
    }

    private static String baseId(String customId) {
        int hash = customId.indexOf('#');
        return hash < 0 ? customId : customId.substring(0, hash);
    }

    private static Extracted parse(String customId, String reply) {
        Matcher m = ANSWER.matcher(reply);
        return m.find() ? new Extracted(customId, m.group(1), m.group(2)) : new Extracted(customId, "OTHER", "none");
    }
}
