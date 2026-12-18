package com.example.nfr.evaluation;

import static com.example.nfr.core.Types.*;
import static org.junit.jupiter.api.Assertions.*;

import com.example.nfr.core.*;
import com.example.nfr.payment.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;

class PaymentHttpTest {
  static AppHarness app;
  static String analyst, reviewer, other;

  @BeforeAll
  static void start() {
    app = new AppHarness(PaymentApplication.class);
    analyst = AppHarness.token("acme", "analyst", "investigate review");
    reviewer = AppHarness.token("acme", "reviewer", "approve review operate");
    other = AppHarness.token("other", "analyst", "investigate review");
  }

  @AfterAll
  static void stop() {
    if (app != null) app.close();
  }

  @Test
  void realHttpWorkflowApprovalAndIdempotentBusinessAction() throws Exception {
    var request = Map.of("question", "Investigate duplicate payment P123");
    var first =
        app.request(
            "POST", "/api/payments/P123/investigations", analyst, request, "payment-http-1");
    assertEquals(202, first.statusCode(), first.body());
    String id = Json.read(first.body(), Map.class).get("runId").toString();
    var duplicate =
        app.request(
            "POST", "/api/payments/P123/investigations", analyst, request, "payment-http-1");
    assertEquals(id, Json.read(duplicate.body(), Map.class).get("runId"));
    var waiting = app.waitFor(id, analyst, "WAITING_FOR_APPROVAL", "FAILED", "BUDGET_EXHAUSTED");
    assertEquals("WAITING_FOR_APPROVAL", waiting.get("status"), waiting.toString());
    assertEquals(403, app.request("GET", "/api/runs/" + id, other, null, null).statusCode());
    Proposal proposal = Json.read(waiting.get("proposal").toString(), Proposal.class);
    assertEquals(
        409,
        app.request(
                "POST",
                "/api/runs/" + id + "/approval",
                reviewer,
                Map.of("proposalHash", "stale", "decision", "ACCEPT", "reason", "Checked"),
                null)
            .statusCode());
    var approve =
        app.request(
            "POST",
            "/api/runs/" + id + "/approval",
            reviewer,
            Map.of(
                "proposalHash",
                proposal.hash(),
                "decision",
                "ACCEPT",
                "reason",
                "Checked evidence and duplicate payment"),
            null);
    assertEquals(202, approve.statusCode(), approve.body());
    var done = app.waitFor(id, analyst, "COMPLETED", "FAILED");
    assertEquals("COMPLETED", done.get("status"), done.toString());
    assertEquals("REFUNDED", app.context.getBean(PaymentLedger.class).get("acme", "P123").status());
    RunInput input = Json.read(done.get("request_payload").toString(), RunInput.class);
    Approval approval = Json.read(done.get("approval").toString(), Approval.class);
    assertEquals(
        "REFUND_RECORDED",
        app.context.getBean(PaymentLedger.class).execute(input, proposal, approval));
    assertEquals(
        1,
        app.context
            .getBean(JdbcTemplate.class)
            .queryForObject(
                "select count(*) from business_actions where resource_id='P123'", Integer.class));
    assertTrue(app.context.getBean(AuditStore.class).verify("acme", id));
    String trace =
        app.context
            .getBean(JdbcTemplate.class)
            .queryForObject(
                "select trace_context from outbox where run_id=? and kind='START'",
                String.class,
                id);
    Map<String, String> headers = Json.read(trace, Map.class);
    assertTrue(headers.containsKey("traceparent"), trace);
    String traceId = headers.get("traceparent").split("-")[1];
    assertTrue(
        app.context.getBean(AuditStore.class).events("acme", id).stream()
            .filter(e -> e.get("kind").equals("MODEL_RESPONSE"))
            .allMatch(e -> e.get("payload").toString().contains(traceId)),
        "HTTP-to-outbox-to-Temporal-to-model trace must remain correlated");
    var feedback =
        app.request(
            "POST",
            "/api/runs/" + id + "/feedback",
            reviewer,
            Map.of(
                "classification",
                "ACCEPT",
                "reason",
                "Reconciled downstream",
                "downstreamSuccess",
                true),
            null);
    assertEquals(202, feedback.statusCode());
  }

  @Test
  void authenticatedReadOnlyCaseAndConversationCommit() throws Exception {
    String question = "Why is P124 pending?";
    var response =
        app.request(
            "POST",
            "/api/payments/P124/investigations",
            analyst,
            Map.of("question", question),
            "payment-http-2");
    assertEquals(202, response.statusCode(), response.body());
    String id = Json.read(response.body(), Map.class).get("runId").toString();
    var done = app.waitFor(id, analyst, "COMPLETED", "FAILED");
    assertEquals("COMPLETED", done.get("status"), done.toString());
    var append =
        app.request(
            "POST",
            "/api/sessions/session-1/turns",
            analyst,
            Map.of("runId", id, "expectedVersion", 0, "question", question),
            null);
    assertEquals(200, append.statusCode(), append.body());
    assertEquals(2, app.context.getBean(ConversationStore.class).load("acme", "session-1").size());
    assertEquals(
        409,
        app.request(
                "POST",
                "/api/sessions/session-2/turns",
                analyst,
                Map.of("runId", id, "expectedVersion", 0, "question", "Invented question"),
                null)
            .statusCode());
  }

