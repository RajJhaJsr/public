package com.example.paymentai.service;

import com.example.paymentai.domain.*;
import com.example.paymentai.domain.Ports.*;
import com.example.paymentai.persistence.ExecutionStore;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.time.Duration;

@Service
public class ExecutionWorker {
    private final ExecutionStore store;
    private final CorrectiveWorkflow workflow;
    private final MeterRegistry metrics;
    public ExecutionWorker(ExecutionStore store, EvidenceProvider source, Generator generator, Judge judge,
            Optimizer optimizer, PaymentAnswerValidator validator, QualityGate qualityGate, MeterRegistry metrics,
            @Value("${app.workflow.max-revisions:2}") int revisions,
            @Value("${app.workflow.max-extra-fetches:1}") int fetches,
            @Value("${app.workflow.deadline-ms:45000}") long deadlineMs) {
        this.store=store; this.metrics=metrics;
        this.workflow=new CorrectiveWorkflow(source,generator,judge,optimizer,validator,qualityGate,
            store::append,revisions,fetches,Duration.ofMillis(deadlineMs));
    }
    @EventListener(ApplicationReadyEvent.class)
    public void onStart() { store.recoverInterrupted(); }
    @Scheduled(fixedDelayString="${app.workflow.poll-delay-ms:3000}")
    public void consumeJobs() { for (String id : store.queued(8)) process(id); }
    public void process(String id) {
        if (!store.claim(id)) return;
        var run = store.get(id).orElseThrow();
        var timer = io.micrometer.core.instrument.Timer.start(metrics);
        try {
            var result = workflow.execute(id,run.paymentId(),run.principalId(),run.question());
            store.complete(id,result);
            if (result.state().equals("HUMAN_REVIEW")) store.openReview(id,result.reason());
            metrics.counter("payment_ai_execution_total","outcome",result.state()).increment();
        } catch (SecurityException denied) {
            store.fail(id,"DENIED","Payment not found or not authorized");
            metrics.counter("payment_ai_execution_total","outcome","DENIED").increment();
        } catch (RuntimeException failure) {
            store.fail(id,"FAILED","Processing failed: " + failure.getClass().getSimpleName());
            metrics.counter("payment_ai_execution_total","outcome","FAILED").increment();
        } finally {
            timer.stop(metrics.timer("payment_ai_execution_duration"));
        }
    }
}
