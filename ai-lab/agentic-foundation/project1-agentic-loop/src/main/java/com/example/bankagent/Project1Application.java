package com.example.bankagent;
import java.util.stream.IntStream;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class Project1Application {
    public static void main(String[] args) { SpringApplication.run(Project1Application.class,args); }
    @Bean ApplicationRunner labs() {
        return args -> {
            var values = args.getOptionValues("stage");
            String stage = values == null || values.isEmpty() ? "all" : values.getFirst();
            AgentLab lab = new AgentLab();
            if ("all".equals(stage)) IntStream.rangeClosed(1,10).forEach(i -> lab.run("1."+i));
            else lab.run(stage);
        };
    }
}
