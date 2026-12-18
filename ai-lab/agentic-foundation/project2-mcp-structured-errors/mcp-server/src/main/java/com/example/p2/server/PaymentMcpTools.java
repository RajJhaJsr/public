package com.example.p2.server;

import com.example.p2.common.PaymentService;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentMcpTools {
    private final PaymentService service = new PaymentService();
    private final JsonMapper json = JsonMapper.builder().build();

    @McpTool(name = "get_payment_status", description = "Read payment settlement status by exact payment ID. Returns zero or one record or a structured error. Read only; never initiates payments.",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false, idempotentHint = true, openWorldHint = false))
    public CallToolResult lookup(@McpToolParam(description = "Payment ID, e.g. PAY-100", required = true) String paymentId,
                                 @McpToolParam(description = "Stable correlation ID for retries of this lookup", required = true) String requestId) {
        System.out.println("get_payment_status/lookup mcp called with requestId=" + requestId);
        var result = service.lookup(paymentId, requestId);
        return CallToolResult.builder().isError(result.isError()).structuredContent(result.payload())
                .addTextContent(json.writeValueAsString(result.envelope())).build();
    }
}
