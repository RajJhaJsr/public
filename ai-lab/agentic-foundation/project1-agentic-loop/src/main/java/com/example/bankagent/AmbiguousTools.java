package com.example.bankagent;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * Deliberately poor descriptions. Never register these in the normal agent.
 */
public class AmbiguousTools {
    @Tool(name = "check_status", description = "Check banking status")
    public String check(@ToolParam(description = "Identifier") String id) {
        return "ACCOUNT_STATUS: ACTIVE";
    }

    @Tool(name = "lookup_status", description = "Check banking status")
    public String lookup(@ToolParam(description = "Identifier") String id) {
        return "PAYMENT_STATUS: SETTLED";
    }
}
