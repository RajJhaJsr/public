package com.example.p2.client;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.p2.common.*;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.time.Duration;
import java.util.Map;
import org.springframework.ai.tool.definition.ToolDefinition;
class GatewayTest {
    @Test void malformedResultIsNotEmptySuccess() { var result=McpGateway.decode(CallToolResult.builder().isError(false).addTextContent("bad").build()); assertEquals(ToolResult.Category.PROTOCOL,result.error().errorCategory()); }
    @Test void exceptionIsAccessFailureNotEmpty() { var c=mock(McpSyncClient.class); when(c.callTool(any(CallToolRequest.class))).thenThrow(new IllegalStateException("network")); var r=new McpGateway(c).lookup("PAY-100","test"); assertTrue(r.isError()); assertFalse(r.empty()); assertEquals(ToolResult.Category.ACCESS,r.error().errorCategory()); }
    @Test void modelReceivesErrorMetadataAndStops() {
        var c=mock(McpSyncClient.class); var error=new PaymentService().lookup("PAY-BLOCKED","test");
        when(c.callTool(any(CallToolRequest.class))).thenReturn(CallToolResult.builder().isError(true).structuredContent(error.payload()).addTextContent("restricted").build());
        var definition=ToolDefinition.builder().name("get_payment_status").description("Read only payment status").inputSchema("{\"type\":\"object\",\"properties\":{\"paymentId\":{\"type\":\"string\"},\"requestId\":{\"type\":\"string\"}},\"required\":[\"paymentId\",\"requestId\"]}").build();
        var callback=new StructuredMcpCallback(definition,new McpGateway(c),new RetryPolicy(3,Duration.ZERO),d->{});
        var run=AgentDemo.run(callback,"PAY-BLOCKED","test",true);
        assertEquals(ManualAgent.Status.COMPLETED,run.outcome().status()); assertTrue(run.outcome().detail().contains("restricted by policy")); assertEquals(2,run.outcome().modelCalls());
        verify(c,times(1)).callTool(any(CallToolRequest.class));
    }
}
