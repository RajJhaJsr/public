package com.example.research;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import com.example.research.core.Domain.Scenario;

import java.nio.file.*;
import java.util.Locale;

@SpringBootApplication
public class Project7Application {
    public static void main(String[] args) {
        SpringApplication.run(Project7Application.class, args);
    }

    @Bean
    ApplicationRunner runStages() {
        return args -> {
            var lab = new ResearchLab(args.containsOption("trace"));
            var opts = args.getOptionValues("stage");
            String stage = opts == null ? "all" : opts.getFirst();
            if (stage.equals("report")) {
                var sc = args.getOptionValues("scenario");
                var report = lab.investigate(sc == null ? Scenario.OUTAGE : Scenario.valueOf(sc.getFirst().toUpperCase(Locale.ROOT)));
                System.out.println(report.markdown());
                var output = args.getOptionValues("output");
                if (output != null) Files.writeString(Path.of(output.getFirst()), report.markdown());
            } else if (stage.equals("all")) {
                for (int i = 1; i <= 28; i++) lab.stage(i);
            } else if (stage.matches("7\\.([1-9]|1[0-9]|2[0-8])")) lab.stage(Integer.parseInt(stage.substring(2)));
            else throw new IllegalArgumentException("Use --stage=all, report, or 7.1 through 7.28");
        };
    }
}
