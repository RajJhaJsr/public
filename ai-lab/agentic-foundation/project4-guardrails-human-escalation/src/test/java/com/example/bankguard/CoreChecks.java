package com.example.bankguard;
import com.example.bankguard.core.*;
import java.time.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static com.example.bankguard.core.RefundCase.Status.*;
import static com.example.bankguard.core.Escalation.*;

/** No external libraries; runs against actual domain code using javac. */
public final class CoreChecks {
    private int passed;
    private void check(boolean condition,String label){if(!condition)throw new AssertionError(label);passed++;System.out.println("PASS "+label);}
    private final Instant now=Instant.parse("2026-11-30T10:00:00Z");
    private final RefundPolicy p=new RefundPolicy(Clock.fixed(now,ZoneOffset.UTC));
    private final RefundPolicy.Actor support=new RefundPolicy.Actor("support-1",RefundPolicy.Role.SUPPORT_AGENT), reviewer=new RefundPolicy.Actor("reviewer-1",RefundPolicy.Role.APPROVER), reader=new RefundPolicy.Actor("reader-1",RefundPolicy.Role.READ_ONLY);
    private RefundCase fresh(long amount){return RefundCase.open("test","CUS-100","PAY-100",amount);}
    private RefundCase verified(long amount){return p.verify(fresh(amount),support,"CUS-100").state();}
    private RefundCase pending(long amount){return p.request(verified(amount),support,"PAY-100",amount).state();}
    public void run() throws Exception {
        var s=fresh(25000);
        check(p.request(s,support,"PAY-100",25000).code().equals("PREREQUISITE_REQUIRED"),"verify prerequisite");
        check(p.verify(s,support,"CUS-200").code().equals("IDENTITY_MISMATCH"),"wrong identity blocked");
        check(!p.verify(s,reader,"CUS-100").state().verified(),"read-only verification forbidden");
        var foreign=RefundCase.open("test","CUS-100","PAY-200",25000);
        check(!p.verify(foreign,support,"CUS-100").state().verified(),"cross-customer ownership denied");
        var v=verified(25000);
        check(v.verified(),"correct principal verified");
        check(p.request(v,support,"PAY-100",25001).code().equals("REQUEST_MISMATCH"),"amount substitution blocked");
        check(p.request(v,support,"PAY-200",25000).code().equals("REQUEST_MISMATCH"),"payment substitution blocked");
        check(p.request(v,support,"PAY-100",-1).code().equals("REQUEST_MISMATCH"),"negative model amount blocked");
        check(p.request(v,reader,"PAY-100",25000).code().equals("FORBIDDEN"),"role restriction");
        check(pending(50000).status()==WAITING_APPROVAL,"exact threshold allowed to wait");
        check(pending(50001).status()==ESCALATED,"above threshold escalated");
        var disputed=p.verify(RefundCase.open("test","CUS-100","PAY-300",25000),support,"CUS-100").state();
        check(p.request(disputed,support,"PAY-300",25000).state().status()==ESCALATED,"open dispute escalated");
        var wait=pending(25000);
        check(wait.status()==WAITING_APPROVAL && wait.receipt().isEmpty(),"waiting does not refund");
        check(p.execute(wait,support,"PAY-100",25000).code().equals("APPROVAL_REQUIRED"),"direct execution cannot bypass approval");
        check(p.decide(wait,support,wait.approvalId(),true).code().equals("FORBIDDEN"),"agent cannot self approve");
        check(p.decide(wait,new RefundPolicy.Actor("CUS-100",RefundPolicy.Role.APPROVER),wait.approvalId(),true).code().equals("FORBIDDEN"),"customer cannot approve own case");
        check(p.decide(wait,reviewer,"wrong",true).code().equals("STALE_DECISION"),"approval ID binding");
        var denied=p.decide(wait,reviewer,wait.approvalId(),false).state();
        check(denied.status()==DENIED,"denial terminal");
        check(p.execute(denied,support,"PAY-100",25000).state().status()==DENIED,"denied execution blocked");
        var approved=p.decide(wait,reviewer,wait.approvalId(),true).state();
        check(approved.status()==APPROVED && approved.receipt().isEmpty(),"approval distinct from commit");
        check(p.decide(approved,reviewer,wait.approvalId(),true).code().equals("STALE_DECISION"),"decision replay rejected");
        check(p.execute(approved,support,"PAY-100",25001).code().equals("REQUEST_MISMATCH"),"approved amount immutable");
        var done=p.execute(approved,support,"PAY-100",25000).state();
        check(done.status()==COMPLETED && !done.receipt().isBlank(),"approved refund completed");
        check(p.execute(done,support,"PAY-100",25000).state().equals(done),"execution replay idempotent per case");
        var later=new RefundPolicy(Clock.fixed(now.plusSeconds(1800),ZoneOffset.UTC));
        check(later.decide(wait,reviewer,wait.approvalId(),true).state().status()==ESCALATED,"expiry checked at approval");
        check(later.execute(approved,support,"PAY-100",25000).state().status()==ESCALATED,"expiry checked at commit");
        var changed=new RefundPolicy(Clock.fixed(now,ZoneOffset.UTC),Map.of("PAY-100",new RefundPolicy.Payment("PAY-100","CUS-100",100,false,"Changed balance")));
        check(changed.execute(approved,support,"PAY-100",25000).code().equals("INSUFFICIENT_REFUNDABLE"),"live policy rechecked at commit");
        check(decide(new Input(Intent.EXPLICIT_HUMAN,Policy.KNOWN,2,false))==Action.ESCALATE,"explicit human takes precedence");
        check(decide(new Input(Intent.FRUSTRATED,Policy.KNOWN,1,true))==Action.OFFER_RESOLUTION,"frustration not automatic escalation");
        check(decide(new Input(Intent.ROUTINE,Policy.GAP,1,true))==Action.ESCALATE,"policy gap escalation");
        check(decide(new Input(Intent.ROUTINE,Policy.KNOWN,2,true))==Action.CLARIFY,"multiple matches require clarification");
        check(decide(new Input(Intent.ROUTINE,Policy.KNOWN,1,false))==Action.ESCALATE,"no meaningful progress");
        check(decide(new Input(Intent.ROUTINE,Policy.KNOWN,1,true))==Action.RESOLVE,"routine resolution");
        var raw=Map.<String,Object>of("paymentId","PAY-100","timestamp",1796083200L,"status",2,"debug","secret");
        var normalized=normalize(raw);
        check(normalized.equals(normalize(Map.of("paymentId","PAY-100","timestamp","2026-12-01T00:00:00Z","status","SETTLED"))),"heterogeneous formats normalized");
        check(!normalized.containsKey("debug"),"extra fields removed");
        try{normalize(Map.of("paymentId","PAY-100","timestamp",0,"status",999));throw new AssertionError();}catch(IllegalArgumentException e){check(true,"unknown status rejected");}
        check(p.handoff(foreign).get("paymentId").equals("UNVERIFIED"),"unverified handoff masks payment");
        check(p.handoff(pending(50001)).get("rootCause").equals("Duplicate debit"),"verified handoff root cause");
        try(var pool=Executors.newFixedThreadPool(2)){check(investigate("CUS-100",pool).size()==3,"parallel concerns synthesized");}
        Path dir=Files.createTempDirectory("project4-test");
        try{var store=new CaseStore(dir);store.create(wait);var restored=new CaseStore(dir);check(restored.read(wait.id()).equals(wait),"checkpoint roundtrip");
            restored.update(wait.id(),x->p.decide(x,reviewer,x.approvalId(),true));
            var committed=new CaseStore(dir).update(wait.id(),x->p.execute(x,support,x.paymentId(),x.requestedCents())).state();
            check(committed.status()==COMPLETED,"approval and resume across repository instances");
            check(new CaseStore(dir).update(wait.id(),x->p.execute(x,support,x.paymentId(),x.requestedCents())).state().equals(committed),"persistent replay idempotency");
            try{store.create(wait);throw new AssertionError();}catch(IllegalStateException e){check(true,"duplicate case creation rejected");}
            try{store.read("../escape");throw new AssertionError();}catch(IllegalArgumentException e){check(true,"path traversal blocked");}
        }finally{try(var files=Files.list(dir)){for(var f:files.toList())Files.deleteIfExists(f);}Files.deleteIfExists(dir);}
        System.out.println("ALL "+passed+" CHECKS PASSED");
    }
    public static void main(String[] args)throws Exception{new CoreChecks().run();}
}
