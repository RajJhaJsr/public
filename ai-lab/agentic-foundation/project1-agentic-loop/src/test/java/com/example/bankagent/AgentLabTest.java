package com.example.bankagent;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.FinishReasonCategory;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import static org.assertj.core.api.Assertions.assertThat;
import static com.example.bankagent.ManualAgent.Status.*;

class AgentLabTest {
    private final BankingTools bank = new BankingTools();
    private final ToolCallback[] tools = ToolCallbacks.from(bank);
    private final ManualAgent.Budget budget = ManualAgent.Budget.defaults();
    private ManualAgent.Outcome run(StubChatModel model, String question) { return AgentLab.manual(model,question,budget,tools); }

    @Test void rawModelDoesNotExecuteTools() {
        var model = new StubChatModel(Scenarios::balance);
        var response = model.call(AgentLab.prompt(AgentLab.BALANCE,tools));
        assertThat(response.hasToolCalls()).isTrue();
        assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo("tool_use");
        assertThat(bank.invocations()).isEmpty();
    }
    @Test void definitionsIncludeSchemaAndBoundary() {
        var balance = java.util.Arrays.stream(tools).map(ToolCallback::getToolDefinition).filter(t -> t.name().equals("get_account_balance")).findFirst().orElseThrow();
        assertThat(balance.inputSchema()).contains("accountId","required");
        assertThat(balance.description()).contains("not for payment tracking");
    }
    @Test void directAnswerWithoutTools() {
        var result = run(new StubChatModel(Scenarios::greeting),"Hello");
        assertThat(result.status()).isEqualTo(COMPLETED);
        assertThat(result.modelCalls()).isEqualTo(1);
        assertThat(result.toolCalls()).isZero();
    }
    @Test void manualLoopPreservesAssistantRequestAndToolResult() {
        var model = new StubChatModel(Scenarios::balance);
        var result = run(model,AgentLab.BALANCE);
        assertThat(result.status()).isEqualTo(COMPLETED);
        assertThat(result.detail()).contains("12500");
        assertThat(result.modelCalls()).isEqualTo(2);
        assertThat(result.toolCalls()).isEqualTo(1);
        assertThat(model.prompts().get(1).getInstructions()).anyMatch(AssistantMessage.class::isInstance).anyMatch(ToolResponseMessage.class::isInstance);
        assertThat(bank.invocations()).containsExactly("get_account_balance:ACC-100");
    }
    @Test void automaticAdvisorExecutesAndReturnsHistoryToModel() {
        var model = new StubChatModel(Scenarios::balance);
        var response = AgentLab.automatic(model,AgentLab.BALANCE,AgentLab.manager(),tools);
        assertThat(response.hasToolCalls()).isFalse();
        assertThat(response.getResult().getOutput().getText()).contains("12500");
        assertThat(model.prompts()).hasSize(2);
        assertThat(bank.invocations()).containsExactly("get_account_balance:ACC-100");
    }
    @Test void sequentialCallsDependOnPriorResult() {
        var result = run(new StubChatModel(Scenarios::sequential),AgentLab.SEQUENTIAL);
        assertThat(result.status()).isEqualTo(COMPLETED);
        assertThat(result.detail()).contains("7300");
        assertThat(result.modelCalls()).isEqualTo(3);
        assertThat(bank.invocations()).containsExactly("get_primary_account:CUS-002","get_account_balance:ACC-200");
    }
    @Test void multipleCallsInOneResponse() {
        var model = new StubChatModel(Scenarios::multiple);
        var result = run(model,AgentLab.MULTIPLE);
        assertThat(result.status()).isEqualTo(COMPLETED);
        assertThat(result.detail()).contains("12500","SETTLED");
        assertThat(result.modelCalls()).isEqualTo(2);
        assertThat(result.toolCalls()).isEqualTo(2);
        assertThat(StubChatModel.results(model.prompts().get(1))).hasSize(2);
        assertThat(bank.invocations()).containsExactlyInAnyOrder("get_account_balance:ACC-100","get_payment_status:PAY-900");
    }
    @Test void runawayIsNotSuccessfulCompletion() {
        var outcome = AgentLab.manual(new StubChatModel(Scenarios::runaway),AgentLab.BALANCE,new ManualAgent.Budget(10,2,Duration.ofSeconds(5)),tools);
        assertThat(outcome.status()).isEqualTo(BUDGET_EXCEEDED);
        assertThat(bank.invocations()).hasSize(2);
    }
    @Test void modelCallBudgetAlsoStopsLoop() {
        var outcome = AgentLab.manual(new StubChatModel(Scenarios::runaway),AgentLab.BALANCE,new ManualAgent.Budget(1,10,Duration.ofSeconds(5)),tools);
        assertThat(outcome.status()).isEqualTo(BUDGET_EXCEEDED);
        assertThat(outcome.modelCalls()).isEqualTo(1);
    }
    @Test void unknownToolIsRejectedBeforeExecution() {
        assertThat(run(new StubChatModel(Scenarios::invalidTool),AgentLab.BALANCE).status()).isEqualTo(TOOL_REJECTED);
        assertThat(bank.invocations()).isEmpty();
    }
    @Test void truncatedTextIsNotCompletion() {
        assertThat(run(new StubChatModel(Scenarios::truncated),AgentLab.BALANCE).status()).isEqualTo(INCOMPLETE);
    }
    @Test void inconsistentFinishReasonIsNotCompletion() {
        var model = new StubChatModel(p -> StubChatModel.finish("", "tool_use", FinishReasonCategory.TOOL_CALL));
        assertThat(run(model,AgentLab.BALANCE).status()).isEqualTo(INCOMPLETE);
    }
    @Test void toolFailureDoesNotFabricateBalance() {
        var result = run(new StubChatModel(Scenarios::invalidAccount),AgentLab.BALANCE);
        assertThat(result.status()).isIn(COMPLETED,FAILED);
        assertThat(result.detail()).contains("Unknown account ID").doesNotContain("12500");
    }
    @Test void duplicateCallIdsRejected() {
        var model = new StubChatModel(p -> StubChatModel.tools("",StubChatModel.tool("same","get_account_balance","{\"accountId\":\"ACC-100\"}")));
        assertThat(run(model,AgentLab.BALANCE).status()).isEqualTo(TOOL_REJECTED);
        assertThat(bank.invocations()).hasSize(1);
    }
    @Test void scriptedAmbiguityAndImprovedBoundary() {
        var bad = AgentLab.manual(new StubChatModel(Scenarios::ambiguous),AgentLab.PAYMENT,budget,ToolCallbacks.from(new AmbiguousTools()));
        var good = run(new StubChatModel(Scenarios::precise),AgentLab.PAYMENT);
        assertThat(bad.detail()).contains("ACCOUNT_STATUS");
        assertThat(good.detail()).contains("SETTLED");
    }
    @Test void automaticAdvisorHonorsNativeToolBudget() {
        var manager = org.springframework.ai.model.tool.ToolCallingManager.builder().maxCallsPerTool(2).maxTotalToolCalls(2).build();
        var response = AgentLab.automatic(new StubChatModel(Scenarios::runaway),AgentLab.BALANCE,manager,tools);
        assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo(org.springframework.ai.model.tool.ToolCallLimitExceededException.FINISH_REASON);
        assertThat(bank.invocations()).hasSize(2);
    }
    @Test void modelExceptionIsFailure() {
        assertThat(run(new StubChatModel(p -> {throw new IllegalStateException("provider unavailable");}),AgentLab.BALANCE).status()).isEqualTo(FAILED);
    }
}
