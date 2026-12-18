package com.learn.secureagents.payoutagent;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.a2aproject.sdk.server.ServerCallContext;
import org.a2aproject.sdk.server.auth.TaskAuthorizationProvider;
import org.a2aproject.sdk.server.auth.TaskOperation;

import com.learn.secureagents.shared.Caller;

/**
 * A2A tasks are resources too: whoever created a task is the only one who may read it.
 * <p>
 * Without this, anyone holding a valid payout token could call {@code tasks/get} with
 * another person's task id (an IDOR). The SDK denies every task operation until an app
 * provides a {@link TaskAuthorizationProvider}; the SDK then answers "task not found" to
 * everyone else, so ids cannot be probed.
 * <p>
 * The owner is the JWT subject, taken from Spring Security's context (see
 * {@link PayoutExecutor#currentCaller()}). Demo storage is in memory.
 */
public class TaskOwners implements TaskAuthorizationProvider {

    private final Map<String, String> ownerByTask = new ConcurrentHashMap<>();

    @Override
    public boolean checkCreate(ServerCallContext context, TaskOperation operation) {
        return currentUser() != null;
    }

    @Override
    public boolean checkRead(ServerCallContext context, String taskId, TaskOperation operation) {
        String user = currentUser();
        return user != null && user.equals(ownerByTask.get(taskId));
    }

    @Override
    public boolean checkWrite(ServerCallContext context, String taskId, TaskOperation operation) {
        return checkRead(context, taskId, operation);
    }

    @Override
    public boolean isTaskRecorded(String taskId) {
        return ownerByTask.containsKey(taskId);
    }

    @Override
    public void recordOwnership(ServerCallContext context, String taskId, TaskOperation operation) {
        String user = currentUser();
        if (user != null) {
            ownerByTask.putIfAbsent(taskId, user); // idempotent, as the SDK requires
        }
    }

    private static String currentUser() {
        Caller caller = PayoutExecutor.currentCaller();
        return caller == null ? null : caller.user();
    }
}
