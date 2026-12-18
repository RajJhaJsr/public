package dev.copilot;

import dev.copilot.Types.*;
import java.util.List;

public final class Ports {
  private Ports() {}

  public interface Tokens {
    int text(String role, String text);

    int prompt(Role role, String system, String user);

    String identity();
  }

  public interface Chat {
    ModelReply call(Role role, String system, String user, int outputLimit, long timeoutMillis);

    String identity(Role role);

    String mode();
  }

  public interface Embeddings {
    float[] embed(String text, boolean query);

    String contract();

    int dimensions();
  }

  public interface Reranker {
    List<Double> scores(String query, List<String> passages);

    String identity();
  }

  public interface Meter {
    void reserve(Resource resource, int amount);

    void event(String action, Object details);
  }
}
