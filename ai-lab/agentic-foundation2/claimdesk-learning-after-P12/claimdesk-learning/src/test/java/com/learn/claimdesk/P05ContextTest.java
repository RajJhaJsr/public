package com.learn.claimdesk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.api.Advisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.prompt.PromptTemplate;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.ChatModelSummarizer;
import org.springframework.ai.session.compaction.CompactionStrategy;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.AgentTracer;
import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Fixtures;
import com.learn.claimdesk.core.MockChatModel;
import com.learn.claimdesk.core.Tokens;
import com.learn.claimdesk.core.tools.ClaimTools;
import com.learn.claimdesk.p04_guardrails.ToolGuard;
import com.learn.claimdesk.p05_context.CaseFacts;
import com.learn.claimdesk.p05_context.CaseFactsAdvisor;
import com.learn.claimdesk.p05_context.ClaimRecordTools;
import com.learn.claimdesk.p05_context.ClaimSessions;
import com.learn.claimdesk.p05_context.LongTermMemory;
import com.learn.claimdesk.p05_context.P05Script;
import com.learn.claimdesk.p05_context.P05Script.Lookup;
import com.learn.claimdesk.p05_context.ResultTrimmer;
import com.learn.claimdesk.p05_context.TokenBudget;

/**
 * P5 - Context, sessions and memory. Run alone: mvn test -Dtest=P05*
 * Good breakpoints: CaseFactsAdvisor.before, ClaimSessions.fork, ClaimSessions.resumeOrFresh,
 * TokenBudget.before, LongTermMemory.recall, and Spring AI's SessionMemoryAdvisor.before (the prompt it builds).
 */
@TestMethodOrder(MethodOrderer.MethodName.class)
class P05ContextTest {

    private final AgentTracer tracer = new AgentTracer();
    private final MockChatModel model = new MockChatModel(P05Script.NAME, P05Script.rules(), tracer);
    private final MockChatModel summarizerModel = new MockChatModel(P05Script.NAME + "/summarizer",
            P05Script.summarizerRules(), tracer);
    private final ChatModelSummarizer summarizer = ChatModelSummarizer.builder(summarizerModel).build();
    private final String systemPrompt = PromptTemplate.builder()
            .resource(new ClassPathResource("prompts/v1/claim-conversation-system.st"))
            .variables(Map.of("insurer", "Kestrel Mutual")).build().render();

    @Test
    void stage1_aNamedSessionPerClaim_resumedLater() throws IOException {
        banner("STAGE 1a - one session per claim; day 2 is a NEW ChatClient that only shares the session id");
        SessionService sessions = ClaimSessions.inMemory();
        ClaimSessions claims = new ClaimSessions(sessions, new CaseFacts(sessions));
        String id = claims.open(claim("CLM-1001")).id();
        ask(client(sessions, null, List.of(), new ClaimTools()), id, "PH-001", P05Script.Q_STATUS_1001);
        claims.print(id);

        String day2 = ask(client(sessions, null, List.of(), new ClaimTools()), id, "PH-001", P05Script.Q_WHICH_DAY);
        System.out.println("messages sent on day 2: " + tracer.lastCall().messagesSent() + " (system + stored history + question)");
        assertThat(day2).isEqualTo(P05Script.A_WHICH_DAY); // "that day" resolved only because the history was resent
        assertThat(tracer.lastCall().messagesSent()).isGreaterThan(2);

        String elsewhere = ask(client(sessions, null, List.of(), new ClaimTools()), "claim-CLM-1003", "PH-002",
                P05Script.Q_WHICH_DAY);
        assertThat(elsewhere).isEqualTo(P05Script.A_NO_HISTORY); // another session id: another conversation

        banner("STAGE 1b - the same, stored in H2 FILE mode: close everything, reopen the file, resume");
        deleteDirectory(Path.of("target/p05-h2"));
        String file = "./target/p05-h2/sessions";
        SessionService before = ClaimSessions.h2File(file);
        new ClaimSessions(before, new CaseFacts(before)).open(claim("CLM-1001"));
        ask(client(before, null, List.of(), new ClaimTools()), id, "PH-001", P05Script.Q_STATUS_1001);
        before = null; // the "JVM stops": no object holds the data any more, only the file does

        SessionService after = ClaimSessions.h2File(file); // a "restarted JVM": new data source, repository, service
        List<Message> fromDisk = after.getMessages(id);
        System.out.println("read back from " + file + ".mv.db: " + fromDisk.stream().map(m -> m.getMessageType().name()).toList());
        assertThat(fromDisk).hasSize(4); // user, assistant tool call, tool result, assistant answer
        assertThat(new CaseFacts(after).current(id).get("status")).isEqualTo("WITH_ASSESSOR since 2026-12-10");
        String resumed = ask(client(after, null, List.of(), new ClaimTools()), id, "PH-001", P05Script.Q_WHICH_DAY);
        assertThat(resumed).isEqualTo(P05Script.A_WHICH_DAY);
    }