  @Test
  void missingTokenScopeAndManagementAccessAreRejected() throws Exception {
    assertEquals(401, app.request("GET", "/api/payments/P123", null, null, null).statusCode());
    assertEquals(403, app.request("GET", "/api/payments/P123", reviewer, null, null).statusCode());
    assertEquals(403, app.request("GET", "/actuator/prometheus", analyst, null, null).statusCode());
    assertEquals(
        200, app.request("GET", "/actuator/prometheus", reviewer, null, null).statusCode());
  }

  @Test
  void trustedRoutesAndBoundedAnswerEnforceBusinessRole() throws Exception {
    var lookup =
        app.request(
            "POST",
            "/api/payment-requests",
            analyst,
            Map.of("type", "STATUS", "paymentId", "P124"),
            "route-status-1");
    assertEquals(200, lookup.statusCode(), lookup.body());
    assertTrue(lookup.body().contains("AUTHORITATIVE_LOOKUP"));
    var response =
        app.request(
            "POST",
            "/api/payment-requests",
            analyst,
            Map.of("type", "POLICY", "question", "duplicate payment refund"),
            "route-policy-1");
    assertEquals(202, response.statusCode(), response.body());
    String id = Json.read(response.body(), Map.class).get("runId").toString();
    assertEquals("COMPLETED", app.waitFor(id, analyst, "COMPLETED", "FAILED").get("status"));
    String service = AppHarness.token("acme", "policy-service", "policy.read");
    assertEquals(403, app.request("GET", "/api/runs/" + id, service, null, null).statusCode());
    assertEquals(
        403, app.request("GET", "/api/runs/" + id + "/budget", service, null, null).statusCode());
    assertEquals(
        200, app.request("GET", "/api/runs/" + id + "/budget", analyst, null, null).statusCode());
    var events = app.context.getBean(AuditStore.class).events("acme", id);
    assertEquals(1, events.stream().filter(e -> e.get("kind").equals("MODEL_RESPONSE")).count());
    assertFalse(events.stream().anyMatch(e -> e.get("kind").equals("TOOL_RESULT")));
  }

  @Test
  void staleResourceCannotExecuteAnApprovedProposal() throws Exception {
    var db = app.context.getBean(JdbcTemplate.class);
    db.update(
        "insert into payments(tenant,id,version,status,amount_cents,currency)"
            + " values('acme','PSTALE',1,'DUPLICATE',100,'USD')");
    var response =
        app.request(
            "POST",
            "/api/payments/PSTALE/investigations",
            analyst,
            Map.of("question", "Investigate duplicate payment"),
            "stale-resource-1");
    assertEquals(202, response.statusCode(), response.body());
    String id = Json.read(response.body(), Map.class).get("runId").toString();
    var waiting = app.waitFor(id, analyst, "WAITING_FOR_APPROVAL", "FAILED");
    Proposal proposal = Json.read(waiting.get("proposal").toString(), Proposal.class);
    db.update("update payments set version=2 where tenant='acme' and id='PSTALE'");
    assertEquals(
        202,
        app.request(
                "POST",
                "/api/runs/" + id + "/approval",
                reviewer,
                Map.of(
                    "proposalHash",
                    proposal.hash(),
                    "decision",
                    "ACCEPT",
                    "reason",
                    "Review completed"),
                null)
            .statusCode());
    assertEquals("FAILED", app.waitFor(id, analyst, "FAILED", "COMPLETED").get("status"));
    assertEquals(
        "DUPLICATE", app.context.getBean(PaymentLedger.class).get("acme", "PSTALE").status());
    assertEquals(
        0,
        db.queryForObject(
            "select count(*) from business_actions where resource_id='PSTALE'", Integer.class));
  }

  @Test
  void cancellationWhileWaitingDoesNotRefund() throws Exception {
    var db = app.context.getBean(JdbcTemplate.class);
    db.update(
        "insert into payments(tenant,id,version,status,amount_cents,currency)"
            + " values('acme','PCANCEL',1,'DUPLICATE',100,'USD')");
    var response =
        app.request(
            "POST",
            "/api/payments/PCANCEL/investigations",
            analyst,
            Map.of("question", "Investigate duplicate payment"),
            "cancel-payment-1");
    assertEquals(202, response.statusCode(), response.body());
    String id = Json.read(response.body(), Map.class).get("runId").toString();
    assertEquals(
        "WAITING_FOR_APPROVAL",
        app.waitFor(id, analyst, "WAITING_FOR_APPROVAL", "FAILED").get("status"));
    assertEquals(
        202, app.request("POST", "/api/runs/" + id + "/cancel", analyst, null, null).statusCode());
    assertEquals(
        "CANCELLED", app.waitFor(id, analyst, "CANCELLED", "COMPLETED", "FAILED").get("status"));
    assertEquals(
        0,
        db.queryForObject(
            "select count(*) from business_actions where resource_id='PCANCEL'", Integer.class));
  }
}
