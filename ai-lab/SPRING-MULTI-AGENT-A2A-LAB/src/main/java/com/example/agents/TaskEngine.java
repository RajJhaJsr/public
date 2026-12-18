package com.example.agents;

import org.a2aproject.sdk.spec.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.*;
import static org.a2aproject.sdk.spec.TaskState.*;
import static com.example.agents.Contracts.*;

/** A deliberately small, in-memory runtime: inspect every lifecycle transition here.
 * Not durable across restarts. All transitions and idempotency decisions use one lock.
 * A database implementation needs transactions/optimistic locking, not this JVM lock.
 */
@Service
public class TaskEngine {
    private static final class Entry {
        Task task;
        WorkOrder work;
        Future<?> future;
        int turns;
        Entry(Task task, WorkOrder work) { this.task = task; this.work = work; this.turns = 1; }
    }
    private record Receipt(String taskId, String fingerprint) {}
    private final Map<String,Entry> tasks = new LinkedHashMap<>();
    private final Map<String,Receipt> receipts = new HashMap<>();
    private final LabProperties settings;
    private final SpecialistService specialist;
    private final ExecutorService executor;
    public TaskEngine(LabProperties settings, SpecialistService specialist,
            @Qualifier("specialistPool") ExecutorService executor) {
        this.settings = settings; this.specialist = specialist; this.executor = executor;
    }

    public synchronized Task send(MessageSendParams params) {
        return send(params, null);
    }
    public synchronized Task send(MessageSendParams params, String traceparent) {
        Message message = params.message();
        if (message == null || message.role() != Message.Role.ROLE_USER || message.messageId().isBlank()
                || message.messageId().length() > 120 || message.parts().size() != 1
                || !(message.parts().get(0) instanceof DataPart data)) throw new InvalidParamsError("One user DataPart is required");
        var configuration = params.configuration();
        if (configuration != null && configuration.taskPushNotificationConfig() != null)
            throw new PushNotificationNotSupportedError();
        if (configuration != null && configuration.acceptedOutputModes() != null
                && !configuration.acceptedOutputModes().isEmpty()
                && !configuration.acceptedOutputModes().contains("application/json"))
            throw new ContentTypeNotSupportedError();

        String fingerprint = A2aJson.toJson(message);
        Receipt prior = receipts.get(message.messageId());
        if (prior != null) {
            if (!prior.fingerprint().equals(fingerprint)) throw new InvalidParamsError("Message ID reused with different content");
            return tasks.get(prior.taskId()).task; // Application-level idempotency; JSON-RPC id is not this key.
        }
        WorkOrder work;
        try { work = Json.convert(data.data(), WorkOrder.class); validate(work); }
        catch (RuntimeException e) { throw new InvalidParamsError("Invalid or excessive specialist context"); }
        Entry entry;
        // ProtoJSON clients may represent an absent optional string as "".
        if (message.taskId() == null || message.taskId().isBlank()) {
            if (message.contextId() != null && !message.contextId().isBlank()) throw new InvalidParamsError("First message must omit contextId in this lab");
            if (tasks.size() >= settings.maxStoredTasks()) throw new A2AError(-32050, "Lab task capacity reached", null);
            var metadata = new HashMap<String,Object>(); metadata.put("runId", work.runId());
            if (traceparent != null && traceparent.matches("00-[0-9a-f]{32}-[0-9a-f]{16}-0[01]"))
                metadata.put("traceparent", traceparent); // Diagnostic correlation only; never authorization.
            Task task = Task.builder().id(UUID.randomUUID().toString()).contextId(UUID.randomUUID().toString())
                    .status(new TaskStatus(TASK_STATE_SUBMITTED)).history(message)
                    .metadata(metadata).build();
            entry = new Entry(task, work);
            tasks.put(task.id(), entry);
        } else {
            entry = require(message.taskId());
            if (entry.task.status().state() != TASK_STATE_INPUT_REQUIRED || entry.turns >= 2)
                throw new InvalidParamsError("Only one follow-up on an input-required task is supported");
            if (!entry.task.contextId().equals(message.contextId()) || !entry.work.runId().equals(work.runId())
                    || !Objects.equals(entry.work.facts().get("orderId"), work.facts().get("orderId")))
                throw new InvalidParamsError("Follow-up context or order mismatch");
            entry.work = work;
            entry.turns++;
            var history = new ArrayList<>(entry.task.history()); history.add(message);
            entry.task = Task.builder(entry.task).history(history).status(new TaskStatus(TASK_STATE_SUBMITTED)).build();
        }
        receipts.put(message.messageId(), new Receipt(entry.task.id(), fingerprint));
        Entry scheduled = entry;
        try { entry.future = executor.submit(() -> execute(scheduled)); }
        catch (RejectedExecutionException e) {
            finish(entry, TASK_STATE_FAILED, "Worker capacity exhausted", null);
        }
        return entry.task;
    }

