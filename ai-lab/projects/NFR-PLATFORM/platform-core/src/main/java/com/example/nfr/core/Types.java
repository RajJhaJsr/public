package com.example.nfr.core;

import java.util.*;

/** Wire contracts: immutable, versioned in prompts, and safe for Temporal JSON payloads. */
public final class Types {
  private Types() {}

  public record Identity(String tenant, String subject, Set<String> scopes) {
    public Identity {
      scopes = Collections.unmodifiableSet(new TreeSet<>(scopes));
    }

    public void require(String scope) {
      if (!scopes.contains(scope)) throw new Denied("MISSING_SCOPE");
    }
  }

  public record Limits(
      int turns, int tools, int tokens, long costMicros, int seconds, int approvalSeconds) {
    public static Limits defaults() {
      return new Limits(8, 12, 24000, 200000, 300, 600);
    }
  }

  public record Evidence(String id, String version, String text) {}

  public record ToolCall(String id, String name, String arguments) {}

  public record ToolResult(
      String id, String name, String content, List<String> evidenceIds, String error) {}

  public record Turn(String role, String text, List<ToolCall> calls, List<ToolResult> results) {
    public static Turn user(String text) {
      return new Turn("user", text, List.of(), List.of());
    }

    public static Turn assistant(ModelReply reply) {
      return new Turn("assistant", reply.text(), reply.calls(), List.of());
    }

    public static Turn tools(List<ToolResult> results) {
      return new Turn("tool", "", List.of(), results);
    }
  }

  public record ModelReply(
      String text,
      List<ToolCall> calls,
      int inputTokens,
      int outputTokens,
      String model,
      String stopReason,
      long latencyMs) {}

  public record Answer(String summary, List<String> evidenceIds, String recommendation) {}

  public record RunInput(
      String runId,
      Identity identity,
      String domain,
      String resourceId,
      String question,
      String promptVersion,
      String policyVersion,
      List<Evidence> evidence,
      List<Turn> history,
      Limits limits) {}

  public record Proposal(
      String action,
      String resourceId,
      int version,
      long amountCents,
      String currency,
      String hash) {}

  public record Approval(String decision, String proposalHash, String reviewer, String reason) {}

  public record Outcome(
      String status, Answer answer, Proposal proposal, int turns, String reason) {}

  public record Unit(String id, String version, String specialist, String text) {}

  public record ReviewInput(
      String runId,
      Identity identity,
      String supplierId,
      List<Unit> units,
      int parallelism,
      Limits limits) {}

  public record UnitResult(String id, String version, String status, Answer answer) {}

  public record ReviewOutcome(
      String status, List<UnitResult> units, Answer report, List<String> missing) {}

  public record Payment(
      String tenant, String id, int version, String status, long amountCents, String currency) {}

  public record Grade(boolean passed, double score, List<String> defects) {}

  public record StartCommand(String workflowType, String input) {}

  public record ApprovalCommand(String runId, Approval approval) {}

  public static class Denied extends RuntimeException {
    public Denied(String code) {
      super(code);
    }
  }

  public static class Invalid extends RuntimeException {
    public Invalid(String code) {
      super(code);
    }
  }

  public static class Exhausted extends RuntimeException {
    public Exhausted(String code) {
      super(code);
    }
  }

  public static class Conflict extends RuntimeException {
    public Conflict(String code) {
      super(code);
    }
  }
}
