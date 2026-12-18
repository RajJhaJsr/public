package com.example.invoice;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Project5Application {
    public static void main(String[] args) {
        SpringApplication.run(Project5Application.class, args);
    }

    @Bean
    ApplicationRunner runStages() {
        return args -> {
            var lab = new ExtractionLab();
            var options = args.getOptionValues("stage");
            String stage = options == null ? "all" : options.getFirst();
            if (stage.equals("all")) {
                for (int i = 1; i <= 26; i++) lab.run(i);
            } else if (stage.matches("5\\.([1-9]|1[0-9]|2[0-6])")) {
                lab.run(Integer.parseInt(stage.substring(2)));
            } else throw new IllegalArgumentException("Use --stage=all or --stage=5.1 through 5.26");
        };
    }
}
