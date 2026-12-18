package com.example.paymentai.domain;

import com.example.paymentai.domain.Models.*;

public final class Ports {
    private Ports() {}
    public interface EvidenceProvider {
        Evidence initial(String paymentId, String principalId);
        Evidence fetchDetails(Evidence previous, String principalId);
    }
    public interface Generator { Draft generate(String question, Evidence evidence); }
    public interface Judge { JudgeReport evaluate(String question, Evidence evidence, Draft draft); }
    public interface Optimizer { Draft revise(String question, Evidence evidence, Draft before, Check check, JudgeReport grade); }
    public interface Events { void append(String id, String stage, int attempt, String result, Object detail); }
}
