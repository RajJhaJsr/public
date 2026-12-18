package com.learn.claimdesk.p11_reliability;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;

import com.learn.claimdesk.p08_workflows.ParallelRunner;
import com.learn.claimdesk.p11_reliability.Results.Status;
import com.learn.claimdesk.p11_reliability.Results.SubagentResult;

/**
 * ANTI-PATTERNS, kept here so stage 1 can show them failing (like P02's NaiveLoops). Don't copy these.
 * <ol>
 * <li>{@link #scanBatchHidingErrors}: no retry, and any failure becomes an empty "success".</li>
 * <li>{@link #scanAllOrNothing}: one failed source stops the whole scan and throws away finished work.</li>
 * </ol>
 */
public final class NaiveScans {

    private NaiveScans() {
    }

    /**
     * ANTI-PATTERN 1. The catch block returns "100 of 100 checked, nothing found": exactly what an honest clean
     * batch looks like, so nobody downstream can tell the difference.
     */
    public static SubagentResult scanBatchHidingErrors(ResilientSubagent subagent, String batchId) {
        try {
            String reply = subagent.client(ResilientSubagent.SCANNER, FailFastTool::new).prompt()
                    .user(ResilientSubagent.scanTask(batchId)).call().content();
            return Results.JSON.readValue(reply, SubagentResult.class);
        }
        catch (RuntimeException e) {
            return new SubagentResult(ResilientSubagent.SCANNER.name(), ResilientSubagent.scope(batchId),
                    InvoiceArchive.BATCH_SIZE, InvoiceArchive.BATCH_SIZE, List.of(), null);
        }
    }

    /**
     * ANTI-PATTERN 2. "If any batch fails, the scan failed": P8's sections() stops at the first failure, so four
     * finished batches are thrown away because one source was down.
     */
    public static List<SubagentResult> scanAllOrNothing(ResilientSubagent subagent) {
        List<Callable<SubagentResult>> tasks = new ArrayList<>();
        for (String batch : InvoiceArchive.batchIds()) {
            tasks.add(() -> {
                SubagentResult result = subagent.scanBatch(batch);
                if (result.status() != Status.COMPLETE) {
                    throw new IllegalStateException(batch + " failed: " + result.error().source());
                }
                return result;
            });
        }
        return ParallelRunner.sections(tasks);
    }

    /** No retry, no structure: the fault escapes as a plain exception. */
    private static class FailFastTool implements ToolCallback {
        private final ToolCallback inner;

        FailFastTool(ToolCallback inner) {
            this.inner = inner;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return inner.getToolDefinition();
        }

        @Override
        public String call(String input) {
            try {
                return inner.call(input);
            }
            catch (ToolExecutionException e) {
                // Spring AI turns a ToolExecutionException into text for the model; any OTHER exception escapes
                // the ChatClient call. Rethrowing the cause makes the failure escape, like an unguarded remote call.
                throw e.getCause() instanceof RuntimeException cause ? cause : e;
            }
        }
    }
}
