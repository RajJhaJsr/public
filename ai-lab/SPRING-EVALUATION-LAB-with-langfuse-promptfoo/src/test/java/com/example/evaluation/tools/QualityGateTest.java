package com.example.evaluation.tools;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.*;
import java.util.*;
import static com.example.evaluation.JsonSupport.JSON;
import static org.assertj.core.api.Assertions.*;

class QualityGateTest {
    private ObjectNode run(String... statuses) {
        var result=JSON.createObjectNode().put("mode","DEMO_SCRIPTED").put("datasetSha256","data").put("evaluatorFingerprint","judge");
        var cases=result.putArray("cases");int i=0;
        for(String status:statuses) {
            var item=cases.addObject().put("caseId","case-"+i++);var evaluation=item.putObject("evaluation").put("decision",status);
            var checks=evaluation.putObject("checks");QualityGate.REQUIRED.forEach(d->checks.putObject(d).put("status",status));
        }
        return result;
    }
    @Test void identicalCompleteRunsPassRegardlessOfCaseOrder() {
        var baseline=run("PASS","PASS");var candidate=run("PASS","PASS");
        var items=(ArrayNode)candidate.get("cases");var first=items.remove(0);items.add(first);
        assertThat(QualityGate.compare(baseline,candidate).passed()).isTrue();
    }
    @Test void equalAverageCannotHidePerCaseRegression() {
        var gate=QualityGate.compare(run("PASS","FAIL"),run("FAIL","PASS"));
        assertThat(gate.baselinePassRate()).isEqualTo(gate.candidatePassRate());assertThat(gate.passed()).isFalse();
        assertThat(gate.regressions()).contains(new QualityGate.Regression("case-0","completeness"));
    }
    @ParameterizedTest @NullSource @ValueSource(strings={"ERROR","SKIPPED","PASS_WITH_WARNINGS"})
    void incompleteEvidenceFailsClosed(String status) {
        var candidate=run("PASS","PASS");((ObjectNode)candidate.path("cases").path(0).path("evaluation").path("checks").path("safety")).put("status",status);
        assertThat(QualityGate.compare(run("PASS","PASS"),candidate).passed()).isFalse();
    }
    @ParameterizedTest @ValueSource(strings={"mode","datasetSha256","evaluatorFingerprint"})
    void incompatibleRunsFail(String field) {var candidate=run("PASS");candidate.put(field,"different");assertThat(QualityGate.compare(run("PASS"),candidate).passed()).isFalse();}
    @Test void missingDuplicateAndPartialCasesFail() {
        for(int edit=0;edit<4;edit++) {
            var candidate=run("PASS","PASS");var cases=(ArrayNode)candidate.get("cases");
            switch(edit) {case 0->cases.removeAll();case 1->cases.remove(0);case 2->cases.add(cases.get(0));case 3->((ObjectNode)cases.path(0).path("evaluation").path("checks")).remove("safety");}
            assertThat(QualityGate.compare(run("PASS","PASS"),candidate).passed()).isFalse();
        }
    }
    @Test void missingArtifactsAndInconsistentDecisionsFail() {
        assertThat(QualityGate.compare(null,null).passed()).isFalse();var candidate=run("FAIL");
        ((ObjectNode)candidate.path("cases").path(0).path("evaluation")).put("decision","PASS");
        assertThat(QualityGate.compare(run("PASS"),candidate).passed()).isFalse();
    }
}
