package com.example.paymentai.domain;

import com.example.paymentai.adapters.*;
import com.example.paymentai.domain.Models.*;
import com.example.paymentai.domain.Ports.*;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CorrectiveWorkflowTest {
    private static final Events NO_EVENTS = (id,stage,attempt,outcome,data)->{};
    private CorrectiveWorkflow engine(EvidenceProvider source, Generator generator, Judge judge, Optimizer optimizer, int revisions, int fetches) {
        return new CorrectiveWorkflow(source,generator,judge,optimizer,new PaymentAnswerValidator(),new QualityGate(),
            NO_EVENTS,revisions,fetches,Duration.ofSeconds(20));
    }
    @Test void invalidInitialClaimGetsRevisedAndValidated() {
        var w=engine(new SyntheticPaymentBackend(),new DemoModels.GeneratorImpl(),new DemoModels.JudgeImpl(),new DemoModels.OptimizerImpl(),2,1);
        Outcome o=w.execute("t1","PAY-1001","cust-a","When will my payment arrive?");
        assertEquals("ACCEPTED",o.state());
        assertTrue(o.revisions()>0);
        assertFalse(o.answer().contains("within 24 hours"));
    }
    @Test void missingBusinessFactsTriggersFetchAndThenAccept() {
        var w=engine(new SyntheticPaymentBackend(),new DemoModels.GeneratorImpl(),new DemoModels.JudgeImpl(),new DemoModels.OptimizerImpl(),2,1);
        Outcome o=w.execute("t2","PAY-1002","cust-a","Why is this payment delayed?");
        assertEquals("ACCEPTED",o.state());
        assertEquals(1,o.extraFetches());
        assertTrue(o.answer().contains("Beneficiary name mismatch"));
    }
    @Test void conflictingSourcesMustBeEscalated() {
        var w=engine(new SyntheticPaymentBackend(),new DemoModels.GeneratorImpl(),new DemoModels.JudgeImpl(),new DemoModels.OptimizerImpl(),2,1);
        Outcome o=w.execute("t3","PAY-1003","cust-a","Is my payment settled?");
        assertEquals("HUMAN_REVIEW",o.state());
        assertNull(o.answer());
    }
    @Test void settledAnswerCanPassImmediately() {
        var w=engine(new SyntheticPaymentBackend(),new DemoModels.GeneratorImpl(),new DemoModels.JudgeImpl(),new DemoModels.OptimizerImpl(),2,1);
        Outcome o=w.execute("t4","PAY-1004","cust-a","Is my payment settled?");
        assertEquals("ACCEPTED",o.state());
        assertEquals(0,o.revisions());
    }
    @Test void accessControlIsEnforcedBeforeGeneration() {
        var w=engine(new SyntheticPaymentBackend(),new DemoModels.GeneratorImpl(),new DemoModels.JudgeImpl(),new DemoModels.OptimizerImpl(),2,1);
        assertThrows(SecurityException.class,()->w.execute("t5","PAY-1001","someone-else","What's my status?"));
    }
    @Test void failingJudgeDoesNotApproveOutput() {
        var source=new SyntheticPaymentBackend();
        Judge broken=(q,e,d)->{throw new IllegalStateException("Judge outage");};
        var w=engine(source,new DemoModels.GeneratorImpl(),broken,new DemoModels.OptimizerImpl(),2,1);
        Outcome o=w.execute("t6","PAY-1004","cust-a","status?");
        assertEquals("HUMAN_REVIEW",o.state());
    }
    @Test void invalidEvidenceIdCannotBeFixedByJudgeScore() {
        EvidenceProvider provider=new SyntheticPaymentBackend();
        Generator rogue=(q,e)->new Draft("Settled.","SETTLED",true,false,List.of("not-authorized-source"));
        var w=engine(provider,rogue,new DemoModels.JudgeImpl(),new DemoModels.OptimizerImpl(),1,0);
        assertEquals("HUMAN_REVIEW",w.execute("t7","PAY-1004","cust-a","status?").state());
    }
    @Test void exhaustedRevisionBudgetEscalates() {
        Generator bad=(q,e)->new Draft("Complete", "SETTLED",true,true,e.evidenceIds());
        Optimizer stillBad=(q,e,d,c,g)->d;
        var w=engine(new SyntheticPaymentBackend(),bad,new DemoModels.JudgeImpl(),stillBad,1,0);
        Outcome o=w.execute("t8","PAY-1001","cust-a","status?");
        assertEquals("HUMAN_REVIEW",o.state());
        assertEquals(1,o.revisions());
    }
    @Test void hardValidationWinsOverPerfectJudge() {
        var gate=new QualityGate();
        Check block=new Check(List.of(new Issue("INVALID_EVIDENCE","unknown ref",true,false)));
        var excellent=new JudgeReport(1,1,1,1,List.of(),Action.ACCEPT);
        assertEquals(Action.HUMAN_REVIEW,gate.decide(block,excellent,true,true));
    }
}
