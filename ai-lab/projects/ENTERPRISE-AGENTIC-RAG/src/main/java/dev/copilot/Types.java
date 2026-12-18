package dev.copilot;

import java.util.*;

public final class Types {
  private Types() {}

  public enum TaskType {
    PROCEDURE_QA,
    VERSION_COMPARISON,
    OPERATIONAL_BRIEF
  }

  public enum State {
    ACCEPTED,
    PLANNING,
    VALIDATING_PLAN,
    RETRIEVING,
    VALIDATING_EVIDENCE,
    GRADING_EVIDENCE,
    REWRITING_QUERY,
    GENERATING,
    VALIDATING_ANSWER,
    GRADING_ANSWER,
    REWRITING_ANSWER,
    ROUTING,
    AWAITING_INPUT,
    AWAITING_REVIEW,
    RELEASE_PENDING,
    COMPLETED,
    PARTIAL,
    ABSTAINED,
    REJECTED,
    FAILED,
    CANCELLED,
    EXPIRED;

    public boolean terminal() {
      return Set.of(COMPLETED, PARTIAL, ABSTAINED, REJECTED, FAILED, CANCELLED, EXPIRED)
          .contains(this);
    }

    public boolean waiting() {
      return this == AWAITING_INPUT || this == AWAITING_REVIEW;
    }
  }

  public enum Role {
    PLANNER,
    QUERY_REWRITER,
    GENERATOR,
    ANSWER_OPTIMIZER,
    EVIDENCE_JUDGE,
    ANSWER_JUDGE
  }

  public enum Resource {
    PLAN_AMENDMENTS,
    RETRIEVAL_ROUNDS,
    TOOLS,
    BACKEND_READS,
    QUERY_EMBEDDINGS,
    RERANK_REQUESTS,
    RERANK_PAIRS,
    MACHINE_CANDIDATES,
    HUMAN_EDITS,
    CHAT_ATTEMPTS,
    CHAT_TOKENS
  }

  public enum Support {
    SUPPORTED,
    MISSING,
    CONFLICT,
    REQUIRES_DISCLOSURE,
    UNKNOWN
  }

  public enum EvidenceVerdict {
    SUFFICIENT,
    INSUFFICIENT,
    CONFLICT,
    UNKNOWN
  }

  public enum Verdict {
    PASS,
    REVISE,
    RETRIEVE,
    REVIEW,
    INSUFFICIENT_EVIDENCE
  }

  public enum Outcome {
    PASS,
    FAIL,
    UNKNOWN
  }

  public enum AssessmentStatus {
    COMPLETE,
    INVALID,
    UNAVAILABLE
  }

  public enum Repair {
    NONE,
    ANSWER_REWRITE,
    QUERY_REWRITE,
    HUMAN_REVIEW
  }

  public enum Severity {
    MINOR,
    MATERIAL,
    CRITICAL
  }

  public enum Origin {
    GENERATOR,
    OPTIMIZER,
    HUMAN
  }

  public enum AnswerStatus {
    ANSWERED,
    PARTIAL,
    CONFLICTING_SOURCES
  }

  public enum Limitation {
    LIVE_STATE_UNAVAILABLE,
    INCOMPLETE_EVIDENCE,
    SOURCE_CONFLICT,
    NO_EXECUTION_AUTHORITY
  }

  public record Actor(String tenant, String principal, Set<String> roles) {
    public Actor {
      text(tenant, 80, "TENANT");
      text(principal, 120, "PRINCIPAL");
      roles = roles == null ? Set.of() : Set.copyOf(roles);
    }

    public boolean has(String role) {
      return roles.contains(role);
    }
  }

  public record Scope(String tenant, String principal, long epoch, long snapshotAt) {}

  public record Task(
      TaskType type, String question, String serviceId, String documentId, List<String> versions) {
    public Task {
      versions = versions == null ? List.of() : List.copyOf(versions);
    }
  }

  public record Requirement(String id, String description, boolean disclosure) {}

  public record Action(
      String id, String tool, String query, List<String> requirementIds, List<String> dependsOn) {}

  public record Plan(
      String taskHash, List<Requirement> requirements, List<Action> actions, int revision) {}

  public record QueryRevision(List<String> queries, List<String> addressedRequirementIds) {}

  public record Locator(
      String format,
      String anchor,
      Integer page,
      Integer lineStart,
      Integer lineEnd,
      List<Double> boundingBox) {}

