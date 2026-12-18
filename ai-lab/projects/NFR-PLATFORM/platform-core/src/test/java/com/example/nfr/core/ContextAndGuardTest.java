package com.example.nfr.core;

import static com.example.nfr.core.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import org.junit.jupiter.api.Test;

class ContextAndGuardTest {
  @Test
  void compactionRetainsWholeToolExchange() {
    var call = new Turn("assistant", "", List.of(new ToolCall("c1", "lookup", "{}")), List.of());
    var response =
        Turn.tools(List.of(new ToolResult("c1", "lookup", "value", List.of("source"), null)));
    var history = List.of(Turn.user("x".repeat(2000)), call, response, Turn.user("follow-up"));
    var compact = ContextWindow.compact(history, 600);
    assertEquals(List.of(call, response, history.get(3)), compact);
  }

  @Test
  void orphanAndMismatchedToolMessagesAreRejected() {
    var call = new Turn("assistant", "", List.of(new ToolCall("c1", "lookup", "{}")), List.of());
    assertThrows(Invalid.class, () -> ContextWindow.compact(List.of(call), 1000));
    assertThrows(
        Invalid.class,
        () ->
            ContextWindow.compact(
                List.of(Turn.tools(List.of(new ToolResult("c1", "lookup", "", List.of(), null)))),
                1000));
  }

  @Test
  void fabricatedCitationsAndActionsAreRejected() {
    assertThrows(
        Invalid.class,
        () ->
            AgentWorkflowImpl.validate(
                new Answer("Done", List.of("fake"), "REFUND"), Set.of("real")));
    assertThrows(
        Invalid.class,
        () ->
            AgentWorkflowImpl.validate(
                new Answer("Done", List.of("real"), "DELETE_ACCOUNT"), Set.of("real")));
  }

  @Test
  void writerAndJudgeHaveNoTools() {
    var tools = new ToolCatalog(List.of());
    assertTrue(tools.allowed("report").isEmpty());
    assertTrue(tools.allowed("judge").isEmpty());
    var run =
        new RunInput(
            "run",
            new Identity("acme", "a", Set.of("review")),
            "report",
            "s",
            "q",
            "v1",
            "v1",
            List.of(),
            List.of(),
            Limits.defaults());
    assertThrows(Denied.class, () -> tools.invoke(run, new ToolCall("c", "refund", "{}")));
  }
}
