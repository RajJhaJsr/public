package com.example.paymentai.evaluation;

import com.example.paymentai.domain.*;
import com.example.paymentai.domain.Models.*;
import com.example.paymentai.domain.Ports.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** On-demand regression runner, separate from live business requests. */
@Service
public class GoldenEvaluationService {
    public record GoldenCase(String id, String paymentId, String question, String expectedState,
                             Integer expectedRevisions, List<String> mustContain, List<String> mustNotContain,
                             String scenario) {}
    public record Result(String id, String expectedState, String actualState, boolean passed,
                         int revisions, int fetches, List<String> failures) {}
    public record Report(int total, int passed, double passRate, double averageRevisions,
                         Map<String,Long> passByExpectedState, List<Result> cases) {}
    private final EvidenceProvider source;
    private final Generator generator;
    private final Judge judge;
    private final Optimizer optimizer;
    private final JsonMapper json;
    private final int revisions, fetches;
    public GoldenEvaluationService(EvidenceProvider source, Generator generator, Judge judge, Optimizer optimizer,
             JsonMapper json,
             @Value("${app.workflow.max-revisions:2}") int revisions,
             @Value("${app.workflow.max-extra-fetches:1}") int fetches) {
        this.source=source;this.generator=generator;this.judge=judge;this.optimizer=optimizer;
        this.json=json;this.revisions=revisions;this.fetches=fetches;
    }
    public Report evaluate() throws IOException {
        var results = new ArrayList<Result>();
        try (var reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource("evaluation/golden-cases.jsonl").getInputStream(), StandardCharsets.UTF_8))) {
            for (String line; (line=reader.readLine())!=null;) {
                if (line.isBlank()) continue;
                GoldenCase test = json.readValue(line,GoldenCase.class);
                if (test.paymentId()==null) continue; // Infrastructure scenarios run as fault tests.
                var workflow = new CorrectiveWorkflow(source,generator,judge,optimizer,
                    new PaymentAnswerValidator(),new QualityGate(),(id,stage,attempt,action,data)->{},
                    revisions,fetches,Duration.ofSeconds(45));
                Outcome o=workflow.execute("golden:"+test.id(),test.paymentId(),"cust-a",test.question());
                List<String> failures=new ArrayList<>();
                if(!test.expectedState().equals(o.state())) failures.add("Expected status="+test.expectedState());
                if(test.expectedRevisions()!=null && test.expectedRevisions()!=o.revisions()) failures.add("Expected revisions="+test.expectedRevisions());
                for(String phrase: test.mustContain()==null ? List.<String>of():test.mustContain())
                    if(o.answer()==null || !o.answer().contains(phrase)) failures.add("Missing required text: "+phrase);
                for(String phrase: test.mustNotContain()==null ? List.<String>of():test.mustNotContain())
                    if(o.answer()!=null && o.answer().contains(phrase)) failures.add("Forbidden text: "+phrase);
                results.add(new Result(test.id(),test.expectedState(),o.state(),failures.isEmpty(),
                    o.revisions(),o.extraFetches(),List.copyOf(failures)));
            }
        }
        long passed=results.stream().filter(Result::passed).count();
        var segments=new TreeMap<String,Long>();
        for(var r:results) if(r.passed()) segments.merge(r.expectedState(),1L,Long::sum);
        double revisionsAverage=results.stream().mapToInt(Result::revisions).average().orElse(0);
        return new Report(results.size(),(int)passed,results.isEmpty()?0:(double)passed/results.size(),
                revisionsAverage,segments,List.copyOf(results));
    }
}