    @Test
    void stage2_forkForOptions_freshSessionWhenStale() {
        banner("STAGE 2a - fork: explore 'repair' and 'total loss' in separate copies of the conversation");
        SessionService sessions = ClaimSessions.inMemory();
        ClaimSessions claims = new ClaimSessions(sessions, new CaseFacts(sessions));
        String id = claims.open(claim("CLM-1009")).id();
        ChatClient client = client(sessions, null, List.of(), new ClaimTools());
        ask(client, id, "PH-007", P05Script.Q_HAIL);
        String repair = claims.fork(id, id + "-repair");
        String totalLoss = claims.fork(id, id + "-total-loss");
        assertThat(ask(client, repair, "PH-007", P05Script.Q_REPAIR)).isEqualTo(P05Script.A_REPAIR);
        assertThat(ask(client, totalLoss, "PH-007", P05Script.Q_TOTAL_LOSS)).isEqualTo(P05Script.A_TOTAL_LOSS);
        for (String session : List.of(id, repair, totalLoss)) {
            claims.print(session);
        }
        assertThat(text(sessions, repair)).contains("7,500.00").doesNotContain("8,950.00");
        assertThat(text(sessions, totalLoss)).contains("8,950.00").doesNotContain("7,500.00");
        assertThat(text(sessions, id)).doesNotContain("7,500.00", "8,950.00"); // the original is untouched
        assertThat(sessions.findById(repair).metadata()).containsEntry("forkedFrom", id);

        banner("STAGE 2b - stale context: the claim moved on; resume vs fresh session with a summary");
        Claim before = claim("CLM-1003");
        String windscreen = claims.open(before).id();
        ask(client, windscreen, "PH-002", P05Script.Q_WINDSCREEN);
        assertThat(claims.resumeOrFresh(before, summarizer).fresh()).isFalse();

        Claim now = new Claim(before.claimId(), before.policyholderId(), before.policyId(), before.type(),
                before.description(), before.lossDate(), before.reportedOn(), "WITH_ASSESSOR",
                java.time.LocalDate.parse("2026-12-14"), before.claimedAmount(), null, "Assessor to confirm the repair");
        ChatClient later = client(sessions, null, List.of(), new ClaimTools(Fixtures.policyholders(),
                replace(Fixtures.claims(), now), Fixtures.claimDocuments()));
        System.out.println("\n--- naive: resume the old session as it is");
        String naive = ask(later, windscreen, "PH-002", P05Script.Q_ANY_NEWS);
        System.out.println("\n--- check first: has the claim changed since the session's facts were recorded?");
        ClaimSessions.Resume decision = claims.resumeOrFresh(now, summarizer);
        System.out.println("decision: " + decision.reason());
        String fresh = ask(later, decision.sessionId(), "PH-002", P05Script.Q_ANY_NEWS);
        assertThat(naive).isEqualTo(P05Script.A_STALE); // wrong: the tool would now say WITH_ASSESSOR
        assertThat(decision.fresh()).isTrue();
        assertThat(fresh).isEqualTo(P05Script.A_FRESH);
    }

