package com.example.bankmemory;
import com.example.bankmemory.core.*;
import static com.example.bankmemory.core.CaseState.*;
import java.nio.file.*;
import java.time.*;
import java.math.BigDecimal;
import java.util.*;

/** No framework dependencies: runnable with javac alone, also called by JUnit. */
public final class CoreChecks {
    private int passed;
    private void check(boolean ok,String name){if(!ok)throw new AssertionError(name);passed++;System.out.println("PASS "+name);}
    private void rejects(Throwing action,String name)throws Exception{boolean rejected=false;try{action.run();}catch(IllegalArgumentException|IllegalStateException|java.io.IOException|NullPointerException e){rejected=true;}check(rejected,name);}
    @FunctionalInterface interface Throwing{void run()throws Exception;}
    public static void main(String[] args)throws Exception{Path dir=Files.createTempDirectory("p3-core-checks-");try{new CoreChecks().run(dir);}finally{try(var paths=Files.walk(dir)){for(var p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}}
    public void run(Path dir)throws Exception{
        Clock clock=Clock.fixed(Instant.parse("2026-11-30T10:00:00Z"),ZoneOffset.UTC);
        var bank=new MockBank(1,clock);var store=new CheckpointStore(dir);var flow=new Workflow(store,bank,clock,Duration.ofHours(24));var trace=new ArrayList<String>();
        var raw=bank.verbose("ORD-100");var compact=MockBank.trim(raw);
        check(raw.size()==50,"50 raw fields");check(compact.size()==8,"8 relevant fields");check(!compact.containsKey("irrelevant_0"),"no irrelevant field");
        var f=bank.lookup("ORD-100");check(f.amount().equals(new BigDecimal("1250.75")),"exact decimal");check(f.expectation().equals("Refund by 2026-11-30"),"exact expectation");
        var invalid=new HashMap<>(raw);invalid.remove("currency");rejects(()->MockBank.trim(invalid),"missing mandatory fact rejected");
        var initial=CaseState.create("parent","ORD-100","ORD-200");store.create(initial);check(store.load("parent").equals(initial),"initial snapshot round trip");
        rejects(()->store.create(initial),"duplicate named session rejected");rejects(()->store.load("../bad"),"path traversal rejected");
        var paused=flow.run("parent",2,trace::add);check(paused.issues().get("ORD-100").next()==Step.REPORT,"pause at third step");check(paused.issues().get("ORD-200").next()==Step.LOOKUP,"unstarted issue unchanged");check(paused.factsBlock().contains("ORD-200 | UNKNOWN"),"absent facts explicit");
        var newStore=new CheckpointStore(dir);var reopened=new Workflow(newStore,bank,clock,Duration.ofHours(24));check(newStore.load("parent").equals(paused),"checkpoint reload");trace.clear();var complete=reopened.run("parent",6,trace::add);
        check(complete.complete(),"resume completes");check(trace.stream().filter(t->t.startsWith("COMMITTED")).count()==4,"only remaining four steps");check(trace.stream().noneMatch(t->t.startsWith("COMMITTED ORD-100 LOOKUP")),"completed lookup not repeated");
        check(complete.factsBlock().contains("349.20"),"second amount scale preserved");trace.clear();reopened.run("parent",6,trace::add);check(trace.equals(List.of("COMPLETE")),"completed resume no-op");
        var branch=reopened.fork("parent","child");check(branch.parentId().equals("parent"),"fork lineage");check(!branch.conversationId().equals(complete.conversationId()),"fork isolated conversation");check(branch.issues().equals(complete.issues()),"fork copies baseline");
        var changed=new Workflow(newStore,new MockBank(2,clock),clock,Duration.ofHours(24));trace.clear();var fresh=changed.run("child",6,trace::add);
        check(fresh.issues().get("ORD-100").facts().status().equals("REFUNDED"),"changed order refreshed");check(newStore.load("parent").equals(complete),"parent unchanged");check(fresh.issues().get("ORD-200").equals(complete.issues().get("ORD-200")),"unaffected issue preserved");check(trace.stream().filter(t->t.startsWith("COMMITTED")).count()==3,"targeted rerun only");check(!fresh.conversationId().equals(branch.conversationId()),"stale context rotated");
        var later=Clock.offset(clock,Duration.ofHours(25));var ttl=new Workflow(newStore,new MockBank(2,later),later,Duration.ofHours(24));var expired=ttl.refresh(fresh,trace::add);check(expired.issues().values().stream().allMatch(i->i.next()==Step.LOOKUP),"TTL invalidation");
        check(!expired.factsBlock().contains("1250.75"),"stale facts excluded");rejects(()->flow.run("parent",-1,trace::add),"negative budget rejected");
        rejects(()->bank.lookup("ORD-404"),"unknown order rejected");
        Files.writeString(dir.resolve("bad.properties"),"schema=1\nid=bad\n");rejects(()->store.load("bad"),"corrupt snapshot rejected");
        check(newStore.load("parent").complete(),"corrupt session isolated");
        System.out.println("CORE CHECKS PASSED: "+passed);
    }
}
