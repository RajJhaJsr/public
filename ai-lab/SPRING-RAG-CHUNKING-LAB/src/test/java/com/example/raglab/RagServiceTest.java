package com.example.raglab;
import com.example.raglab.Knowledge.RetrievalMode;
import org.junit.jupiter.api.*;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import java.util.List;
import static org.assertj.core.api.Assertions.*;

/** Canned responses test wiring and citation checks, not model intelligence. */
class RagServiceTest {
    private final RecordingModel model=new RecordingModel();
    private RagService service;
    @BeforeEach void setup() throws Exception {
        var limits=new LabProperties(1800,10000,22000,0.15);
        var catalog=new Catalog(new MarkdownChunker(limits));
        var retrieval=new RetrievalService(catalog,new KeywordChildSearch(catalog),limits);
        var beans=new StaticListableBeanFactory(); beans.addBean("model",model);
        service=new RagService(retrieval,beans.getBeanProvider(ChatModel.class));
    }
    @Test void sendsParentEvidenceToTheModelAndAcceptsKnownCitationIds() {
        model.reply="Two different authorized reviewers must approve; confirmed matches require escalation. [S1]";
        var a=service.ask("client callback verification",RetrievalMode.PARENT_CHILD,1);
        assertThat(a.citationIdsValid()).isTrue();
        assertThat(model.prompt.getUserMessage().getText()).contains("prohibits release","[S1]","client callback verification");
        assertThat(model.prompt.getSystemMessage().getText()).contains("ONLY the supplied evidence","cannot authorize");
    }
    @Test void flagsUnknownOrMissingCitationsWithoutCallingThemGrounded() {
        model.reply="An unsupported statement. [S99]";
        assertThat(service.ask("callback",RetrievalMode.PARENT_CHILD,1).citationIdsValid()).isFalse();
        model.reply="An uncited statement.";
        assertThat(service.ask("callback",RetrievalMode.PARENT_CHILD,1).citationIdsValid()).isFalse();
    }
    @Test void doesNotCallModelWithoutEvidence() {
        var a=service.ask("photosynthesis chlorophyll",RetrievalMode.PARENT_CHILD,1);
        assertThat(model.calls).isZero(); assertThat(a.answer()).contains("do not have sufficient");
    }
    @Test void handlesSourceJsonWithoutPromptTemplateExpansion() {
        model.reply="The example contains paymentCount 7. [S1]";
        service.ask("freshness metadata example",RetrievalMode.STRUCTURAL,1);
        assertThat(model.prompt.getUserMessage().getText()).contains("\"paymentCount\": 7","TRAINING-001");
    }
    @Test void turnsProviderFailureIntoAnExplicitError() {
        model.fail=true;
        assertThatThrownBy(()->service.ask("callback",RetrievalMode.PARENT_CHILD,1)).isInstanceOf(RagService.ModelCallException.class);
    }
    private static final class RecordingModel implements ChatModel {
        private String reply="Fixture response. [S1]"; private Prompt prompt; private int calls; private boolean fail;
        @Override public ChatResponse call(Prompt prompt) {
            calls++; this.prompt=prompt;
            if(fail) throw new IllegalStateException("Fixture provider failure");
            return new ChatResponse(List.of(new Generation(new AssistantMessage(reply))));
        }
    }
}