    private void validate(WorkOrder work) {
        if (!"1".equals(work.schemaVersion()) || work.skill() == null
                || !work.skill().name().equalsIgnoreCase(settings.role())) throw new IllegalArgumentException();
        UUID.fromString(work.runId());
        long remaining = work.deadlineEpochMs() - System.currentTimeMillis();
        if (remaining < 1 || remaining > 120_000) throw new IllegalArgumentException();
        if (work.skill() == Skill.DELIVERY) {
            var input = Json.convert(work.facts(), DeliveryContext.class);
            validateOrder(input.orderId(), input.snapshotVersion());
            if (input.trackingId() != null && !input.trackingId().matches("TRK-[0-9]{1,6}")) throw new IllegalArgumentException();
            java.time.LocalDate.parse(input.promisedDate()); java.time.LocalDate.parse(input.asOfDate());
        } else {
            var input = Json.convert(work.facts(), RefundContext.class);
            validateOrder(input.orderId(), input.snapshotVersion());
            if (input.paidMinor() < 0 || input.paidMinor() > 100_000_000 || input.daysLate() < 0 || input.daysLate() > 365
                    || !Set.of("IN_TRANSIT", "DELIVERED").contains(input.deliveryState())
                    || input.currency() == null || input.policyVersion() == null) throw new IllegalArgumentException();
        }
    }
    private static void validateOrder(String id, int version) {
        if (id == null || !id.matches("ORD-[0-9]{4}") || version < 1) throw new IllegalArgumentException();
    }
    private void execute(Entry entry) {
        synchronized (this) {
            if (entry.task.status().state().isFinal()) return;
            entry.task = Task.builder(entry.task).status(new TaskStatus(TASK_STATE_WORKING)).build();
        }
        try {
            Finding finding = specialist.investigate(entry.work, () -> canceled(entry));
            finish(entry, TASK_STATE_COMPLETED, "Investigation finished", finding);
        } catch (SpecialistService.InputRequired e) {
            finish(entry, TASK_STATE_INPUT_REQUIRED, e.getMessage(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); finish(entry, TASK_STATE_CANCELED, "Canceled", null);
        } catch (Exception e) {
            // Do not serialize arbitrary exception messages, prompts or source records to other agents.
            finish(entry, TASK_STATE_FAILED, "Specialist could not complete its check", null);
        }
    }
    private synchronized boolean canceled(Entry entry) { return entry.task.status().state().isFinal(); }
    private synchronized void finish(Entry entry, TaskState state, String detail, Finding finding) {
        if (entry.task.status().state().isFinal()) return; // Late result cannot resurrect a canceled task.
        var statusMessage = Message.builder().role(Message.Role.ROLE_AGENT).parts(new TextPart(detail)).build();
        var builder = Task.builder(entry.task).status(new TaskStatus(state, statusMessage, null));
        if (finding != null) builder.artifacts(List.of(Artifact.builder().artifactId(UUID.randomUUID().toString())
                .name("specialist-finding").parts(new DataPart(Json.map(finding))).build()));
        entry.task = builder.build();
    }
    public synchronized Task get(String id, Integer historyLength) {
        if (historyLength != null && historyLength < 0) throw new InvalidParamsError();
        Entry entry = require(id);
        Task task = entry.task;
        if (historyLength == null) return task;
        var history = task.history();
        return Task.builder(task).history(history.subList(Math.max(0, history.size() - historyLength), history.size())).build();
    }
    public synchronized Task cancel(String id) {
        Entry entry = require(id);
        if (entry.task.status().state().isFinal()) throw new TaskNotCancelableError();
        finish(entry, TASK_STATE_CANCELED, "Cancellation accepted", null);
        if (entry.future != null) entry.future.cancel(true);
        return entry.task;
    }
    private Entry require(String id) {
        Entry entry = tasks.get(id);
        if (entry == null) throw new TaskNotFoundError();
        return entry;
    }
}
