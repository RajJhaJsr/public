package com.example.research;
import com.example.research.core.*;
import static com.example.research.core.Domain.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class ResearchLabTest {
    private final SpringAgents spring=new SpringAgents(false);
    private Request request(Scenario scenario,Topic... topics){return new Request("Fictional financial evidence",Set.of(topics),scenario);}
    @Test void coreSuite(){CoreChecks.main(new String[0]);}
    @Test void multipleDelegateCalls(){assertEquals(4,spring.initial(request(Scenario.NORMAL,Topic.values())).size());}
    @Test void selectiveDispatch(){assertEquals(1,spring.initial(request(Scenario.NORMAL,Topic.LIQUIDITY)).size());}
    @Test void workerToolReturnsStructuredEvidence(){var r=request(Scenario.NORMAL,Topic.REVENUE);var t=new Task("a",Role.SEARCH,Topic.REVENUE,"revenue");var result=spring.run(Registry.get(t.role()),t,Context.forTask(r,t,List.of()),new FixtureGateway(r.scenario()));assertEquals(Status.SUCCESS,result.status());assertEquals(2,result.claims().size());assertFalse(result.claims().getFirst().sources().isEmpty());}
    @Test void partialResultSurvivesSerialization(){var r=request(Scenario.OUTAGE,Topic.RISK);var t=new Task("a",Role.ANALYSIS,Topic.RISK,"risk");var result=spring.run(Registry.get(t.role()),t,Context.forTask(r,t,List.of()),new FixtureGateway(r.scenario()));assertEquals(Status.PARTIAL,result.status());assertEquals(2,result.failure().attempts());}
    @Test void actualToolChoiceDemo(){for(var choice:SpringAgents.Choice.values())assertNotNull(spring.choice(choice,false));assertThrows(IllegalStateException.class,()->spring.choice(SpringAgents.Choice.FORCED,true));}
    @Test void narrowVerifier(){var r=request(Scenario.NORMAL,Topic.REVENUE);var t=new Task("a",Role.SEARCH,Topic.REVENUE,"revenue");var evidence=new FixtureGateway(r.scenario()).fetch(t,"search_public",Topic.REVENUE).claims();assertTrue(spring.verify(evidence,"rev-current-a").contains("rev-current-a"));assertEquals("[]",spring.verify(evidence,"unknown"));}
    @Test void endToEndWithRecovery(){var r=request(Scenario.OUTAGE,Topic.values());var s=new Coordinator(spring,spring,Duration.ofSeconds(10),10,3).run(r);var report=Synthesis.report(r,s.results());assertEquals("RECOVERED_WITH_SOURCE_GAP",report.coverage().get(Topic.RISK));assertEquals(1,report.contested().size());assertEquals(6,spring.synthesisPlan(r,s.results()).claimIds().size());}
    @Test void completeReport(){var report=new ResearchLab(false).investigate(Scenario.NORMAL);assertTrue(report.markdown().contains("Evidence register"));assertTrue(report.coverage().values().stream().allMatch("COVERED"::equals));}
}
