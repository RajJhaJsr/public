package dev.copilot;

import dev.copilot.Types.*;
import java.util.*;

/** Checkpoint envelope; referenced domain values are immutable and separately audited. */
public final class RunData {
  public Task task;
  public Scope scope;
  public Plan plan;
  public Bundle bundle;
  public Candidate candidate;
  public EvidenceGrade evidenceGrade;
  public AnswerGrade answerGrade;
  public Validation validation;
  public Assessment evidenceAssessment, codeAssessment, answerAssessment;
  public List<String> queries = new ArrayList<>(),
      queryHashes = new ArrayList<>(),
      bundleHashes = new ArrayList<>(),
      candidateHashes = new ArrayList<>();
  public Map<Resource, Integer> used = new EnumMap<>(Resource.class);
  public Map<String, Integer> technicalFailures = new TreeMap<>();
  public String reviewId, approvedBinding, lastAttempt, lastPromptHash, verificationMode, reason;
  public boolean humanPhase;
  public int clarificationCount;
}
