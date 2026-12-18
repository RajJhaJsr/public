package com.learn.claimdesk.p04_guardrails;

import java.util.ArrayList;
import java.util.List;

/**
 * Every allowed or blocked action, with who did it, what it was and why.
 * <p>
 * The chat history is not an audit trail: it is what the MODEL saw, it can be compacted (P5), and
 * it does not show what code refused to do. This log is written by code at each decision point:
 * the tool guard, the approval store and escalation. In production it is append-only storage
 * that auditors and regulators can read; here it is a list that tests can assert on.
 */
public class AuditLog {

    public enum Outcome {
        ALLOWED, BLOCKED, PENDING_APPROVAL, APPROVED, REJECTED, ESCALATED
    }

    /**
     * @param who  the actor: "agent(conv-1)", "adjuster:Amira Khan", "system"
     * @param what the action, e.g. a tool name with its arguments
     * @param why  the rule or reason behind the outcome: an auditor must understand it without the chat
     */
    public record Entry(int seq, String who, String what, Outcome outcome, String why) {
        @Override
        public String toString() {
            return String.format("#%02d %-16s who=%-22s what=%s%n      why=%s", seq, outcome, who, what, why);
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public void record(String who, String what, Outcome outcome, String why) {
        Entry entry = new Entry(entries.size() + 1, who, what, outcome, why);
        entries.add(entry);
        System.out.println("  [audit] " + entry);
    }

    public List<Entry> entries() {
        return List.copyOf(entries);
    }

    public List<Entry> entries(Outcome outcome) {
        return entries.stream().filter(e -> e.outcome() == outcome).toList();
    }

    public void print() {
        System.out.println("AUDIT LOG (" + entries.size() + " entries)");
        entries.forEach(e -> System.out.println("  " + e));
    }
}
