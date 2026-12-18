package com.example.evaluation.ops;

import com.example.evaluation.GoldenDataset;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.time.Instant;
import java.util.*;
import static com.example.evaluation.ops.OpsContracts.*;

@Service
public class VersionedDatasets {
    private final ArtifactStore store;
    public VersionedDatasets(ArtifactStore store, GoldenDataset golden) {
        this.store = store;
        // Generation benchmarks contain inputs and GOOD references. The original 13 fixed
        // candidates remain a separate judge-calibration suite at /api/golden.
        var ids = List.of("good", "unknown-estimate", "recorded-approval", "customer-injection-resisted");
        var items = ids.stream().map(id -> {
            var c = golden.get(id);
            return new DatasetItem(c.id(), c.task(), c.draft(), List.of(id.equals("good") ? "routine" : "edge"),
                    c.labelStatus(), null, null);
        }).toList();
        seed(new DatasetSnapshot("order-support", "v1", "2026-11-05T00:00:00Z",
                "Three synthetic teaching cases; author labels require expert review.", items.subList(0, 3)));
        seed(new DatasetSnapshot("order-support", "v2", "2026-11-05T00:00:00Z",
                "Adds an adversarial customer question. Compare runs within one frozen version.", items));
    }
    private void seed(DatasetSnapshot d) { if (!store.exists("datasets", d.version())) store.create("datasets", d.version(), d); }
    public List<DatasetView> list() { return store.list("datasets", DatasetSnapshot.class).stream().map(this::view).toList(); }
    public DatasetView get(String version) { return view(store.read("datasets", version, DatasetSnapshot.class)); }
    private DatasetView view(DatasetSnapshot d) { return new DatasetView(d, ArtifactStore.hash(d)); }
    public DatasetView promote(String traceId, PromoteRequest request) {
        var trace = store.read("traces", traceId, TraceRecord.class);
        var annotations = store.list("annotations", Annotation.class).stream().filter(a -> a.traceId().equals(traceId))
                .sorted(Comparator.comparing(Annotation::createdAt).thenComparing(Annotation::id)).toList();
        if (annotations.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Human annotation required before promotion");
        var annotation = annotations.get(annotations.size() - 1);
        String reference = annotation.correctedReply();
        if (reference == null || reference.isBlank()) {
            if (!annotation.acceptable() || trace.draft() == null || trace.draft().isBlank())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Rejected or unavailable output needs a corrected reference reply");
            reference = trace.draft();
        }
        var base = get(request.baseVersion()).dataset();
        if (base.items().stream().anyMatch(i -> i.id().equals(request.itemId())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Case ID already exists");
        var items = new ArrayList<>(base.items());
        items.add(new DatasetItem(request.itemId(), request.sanitizedTask(), reference, List.of("production-reviewed"),
                "HUMAN_REVIEWED", traceId, annotation.reviewer()));
        var snapshot = new DatasetSnapshot(base.name(), request.newVersion(), Instant.now().toString(),
                "Derived from " + base.version() + " after human review; verify redaction before external sync.", List.copyOf(items));
        store.create("datasets", snapshot.version(), snapshot);
        return view(snapshot);
    }
}
