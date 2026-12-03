package com.gdufe.nl2sql.module.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.gdufe.nl2sql.config.Nl2SqlProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * L2-normalized dense vector embedding service.
 * Calls OpenAI-compatible /v1/embeddings when nl2sql.llm.api-key is configured;
 * otherwise computes deterministic Chinese/English n-gram hashed dense vectors locally.
 */
@Service
public class VectorEmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(VectorEmbeddingService.class);
    private static final int LOCAL_DIM = 2048;

    private final Nl2SqlProperties properties;
    private final RestClient restClient;

    public VectorEmbeddingService(Nl2SqlProperties properties, RestClient.Builder restClientBuilder) {
        this.properties = properties;
        this.restClient = restClientBuilder.build();
    }

    public String activeEmbeddingModel() {
        if (properties.getLlm().hasExternalApiKey()) {
            String configured = properties.getLlm().getEmbeddingModel();
            return (configured == null || configured.isBlank()) ? "text-embedding-3-small" : configured;
        }
        return "local-char-ngram-v1";
    }

    public double[] embed(String text) {
        if (text == null || text.isBlank()) {
            return new double[LOCAL_DIM];
        }
        if (properties.getLlm().hasExternalApiKey()) {
            try {
                double[] remote = callExternalEmbeddingApi(text);
                if (remote != null && remote.length > 0) {
                    return l2Normalize(remote);
                }
            } catch (Exception e) {
                log.warn("External embedding API call failed, falling back to local dense vector: {}", e.getMessage());
            }
        }
        return embedLocally(text);
    }

    public double cosineSimilarity(double[] a, double[] b) {
        if (a == null || b == null || a.length == 0 || b.length == 0) {
            return 0.0;
        }
        int len = Math.min(a.length, b.length);
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < len; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA <= 1e-12 || normB <= 1e-12) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }

    private double[] callExternalEmbeddingApi(String text) {
        String baseUrl = properties.getLlm().getApiBaseUrl();
        String endpoint = baseUrl.endsWith("/") ? baseUrl + "embeddings" : baseUrl + "/embeddings";
        JsonNode root = restClient.post()
                .uri(endpoint)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getLlm().getApiKey().trim())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "model", activeEmbeddingModel(),
                        "input", text
                ))
                .retrieve()
                .body(JsonNode.class);

        if (root == null || !root.has("data") || !root.get("data").isArray() || root.get("data").isEmpty()) {
            return null;
        }
        JsonNode embNode = root.get("data").get(0).get("embedding");
        if (embNode == null || !embNode.isArray()) {
            return null;
        }
        double[] vec = new double[embNode.size()];
        for (int i = 0; i < embNode.size(); i++) {
            vec[i] = embNode.get(i).asDouble();
        }
        return vec;
    }

    /**
     * Deterministic Chinese/English n-gram hashed dense vector (L2-normalized).
     */
    public double[] embedLocally(String rawText) {
        double[] vec = new double[LOCAL_DIM];
        String normalized = rawText.toLowerCase(Locale.ROOT).replace('_', ' ');

        // 1. ASCII word tokens + character 3-grams
        List<String> asciiWords = extractAsciiWords(normalized);
        for (String w : asciiWords) {
            addFeature(vec, "w:" + w, 2.0);
            if (w.length() >= 3) {
                for (int i = 0; i <= w.length() - 3; i++) {
                    addFeature(vec, "g3:" + w.substring(i, i + 3), 0.7);
                }
            }
        }

        // 2. CJK unigrams & bigrams
        StringBuilder cjkSeq = new StringBuilder();
        for (int i = 0; i < normalized.length(); i++) {
            char ch = normalized.charAt(i);
            if (isCjk(ch)) {
                cjkSeq.append(ch);
            } else if (!cjkSeq.isEmpty()) {
                addCjkFeatures(vec, cjkSeq.toString());
                cjkSeq.setLength(0);
            }
        }
        if (!cjkSeq.isEmpty()) {
            addCjkFeatures(vec, cjkSeq.toString());
        }

        return l2Normalize(vec);
    }

    private void addCjkFeatures(double[] vec, String seq) {
        for (int i = 0; i < seq.length(); i++) {
            addFeature(vec, "c1:" + seq.charAt(i), 0.2);
            if (i + 1 < seq.length()) {
                addFeature(vec, "c2:" + seq.substring(i, i + 2), 2.5);
            }
            if (i + 2 < seq.length()) {
                addFeature(vec, "c3:" + seq.substring(i, i + 3), 1.8);
            }
        }
    }

    private static List<String> extractAsciiWords(String text) {
        List<String> words = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')) {
                sb.append(ch);
            } else if (!sb.isEmpty()) {
                words.add(sb.toString());
                sb.setLength(0);
            }
        }
        if (!sb.isEmpty()) {
            words.add(sb.toString());
        }
        return words;
    }

    private static void addFeature(double[] vec, String feature, double weight) {
        byte[] bytes = feature.getBytes(StandardCharsets.UTF_8);
        int h1 = fnv1a32(bytes, 0x811c9dc5);
        int h2 = fnv1a32(bytes, 0x9e3779b9);
        int bucket = Math.floorMod(h1, vec.length);
        double sign = (h2 & 1) == 0 ? 1.0 : -1.0;
        vec[bucket] += sign * weight;
    }

    private static int fnv1a32(byte[] data, int seed) {
        int hash = seed;
        for (byte b : data) {
            hash ^= (b & 0xff);
            hash *= 0x01000193;
        }
        return hash;
    }

    private static boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }

    private static double[] l2Normalize(double[] vec) {
        double sumSq = 0.0;
        for (double v : vec) {
            sumSq += v * v;
        }
        if (sumSq <= 1e-12) {
            return vec;
        }
        double inv = 1.0 / Math.sqrt(sumSq);
        double[] out = new double[vec.length];
        for (int i = 0; i < vec.length; i++) {
            out[i] = vec[i] * inv;
        }
        return out;
    }
}
