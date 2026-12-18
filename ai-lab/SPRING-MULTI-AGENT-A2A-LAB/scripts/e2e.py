#!/usr/bin/env python3
"""Packaged-JAR, real-network regression. Assertions examine both the answer AND the trajectory."""
import json
import time
import uuid
from lab import Cluster, ROOT, free_port, request

checks = []
reports = {}
def check(condition, name):
    if not condition:
        raise AssertionError(name)
    checks.append(name)

def wait_run(base, run_id, timeout=10):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        status, run = request(base + "/api/investigations/" + run_id)
        if status == 200 and run["state"] != "RUNNING":
            return run
        time.sleep(.03)
    raise AssertionError("Coordinator exceeded end-to-end deadline")

def start(base, order, objective="DELIVERY_AND_REFUND", key=None):
    body = {"orderId": order, "objective": objective, "question": "Why is this late? Can a person review refund eligibility?"}
    status, result = request(base + "/api/investigations", body, {"X-Request-Id": key or str(uuid.uuid4())})
    check(status == 202, f"{order}/{objective}: accepted asynchronously")
    return result

def trajectory(run):
    events = run["trajectory"]
    def seq(event, skill=None):
        return next(e["sequence"] for e in events if e["event"] == event and e.get("skill") == skill)
    for skill in run["plan"]["delegates"]:
        check(seq("PLAN_VALIDATED") < seq("CONTEXT_PROJECTED", skill) < seq("DELEGATE", skill) < seq("RESULT", skill),
              f"{run['orderId']}/{skill}: validated plan -> scoped context -> delegation -> result")
    check(max(e["sequence"] for e in events if e["event"] == "RESULT") < seq("RECONCILE") < seq("COMPLETENESS_CHECKED") < seq("FINISHED"),
          f"{run['orderId']}: reconcile after all results, then verify completeness")
    check("SYNTHETIC_PRIVATE" not in json.dumps(run) and "example.invalid" not in json.dumps(run), f"{run['orderId']}: no private snapshot fields leaked")

with Cluster(ports=[free_port(), free_port(), free_port()]) as cluster:
    base = cluster.urls["coordinator"]
    expected = {"ORD-1001": "COMPLETED", "ORD-1002": "PARTIAL", "ORD-1003": "PARTIAL", "ORD-1004": "NEEDS_REVIEW", "ORD-1005": "NEEDS_INPUT", "ORD-1006": "FAILED"}
    for order, expected_state in expected.items():
        run = wait_run(base, start(base, order)["runId"])
        check(run["state"] == expected_state, f"{order}: {expected_state}")
        check(run["decision"]["humanReviewRequired"], f"{order}: no autonomous business action")
        trajectory(run)
        reports[order] = run
    check(reports["ORD-1001"]["decision"]["recommendation"] == "REFUND_REVIEW_RECOMMENDED", "Happy path proposes review only")
    check(reports["ORD-1002"]["decision"]["missingSkills"] == ["DELIVERY"], "Slow delivery leaves refund finding usable")
    check(reports["ORD-1003"]["decision"]["missingSkills"] == ["REFUND"], "Failed refund leaves delivery finding usable")
    check(len(reports["ORD-1004"]["decision"]["conflicts"]) == 1, "Conflicting snapshots require resolution")
    only = wait_run(base, start(base, "ORD-1001", "DELIVERY_ONLY")["runId"])
    check(only["plan"]["delegates"] == ["DELIVERY"] and len(only["results"]) == 1, "Delivery-only scope omits refund agent")
    first = start(base, "ORD-1001", key="dedupe")
    second = start(base, "ORD-1001", key="dedupe")
    check(first["runId"] == second["runId"], "Identical request id returns original run")
    status, _ = request(base + "/api/investigations", {"orderId":"ORD-1004", "objective":"DELIVERY_ONLY", "question":"different"}, {"X-Request-Id":"dedupe"})
    check(status == 409, "Idempotency-key content conflict returns 409")
    canceled = start(base, "ORD-1002")
    end = time.monotonic() + 3
    while time.monotonic() < end:
        _, current = request(base + "/api/investigations/" + canceled["runId"])
        if any(e["event"] == "TASK_ACCEPTED" and e.get("skill") == "DELIVERY" for e in current["trajectory"]):
            break
        time.sleep(.03)
    status, _ = request(base + "/api/investigations/" + canceled["runId"] + "/cancel", {})
    check(status == 200, "Cancellation accepted")
    time.sleep(.4)
    _, current = request(base + "/api/investigations/" + canceled["runId"])
    check(current["state"] == "CANCELED", "Canceled coordinator cannot become completed")
    check(any(e["event"] == "CANCEL_ACKNOWLEDGED" for e in current["trajectory"]), "Remote A2A cancellation acknowledged")
    reports["cancellation"] = current
    # Stop one real JVM: this exercises network unavailability rather than a simulated return value.
    cluster.processes[2].terminate(); cluster.processes[2].wait(timeout=8)
    unavailable = wait_run(base, start(base, "ORD-1001")["runId"])
    check(unavailable["state"] == "PARTIAL", "Stopped refund process preserves delivery result")
    check(any(r["skill"] == "REFUND" and r["outcome"] == "UNAVAILABLE" for r in unavailable["results"]), "Network outage classified separately")
    reports["refund-process-down"] = unavailable
    status, _ = request(base + "/api/investigations", {"orderId":"bad","objective":"DELIVERY_ONLY","question":"x"}, {"X-Request-Id":"invalid"})
    check(status == 400, "Bad input rejected before scheduling")

output = {"mode":"DEMO_SCRIPTED", "liveModelEvaluated":False, "assertionsPassed":len(checks), "checks":checks, "scenarios":reports}
(ROOT / "reports/e2e-demo.json").write_text(json.dumps(output, indent=2) + "\n")
print(f"PASS: {len(checks)} assertions; 3 real Spring JVMs; scripted reasoning; no live LLM.")
