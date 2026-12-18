package com.example.review;
import com.example.review.core.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static com.example.review.core.Domain.*;
class ReviewLabTest {
    private final CaseDocuments repo=CaseDocuments.sample();
    private final Criteria criteria=Criteria.standard();
    private final Workflows flow=new Workflows(repo,SpringReviewModel::new,3,Duration.ofSeconds(20));
    @Test void core(){CoreChecks.run();}
    @Test void structuredRouting(){assertThat(new SpringReviewModel().route("financial review").route()).isEqualTo(Route.FINANCIAL);}
    @Test void chain(){assertThat(flow.chain("review vendor proposal")).contains("Procurement case summary");}
    @Test void local(){assertThat(flow.parallel(flow.localPlan(),criteria).findings()).extracting(Finding::id).containsExactlyInAnyOrder("F-OWNER","F-QUOTE","F-NET");}
    @Test void integration(){assertThat(flow.sequential(List.of(flow.crossDocuments()),criteria).findings()).extracting(Finding::id).containsExactlyInAnyOrder("F-RENEWAL","F-OUTCOME","F-BUDGET");}
    @Test void verification(){var r=flow.verify(flow.fixed(criteria),criteria,.9);assertThat(r.complete()).isTrue();assertThat(r.reviews()).anyMatch(x->x.finding().id().equals("F-OWNER")&&x.route()==ReviewRoute.DISMISSED).anyMatch(x->x.finding().id().equals("F-RENEWAL")&&x.route()==ReviewRoute.HUMAN_REVIEW);}
    @Test void adaptive(){assertThat(flow.adaptive(criteria,4).result().failures()).isEmpty();}
    @Test void realToolLoop(){var a=AgentComparison.run(repo);assertThat(a.status()).isEqualTo(ManualAgent.Status.COMPLETED);assertThat(a.modelCalls()).isEqualTo(3);assertThat(a.toolCalls()).isEqualTo(2);}
    @Test void allStages(){var lab=new ReviewLab();for(int i=1;i<=13;i++)lab.run(i);}
}
