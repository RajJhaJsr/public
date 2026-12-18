package com.learn.claimdesk.p05_context;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * The exact facts of a case (amounts, dates, ids, promises) kept OUTSIDE the conversation.
 * <p>
 * Summaries lose exact numbers: "the customer shared the plumber's quote" instead of
 * "GBP 1,180.00". So each fact is stored as its own session event of a custom type,
 * {@code CLAIMDESK.CASE_FACT}. The Session API only puts MESSAGE events into prompts and only
 * compacts MESSAGE events, so these are never summarised and never dropped. {@link CaseFactsAdvisor}
 * renders them as a block at the very top of every prompt.
 * <p>
 * Facts arrive two ways: code records what it knows (the claim status when a session opens),
 * and the model records what it hears, through the {@code record_case_fact} tool.
 */
public class CaseFacts {

    public static final EventType CASE_FACT = EventType.of("CLAIMDESK.CASE_FACT");

    private final SessionService sessions;

    public CaseFacts(SessionService sessions) {
        this.sessions = sessions;
    }

    /** Appends a fact. The log is append-only, so a newer value for the same name wins and the old one stays as history. */
    public void record(String sessionId, String name, String value) {
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(CASE_FACT)
                .payload("name", name).payload("value", value).build());
        System.out.println("  [case facts] " + sessionId + ": " + name + " = " + value);
    }

    /** The current value of every fact, in the order the names first appeared. */
    public Map<String, String> current(String sessionId) {
        Map<String, String> facts = new LinkedHashMap<>();
        for (SessionEvent event : events(sessionId)) {
            facts.put(String.valueOf(event.getPayload().get("name")), String.valueOf(event.getPayload().get("value")));
        }
        return facts;
    }

    /** Every fact event of the WHOLE log (not the active view: compaction must not hide facts). */
    public List<SessionEvent> events(String sessionId) {
        return sessions.getEvents(sessionId, EventFilter.builder().eventTypes(Set.of(CASE_FACT)).build());
    }

    /** The block for the prompt, or "" when there are no facts. Clear headers help the model find it. */
    public String render(String sessionId) {
        Map<String, String> facts = current(sessionId);
        if (facts.isEmpty()) {
            return "";
        }
        StringBuilder block = new StringBuilder("=== CASE FACTS (exact values; trust these over the conversation) ===\n");
        facts.forEach((name, value) -> block.append("- ").append(name).append(": ").append(value).append('\n'));
        return block.append("=== END CASE FACTS ===\n").toString();
    }

    @Tool(name = "record_case_fact", description = """
            Save an exact fact of this case so it is never lost when the conversation is summarised: an \
            amount, a date, an id, or a promise we made. Use the customer's exact figures. \
            Example: {"name": "plumber's quote", "value": "GBP 1,180.00 pipe + GBP 3,020.00 floor"}. \
            Saving a name again replaces its value.""")
    public String recordCaseFact(@ToolParam(description = "Short name, e.g. 'promise' or 'repair estimate'") String name,
            @ToolParam(description = "The exact value, with currency and ISO dates") String value, ToolContext context) {
        // SessionAdvisors.sessionIdInToolContext(true) puts the session id here, so the model never
        // has to (and can never) name the session itself.
        String sessionId = (String) context.getContext().get(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY);
        record(sessionId, name, value);
        return "Recorded " + name + ".";
    }
}
