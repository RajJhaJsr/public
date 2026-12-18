package com.example.agents;

import java.util.function.*;
import static com.example.agents.Contracts.*;

public interface Delegator {
    AgentResult investigate(WorkOrder work, BooleanSupplier canceled, BiConsumer<String,String> trace);
}
