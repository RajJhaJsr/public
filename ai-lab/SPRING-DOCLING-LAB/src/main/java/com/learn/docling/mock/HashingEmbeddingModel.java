package com.learn.docling.mock;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * A no-API-key stand-in for a real embedding model: a "bag of words" hashed into 256 numbers.
 *
 * <p>Each word (lower case, crude plural/suffix stripping, stop words dropped) adds 1 to the dimension
 * {@code hash(word) % 256}; the vector is then scaled to length 1, so cosine similarity = dot product.
 * Two texts are close when they share words.
 *
 * <p>SIMULATION: a real embedding model also puts "burst pipe" near "escape of water" (same meaning, no
 * shared word). This one cannot: it only finds chunks that use the question's words. Good enough to
 * show the pipeline; switch to a real one with {@code claimdesk.embedding-model=provider}.
 */
public class HashingEmbeddingModel implements EmbeddingModel {

    static final int DIMENSIONS = 256;

    private static final Set<String> STOP_WORDS = Set.of("a", "an", "the", "and", "or", "of", "to", "in", "on",
            "for", "is", "are", "was", "be", "it", "by", "with", "as", "at", "this", "that", "what", "which",
            "how", "do", "does", "i", "my", "me", "we", "you", "your", "our", "us", "from", "if", "can", "will",
            "there", "any", "much", "many", "who", "when", "where", "need", "have", "has");

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<Embedding> embeddings = new ArrayList<>();
        List<String> texts = request.getInstructions();
        for (int i = 0; i < texts.size(); i++) {
            embeddings.add(new Embedding(vectorOf(texts.get(i)), i));
        }
        return new EmbeddingResponse(embeddings);
    }

    /** SimpleVectorStore.add(..) embeds every chunk through this method. */
    @Override
    public float[] embed(Document document) {
        return vectorOf(document.getText() == null ? "" : document.getText());
    }

    @Override
    public int dimensions() {
        return DIMENSIONS;
    }

    /** The words that count, in order. Shared with {@link ExtractiveChatModel} so both agree on "a word". */
    public static List<String> words(String text) {
        List<String> words = new ArrayList<>();
        for (String raw : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (raw.length() > 1 && !STOP_WORDS.contains(raw)) {
                words.add(stem(raw));
            }
        }
        return words;
    }

    /** "claims" -> "claim", "reported" -> "report", "reporting" -> "report". Crude, but deterministic. */
    static String stem(String word) {
        for (String suffix : List.of("ing", "ed", "es", "s")) {
            if (word.length() > suffix.length() + 3 && word.endsWith(suffix)) {
                return word.substring(0, word.length() - suffix.length());
            }
        }
        return word;
    }

    private static float[] vectorOf(String text) {
        float[] vector = new float[DIMENSIONS];
        for (String word : words(text)) {
            vector[Math.floorMod(word.hashCode(), DIMENSIONS)] += 1;
        }
        double norm = 0;
        for (float v : vector) {
            norm += v * v;
        }
        if (norm == 0) {
            vector[0] = 1; // SimpleVectorStore throws on an all-zero vector ("zero norm")
            return vector;
        }
        float length = (float) Math.sqrt(norm);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= length;
        }
        return vector;
    }
}
