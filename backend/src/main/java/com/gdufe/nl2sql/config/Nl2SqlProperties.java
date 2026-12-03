package com.gdufe.nl2sql.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "nl2sql")
public class Nl2SqlProperties {

    private Guard guard = new Guard();
    private Demo demo = new Demo();
    private Auth auth = new Auth();
    private Llm llm = new Llm();

    public Guard getGuard() {
        return guard;
    }

    public void setGuard(Guard guard) {
        this.guard = guard;
    }

    public Demo getDemo() {
        return demo;
    }

    public void setDemo(Demo demo) {
        this.demo = demo;
    }

    public Auth getAuth() {
        return auth;
    }

    public void setAuth(Auth auth) {
        this.auth = auth;
    }

    public Llm getLlm() {
        return llm;
    }

    public void setLlm(Llm llm) {
        this.llm = llm;
    }

    public static class Guard {
        private int previewLimit = 200;
        private int queryTimeoutSeconds = 5;
        private boolean blockCartesian = true;

        public int getPreviewLimit() { return previewLimit; }
        public void setPreviewLimit(int previewLimit) { this.previewLimit = previewLimit; }
        public int getQueryTimeoutSeconds() { return queryTimeoutSeconds; }
        public void setQueryTimeoutSeconds(int queryTimeoutSeconds) { this.queryTimeoutSeconds = queryTimeoutSeconds; }
        public boolean isBlockCartesian() { return blockCartesian; }
        public void setBlockCartesian(boolean blockCartesian) { this.blockCartesian = blockCartesian; }
    }

    public static class Demo {
        private String dataDir = "./data";

        public String getDataDir() { return dataDir; }
        public void setDataDir(String dataDir) { this.dataDir = dataDir; }
    }

    public static class Auth {
        private String jwtSecret = "gdufe-nl2sql-rag-jwt-secret-key-2026-change-in-prod";
        private long ttlSeconds = 86400;

        public String getJwtSecret() { return jwtSecret; }
        public void setJwtSecret(String jwtSecret) { this.jwtSecret = jwtSecret; }
        public long getTtlSeconds() { return ttlSeconds; }
        public void setTtlSeconds(long ttlSeconds) { this.ttlSeconds = ttlSeconds; }
    }

    public static class Llm {
        private String apiBaseUrl = "https://api.openai.com/v1";
        private String apiKey = "";
        private String chatModel = "local-nl2sql-demo-v1";
        private String embeddingModel = "local-char-ngram-v1";
        private double temperature = 0.0;
        private int timeoutSeconds = 20;

        public String getApiBaseUrl() { return apiBaseUrl; }
        public void setApiBaseUrl(String apiBaseUrl) { this.apiBaseUrl = apiBaseUrl; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String apiKey) { this.apiKey = apiKey; }
        public String getChatModel() { return chatModel; }
        public void setChatModel(String chatModel) { this.chatModel = chatModel; }
        public String getEmbeddingModel() { return embeddingModel; }
        public void setEmbeddingModel(String embeddingModel) { this.embeddingModel = embeddingModel; }
        public double getTemperature() { return temperature; }
        public void setTemperature(double temperature) { this.temperature = temperature; }
        public int getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }

        public boolean hasExternalApiKey() {
            return apiKey != null && !apiKey.isBlank();
        }
    }
}
