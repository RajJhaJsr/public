package com.example.nfr.policy;

import com.example.nfr.core.*;
import java.util.*;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.*;

@SpringBootApplication
@Import({SecurityConfiguration.class, RequestControls.class, ApiErrors.class})
public class PolicyApplication {
  public static void main(String[] args) {
    SpringApplication.run(PolicyApplication.class, args);
  }

  @Bean
  ToolCallbackProvider policies() {
    return MethodToolCallbackProvider.builder().toolObjects(new Policies()).build();
  }

  public static class Policies {
    @Tool(
        description =
            "Read the approved v1 contract policy for a named specialist. This tool is read-only.")
    public String lookupPolicy(String specialist) {
      String text =
          switch (specialist) {
            case "commercial" ->
                "Flag unlimited liability and ambiguous payment obligations; cite the exact"
                    + " section.";
            case "privacy" ->
                "Identify missing personal-data purpose, retention, deletion and processor"
                    + " obligations.";
            case "operations" ->
                "Identify absent service levels, recovery commitments and incident notification"
                    + " terms.";
            default -> throw new Types.Denied("SPECIALIST_SCOPE_DENIED");
          };
      return Json.write(
          Map.of("evidenceId", "policy:" + specialist + ":v1", "version", "v1", "policy", text));
    }
  }
}
