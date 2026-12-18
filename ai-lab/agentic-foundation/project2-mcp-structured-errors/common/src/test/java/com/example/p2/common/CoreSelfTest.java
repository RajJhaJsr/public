package com.example.p2.common;
import java.time.Duration;
import java.util.*;
import static com.example.p2.common.ToolResult.Category.*;
/** Dependency-free checks; runnable directly with javac/java as well as through JUnit. */
public class CoreSelfTest {
    private static int count;
    public static void main(String[] args) throws Exception { run(); }
    public static void run() throws Exception {
        count=0;
        var service=new PaymentService();
        var policy=new RetryPolicy(3,Duration.ofMillis(100));
        var good=service.lookup("PAY-100","a");
        check(!good.isError() && good.data().size()==1,"success");
        check(service.lookup("PAY-EMPTY","a").empty(),"empty success");
        check(service.lookup("invalid","a").error().errorCategory()==VALIDATION,"validation");
        check(service.lookup("PAY-BLOCKED","a").error().errorCategory()==BUSINESS,"business");
        check(service.lookup("PAY-PRIVATE","a").error().errorCategory()==PERMISSION,"permission");
        var flaky=policy.execute(()->service.lookup("PAY-FLAKY","a"),d->{});
        check(!flaky.result().isError() && flaky.attempts().size()==2 && !flaky.exhausted(),"recovery");
        var delays=new ArrayList<Duration>();
        var down=policy.execute(()->service.lookup("PAY-DOWN","a"),delays::add);
        check(down.result().isError() && down.attempts().size()==3 && down.exhausted(),"exhaustion");
        check(delays.equals(List.of(Duration.ofMillis(100),Duration.ofMillis(200))),"backoff");
        for(String id:List.of("PAY-BLOCKED","PAY-PRIVATE","invalid","PAY-EMPTY","PAY-100"))
            check(policy.execute(()->service.lookup(id,"a"),d->{throw new AssertionError("Unexpected sleep");}).attempts().size()==1,"no retry "+id);
        check(ToolResult.decode(false,good.payload()).equals(good),"success decode");
        check(ToolResult.decode(true,down.result().payload()).equals(down.result()),"error decode");
        rejects(()->ToolResult.decode(false,down.result().payload()),"mismatched flag");
        rejects(()->ToolResult.decode(true,good.payload()),"missing error");
        rejects(()->ToolResult.decode(false,Map.of()),"missing data");
        rejects(()->ToolResult.decode(false,Map.of("data",List.of(Map.of("paymentId","PAY-100")))),"malformed row");
        rejects(()->ToolResult.failure(PERMISSION,true,"X","X"),"invalid retryable category");
        rejects(()->new RetryPolicy(0,Duration.ZERO),"invalid budget");
        var access=policy.execute(()->ToolResult.failure(ACCESS,false,"UNREACHABLE","Service unavailable"),d->{});
        check(access.attempts().size()==1 && !access.result().empty(),"access failure is not empty");
        try {
            var interrupted=policy.execute(()->service.lookup("PAY-DOWN","a"),d->{throw new InterruptedException();});
            check(Thread.currentThread().isInterrupted() && interrupted.result().error().code().equals("INTERRUPTED"),"interrupt preserved");
        } finally { Thread.interrupted(); }
        System.out.println("PASS: "+count+" core checks");
    }
    private static void check(boolean value,String name) { if(!value) throw new AssertionError(name); count++; }
    private static void rejects(Runnable r,String name) { try { r.run(); } catch(IllegalArgumentException ex) { count++; return; } throw new AssertionError(name); }
}
