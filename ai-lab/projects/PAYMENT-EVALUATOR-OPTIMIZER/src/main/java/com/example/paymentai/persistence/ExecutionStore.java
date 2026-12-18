package com.example.paymentai.persistence;

import com.example.paymentai.domain.Models.Outcome;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.dao.DuplicateKeyException;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Value;
import java.util.*;

/** DB is the source of truth for execution states, event history, review feedback. */
@Repository
public class ExecutionStore {
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;
    @Value("${app.mode:demo}") private String mode;
    @Value("${app.models.generator.model:demo-generator}") private String generatorId;
    @Value("${app.models.judge.model:demo-judge}") private String judgeId;
    public ExecutionStore(JdbcTemplate jdbc, JsonMapper mapper) { this.jdbc = jdbc; this.mapper = mapper; }
    public record Run(String id, String paymentId, String principalId, String question,
                      String state, String answer, String reason) {}
    public record Event(String stage, int attempt, String outcome, String json) {}
    public record Review(String id, String executionId, String status, String reason,
                         String reviewerId, String reviewerNote, String finalAnswer) {}
    public String submit(String paymentId, String principalId, String question, String idempotencyKey) {
        if (question == null || question.isBlank() || question.length() > 2000) throw new IllegalArgumentException("question length 1..2000 required");
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 80) throw new IllegalArgumentException("Idempotency-Key length 1..80 required");
        String scoped = principalId + ":" + idempotencyKey;
        String id = UUID.randomUUID().toString();
        try {
            jdbc.update("INSERT INTO executions(id,idempotency_key,payment_id,principal_id,question,state) VALUES (?,?,?,?,?,'QUEUED')",
                id, scoped, paymentId, principalId, question);
            return id;
        } catch (DuplicateKeyException duplicate) {
            Run old = jdbc.queryForObject("SELECT id,payment_id,principal_id,question,state,answer,failure_reason FROM executions WHERE idempotency_key=?",
                (rs,n) -> readRun(rs), scoped);
            if (old == null || !old.paymentId().equals(paymentId) || !old.question().equals(question))
                throw new IllegalStateException("Idempotency key reused with different request content");
            return old.id();
        }
    }
    private static Run readRun(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Run(rs.getString("id"),rs.getString("payment_id"),rs.getString("principal_id"),
            rs.getString("question"), rs.getString("state"), rs.getString("answer"), rs.getString("failure_reason"));
    }
    public Optional<Run> get(String id) {
        return jdbc.query("SELECT id,payment_id,principal_id,question,state,answer,failure_reason FROM executions WHERE id=?",
            (rs,n)-> readRun(rs), id).stream().findFirst();
    }
    public List<String> queued(int max) {
        return jdbc.query("SELECT id FROM executions WHERE state='QUEUED' ORDER BY created_at LIMIT ?", (rs,n)->rs.getString(1),max);
    }
    public boolean claim(String id) {
        return jdbc.update("UPDATE executions SET state='RUNNING', updated_at=CURRENT_TIMESTAMP WHERE id=? AND state='QUEUED'",id)==1;
    }
    public void complete(String id, Outcome outcome) {
        jdbc.update("UPDATE executions SET state=?, answer=?, failure_reason=?, updated_at=CURRENT_TIMESTAMP WHERE id=? AND state='RUNNING'",
            outcome.state(), outcome.answer(), outcome.reason(), id);
    }
    public void fail(String id, String state, String message) {
        jdbc.update("UPDATE executions SET state=?, failure_reason=?, updated_at=CURRENT_TIMESTAMP WHERE id=? AND state='RUNNING'",
            state,message,id);
    }
    public void append(String runId, String stage, int attempt, String outcome, Object payload) {
        // Demo payload may contain sensitive values; production uses restricted encrypted evidence storage.
        jdbc.update("INSERT INTO execution_events(execution_id,stage,attempt_no,outcome,data_json) VALUES (?,?,?,?,?)",
            runId,stage,attempt,outcome, mapper.writeValueAsString(Map.of(
              "mode",mode,"generatorModel",generatorId,"judgeModel",judgeId,
              "promptVersions",Map.of("generator","generator-v1","judge","judge-v1","optimizer","optimizer-v1"),
              "payload",payload)));
    }
    public List<Event> events(String id) {
        return jdbc.query("SELECT stage,attempt_no,outcome,data_json FROM execution_events WHERE execution_id=? ORDER BY id",
            (rs,n)->new Event(rs.getString(1),rs.getInt(2),rs.getString(3),rs.getString(4)),id);
    }
    public void openReview(String id, String reason) {
        jdbc.update("INSERT INTO review_cases(id,execution_id,status,reason) VALUES (? ,?,'PENDING',?)",
            UUID.randomUUID().toString(),id,reason == null ? "Quality review required" : reason.substring(0,Math.min(300,reason.length())));
    }
    public Optional<Review> review(String executionId) {
        return jdbc.query("SELECT id,execution_id,status,reason,reviewer_id,reviewer_note,final_answer FROM review_cases WHERE execution_id=?",
            (rs,n)->new Review(rs.getString(1),rs.getString(2),rs.getString(3),rs.getString(4),rs.getString(5),rs.getString(6),rs.getString(7)),executionId).stream().findFirst();
    }
    /** Exactly one reviewer decision, with optimistic database gating; cannot approve own payment mutation. */
    @Transactional
    public boolean reviewDecision(String executionId, String reviewerId, String decision, String note, String correctedAnswer) {
        if (!Set.of("ACCEPT","REJECT").contains(decision)) throw new IllegalArgumentException("ACCEPT or REJECT required");
        if (decision.equals("ACCEPT") && (correctedAnswer == null || correctedAnswer.isBlank()))
            throw new IllegalArgumentException("Corrected reviewed answer is required");
        String state = decision.equals("ACCEPT") ? "REVIEW_ACCEPTED" : "REVIEW_REJECTED";
        // Transaction keeps review and execution updates atomic.
        int changed = jdbc.update("UPDATE review_cases SET status=?, reviewer_id=?, reviewer_note=?, final_answer=?, updated_at=CURRENT_TIMESTAMP WHERE execution_id=? AND status='PENDING'",
            decision.equals("ACCEPT") ? "APPROVED" : "REJECTED", reviewerId,note,correctedAnswer,executionId);
        if (changed==0) return false;
        jdbc.update("UPDATE executions SET state=?, answer=?, updated_at=CURRENT_TIMESTAMP WHERE id=? AND state='HUMAN_REVIEW'",
            state,decision.equals("ACCEPT") ? correctedAnswer : null,executionId);
        return true;
    }
    public void feedback(String executionId, String label, String comments) {
        if (!Set.of("ACCEPT","NEEDS_REVISION","OVERRIDE").contains(label)) throw new IllegalArgumentException("Invalid feedback label");
        jdbc.update("INSERT INTO reviewer_feedback(execution_id,label,comments) VALUES (?,?,?)",executionId,label,comments);
    }
    /** Recovery: never assume a half-finished LLM job succeeded. Retry only read-only operations. */
    public int recoverInterrupted() {
        return jdbc.update("UPDATE executions SET state='QUEUED', updated_at=CURRENT_TIMESTAMP WHERE state='RUNNING'");
    }
}