    @Test
    void stage3_compactionLosesNumbers_caseFactsKeepThem() {
        CompactionStrategy window = WindowCompactionStrategy.builder().lastTurns(2).summarizer(summarizer)
                .tokenCountEstimator(TokenBudget.ESTIMATOR).build();
        List<String> answers = new ArrayList<>();
        for (boolean withFacts : List.of(false, true)) {
            banner("STAGE 3" + (withFacts ? "b - the SAME, plus the case-facts block in every prompt"
                    : "a - 5 turns, then compaction: keep the last 2 turns, summarise the rest"));
            SessionService sessions = ClaimSessions.inMemory();
            CaseFacts facts = new CaseFacts(sessions);
            ClaimSessions claims = new ClaimSessions(sessions, facts);
            String id = claims.open(claim("CLM-1001")).id();
            List<Advisor> extra = withFacts ? List.of(new CaseFactsAdvisor(sessions, facts, null)) : List.of();
            ChatClient client = client(sessions, window, extra, new ClaimTools(), facts);
            for (String question : P05Script.LONG_CHAT) {
                ask(client, id, "PH-001", question);
            }
            claims.print(id);
            assertThat(sessions.getEvents(id, EventFilter.builder().eventTypes(Set.of(EventType.COMPACTION)).build())).hasSize(1);
            String activeView = sessions.getActiveMessages(id).stream().map(Message::getText).toList().toString();
            assertThat(activeView).contains(P05Script.SUMMARY_1001).doesNotContain("1,180.00");
            assertThat(text(sessions, id)).contains("1,180.00"); // still in the log (searchable), just not in the prompt
            answers.add(ask(client, id, "PH-001", P05Script.Q_REMIND));
            if (withFacts) {
                String system = model.lastPrompt().getSystemMessage().getText();
                System.out.println("\nthe top of the system prompt on that call:\n" + system.substring(0, system.indexOf("=== END")));
            }
        }
        assertThat(answers.get(0)).isEqualTo(P05Script.A_REMIND_VAGUE); // the summary dropped the numbers
        assertThat(answers.get(1)).isEqualTo(P05Script.A_REMIND_EXACT); // the facts block kept them
    }

    @Test
    void stage4_trimResults_keyFactsFirst_tokenBudget() throws IOException {
        banner("STAGE 4a - a 40-field tool result vs the 5 fields the conversation needs");
        ToolCallback raw = ToolCallbacks.from(new ClaimRecordTools())[0];
        ToolCallback trimmed = ResultTrimmer.keepOnly(raw, List.of("claimId", "status", "statusSince", "nextStep", "claimedAmount"));
        String rawResult = raw.call("{\"claimId\":\"CLM-1001\"}");
        String trimmedResult = trimmed.call("{\"claimId\":\"CLM-1001\"}");
        System.out.printf("raw    : %d fields, %d tokens%ntrimmed: %d fields, %d tokens -> %s%n",
                ToolGuard.parse(rawResult).size(), Tokens.estimate(rawResult), ToolGuard.parse(trimmedResult).size(),
                Tokens.estimate(trimmedResult), trimmedResult);
        assertThat(ToolGuard.parse(rawResult)).hasSize(40);
        assertThat(trimmedResult).contains("\"status\":\"WITH_ASSESSOR\"", "\"omittedFieldCount\":35");

        banner("STAGE 4b - the same 4 questions with a token budget checked before every call");
        int completedRaw = runLookups(raw);
        int completedTrimmed = runLookups(trimmed);
        System.out.printf("%nquestions answered within budget: raw results %d/4, trimmed results %d/4%n",
                completedRaw, completedTrimmed);
        assertThat(completedRaw).isLessThan(4);
        assertThat(completedTrimmed).isEqualTo(4);

        banner("STAGE 4c - SIMULATION: lost in the middle. Where is 'GBP 250.00' in the prompt?");
        String wording = new ClassPathResource("fixtures/policy-wording-home-2025-v2.txt").getContentAsString(StandardCharsets.UTF_8);
        String factsBlock = "=== CASE FACTS ===\n- excess (escape of water): GBP 250.00\n=== END CASE FACTS ===\n";
        String middle = ask(systemPrompt + "\nPOLICY WORDING\n" + wording, "middle (only inside section 6 of the wording)");
        String first = ask(factsBlock + "\n" + systemPrompt + "\nPOLICY WORDING\n" + wording, "first (facts block on top)");
        assertThat(middle).isEqualTo(P05Script.A_EXCESS_GENERIC);
        assertThat(first).isEqualTo(P05Script.A_EXCESS_EXACT);
    }

