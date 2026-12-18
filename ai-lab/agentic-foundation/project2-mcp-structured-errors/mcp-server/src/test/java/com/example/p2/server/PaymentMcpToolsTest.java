package com.example.p2.server;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.Map;
class PaymentMcpToolsTest {
    @Test void successFlagAndPayload() { var r=new PaymentMcpTools().lookup("PAY-100","test"); assertFalse(Boolean.TRUE.equals(r.isError())); assertNotNull(r.structuredContent()); assertFalse(r.content().isEmpty()); }
    @Test void businessErrorFlagAndMetadata() { var r=new PaymentMcpTools().lookup("PAY-BLOCKED","test"); assertEquals(Boolean.TRUE,r.isError()); var payload=(Map<?,?>)r.structuredContent(); var error=(Map<?,?>)payload.get("error"); assertEquals("BUSINESS",error.get("errorCategory")); assertEquals(false,error.get("isRetryable")); }
}
