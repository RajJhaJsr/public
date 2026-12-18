package com.example.review;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Project6Application {
    public static void main(String[] args) {
        SpringApplication.run(Project6Application.class, args);
    }

    @Bean
    ApplicationRunner runStages() {
        return args -> {
            System.out.println("Project 6: procurement business-case evaluation workflow");
            var lab = new ReviewLab(args.containsOption("trace"));
            var options = args.getOptionValues("stage");
            String stage = options == null ? "all" : options.getFirst();
            if (stage.equals("all")) {
                for (int i = 1; i <= 13; i++) lab.run(i);
            } else if (stage.matches("6\\.([1-9]|1[0-3])")) lab.run(Integer.parseInt(stage.substring(2)));
            else throw new IllegalArgumentException("Use --stage=all or choose a learning stage from 6.1 through 6.13");
        };
    }
}
