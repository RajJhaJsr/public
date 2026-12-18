package dev.copilot;

import static dev.copilot.Types.*;

import java.util.List;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.evaluation.*;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.evaluation.*;

/** Offline baselines. Binary pass is deliberately not exposed as an accuracy probability. */
public final class SpringBaselines {
  public record Result(
      String evaluator, AssessmentStatus status, Boolean pass, String rawVerdict) {}

  public Result relevance(
      ChatModel judge, String question, List<Document> evidence, String answer) {
    return evaluate(judge, question, evidence, answer, false);
  }

  public Result facts(ChatModel judge, List<Document> evidence, String claim) {
    return evaluate(judge, "", evidence, claim, true);
  }

  private Result evaluate(
      ChatModel judge, String question, List<Document> evidence, String answer, boolean fact) {
    require(!evidence.isEmpty(), "EVIDENCE_REQUIRED");
    Recording model = new Recording(judge);
    String name = fact ? "FactCheckingEvaluator" : "RelevancyEvaluator";
    try {
      var builder = ChatClient.builder(model);
      EvaluationResponse response =
          fact
              ? FactCheckingEvaluator.builder(builder)
                  .build()
                  .evaluate(new EvaluationRequest(question, evidence, answer))
              : new RelevancyEvaluator(builder)
                  .evaluate(new EvaluationRequest(question, evidence, answer));
      String raw = model.raw == null ? "" : model.raw.strip();
      boolean recognized = raw.equalsIgnoreCase("yes") || raw.equalsIgnoreCase("no");
      return new Result(
          name,
          recognized ? AssessmentStatus.COMPLETE : AssessmentStatus.INVALID,
          recognized ? response.isPass() : null,
          raw);
    } catch (Exception ex) {
      return new Result(name, AssessmentStatus.UNAVAILABLE, null, null);
    }
  }

  private static final class Recording implements ChatModel {
    private final ChatModel delegate;
    String raw;

    Recording(ChatModel d) {
      delegate = d;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
      ChatResponse r = delegate.call(prompt);
      raw = r.getResult().getOutput().getText();
      return r;
    }
  }
}
