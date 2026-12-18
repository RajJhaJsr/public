package com.example.invoice.core;

import java.nio.file.*;
import java.util.*;

/**
 * Export the exact synthetic observations used by the stage demonstrations.
 */
public final class DatasetExport {
    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args.length == 0 ? "data" : args[0]);
        Files.createDirectories(dir);
        write(dir.resolve("calibration.csv"), Quality.synthetic("cal", 200, 42));
        write(dir.resolve("evaluation.csv"), Quality.synthetic("eval", 200, 84));
    }

    static void write(Path file, List<Quality.Observation> rows) throws Exception {
        var b = new StringBuilder("documentId,type,field,predicted,truth,confidence,ambiguous\n");
        for (var o : rows)
            b.append(String.join(",", o.documentId(), o.type(), o.field(), o.predicted(), o.truth(), Double.toString(o.confidence()), Boolean.toString(o.ambiguous()))).append('\n');
        Files.writeString(file, b);
    }
}
