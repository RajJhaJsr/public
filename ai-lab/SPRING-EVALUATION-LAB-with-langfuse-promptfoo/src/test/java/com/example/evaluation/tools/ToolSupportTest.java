package com.example.evaluation.tools;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.assertj.core.api.Assertions.*;

class ToolSupportTest {
    @Test void httpErrorsPreserveTheStatusWithoutPrintingBodiesOrSecretQueries() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/unavailable",exchange->{
            byte[] body="private-response-body".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503,body.length);exchange.getResponseBody().write(body);exchange.close();
        });
        server.start();
        try {
            String url="http://127.0.0.1:"+server.getAddress().getPort()+"/unavailable?key=private-query";
            assertThatThrownBy(()->ToolSupport.request(url,"GET",null,Map.of(),2)).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("HTTP 503").hasMessageNotContaining("private-response-body").hasMessageNotContaining("private-query");
        } finally {server.stop(0);}
    }
    @Test void pollingRetriesTransientFailuresAndMissingIngestion() throws Exception {
        var attempts=new AtomicInteger();
        String value=ToolSupport.poll("ingested score",()->switch(attempts.incrementAndGet()) {
            case 1->throw new IllegalStateException("Transient ingestion delay");case 2->null;default->"ready";
        },2,1);
        assertThat(value).isEqualTo("ready");assertThat(attempts.get()).isEqualTo(3);
    }
}
