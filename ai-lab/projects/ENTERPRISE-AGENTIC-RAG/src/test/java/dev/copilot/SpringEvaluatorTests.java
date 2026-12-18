package dev.copilot;

import static dev.copilot.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.document.Document;

class SpringEvaluatorTests {
  private ChatModel model(String response) {
    return prompt -> new ChatResponse(List.of(new Generation(new AssistantMessage(response))));
  }

  @Test
  void yesNoAreBinaryOutcomesNotProbabilities() {
    var e = new SpringBaselines();
    assertTrue(
        e.relevance(model(" YES "), "q", List.of(new Document("evidence")), "answer").pass());
    assertFalse(e.facts(model("no"), List.of(new Document("evidence")), "claim").pass());
  }

  @Test
  void verboseMalformedAndEmptyAreInvalidNotSemanticNo() {
    var e = new SpringBaselines();
    for (String raw : List.of("yes because it is true", "{\"verdict\":\"PASS\"}", "")) {
      var result = e.relevance(model(raw), "q", List.of(new Document("evidence")), "answer");
      assertEquals(AssessmentStatus.INVALID, result.status());
      assertNull(result.pass());
    }
  }

  @Test
  void supportingDocumentsReachFactPrompt() {
    var captured = new AtomicReference<String>();
    ChatModel m =
        p -> {
          captured.set(p.getContents());
          return new ChatResponse(List.of(new Generation(new AssistantMessage("yes"))));
        };
    assertTrue(
        new SpringBaselines().facts(m, List.of(new Document("SOURCE_CANARY_991")), "claim").pass());
    assertTrue(captured.get().contains("SOURCE_CANARY_991"));
  }

  @Test
  void unavailableIsDistinctAndEmptyEvidenceRejected() {
    var e = new SpringBaselines();
    ChatModel failed =
        p -> {
          throw new IllegalStateException("unavailable");
        };
    assertEquals(
        AssessmentStatus.UNAVAILABLE,
        e.facts(failed, List.of(new Document("e")), "claim").status());
    assertThrows(Failure.class, () -> e.facts(model("yes"), List.of(), "claim"));
  }
}
