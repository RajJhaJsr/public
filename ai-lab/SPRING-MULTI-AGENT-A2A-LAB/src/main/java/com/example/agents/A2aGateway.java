package com.example.agents;

import org.a2aproject.sdk.jsonrpc.common.wrappers.*;
import org.a2aproject.sdk.spec.*;
import org.springframework.stereotype.Service;
import java.net.*;
import java.net.http.*;
import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.function.*;
import static com.example.agents.Contracts.*;

/** A2A client adapter with explicit discovery, network budget, polling and cancellation. */
@Service
public class A2aGateway implements Delegator {
    private final LabProperties settings;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    public A2aGateway(LabProperties settings) { this.settings = settings; }
    public AgentResult investigate(WorkOrder work, BooleanSupplier canceled, BiConsumer<String,String> trace) {
        String base = work.skill() == Skill.DELIVERY ? settings.deliveryUrl() : settings.refundUrl();
        String endpoint = base + "/a2a";
        Task task = null;
        // Same trace ID across agents; separate delegation span IDs. No customer text in headers.
        String traceparent = "00-" + work.runId().replace("-", "") + "-"
                + UUID.randomUUID().toString().replace("-", "").substring(0,16) + "-01";
        try {
            checkpoint(work, canceled);
            trace.accept("DISCOVER", "Fetch the configured agent card");
            AgentCard card = A2aJson.fromJson(http(base + "/.well-known/agent-card.json", null,
                    remaining(work), traceparent), AgentCard.class);
            boolean match = card.supportedInterfaces().stream().anyMatch(i -> "JSONRPC".equals(i.protocolBinding())
                    && "1.0".equals(i.protocolVersion()) && endpoint.equals(i.url()));
            if (!match || card.skills().stream().noneMatch(s -> s.id().equals(work.skill().name())))
                throw new IllegalArgumentException("Untrusted endpoint, version or skill in card");
            checkpoint(work, canceled);
            var message = Message.builder().role(Message.Role.ROLE_USER)
                    .messageId(work.runId() + "-" + work.skill()).parts(new DataPart(Json.map(work))).build();
            var params = MessageSendParams.builder().message(message).configuration(MessageSendConfiguration.builder()
                    .returnImmediately(true).historyLength(0).acceptedOutputModes(List.of("application/json")).build()).build();
            trace.accept("SEND", "Dispatch the projected WorkOrder");
            var send = A2aJson.fromJson(http(endpoint, A2aJson.toJson(new SendMessageRequest(UUID.randomUUID().toString(), params)),
                    remaining(work), traceparent), SendMessageResponse.class);
            if (send.getError() != null) throw send.getError();
            if (!(send.getResult() instanceof Task returned)) throw new IllegalArgumentException("Expected an A2A task");
            task = returned;
            String taskId = task.id(); String contextId = task.contextId();
            trace.accept("TASK_ACCEPTED", taskId);
            while (true) {
                checkpoint(work, canceled);
                if (!taskId.equals(task.id()) || !contextId.equals(task.contextId())
                        || task.metadata() == null || !work.runId().equals(task.metadata().get("runId")))
                    throw new IllegalArgumentException("Cross-task response rejected");
                if (task.status().state().isFinal() || task.status().state() == TaskState.TASK_STATE_INPUT_REQUIRED) break;
                Thread.sleep(Math.min(settings.pollMs(), remaining(work)));
                checkpoint(work, canceled);
                var get = A2aJson.fromJson(http(endpoint, A2aJson.toJson(new GetTaskRequest(UUID.randomUUID().toString(),
                        new TaskQueryParams(taskId, 0))), remaining(work), traceparent), GetTaskResponse.class);
                if (get.getError() != null) throw get.getError();
                task = get.getResult();
            }
            if (task.status().state() == TaskState.TASK_STATE_COMPLETED) {
                if (task.artifacts().size() != 1 || task.artifacts().get(0).parts().size() != 1
                        || !(task.artifacts().get(0).parts().get(0) instanceof DataPart data))
                    throw new IllegalArgumentException("Expected one structured finding");
                Finding finding = Json.convert(data.data(), Finding.class);
                FindingVerifier.verify(work, finding);
                trace.accept("VALIDATED", "Identity, schema and evidence references checked");
                return new AgentResult(work.skill(), Outcome.SUCCESS, task.id(), task.contextId(), finding, "Validated finding");
            }
            Outcome outcome = switch (task.status().state()) {
                case TASK_STATE_INPUT_REQUIRED -> Outcome.INPUT_REQUIRED;
                case TASK_STATE_CANCELED -> Outcome.CANCELED;
                default -> Outcome.FAILED;
            };
            return new AgentResult(work.skill(), outcome, task.id(), task.contextId(), null,
                    outcome == Outcome.INPUT_REQUIRED ? "Specialist needs more input; inspect its task status" : "Remote task did not complete");
        } catch (InterruptedException e) {
            // Clearing the interrupt briefly lets best-effort remote cancellation run.
            boolean interrupted = Thread.interrupted();
            cancel(endpoint, task, traceparent, trace);
            if (interrupted) Thread.currentThread().interrupt();
            return result(work, task, Outcome.CANCELED, "Delegation canceled");
        } catch (java.util.concurrent.TimeoutException e) {
            cancel(endpoint, task, traceparent, trace);
            return result(work, task, Outcome.TIMEOUT, "Deadline expired; cancellation is best effort");
        } catch (HttpTimeoutException e) {
            cancel(endpoint, task, traceparent, trace);
            return result(work, task, Outcome.TIMEOUT, "HTTP call budget expired; remote completion is uncertain");
        } catch (IOException e) {
            cancel(endpoint, task, traceparent, trace);
            return result(work, task, Outcome.UNAVAILABLE, "Network failure; task may still exist until its deadline");
        } catch (A2AError e) {
            cancel(endpoint, task, traceparent, trace);
            return result(work, task, Outcome.FAILED, "Remote protocol error " + e.getCode());
        } catch (RuntimeException e) {
            cancel(endpoint, task, traceparent, trace);
            return result(work, task, Outcome.INVALID_RESULT, "Protocol or finding validation failed");
        }
    }
    private AgentResult result(WorkOrder work, Task task, Outcome outcome, String detail) {
        return new AgentResult(work.skill(), outcome, task == null ? null : task.id(), task == null ? null : task.contextId(), null, detail);
    }
    private void checkpoint(WorkOrder work, BooleanSupplier canceled) throws InterruptedException, java.util.concurrent.TimeoutException {
        if (canceled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (work.deadlineEpochMs() <= System.currentTimeMillis()) throw new java.util.concurrent.TimeoutException();
    }
    private long remaining(WorkOrder work) throws java.util.concurrent.TimeoutException {
        long time = work.deadlineEpochMs() - System.currentTimeMillis();
        if (time <= 0) throw new java.util.concurrent.TimeoutException();
        return Math.min(settings.httpTimeoutMs(), time);
    }
    private String http(String url, String body, long budget, String traceparent) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(Math.max(1,budget)))
                .header("A2A-Version", "1.0").header("traceparent", traceparent);
        if (body == null) request.GET();
        else request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) throw new IOException("Remote HTTP status");
        if (response.body().length() > 64000) throw new IOException("Remote body too large");
        return response.body();
    }
    private void cancel(String endpoint, Task task, String traceparent, BiConsumer<String,String> trace) {
        if (task == null || task.status().state().isFinal()) return;
        try {
            var response = A2aJson.fromJson(http(endpoint, A2aJson.toJson(new CancelTaskRequest(UUID.randomUUID().toString(),
                    new CancelTaskParams(task.id()))), 250, traceparent), CancelTaskResponse.class);
            trace.accept(response.getError() == null ? "CANCEL_ACKNOWLEDGED" : "CANCEL_UNCONFIRMED", task.id());
        } catch (Exception e) { trace.accept("CANCEL_UNCONFIRMED", task.id()); }
    }
}
