package com.learn.claimdesk.p11_reliability;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.learn.claimdesk.p11_reliability.Results.SubagentResult;

/**
 * Crash recovery for a long run. Two kinds of files in a known directory:
 * <pre>
 *   manifest.json        every work item and its state: PENDING -> RUNNING -> DONE
 *   state/B1.json ...    each finished item's result, written the moment it finishes
 * </pre>
 * On restart, the coordinator opens the same directory: DONE items are read from their state files and not re-run;
 * everything else (PENDING, and RUNNING = "started, outcome unknown") runs again. That is only safe because the work
 * is idempotent: scanning reads and never changes anything (P3's idempotency lesson again).
 */
public class RunManifest {

    public enum State { PENDING, RUNNING, DONE }

    /** @param starts how many times the item was started: 2 = it was interrupted once */
    public record Item(String id, State state, int starts) {
    }

    private final Path dir;
    private final Map<String, Item> items = new LinkedHashMap<>();

    private RunManifest(Path dir) {
        this.dir = dir;
    }

    /** Opens the manifest in this directory, or starts a new one. The same call on first start and on restart. */
    public static RunManifest openOrCreate(Path dir) {
        RunManifest manifest = new RunManifest(dir);
        Path file = dir.resolve("manifest.json");
        if (Files.exists(file)) {
            for (Item item : Results.JSON.readValue(file.toFile(), Item[].class)) {
                manifest.items.put(item.id(), item);
            }
        }
        return manifest;
    }

    /** Adds the items not planned yet. Already-known items keep their state: that is what makes resume work. */
    public synchronized void plan(List<String> ids) {
        ids.forEach(id -> items.putIfAbsent(id, new Item(id, State.PENDING, 0)));
        save();
    }

    public synchronized boolean isDone(String id) {
        return items.containsKey(id) && items.get(id).state() == State.DONE;
    }

    public synchronized void start(String id) {
        items.put(id, new Item(id, State.RUNNING, items.get(id).starts() + 1));
        save();
    }

    /** Result file FIRST, then DONE. A crash in between leaves the item RUNNING, so it is redone, never lost. */
    public synchronized void done(String id, SubagentResult result) {
        writeAtomically(stateFile(id), Results.JSON.writeValueAsString(result));
        items.put(id, new Item(id, State.DONE, items.get(id).starts()));
        save();
    }

    public SubagentResult result(String id) {
        return Results.JSON.readValue(stateFile(id).toFile(), SubagentResult.class);
    }

    public synchronized List<Item> items() {
        return new ArrayList<>(items.values());
    }

    private Path stateFile(String id) {
        return dir.resolve("state").resolve(id.replaceAll("[^A-Za-z0-9-]", "_") + ".json");
    }

    private void save() {
        writeAtomically(dir.resolve("manifest.json"), Results.JSON.writeValueAsString(items.values()));
    }

    /** Write a temp file, then rename it: a crash mid-write leaves the old file, never half a file. */
    private static void writeAtomically(Path target, String content) {
        try {
            Files.createDirectories(target.getParent());
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.writeString(tmp, content);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