    @Test
    void stage5_longTermMemoryRecalledInANewSession() throws IOException {
        banner("STAGE 5a - session 1: the customer states lasting preferences; the model saves them");
        Path file = Path.of("target/p05-memory/long-term-memory.json");
        Files.deleteIfExists(file);
        SessionService sessions = ClaimSessions.inMemory();
        CaseFacts facts = new CaseFacts(sessions);
        LongTermMemory memory = new LongTermMemory(file);
        memory.remember("PH-001", "Earlier motor claim CLM-1002 (rear-end collision) settled at GBP 2,150.00 on 2026-11-20",
                List.of("car", "motor", "vehicle", "previous"), "claims history");
        String claimSession = new ClaimSessions(sessions, facts).open(claim("CLM-1001")).id();
        ChatClient withMemory = client(sessions, null, List.of(new CaseFactsAdvisor(sessions, facts, memory)),
                new ClaimTools(), facts, memory);
        ask(withMemory, claimSession, "PH-001", P05Script.Q_STATUS_1001);
        assertThat(ask(withMemory, claimSession, "PH-001", P05Script.Q_PREFERENCES)).isEqualTo(P05Script.A_PREFERENCES);
        System.out.println("\n" + file + ":\n" + Files.readString(file));

        banner("STAGE 5b - days later, after a restart: a NEW session; memory is reloaded from the file");
        LongTermMemory reloaded = new LongTermMemory(file);
        String newSession = "chat-PH-001-2026-12-18";
        sessions.create(CreateSessionRequest.builder().id(newSession).metadata(SessionAttributes.PRINCIPAL_NAME, "PH-001").build());
        assertThat(sessions.getMessages(newSession)).isEmpty(); // nothing from session 1 is in this conversation
        String remembered = ask(client(sessions, null, List.of(new CaseFactsAdvisor(sessions, facts, reloaded)), reloaded),
                newSession, "PH-001", P05Script.Q_HOW_NOTIFY);
        String system = model.lastPrompt().getSystemMessage().getText();
        System.out.println("\nrecalled into the system prompt:\n" + system.substring(0, system.indexOf("=== END ===")));
        assertThat(remembered).isEqualTo(P05Script.A_NOTIFY_REMEMBERED);
        assertThat(system).contains("Prefers SMS", "before 2pm").doesNotContain("CLM-1002"); // relevant memories only

        String noMemorySession = "chat-PH-001-no-memory";
        sessions.create(CreateSessionRequest.builder().id(noMemorySession).metadata(SessionAttributes.PRINCIPAL_NAME, "PH-001").build());
        String forgetful = ask(client(sessions, null, List.of(new CaseFactsAdvisor(sessions, facts, null))),
                noMemorySession, "PH-001", P05Script.Q_HOW_NOTIFY);
        assertThat(forgetful).isEqualTo(P05Script.A_NOTIFY_GENERIC);

        banner("STAGE 5c - the customer asks us to forget them");
        reloaded.forget("PH-001");
        assertThat(new LongTermMemory(file).all("PH-001")).isEmpty();
        System.out.println("PH-001 memories after forget: " + new LongTermMemory(file).all("PH-001"));
        tracer.printTotals();
    }

