package com.learn.claimdesk.p05_context;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.CompactionSummarizer;
import org.springframework.ai.session.compaction.SummaryRequest;
import org.springframework.ai.session.jdbc.JdbcSessionRepository;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import com.learn.claimdesk.core.Domain.Claim;

/**
 * Sessions for claim conversations, on Spring AI's Session API.
 * <ul>
 * <li>One named session per claim, {@code claim-CLM-1001}, owned by the policyholder (the
 * session's principal). Resuming = using the same id again: the history is in the store.</li>
 * <li>{@link #fork}: copy a session to explore an option without mixing it into the other.</li>
 * <li>{@link #resumeOrFresh}: resume while earlier context is valid; when the claim changed,
 * start a fresh session seeded with a summary, because old tool results would mislead.</li>
 * </ul>
 */
public class ClaimSessions {

    private final SessionService sessions;
    private final CaseFacts facts;

    public ClaimSessions(SessionService sessions, CaseFacts facts) {
        this.sessions = sessions;
        this.facts = facts;
    }

    /** Everything in JVM memory: gone when the JVM stops. */
    public static SessionService inMemory() {
        return DefaultSessionService.builder().sessionRepository(InMemorySessionRepository.builder().build()).build();
    }

    /**
     * Embedded H2 in FILE mode: the sessions live in a file and survive a restart. Every call
     * builds new objects on the same file, which is what a restarted application does.
     */
    public static SessionService h2File(String path) {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:h2:file:" + path, "sa", "");
        // The schema ships inside spring-ai-session-jdbc; it uses CREATE TABLE IF NOT EXISTS, so it is safe to rerun.
        new ResourceDatabasePopulator(new ClassPathResource("org/springframework/ai/session/jdbc/schema-h2.sql"))
                .execute(dataSource);
        return DefaultSessionService.builder()
                .sessionRepository(JdbcSessionRepository.builder().dataSource(dataSource).build()).build();
    }

    public static String idFor(String claimId) {
        return "claim-" + claimId;
    }

    /** Finds the claim's session or creates it, recording the claim's status as a case fact when new. */
    public Session open(Claim claim) {
        String id = idFor(claim.claimId());
        boolean isNew = sessions.findById(id) == null;
        Session session = sessions.findOrCreate(CreateSessionRequest.builder().id(id)
                .metadata(SessionAttributes.PRINCIPAL_NAME, claim.policyholderId())
                .metadata("claimId", claim.claimId()).build());
        if (isNew) {
            facts.record(id, "status", statusOf(claim)); // what the conversation will be based on
        }
        return session;
    }

    /**
     * Copies a session's conversation (its active view) and case facts into a new session.
     * Afterwards the two are independent: what is said in one never shows up in the other.
     * (The Session API has no fork operation, so we build it from findById, create and appendEvents.)
     */
    public String fork(String fromId, String newId) {
        Session from = sessions.findById(fromId);
        sessions.create(CreateSessionRequest.builder().id(newId).metadata(from.metadata())
                .metadata("forkedFrom", fromId).build());
        List<SessionEvent> copy = new ArrayList<>();
        for (SessionEvent event : sessions.getEvents(fromId, EventFilter.active())) {
            // New events with new ids: an event belongs to exactly one session.
            copy.add(SessionEvent.builder().sessionId(newId).message(event.getMessage()).build());
        }
        for (SessionEvent fact : facts.events(fromId)) {
            copy.add(SessionEvent.builder().sessionId(newId).type(CaseFacts.CASE_FACT).payload(fact.getPayload()).build());
        }
        sessions.appendEvents(newId, copy, 0); // version 0: the new session's log is empty
        System.out.println("  [sessions] forked " + fromId + " -> " + newId + " (" + copy.size() + " events copied)");
        return newId;
    }

    public record Resume(String sessionId, boolean fresh, String reason) {}

    /**
     * Resume the claim's session if the claim has not changed since; otherwise start a fresh one,
     * seeded with a summary of the old conversation and a note on what changed.
     */
    public Resume resumeOrFresh(Claim current, CompactionSummarizer summarizer) {
        String oldId = idFor(current.claimId());
        String recorded = facts.current(oldId).get("status");
        String now = statusOf(current);
        if (now.equals(recorded)) {
            return new Resume(oldId, false, "claim unchanged (" + now + "): resume");
        }
        String freshId = oldId + "-" + current.statusSince();
        sessions.create(CreateSessionRequest.builder().id(freshId).metadata(sessions.findById(oldId).metadata())
                .metadata("continues", oldId).build());

        // The summarizer gets the old conversation; the change note comes from code, which KNOWS what changed.
        List<SessionEvent> old = sessions.getEvents(oldId, EventFilter.active());
        List<Message> summary = summarizer.summarize(new SummaryRequest(sessions.findById(oldId), List.of(), old, List.of()));
        String summaryText = summary.isEmpty() ? "(no summary)" : summary.get(summary.size() - 1).getText();
        String note = "Earlier conversation, summarised: " + summaryText + "\nSince then the claim status changed from "
                + recorded + " to " + now + ". Tool results from the earlier conversation are out of date: "
                + "re-check with get_claim before answering.";
        sessions.appendMessage(freshId, new UserMessage(
                "(Context carried over from our earlier conversation.)"));
        sessions.appendMessage(freshId, AssistantMessage.builder().content(note).build());
        facts.record(freshId, "status", now);
        return new Resume(freshId, true, "claim changed (" + recorded + " -> " + now + "): fresh session " + freshId);
    }

    public static String statusOf(Claim claim) {
        return claim.status() + " since " + claim.statusSince();
    }

    /** Prints the log: what is stored vs what the next prompt would carry. */
    public void print(String sessionId) {
        List<SessionEvent> all = sessions.getEvents(sessionId);
        List<SessionEvent> active = sessions.getEvents(sessionId, EventFilter.active());
        System.out.println("  [sessions] " + sessionId + ": " + all.size() + " events in the log, " + active.size()
                + " messages in the active view, " + facts.current(sessionId).size() + " case facts");
    }
}
