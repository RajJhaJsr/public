package com.example.evaluation.ops;

import org.springframework.stereotype.Component;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static com.example.evaluation.JsonSupport.JSON;

/** A deliberately small single-process file store. Immutable snapshots/runs, atomic trace updates. */
@Component
public class ArtifactStore {
    private final Path root;
    public ArtifactStore(OpsProperties p) {
        root = Path.of(p.dataDir()).toAbsolutePath().normalize();
    }
    private Path path(String kind, String id) {
        if (!kind.matches("[a-z-]+") || !id.matches("[a-zA-Z0-9_-]{1,160}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid artifact ID");
        return root.resolve(kind).resolve(id + ".json");
    }
    public synchronized void create(String kind, String id, Object value) {
        Path file = path(kind, id);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value),
                    StandardOpenOption.CREATE_NEW);
        } catch (FileAlreadyExistsException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Artifact already exists; choose a new version");
        } catch (IOException e) { throw new IllegalStateException("Cannot persist lab artifact", e); }
    }
    public synchronized void replace(String kind, String id, Object value) {
        Path file = path(kind, id);
        Path temp = null;
        try {
            Files.createDirectories(file.getParent());
            temp = Files.createTempFile(file.getParent(), "write-", ".tmp");
            Files.writeString(temp, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));
            try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException e) { throw new IllegalStateException("Cannot update lab artifact", e); }
        finally { if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException ignored) {} }
    }
    public synchronized boolean exists(String kind, String id) { return Files.exists(path(kind, id)); }
    public synchronized <T> T read(String kind, String id, Class<T> type) {
        try { return JSON.readValue(Files.readString(path(kind, id)), type); }
        catch (NoSuchFileException e) { throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Artifact not found"); }
        catch (IOException e) { throw new IllegalStateException("Cannot read lab artifact", e); }
    }
    public synchronized <T> List<T> list(String kind, Class<T> type) {
        Path dir = path(kind, "index").getParent();
        if (!Files.exists(dir)) return List.of();
        try (var files = Files.list(dir)) {
            return files.filter(p -> p.getFileName().toString().endsWith(".json")).sorted()
                    .map(p -> read(kind, p.getFileName().toString().replaceFirst("\\.json$", ""), type)).toList();
        } catch (IOException e) { throw new IllegalStateException("Cannot list lab artifacts", e); }
    }
    /** Canonical object keys; topic sets are unordered, so sort only that array. */
    public static String hash(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(JSON.writeValueAsBytes(canonical(JSON.valueToTree(value), ""))));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private static Object canonical(tools.jackson.databind.JsonNode node, String key) {
        if (node.isObject()) {
            var result = new TreeMap<String, Object>();
            node.properties().forEach(e -> result.put(e.getKey(), canonical(e.getValue(), e.getKey())));
            return result;
        }
        if (node.isArray()) {
            var result = new ArrayList<Object>();
            node.forEach(n -> result.add(canonical(n, "")));
            if (key.equals("topics")) result.sort(Comparator.comparing(Object::toString));
            return result;
        }
        return JSON.convertValue(node, Object.class);
    }
}