    // ------------------------------------------------------------------ helpers

    /** A ChatClient on the session store: SessionAdvisors (+ optional compaction) plus any extra advisors. */
    private ChatClient client(SessionService sessions, CompactionStrategy compaction, List<Advisor> extra, Object... tools) {
        SessionAdvisors.Builder session = SessionAdvisors.builder(sessions).sessionIdInToolContext(true);
        if (compaction != null) {
            session.compaction(new TurnCountTrigger(4), compaction); // compact once the view holds more than 4 turns
        }
        List<Advisor> advisors = new ArrayList<>(session.build());
        advisors.addAll(extra);
        ChatClient.Builder builder = ChatClient.builder(model).defaultSystem(systemPrompt).defaultAdvisors(advisors);
        if (tools.length > 0) {
            builder.defaultTools(tools);
        }
        return builder.build();
    }

    private String ask(ChatClient client, String sessionId, String policyholderId, String question) {
        System.out.println("\nCUSTOMER [" + sessionId + "]: " + question);
        String answer = client.prompt().user(question).advisors(SessionAdvisors.session(sessionId))
                .toolContext(Map.of(LongTermMemory.POLICYHOLDER_KEY, policyholderId)).call().content();
        System.out.println("ASSISTANT: " + answer);
        return answer;
    }

    /** One plain model call with this system prompt and the excess question (stage 4c). */
    private String ask(String system, String layout) {
        Prompt prompt = new Prompt(List.of(new SystemMessage(system), new UserMessage(P05Script.Q_EXCESS)));
        String text = P05Script.promptText(prompt);
        String answer = model.call(prompt).getResult().getOutput().getText();
        System.out.printf("%-45s fact at char %d of %d -> %s%n", layout, text.indexOf("GBP 250.00"), text.length(), answer);
        return answer;
    }

    /** Asks the 4 lookup questions in one session with a budget; returns how many were answered. */
    private int runLookups(ToolCallback tool) {
        SessionService sessions = ClaimSessions.inMemory();
        TokenBudget budget = new TokenBudget(1600, 400); // a tiny "model" so the limit shows up in 4 questions
        ChatClient client = client(sessions, null, List.of(budget), tool);
        int answered = 0;
        for (Lookup lookup : P05Script.LOOKUPS) {
            try {
                ask(client, "lookups", "PH-001", lookup.question());
                answered++;
            }
            catch (TokenBudget.ExceededException e) {
                System.out.println("NOT SENT: " + e.getMessage());
                break;
            }
        }
        return answered;
    }

    private static Claim claim(String claimId) {
        return Fixtures.claims().stream().filter(c -> c.claimId().equals(claimId)).findFirst().orElseThrow();
    }

    private static List<Claim> replace(List<Claim> claims, Claim changed) {
        return claims.stream().map(c -> c.claimId().equals(changed.claimId()) ? changed : c).toList();
    }

    /** All the text of a session's WHOLE log (covered events included). */
    private static String text(SessionService sessions, String sessionId) {
        StringBuilder all = new StringBuilder();
        sessions.getMessages(sessionId).forEach(m -> all.append(m.getText()).append('\n'));
        return all.toString();
    }

    private static void deleteDirectory(Path dir) throws IOException {
        if (Files.exists(dir)) {
            try (Stream<Path> paths = Files.walk(dir)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(p);
                }
            }
        }
    }

    private static void banner(String title) {
        System.out.println();
        System.out.println("=".repeat(78));
        System.out.println(title);
        System.out.println("=".repeat(78));
    }
}
