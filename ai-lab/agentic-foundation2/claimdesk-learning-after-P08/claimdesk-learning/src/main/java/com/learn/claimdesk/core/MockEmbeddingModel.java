package com.learn.claimdesk.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * A deterministic stand-in for a real embedding model, implementing Spring AI's {@link EmbeddingModel}
 * (added in P6). Like {@link MockChatModel}, it is the seam where a real model would plug in.
 *
 * <p>SIMULATION: a real embedding model learned from huge amounts of text that "burst pipe" and
 * "escape of water" mean nearly the same thing, and returns ~1,000 opaque numbers. This mock has one
 * readable dimension per insurance CONCEPT and a hand-written list of words for each, so you can
 * print a vector and see why two texts end up close. It can only illustrate meaning-based search:
 * a word that is not in any list is invisible to it.
 */
public class MockEmbeddingModel implements EmbeddingModel {

    /** Dimension name -> words (or word starts) that push a text along that dimension. */
    private static final Map<String, List<String>> CONCEPTS = new LinkedHashMap<>();

    static {
        CONCEPTS.put("storm", List.of("storm", "wind", "gale", "gust", "blew", "blown", "hail"));
        CONCEPTS.put("flood", List.of("flood", "rising water", "river", "rain"));
        CONCEPTS.put("fence", List.of("fence", "gate", "hedge", "garden wall"));
        CONCEPTS.put("water_escape", List.of("escape", "escaping", "leak", "burst", "pipe", "washing machine",
                "dishwasher", "plumb", "heating installation"));
        CONCEPTS.put("fire", List.of("fire", "smoke", "lightning", "explosion", "burn", "flame", "scorch"));
        CONCEPTS.put("theft", List.of("theft", "stolen", "steal", "burglar", "break in", "broke in", "crime"));
        CONCEPTS.put("ground", List.of("subsidence", "heave", "landslip"));
        CONCEPTS.put("accident", List.of("accidental", "spill", "spilt", "sudden and unexpected"));
        CONCEPTS.put("building", List.of("building", "roof", "tile", "wall", "garage", "shed"));
        CONCEPTS.put("contents", List.of("contents", "belongings", "household goods", "carpet"));
        CONCEPTS.put("excess", List.of("excess", "deductible"));
        CONCEPTS.put("reporting", List.of("report", "tell us", "notify", "deadline", "how long", "within", "days"));
        CONCEPTS.put("settlement", List.of("settle", "repair", "replace", "cash", "sum insured"));
        CONCEPTS.put("complaint", List.of("complain", "unhappy", "ombudsman"));
        CONCEPTS.put("policy_terms", List.of("contract", "schedule", "endorsement", "definition", "means"));
        // Text that matches no concept points here. A real model never returns an all-zero vector, and
        // cosine similarity is undefined for one (SimpleVectorStore throws "zero norm").
        CONCEPTS.put("other", List.of());
    }

    private int calls; // how many texts were embedded: each one is a (paid) API call in real life

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> embeddings = new ArrayList<>();
        List<String> texts = request.getInstructions();
        for (int i = 0; i < texts.size(); i++) {
            embeddings.add(new Embedding(vectorOf(texts.get(i)), i));
        }
        return new EmbeddingResponse(embeddings);
    }

    /** SimpleVectorStore.add(..) calls this once per chunk. */
    @Override
    public float[] embed(Document document) {
        return vectorOf(document.getText() == null ? "" : document.getText());
    }

    @Override
    public int dimensions() {
        return CONCEPTS.size();
    }

    public int calls() {
        return calls;
    }

    public static List<String> dimensionNames() {
        return List.copyOf(CONCEPTS.keySet());
    }

    /** Shows only the dimensions a text "lit up", e.g. {@code storm=0.71 fence=0.71}. */
    public static String describe(float[] vector) {
        List<String> names = dimensionNames();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < vector.length; i++) {
            if (vector[i] > 0) {
                out.append(String.format(Locale.ROOT, "%s=%.2f ", names.get(i), vector[i]));
            }
        }
        return out.toString().trim();
    }

    private float[] vectorOf(String text) {
        calls++;
        // Pad and simplify so " fence" matches the START of a word: "fences" yes, "defence" no.
        String padded = " " + text.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim() + " ";
        float[] vector = new float[CONCEPTS.size()];
        int dimension = 0;
        for (List<String> words : CONCEPTS.values()) {
            for (String word : words) {
                vector[dimension] += count(padded, " " + word);
            }
            dimension++;
        }
        if (norm(vector) == 0) {
            vector[vector.length - 1] = 1; // "other"
        }
        return normalise(vector);
    }

    private static int count(String text, String needle) {
        int found = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            found++;
        }
        return found;
    }

    private static double norm(float[] vector) {
        double sum = 0;
        for (float v : vector) {
            sum += v * v;
        }
        return Math.sqrt(sum);
    }

    /** Unit length, like most real embedding models return. Then cosine similarity is a dot product. */
    private static float[] normalise(float[] vector) {
        double norm = norm(vector);
        for (int i = 0; i < vector.length; i++) {
            vector[i] = (float) (vector[i] / norm);
        }
        return vector;
    }
}
