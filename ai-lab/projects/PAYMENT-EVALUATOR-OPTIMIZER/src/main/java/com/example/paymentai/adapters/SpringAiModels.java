package com.example.paymentai.adapters;

import com.example.paymentai.domain.Models.*;
import com.example.paymentai.domain.Ports.*;
import org.springframework.ai.chat.client.ChatClient;
import tools.jackson.databind.json.JsonMapper;

/** Production-style local model implementation; no RAG or vector database. */
public final class SpringAiModels {
    private SpringAiModels() {}
    public static final class GeneratorImpl implements Generator {
        private final ChatClient client;
        private final JsonMapper json;
        public GeneratorImpl(ChatClient client, JsonMapper json) { this.client = client; this.json = json; }
        @Override public Draft generate(String question, Evidence evidence) {
            String prompt = "User question:\n" + question + "\n\nAuthoritative payment evidence (JSON):\n" + json.writeValueAsString(evidence);
            return client.prompt()
                .system(Prompts.load("generator"))
                .user(prompt).call().entity(Draft.class, spec -> spec.validateSchema());
        }
    }
    public static final class JudgeImpl implements Judge {
        private final ChatClient client;
        private final JsonMapper json;
        public JudgeImpl(ChatClient client, JsonMapper json) { this.client = client; this.json = json; }
        @Override public JudgeReport evaluate(String question, Evidence evidence, Draft draft) {
            return client.prompt().system(Prompts.load("judge"))
                .user("Question:\n" + question + "\nVerified evidence:\n" + json.writeValueAsString(evidence) +
                      "\nDraft:\n" + json.writeValueAsString(draft))
                .call().entity(JudgeReport.class, spec -> spec.validateSchema());
        }
    }
    public static final class OptimizerImpl implements Optimizer {
        private final ChatClient client;
        private final JsonMapper json;
        public OptimizerImpl(ChatClient client, JsonMapper json) { this.client = client; this.json = json; }
        @Override public Draft revise(String question, Evidence evidence, Draft before, Check check, JudgeReport grade) {
            return client.prompt().system(Prompts.load("optimizer"))
                .user("Question:\n" + question + "\nEvidence:\n" + json.writeValueAsString(evidence) +
                      "\nPrevious draft:\n" + json.writeValueAsString(before) +
                      "\nValidator feedback:\n" + json.writeValueAsString(check) +
                      "\nJudge feedback:\n" + (grade == null ? "not run" : json.writeValueAsString(grade)))
                .call().entity(Draft.class, spec -> spec.validateSchema());
        }
    }
}
