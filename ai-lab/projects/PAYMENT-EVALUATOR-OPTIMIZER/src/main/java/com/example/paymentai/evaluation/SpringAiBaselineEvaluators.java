package com.example.paymentai.evaluation;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.evaluation.*;
import org.springframework.ai.document.Document;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import java.util.*;

/** Comparison-grade Spring AI built-ins; optional offline verification, not an automatic release gate. */
@Service
@ConditionalOnProperty(name="app.mode", havingValue="local")
public class SpringAiBaselineEvaluators {
    private final RelevancyEvaluator relevancy;
    private final FactCheckingEvaluator factChecker;
    public SpringAiBaselineEvaluators(@Qualifier("judgeModel") ChatModel judgeModel) {
        relevancy = new RelevancyEvaluator(ChatClient.builder(judgeModel));
        factChecker = new FactCheckingEvaluator(ChatClient.builder(judgeModel));
    }
    public Map<String,Boolean> compare(String question, String evidenceJson, String answer, String materialClaim) {
        boolean relevant = relevancy.evaluate(new EvaluationRequest(question,
            List.of(new Document(evidenceJson)), answer)).isPass();
        boolean supported = factChecker.evaluate(new EvaluationRequest(evidenceJson,
            Collections.emptyList(), materialClaim)).isPass();
        return Map.of("relevant",relevant,"claimSupported",supported);
    }
}