  public record Block(
      String id,
      String section,
      String kind,
      String text,
      Locator locator,
      List<List<String>> cells,
      List<String> headers,
      String partition) {}

  public record Parsed(
      String parser,
      String version,
      String sourceHash,
      List<Block> blocks,
      List<String> findings,
      int pageCount) {}

  public record Chunk(
      String id,
      String parentId,
      String versionId,
      String section,
      String text,
      String searchText,
      List<String> blockIds,
      List<Locator> locators,
      List<String> entities,
      int tokens,
      String textHash) {}

  public record Evidence(
      String id,
      String chunkId,
      String documentId,
      String versionId,
      String version,
      String title,
      String section,
      String text,
      String textHash,
      String sourceHash,
      List<String> blockIds,
      List<Locator> locators,
      List<String> entities) {}

  public record Bundle(
      String hash,
      String scopeHash,
      String indexContract,
      List<Evidence> evidence,
      List<String> queries,
      List<String> missingVersions) {}

  public record RequirementResult(String id, Support status, List<String> evidenceIds) {}

  public record Finding(
      String code,
      Severity severity,
      List<String> claimIds,
      List<String> requirementIds,
      List<String> evidenceIds,
      String reason,
      Repair repair) {}

  public record EvidenceGrade(
      EvidenceVerdict verdict, List<RequirementResult> requirements, List<Finding> findings) {}

  public record Claim(
      String id,
      String text,
      String section,
      List<String> evidenceIds,
      List<String> requirementIds) {}

  public record Draft(AnswerStatus status, List<Claim> claims, List<Limitation> limitations) {}

  public record Candidate(
      String id, String hash, String bundleHash, String taskHash, Origin origin, Draft draft) {}

  public record Criterion(String id, Outcome outcome, int rating) {}

  public record ClaimGrade(String claimId, Outcome outcome, List<String> evidenceIds) {}

  public record AnswerGrade(
      Verdict verdict,
      List<Criterion> criteria,
      List<ClaimGrade> claims,
      List<RequirementResult> requirements,
      List<Finding> findings) {}

  public record Validation(boolean pass, boolean hardFailure, List<String> codes) {}

  public record Assessment(
      String id,
      String kind,
      AssessmentStatus status,
      String taskHash,
      String planHash,
      String bundleHash,
      String candidateHash,
      String scopeHash,
      String policy,
      String model,
      String promptHash,
      String attempt,
      String resultHash,
      Object result) {}

  public record Citation(
      String id,
      String evidenceId,
      String documentId,
      String versionId,
      String version,
      String title,
      String section,
      String excerpt,
      String excerptHash,
      List<Locator> locators) {}

  public record Answer(
      String runId,
      AnswerStatus status,
      String text,
      List<Claim> claims,
      List<Citation> citations,
      List<Limitation> limitations,
      String candidateHash,
      String bundleHash,
      String assessmentSetHash,
      String verificationMode) {}

  public record Review(
      String id,
      String runId,
      long revision,
      String status,
      String binding,
      long expiresAt,
      String candidateHash,
      String bundleHash,
      String assessmentSetHash) {}

  public record Decision(
      String action, long expectedRevision, String binding, String reason, Draft editedDraft) {}

  public record Event(
      long sequence,
      String runId,
      String kind,
      String action,
      String taskHash,
      String planHash,
      String bundleHash,
      String candidateHash,
      String scopeHash,
      String details,
      long at) {}

  public record ModelReply(
      String content, Integer inputTokens, Integer outputTokens, String model, boolean truncated) {}

  public record Hit(Chunk chunk, double score, String lane) {}

  public record IngestRequest(
      String sourceId,
      String version,
      String title,
      String serviceId,
      String fileName,
      String contentBase64,
      List<String> readers,
      long effectiveAt,
      boolean approved) {}

  public record IngestStatus(
      String id, String state, String versionId, String reason, int chunks) {}

  public static void require(boolean ok, String code) {
    if (!ok) throw new Failure(code);
  }

  public static void text(String value, int max, String code) {
    require(value != null && !value.isBlank() && value.length() <= max, code);
  }

  public static final class Failure extends RuntimeException {
    public final String code;

    public Failure(String code) {
      super(code);
      this.code = code;
    }

    public Failure(String code, Throwable cause) {
      super(code, cause);
      this.code = code;
    }
  }
}
