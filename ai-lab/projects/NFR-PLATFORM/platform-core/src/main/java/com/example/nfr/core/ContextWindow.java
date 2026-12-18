package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

import java.util.*;

/** Keep complete interaction groups; never split an assistant tool call from its response. */
public final class ContextWindow {
  private ContextWindow() {}

  public static List<Turn> compact(List<Turn> history, int maxCharacters) {
    List<List<Turn>> groups = new ArrayList<>();
    for (int i = 0; i < history.size(); i++) {
      Turn turn = history.get(i);
      var group = new ArrayList<Turn>();
      group.add(turn);
      if (!turn.calls().isEmpty()) {
        if (i + 1 >= history.size() || !history.get(i + 1).role().equals("tool"))
          throw new Invalid("UNPAIRED_TOOL_TURN");
        Turn result = history.get(++i);
        var expected = new HashSet<>(turn.calls().stream().map(ToolCall::id).toList());
        var actual = new HashSet<>(result.results().stream().map(ToolResult::id).toList());
        if (!expected.equals(actual) || result.results().size() != expected.size())
          throw new Invalid("UNPAIRED_TOOL_RESULT");
        group.add(result);
      } else if (turn.role().equals("tool")) throw new Invalid("ORPHAN_TOOL_RESULT");
      groups.add(group);
    }
    int size = 0;
    var kept = new LinkedList<Turn>();
    for (int i = groups.size() - 1; i >= 0; i--) {
      var group = groups.get(i);
      int cost = Json.write(group).length();
      if (size + cost > maxCharacters) break;
      kept.addAll(0, group);
      size += cost;
    }
    return List.copyOf(kept);
  }
}
