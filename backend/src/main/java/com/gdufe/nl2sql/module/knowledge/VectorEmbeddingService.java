package com.gdufe.nl2sql.module.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gdufe.nl2sql.config.Nl2SqlProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * L2-normalized dense vector embedding service with in-memory + disk caching and batch API support.
 * Calls OpenAI-compatible /v1/embeddings when nl2sql.llm.api-key is configured;
 * otherwise computes deterministic Chinese/English n-gram hashed dense vectors locally.
 */
@Service
public class VectorEmbeddingService {

    private static final Logger log = LoggerFactory.getLogger(VectorEmbeddingService.class);
    private static final int LOCAL_DIM = 2048;
    private static final int BATCH_SIZE = 32;
    private static final int MAX_RETRIES = 3;

    private final Nl2SqlProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;
    private final Map<String, double[]> memoryCache = new ConcurrentHashMap<>();
    private final Object diskCacheLock = new Object();
    private volatile String loadedCacheModel = null;

    public VectorEmbeddingService(
            Nl2SqlProperties properties,
            ObjectMapper objectMapper,
            RestClient.Builder restClientBuilder
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        int timeoutSec = Math.max(15, properties.getLlm().getTimeoutSeconds());
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(15));
        rf.setReadTimeout(Duration.ofSeconds(timeoutSec));
        this.restClient = restClientBuilder.requestFactory(rf).build();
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
        if (!properties.getLlm().hasExternalApiKey()) {
            return embedLocally(text);
        }
        ensureDiskCacheLoaded();
        String cacheKey = sha256(activeEmbeddingModel() + "\0" + text);
        double[] cached = memoryCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        List<double[]> batch = embedBatch(List.of(text));
        return batch.isEmpty() ? embedLocally(text) : batch.get(0);
    }

    public List<double[]> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        if (!properties.getLlm().hasExternalApiKey()) {
            List<double[]> local = new ArrayList<>(texts.size());
            for (String t : texts) {
                local.add((t == null || t.isBlank()) ? new double[LOCAL_DIM] : embedLocally(t));
            }
            return local;
        }

        ensureDiskCacheLoaded();
        String model = activeEmbeddingModel();
        List<String> keys = new ArrayList<>(texts.size());
        Map<String, String> missingKeyToText = new LinkedHashMap<>();

        for (String t : texts) {
            if (t == null || t.isBlank()) {
                keys.add(null);
            } else {
                String k = sha256(model + "\0" + t);
                keys.add(k);
                if (!memoryCache.containsKey(k)) {
                    missingKeyToText.putIfAbsent(k, t);
                }
            }
        }

        if (!missingKeyToText.isEmpty()) {
            List<Map.Entry<String, String>> missingEntries = new ArrayList<>(missingKeyToText.entrySet());
            Map<String, double[]> newlyComputed = new LinkedHashMap<>();
            for (int start = 0; start < missingEntries.size(); start += BATCH_SIZE) {
                int end = Math.min(start + BATCH_SIZE, missingEntries.size());
                List<Map.Entry<String, String>> chunk = missingEntries.subList(start, end);
                List<String> chunkInputs = chunk.stream().map(e -> truncateForEmbedding(e.getValue())).toList();
                List<double[]> vecs = callExternalEmbeddingBatchWithRetry(chunkInputs);
                if (vecs != null && vecs.size() == chunk.size()) {
                    for (int i = 0; i < chunk.size(); i++) {
                        double[] norm = l2Normalize(vecs.get(i));
                        String key = chunk.get(i).getKey();
                        memoryCache.put(key, norm);
                        newlyComputed.put(key, norm);
                    }
                } else {
                    for (Map.Entry<String, String> entry : chunk) {
                        double[] single = callExternalEmbeddingSingleWithRetry(truncateForEmbedding(entry.getValue()));
                        if (single != null && single.length > 0) {
                            double[] norm = l2Normalize(single);
                            memoryCache.put(entry.getKey(), norm);
                            newlyComputed.put(entry.getKey(), norm);
                        }
                    }
                }
            }
            appendDiskCache(newlyComputed);
        }

        List<double[]> results = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            String k = keys.get(i);
            if (k == null) {
                results.add(new double[LOCAL_DIM]);
            } else {
                double[] v = memoryCache.get(k);
                results.add(v != null ? v : embedLocally(texts.get(i)));
            }
        }
        return results;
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

    private List<double[]> callExternalEmbeddingBatchWithRetry(List<String> inputs) {
        long backoffMs = 1000L;
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            try {
                List<double[]> result = callExternalEmbeddingBatch(inputs);
                if (result != null && result.size() == inputs.size()) {
                    return result;
                }
            } catch (Exception e) {
                log.warn("External embedding batch attempt {}/{} failed (size={}): {}", attempt, MAX_RETRIES, inputs.size(), e.getMessage());
            }
            if (attempt < MAX_RETRIES) {
                sleepQuietly(backoffMs);
                backoffMs = (long) (backoffMs * 2.5);
            }
        }
        return null;
    }

    private double[] callExternalEmbeddingSingleWithRetry(String text) {
        List<double[]> res = callExternalEmbeddingBatchWithRetry(List.of(text));
        return (res == null || res.isEmpty()) ? null : res.get(0);
    }

    private List<double[]> callExternalEmbeddingBatch(List<String> inputs) {
        String baseUrl = properties.getLlm().getApiBaseUrl();
        String endpoint = baseUrl.endsWith("/") ? baseUrl + "embeddings" : baseUrl + "/embeddings";
        JsonNode root = restClient.post()
                .uri(endpoint)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getLlm().getApiKey().trim())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "model", activeEmbeddingModel(),
                        "input", inputs
                ))
                .retrieve()
                .body(JsonNode.class);

        if (root == null || !root.has("data") || !root.get("data").isArray() || root.get("data").size() != inputs.size()) {
            return null;
        }
        double[][] ordered = new double[inputs.size()][];
        int fallbackIdx = 0;
        for (JsonNode item : root.get("data")) {
            int idx = item.has("index") ? item.get("index").asInt(fallbackIdx) : fallbackIdx;
            fallbackIdx++;
            JsonNode embNode = item.get("embedding");
            if (embNode == null || !embNode.isArray() || idx < 0 || idx >= inputs.size()) {
                return null;
            }
            double[] vec = new double[embNode.size()];
            for (int i = 0; i < embNode.size(); i++) {
                vec[i] = embNode.get(i).asDouble();
            }
            ordered[idx] = vec;
        }
        List<double[]> out = new ArrayList<>(inputs.size());
        for (double[] vec : ordered) {
            if (vec == null) {
                return null;
            }
            out.add(vec);
        }
        return out;
    }

    private void ensureDiskCacheLoaded() {
        String model = activeEmbeddingModel();
        if (model.equals(loadedCacheModel)) {
            return;
        }
        synchronized (diskCacheLock) {
            if (model.equals(loadedCacheModel)) {
                return;
            }
            Path cacheFile = diskCachePath(model);
            if (Files.isRegularFile(cacheFile)) {
                int count = 0;
                try (BufferedReader br = Files.newBufferedReader(cacheFile, StandardCharsets.UTF_8)) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.isBlank()) {
                            continue;
                        }
                        JsonNode node = objectMapper.readTree(line);
                        String k = node.path("k").asText("");
                        JsonNode arr = node.path("v");
                        if (!k.isBlank() && arr.isArray() && !arr.isEmpty()) {
                            double[] vec = new double[arr.size()];
                            for (int i = 0; i < arr.size(); i++) {
                                vec[i] = arr.get(i).asDouble();
                            }
                            memoryCache.putIfAbsent(k, vec);
                            count++;
                        }
                    }
                    log.info("Loaded {} cached embeddings from {}", count, cacheFile);
                } catch (Exception e) {
                    log.warn("Failed reading embedding disk cache {}: {}", cacheFile, e.getMessage());
                }
            }
            loadedCacheModel = model;
        }
    }

    private void appendDiskCache(Map<String, double[]> newlyComputed) {
        if (newlyComputed == null || newlyComputed.isEmpty()) {
            return;
        }
        synchronized (diskCacheLock) {
            Path cacheFile = diskCachePath(activeEmbeddingModel());
            try {
                Path parent = cacheFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try (BufferedWriter bw = Files.newBufferedWriter(
                        cacheFile,
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND
                )) {
                    for (Map.Entry<String, double[]> e : newlyComputed.entrySet()) {
                        bw.write(objectMapper.writeValueAsString(Map.of("k", e.getKey(), "v", e.getValue())));
                        bw.newLine();
                    }
                }
            } catch (IOException e) {
                log.warn("Failed appending embedding disk cache {}: {}", cacheFile, e.getMessage());
            }
        }
    }

    private Path diskCachePath(String model) {
        String safeModel = model.replaceAll("[^A-Za-z0-9._-]+", "_");
        return Path.of(properties.getDemo().getDataDir(), "embedding_cache_" + safeModel + ".jsonl");
    }

    private static String truncateForEmbedding(String text) {
        if (text == null) {
            return "";
        }
        String trimmed = text.trim();
        return trimmed.length() > 3500 ? trimmed.substring(0, 3500) : trimmed;
    }

    private static String sha256(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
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
