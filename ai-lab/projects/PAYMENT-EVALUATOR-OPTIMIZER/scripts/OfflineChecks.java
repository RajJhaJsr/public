import com.example.paymentai.adapters.*;
import com.example.paymentai.domain.*;
import com.example.paymentai.domain.Models.*;
import com.example.paymentai.domain.Ports.*;
import java.time.Duration;
import java.util.*;

/** Run with java --source ...? See scripts/offline-check.sh. No Maven or remote model needed. */
public class OfflineChecks {
    static int checks=0;
    static final Events events=(id,s,n,o,d)->{};
    static void eq(Object actual,Object expected,String msg) {
        checks++; if(!Objects.equals(actual,expected)) throw new AssertionError(msg+": expected "+expected+" got "+actual);
    }
    static void truth(boolean actual,String msg) { checks++;if(!actual)throw new AssertionError(msg); }
    static CorrectiveWorkflow flow(Generator generator,Judge judge,Optimizer optimizer,int revisions,int fetches) {
        return new CorrectiveWorkflow(new SyntheticPaymentBackend(),generator,judge,optimizer,
            new PaymentAnswerValidator(),new QualityGate(),events,revisions,fetches,Duration.ofSeconds(30));
    }
    public static void main(String[] args) {
        Generator gen=new DemoModels.GeneratorImpl(); Judge judge=new DemoModels.JudgeImpl(); Optimizer opt=new DemoModels.OptimizerImpl();
        var flow=flow(gen,judge,opt,2,1);
        Outcome a=flow.execute("offline1","PAY-1001","cust-a","When will it arrive?");
        eq(a.state(),"ACCEPTED","bad initial draft corrected"); truth(a.revisions()>=1,"revision happened");
        truth(!a.answer().contains("within 24 hours"),"unsupported ETA removed");
        truth(a.answer().contains("not settled"),"settlement truth preserved");
        Outcome b=flow.execute("offline2","PAY-1002","cust-a","What is happening?");
        eq(b.state(),"ACCEPTED","missing detail recovered");eq(b.extraFetches(),1,"one fetch");
        truth(b.answer().contains("Beneficiary name mismatch"),"new evidence used");
        Outcome c=flow.execute("offline3","PAY-1003","cust-a","Is it good?");
        eq(c.state(),"HUMAN_REVIEW","conflict escalated");eq(c.answer(),null,"no unsafe answer");
        Outcome d=flow.execute("offline4","PAY-1004","cust-a","Is it settled?");
        eq(d.state(),"ACCEPTED","clean fast path");eq(d.revisions(),0,"no optimizer overhead on clean result");
        try {flow.execute("offline5","PAY-1001","other-user","status?");throw new AssertionError("security bypass");}
        catch(SecurityException expected) {checks++;}
        var badJudge=flow(gen,(q,e,draft)->{throw new IllegalStateException("unavailable");},opt,2,1);
        eq(badJudge.execute("offline6","PAY-1004","cust-a","status?").state(),"HUMAN_REVIEW","judge outage fail closed");
        Generator fakeEvidence=(q,e)->new Draft("settled",e.payment().status(),e.payment().settled(),false,List.of("FICTITIOUS"));
        var forged=flow(fakeEvidence,judge,opt,2,1);
        eq(forged.execute("offline7","PAY-1004","cust-a","status?").state(),"HUMAN_REVIEW","invalid evidence never accepted");
        var looping=flow((q,e)->new Draft("completed","SETTLED",true,true,e.evidenceIds()),judge,(q,e,draft,chk,grade)->draft,1,0);
        Outcome bad=looping.execute("offline8","PAY-1001","cust-a","status?");
        eq(bad.state(),"HUMAN_REVIEW","revision budget ends looping");eq(bad.revisions(),1,"one revision attempted");
        QualityGate gate=new QualityGate();
        eq(gate.decide(new Check(List.of(new Issue("BLOCK","policy",true,false))),
            new JudgeReport(1,1,1,1,List.of(),Action.ACCEPT),true,true),Action.HUMAN_REVIEW,"hard gate beats judge");
        var base=new SyntheticPaymentBackend();
        var evidence=base.initial("PAY-1001","cust-a");
        var invalid=new Draft("", "SETTLED",true,true,List.of());
        truth(new PaymentAnswerValidator().check(evidence,invalid).blocking(),"empty draft rejected");
        truth(new PaymentAnswerValidator().check(evidence,new Draft("hello","SETTLED",true,true,List.of("foreign"))).blocking(),"wrong claims rejected");
        eq(base.fetchDetails(evidence,"cust-a").detailsFetched(),true,"detail retrieval");
        System.out.println("PASS: "+checks+" deterministic offline checks");
    }
}
