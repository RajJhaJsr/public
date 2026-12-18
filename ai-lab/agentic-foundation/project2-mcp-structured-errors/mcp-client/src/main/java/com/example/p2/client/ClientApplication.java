package com.example.p2.client;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
public class ClientApplication {
    public static void main(String[] args) {
        try (ConfigurableApplicationContext context = SpringApplication.run(ClientApplication.class, args)) {
            // Runner completes synchronously at startup; close MCP session after the demo.
        }
    }
}
