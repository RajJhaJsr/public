package com.example.invoice;
import com.example.invoice.core.*;
import java.math.BigDecimal;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

public final class CoreChecks {
    static int count;
    static void check(boolean condition,String name){if(!condition)throw new AssertionError(name);System.out.println("PASS "+(++count)+": "+name);}
    static BigDecimal bd(String s){return new BigDecimal(s);}
    public static void main(String[] args)throws Exception {run();}
    public static void run()throws Exception{
        count=0;
        var good=Invoice.sample(bd("50"),bd("50"),false);var wrong=Invoice.sample(bd("50"),bd("60"),false);
        var normal=new Validation.Evidence(false,false,false,bd("50"));
        check(Validation.check(good,normal).isEmpty(),"valid invoice");
        check(Validation.check(wrong,normal).stream().anyMatch(e->e.detectedPattern().equals("ARITHMETIC")),"arithmetic mismatch");
        var conflict=Invoice.sample(bd("60"),bd("50"),true);var conflictEvidence=new Validation.Evidence(false,false,false,bd("60"));
        check(Validation.check(conflict,conflictEvidence).stream().anyMatch(e->e.kind()==Validation.Kind.CONFLICT),"true printed total conflict preserved");
        check(Validation.check(Invoice.sample(bd("60"),bd("50"),false),conflictEvidence).stream().anyMatch(e->e.detectedPattern().equals("CONFLICT_FLAG")),"flag mismatch");
        check(Validation.check(Invoice.sample(bd("60"),bd("50"),true),normal).stream().anyMatch(e->e.detectedPattern().equals("WRONG_TOTAL")),"source total mismatch");
        var missing=new Invoice("INV-100",null,"2026-11-20","USD",Invoice.Category.GOODS,null,good.lines(),bd("50"),bd("50"),false);
        var missingEvidence=new Validation.Evidence(true,false,false,bd("50"));
        check(Validation.check(missing,missingEvidence).stream().anyMatch(e->e.kind()==Validation.Kind.MISSING_SOURCE),"missing source is not correctable");
        check(Validation.check(missing,normal).stream().anyMatch(e->e.kind()==Validation.Kind.CORRECTABLE),"present source but absent extracted value");
        check(Validation.check(good,missingEvidence).stream().anyMatch(e->e.kind()==Validation.Kind.MISSING_SOURCE),"invented supplier not accepted");
        check(Validation.check(good,new Validation.Evidence(false,true,false,null)).stream().anyMatch(e->e.detectedPattern().equals("MISSING_TOTAL")),"missing total routes review");
        check(Validation.check(null,normal).size()==1,"null object handled");
        var badDate=new Invoice("INV-100","Acme","20/11/26","USD",Invoice.Category.GOODS,null,good.lines(),bd("50"),bd("50"),false);
        check(Validation.check(badDate,normal).stream().anyMatch(e->e.detectedPattern().equals("DATE_FORMAT")),"ISO date enforced");
        var other=new Invoice("INV-100","Acme","2026-11-20","USD",Invoice.Category.OTHER,null,good.lines(),bd("50"),bd("50"),false);
        check(Validation.check(other,normal).stream().anyMatch(e->e.detectedPattern().equals("OTHER_DETAIL")),"OTHER requires detail");
        var corrected=CorrectionLoop.run("source",normal,3,r->{if(r.attempt()==2)check(r.previous().equals(wrong)&&!r.errors().isEmpty()&&r.document().equals("source"),"retry contains document and failed extraction and errors");return r.attempt()==1?wrong:good;});
        check(corrected.status().equals("VALID")&&corrected.attempts()==2,"bounded correction succeeds");
        check(CorrectionLoop.run("source",normal,2,r->wrong).status().equals("RETRY_EXHAUSTED"),"retry exhaustion");
        check(CorrectionLoop.run("source",missingEvidence,3,r->missing).attempts()==1,"missing source no retry");
        check(CorrectionLoop.run("source",conflictEvidence,3,r->conflict).status().equals("HUMAN_REVIEW"),"conflict routed to human");
        check(CorrectionLoop.run("source",normal,3,r->{throw new IllegalStateException();}).status().equals("HUMAN_REVIEW"),"model failure review");
        try{CorrectionLoop.run("source",normal,0,r->good);throw new AssertionError();}catch(IllegalArgumentException ex){check(true,"invalid retry budget rejected");}
        Path path=Files.createTempFile("feedback-test",".tsv");try{FeedbackLog.append(path,new FeedbackLog.Feedback("I-1","ARITHMETIC",true));FeedbackLog.append(path,new FeedbackLog.Feedback("I-2","ARITHMETIC",false));check(FeedbackLog.summarize(path).get("ARITHMETIC").dismissalRate()==.5,"feedback aggregation");}finally{Files.deleteIfExists(path);}
        var cal=Quality.synthetic("cal",200,42);var eval=Quality.synthetic("eval",200,84);
        check(cal.size()==1200&&eval.size()==1200,"synthetic dataset sizes");
        check(Collections.disjoint(cal.stream().map(Quality.Observation::documentId).toList(),eval.stream().map(Quality.Observation::documentId).toList()),"document-level split isolation");
        check(Quality.metrics(eval,Quality.Observation::segment).size()==6,"six segment metrics");
        check(Quality.metric(eval).accuracy()>0&&Quality.metric(eval).accuracy()<1,"nontrivial synthetic accuracy");
        check(Quality.brier(eval)>=0&&Quality.ece(eval)>=0,"calibration metrics");
        var calibrator=Quality.fit(cal,20);var thresholds=Quality.thresholds(cal,.90,20);
        check(!thresholds.isEmpty(),"some segments pass threshold");
        check(!thresholds.containsKey("CREDIT_NOTE/total"),"weak segment fails threshold");
        check(calibrator.score(eval.getFirst()).isPresent(),"calibration lookup");
        var unknown=new Quality.Observation("new","OTHER","total","1","1",.99,false);
        check(calibrator.score(unknown).isEmpty(),"unseen segment not trusted");
        var decisions=Quality.route(eval,calibrator,thresholds,.90);var strata=Quality.acceptedStrata(eval,decisions);
        check(decisions.size()==600,"document level routing");
        check(!strata.isEmpty()&&strata.size()<600,"both routes exercised");
        check(decisions.stream().filter(d->d.documentId().endsWith("-0")).allMatch(d->d.route().equals("HUMAN_REVIEW")),"ambiguity overrides confidence");
        check(Quality.route(List.of(eval.getFirst()),calibrator,thresholds,.90).getFirst().route().equals("HUMAN_REVIEW"),"incomplete field set cannot automate");
        var sample=Quality.sample(strata,.10,2026);
        check(!sample.isEmpty()&&strata.keySet().containsAll(sample),"sample only auto-eligible documents");
        check(new HashSet<>(sample).size()==sample.size(),"no duplicate samples");
        check(sample.equals(Quality.sample(strata,.10,2026)),"reproducible sampling");
        check(new HashSet<>(sample.stream().map(strata::get).toList()).equals(new HashSet<>(strata.values())),"all accepted strata represented");
        check(Math.abs(Quality.weightedError(Map.of("a","x","b","x","c","y"),Map.of("a",false,"c",true))-2.0/3)<1e-9,"weighted stratified error");
        check(Double.isNaN(Quality.weightedError(Map.of("a","x","b","y"),Map.of("a",true))),"unsampled stratum fails closed");
        try{new Quality.Observation("x","t","f","a","b",Double.NaN,false);throw new AssertionError();}catch(IllegalArgumentException ex){check(true,"nonfinite confidence rejected");}
        System.out.println("ALL "+count+" CORE CHECKS PASSED");
    }
}
