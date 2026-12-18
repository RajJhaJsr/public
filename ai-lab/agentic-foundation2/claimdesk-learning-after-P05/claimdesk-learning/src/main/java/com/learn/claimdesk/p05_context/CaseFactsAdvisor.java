package com.learn.claimdesk.p05_context;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionContexts;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;

/**
 * Puts the case-facts block (and, if given, what long-term memory recalls about the customer)
 * at the TOP of the system prompt on every model call.
 * <pre>
 *   ChatClient call
 *     SessionTurnAdvisor     (order +200)   the turn; compaction after it
 *     ToolCallingAdvisor     (order +300)   the tool loop
 *       SessionMemoryAdvisor (order +1000)  prepends the session's active view, stores new messages
 *       CaseFactsAdvisor     (order +1010)  prepends CASE FACTS + memories to the system message   <- this
 *       TokenBudget          (innermost)    checks the final prompt's size
 *         MockChatModel
 * </pre>
 * Why the top: models use the start and the end of a long input best and may miss the middle.
 * Why not stored in the session: the block is rebuilt from the facts on every call, so it is
 * always current and compaction never sees it.
 */
public class CaseFactsAdvisor implements BaseAdvisor {

    public static final int ORDER = SessionMemoryAdvisor.DEFAULT_ORDER + 10; // inside the tool loop, after the history

    private final SessionService sessions;
    private final CaseFacts facts;
    private final LongTermMemory memory; // null: no long-term memory

    public CaseFactsAdvisor(SessionService sessions, CaseFacts facts, LongTermMemory memory) {
        this.sessions = sessions;
        this.facts = facts;
        this.memory = memory;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        String sessionId = SessionContexts.sessionId(request.context());
        String blocks = facts.render(sessionId);
        if (memory != null) {
            // Recall by the customer (the session's principal) and by what they are asking now.
            String policyholderId = SessionAttributes.principalName(sessions.findById(sessionId));
            UserMessage question = request.prompt().getUserMessage();
            blocks += memory.render(policyholderId, question == null ? "" : question.getText());
        }
        if (blocks.isEmpty()) {
            return request;
        }
        String top = blocks;
        return request.mutate()
                .prompt(request.prompt().augmentSystemMessage(system -> system.mutate().text(top + "\n" + system.getText()).build()))
                .build();
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
