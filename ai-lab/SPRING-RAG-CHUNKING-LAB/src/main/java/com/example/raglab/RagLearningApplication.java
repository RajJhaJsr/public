package com.example.raglab;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(LabProperties.class)
public class RagLearningApplication {
    public static void main(String[] args) { SpringApplication.run(RagLearningApplication.class, args); }
}
