package com.example.evaluation.tools;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import static com.example.evaluation.tools.ToolSupport.*;

/** Evidence comes from fresh Java/JUnit and server results; historical Node reports are not reused. */
public final class VerificationReport {
    private VerificationReport() {}
    public static void write(boolean withPromptfoo,String requestedClasses) throws Exception {
        var report=new LinkedHashMap<String,Object>();
        report.putAll(Map.of("checkedAt",Instant.now().toString(),"result","PASS","toolingLanguage","Java",
                "hostNodeRequired",withPromptfoo,"hostPythonRequired",false,"requestedSuites",requestedClasses));
        var unit=tests(ROOT.resolve("target/surefire-reports"));
        save(ROOT.resolve("reports/test-summary.json"),Map.of("checkedAt",Instant.now().toString(),"scope","Java unit and HTTP contract suites",
                "totalTests",unit.get("tests"),"failures",unit.get("failures"),"errors",unit.get("errors"),"classes",unit.get("classes"),"liveModelInferenceTested",false));
        report.put("java",unit);
        report.put("deployment",Map.of("type","Local Docker Compose","langfuse","4.75.0 OSS","nativeDashboard","http://localhost:3000",
                "projectId","spring-evaluation-lab"));
        if(requestedClasses.contains("LangfuseCoreIT")) {
            var core=read(ROOT.resolve("reports/local-langfuse-e2e.json"));require(text(core,"result").equals("PASS"),"Core report failed");
            report.put("coreIntegration",core);report.put("qualityGate",core.path("artifacts").path("regressionGate"));
        }
        if(requestedClasses.contains("LangfuseLiveIT")) {
            var live=read(ROOT.resolve("reports/local-langfuse-live-e2e.json"));require(text(live,"result").equals("PASS"),"Live report failed");report.put("liveIntegration",live);
        }
        if(withPromptfoo) {
            var pf=read(ROOT.resolve("reports/local-langfuse-promptfoo-summary.json"));require(text(pf,"result").equals("PASS"),"Promptfoo report failed");report.put("promptfoo",pf);
            report.put("promptfooIngestion",read(ROOT.resolve("reports/local-langfuse-promptfoo-ingestion.json")));
        }
        report.put("limits",Map.of("productionTrafficIsSynthetic",true,"independentHumanReviewPerformed",false,"nativeReviewItemRemainsPending",true,
                "modelQualityCalibrated",false,"costRatesAreTeachingEstimates",true,"remoteGithubActionsRun",false,"branchProtectionConfigured",false));
        save(ROOT.resolve("reports/docker-langfuse-verification.json"),report);
        System.out.println("Saved Java/JUnit verification evidence: reports/docker-langfuse-verification.json");
    }
    public static Map<String,Object> tests(Path folder) throws Exception {
        var classes=new ArrayList<Map<String,Object>>();int tests=0,failures=0,errors=0;
        var factory=DocumentBuilderFactory.newInstance();factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        try(var files=Files.list(folder)) {
            for(var file:files.filter(p->p.getFileName().toString().matches("TEST-.*\\.xml")).sorted().toList()) {
                Element suite=factory.newDocumentBuilder().parse(file.toFile()).getDocumentElement();
                int count=Integer.parseInt(suite.getAttribute("tests")),failed=Integer.parseInt(suite.getAttribute("failures")),error=Integer.parseInt(suite.getAttribute("errors"));
                tests+=count;failures+=failed;errors+=error;
                classes.add(Map.of("testClass",suite.getAttribute("name"),"tests",count,"failures",failed,"errors",error,"skipped",Integer.parseInt(suite.getAttribute("skipped"))));
            }
        }
        require(!classes.isEmpty() && failures+errors==0,"Java test reports are missing or failing");
        return Map.of("tests",tests,"failures",failures,"errors",errors,"classes",classes);
    }
}
