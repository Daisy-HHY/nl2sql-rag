package com.gdufe.nl2sql.module.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gdufe.nl2sql.config.Nl2SqlProperties;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedExampleEvidence;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.LlmGenerationOutput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Structured JSON LLM gateway client.
 * Calls OpenAI-compatible /v1/chat/completions when nl2sql.llm.api-key is configured;
 * otherwise uses deterministic local structured provider (local-nl2sql-demo-v1).
 * Never bypasses SqlStaticGuard.
 */
@Component
public class LlmGatewayClient {

    private static final Logger log = LoggerFactory.getLogger(LlmGatewayClient.class);
    private static final String LOCAL_MODEL = "local-nl2sql-demo-v1";
    private static final int MAX_API_RETRIES = 3;

    private final Nl2SqlProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    public LlmGatewayClient(
            Nl2SqlProperties properties,
            ObjectMapper objectMapper,
            RestClient.Builder restClientBuilder
    ) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        int timeoutSec = Math.max(20, properties.getLlm().getTimeoutSeconds());
        SimpleClientHttpRequestFactory rf = new SimpleClientHttpRequestFactory();
        rf.setConnectTimeout(Duration.ofSeconds(15));
        rf.setReadTimeout(Duration.ofSeconds(timeoutSec));
        this.restClient = restClientBuilder.requestFactory(rf).build();
    }

    public LlmGenerationOutput generate(
            String dbCode,
            String question,
            String schemaPromptContext,
            List<RetrievedExampleEvidence> examples,
            int attemptNo,
            String repairFeedback
    ) {
        return generate(dbCode, question, schemaPromptContext, examples, attemptNo, repairFeedback, false);
    }

    public LlmGenerationOutput generate(
            String dbCode,
            String question,
            String schemaPromptContext,
            List<RetrievedExampleEvidence> examples,
            int attemptNo,
            String repairFeedback,
            boolean benchmarkMode
    ) {
        return generate(dbCode, question, schemaPromptContext, examples, attemptNo, repairFeedback, benchmarkMode, null);
    }

    public LlmGenerationOutput generate(
            String dbCode,
            String question,
            String schemaPromptContext,
            List<RetrievedExampleEvidence> examples,
            int attemptNo,
            String repairFeedback,
            boolean benchmarkMode,
            String chatModelOverride
    ) {
        if (properties.getLlm().hasExternalApiKey()) {
            return callExternalChatCompletions(dbCode, question, schemaPromptContext, examples, attemptNo, repairFeedback, benchmarkMode, chatModelOverride);
        }
        return generateLocally(dbCode, question, schemaPromptContext, examples, attemptNo, repairFeedback);
    }

    private LlmGenerationOutput callExternalChatCompletions(
            String dbCode,
            String question,
            String schemaPromptContext,
            List<RetrievedExampleEvidence> examples,
            int attemptNo,
            String repairFeedback,
            boolean benchmarkMode,
            String chatModelOverride
    ) {
        long startNanos = System.nanoTime();
        String systemPrompt = benchmarkMode
                ? """
                You are a precise read-only NL2SQL generator for SQLite.
                Respond ONLY with a single JSON object.
                Choose EXACTLY ONE value for "action": "SQL", "CLARIFY", or "REJECT".
                - When generating a query: {"action":"SQL","sql":"SELECT ...","clarification":"","suggestions":[]}
                - When the question genuinely cannot be answered from the schema: {"action":"CLARIFY","sql":null,"clarification":"reason","suggestions":[]}
                - When asked to modify/delete data: {"action":"REJECT","sql":null,"clarification":"reason","suggestions":[]}
                Rules:
                1. Output a single valid SQLite SELECT query (never INSERT/UPDATE/DELETE/DROP/ALTER/PRAGMA).
                2. Use ONLY tables and columns from the provided Target DB schema context; never copy table/column names from reference few-shot examples.
                3. Return ONLY the exact columns requested by the question, with proper JOIN, WHERE, GROUP BY, ORDER BY, and LIMIT when asked.
                4. If External Evidence is provided, follow its formulas and value mappings strictly.
                """
                : """
                You are a read-only NL2SQL generator for SQLite.
                Respond ONLY with a single JSON object.
                Choose EXACTLY ONE value for "action": "SQL", "CLARIFY", or "REJECT" (never output pipe-separated placeholders).
                - When generating a query: {"action":"SQL","sql":"SELECT ...","clarification":"","suggestions":[]}
                - When a metric or concept (such as "优秀学生") is undefined in Business Rules: {"action":"CLARIFY","sql":null,"clarification":"中文澄清说明","suggestions":["具体可执行的改写建议1","具体可执行的改写建议2"]}
                - When asked to modify/delete data: {"action":"REJECT","sql":null,"clarification":"中文拒绝原因","suggestions":[]}
                Rules:
                1. Never output INSERT/UPDATE/DELETE/DROP/ALTER/PRAGMA.
                2. Use ONLY tables and columns from the provided schema context.
                3. If a subjective metric is undefined and missing from Business Rules, return action="CLARIFY" with sql=null.
                """;

        StringBuilder userPrompt = new StringBuilder();
        userPrompt.append("Target DB: ").append(dbCode).append("\n\n");
        userPrompt.append(schemaPromptContext).append("\n");
        userPrompt.append("User Question: ").append(question).append("\n");
        if (repairFeedback != null && !repairFeedback.isBlank()) {
            userPrompt.append("\nPrevious Attempt #").append(attemptNo - 1)
                    .append(" failed validation/execution. Fix the SQL using this diagnostic:\n")
                    .append(repairFeedback).append("\n");
        }

        String model = (chatModelOverride != null && !chatModelOverride.isBlank())
                ? chatModelOverride.trim()
                : properties.getLlm().getChatModel();
        if (model == null || model.isBlank() || LOCAL_MODEL.equals(model)) {
            model = "gpt-4o-mini";
        }

        String baseUrl = properties.getLlm().getApiBaseUrl();
        String endpoint = baseUrl.endsWith("/") ? baseUrl + "chat/completions" : baseUrl + "/chat/completions";

        String lastErr = "";
        long backoffMs = 1000L;
        for (int retry = 1; retry <= MAX_API_RETRIES; retry++) {
            try {
                JsonNode root = restClient.post()
                        .uri(endpoint)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + properties.getLlm().getApiKey().trim())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of(
                                "model", model,
                                "temperature", properties.getLlm().getTemperature(),
                                "response_format", Map.of("type", "json_object"),
                                "messages", List.of(
                                        Map.of("role", "system", "content", systemPrompt),
                                        Map.of("role", "user", "content", userPrompt.toString())
                                )
                        ))
                        .retrieve()
                        .body(JsonNode.class);

                int latencyMs = elapsedMs(startNanos);
                if (root == null || !root.has("choices") || root.get("choices").isEmpty()) {
                    lastErr = "empty choices in response";
                    if (retry < MAX_API_RETRIES) {
                        sleepQuietly(backoffMs);
                        backoffMs = (long) (backoffMs * 2.5);
                        continue;
                    }
                    return benchmarkMode
                            ? new LlmGenerationOutput("API_ERROR", null, "External LLM returned empty choices", List.of(), model, 0, 0, latencyMs)
                            : new LlmGenerationOutput("CLARIFY", null, "外部模型未返回有效内容，请稍后重试。", List.of(), model, 0, 0, latencyMs);
                }
                String content = root.get("choices").get(0).path("message").path("content").asText("");
                int promptTokens = root.path("usage").path("prompt_tokens").asInt(estimateTokens(systemPrompt + userPrompt));
                int completionTokens = root.path("usage").path("completion_tokens").asInt(estimateTokens(content));
                return parseStructuredOutput(content, model, promptTokens, completionTokens, latencyMs);
            } catch (Exception e) {
                lastErr = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                log.warn("External LLM API attempt {}/{} failed (db={}, benchmarkMode={}): {}",
                        retry, MAX_API_RETRIES, dbCode, benchmarkMode, lastErr);
                if (retry < MAX_API_RETRIES) {
                    sleepQuietly(backoffMs);
                    backoffMs = (long) (backoffMs * 2.5);
                }
            }
        }

        if (benchmarkMode) {
            return new LlmGenerationOutput(
                    "API_ERROR",
                    null,
                    "External LLM API failed after " + MAX_API_RETRIES + " retries: " + lastErr,
                    List.of(),
                    model,
                    0,
                    0,
                    elapsedMs(startNanos)
            );
        }
        log.warn("External LLM API exhausted retries in demo mode, falling back to local structured provider");
        return generateLocally(dbCode, question, schemaPromptContext, examples, attemptNo, repairFeedback);
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Resilient JSON parser for small/medium LLMs (e.g. 7B models) that may copy enum placeholders
     * like "SQL|CLARIFY|REJECT", emit "NEED_CLARIFICATION", or leave sql=null with a clarification message.
     */
    public LlmGenerationOutput parseStructuredOutput(
            String content,
            String model,
            int promptTokens,
            int completionTokens,
            int latencyMs
    ) throws Exception {
        JsonNode parsed = objectMapper.readTree(stripJsonFence(content));
        String rawAction = parsed.hasNonNull("action")
                ? parsed.get("action").asText("")
                : parsed.path("status").asText("");
        String normalizedAction = rawAction.trim().toUpperCase(Locale.ROOT);

        String sql = extractNullableText(parsed, "sql");
        if (sql == null) {
            sql = extractNullableText(parsed, "query");
        }
        String clarification = extractNullableText(parsed, "clarification");
        if (clarification == null) {
            clarification = extractNullableText(parsed, "reason");
        }
        if (clarification == null) {
            clarification = "";
        }

        List<String> suggestions = new ArrayList<>();
        if (parsed.has("suggestions") && parsed.get("suggestions").isArray()) {
            for (JsonNode s : parsed.get("suggestions")) {
                String txt = s.asText("").trim();
                if (!txt.isBlank()) {
                    suggestions.add(txt);
                }
            }
        }

        String finalAction;
        if (sql != null) {
            finalAction = (!normalizedAction.contains("|") && normalizedAction.contains("REJECT"))
                    ? "REJECT"
                    : "SQL";
        } else if (!normalizedAction.contains("|") && normalizedAction.contains("REJECT")) {
            finalAction = "REJECT";
        } else {
            // Whenever sql is null/empty (including placeholder "SQL|CLARIFY|REJECT" or "NEED_CLARIFICATION"),
            // route cleanly to CLARIFY instead of feeding an empty string to JSqlParser 3 times.
            finalAction = "CLARIFY";
            if (clarification.isBlank()) {
                clarification = "模型未生成可执行 SQL，请补充更明确的业务统计口径、过滤条件或时间范围后重新查询。";
            }
        }

        return new LlmGenerationOutput(
                finalAction,
                "SQL".equals(finalAction) ? sql : null,
                clarification,
                suggestions,
                model,
                promptTokens,
                completionTokens,
                latencyMs
        );
    }

    private static String extractNullableText(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        String val = node.get(field).asText("").trim();
        if (val.isBlank() || "null".equalsIgnoreCase(val)) {
            return null;
        }
        return val;
    }

    private LlmGenerationOutput generateLocally(
            String dbCode,
            String question,
            String schemaPromptContext,
            List<RetrievedExampleEvidence> examples,
            int attemptNo,
            String repairFeedback
    ) {
        long startNanos = System.nanoTime();
        String q = question == null ? "" : question.trim();
        int promptTokens = estimateTokens(schemaPromptContext) + estimateTokens(q)
                + (examples == null ? 0 : examples.size() * 48)
                + (repairFeedback == null ? 0 : estimateTokens(repairFeedback));

        // 1. Ambiguous / undefined metric -> CLARIFY
        if (containsAny(q, "优秀学生", "优秀", "最好", "表现好", "优质", "高价值客户")) {
            List<String> suggestions = "order_demo".equalsIgnoreCase(dbCode)
                    ? List.of(
                            "统计各商品类目的有效订单成交总额，按金额降序排列",
                            "统计各区域客户的订单数量和成交总额",
                            "统计 2025 年各月有效订单成交总额变化趋势"
                    )
                    : List.of(
                            "统计各学院在读本科生人数，按人数从高到低排序",
                            "查询近四个学期计算机学院学生选课平均成绩的变化趋势",
                            "统计每门课程的平均成绩与选课学生人数"
                    );
            String clarifyMsg = "当前知识库与业务规则未定义问题中主观指标（如「优秀学生」/「最好」）的量化阈值，系统已停止生成推测性 SQL，请明确筛选标准后重新查询。";
            return new LlmGenerationOutput(
                    "CLARIFY",
                    null,
                    clarifyMsg,
                    suggestions,
                    LOCAL_MODEL,
                    promptTokens,
                    64,
                    elapsedMs(startNanos)
            );
        }

        // 2. Target DB routing: order_demo
        if ("order_demo".equalsIgnoreCase(dbCode)) {
            String sql = generateOrderDemoSql(q);
            return new LlmGenerationOutput("SQL", sql, "", List.of(), LOCAL_MODEL, promptTokens, estimateTokens(sql), elapsedMs(startNanos));
        }

        // 3. Target DB routing: campus_demo
        String sql = generateCampusDemoSql(q, attemptNo, repairFeedback);
        return new LlmGenerationOutput("SQL", sql, "", List.of(), LOCAL_MODEL, promptTokens, estimateTokens(sql), elapsedMs(startNanos));
    }

    private String generateCampusDemoSql(String q, int attemptNo, String repairFeedback) {
        // Trend / average score by semester scenario:
        // Intentionally emits e.grade on Attempt 1 so real SqlStaticGuard catches UNKNOWN_COLUMN,
        // and Attempt 2 repairs to e.score + score IS NOT NULL!
        if (containsAny(q, "平均成绩", "均分", "成绩趋势", "成绩") && containsAny(q, "趋势", "学期", "变化")) {
            String collegeName = extractCollegeName(q);
            if (attemptNo == 1 && (repairFeedback == null || repairFeedback.isBlank())) {
                return """
                        SELECT e.semester, ROUND(AVG(e.grade), 2) AS avg_score, COUNT(e.grade) AS sample_cnt
                        FROM enrollments AS e
                        JOIN students AS s ON e.student_id = s.student_id
                        JOIN colleges AS c ON s.college_id = c.college_id
                        WHERE c.college_name = '%s'
                        GROUP BY e.semester
                        ORDER BY e.semester ASC
                        """.formatted(collegeName).trim();
            }
            return """
                    SELECT e.semester, ROUND(AVG(e.score), 2) AS avg_score, COUNT(e.score) AS sample_cnt
                    FROM enrollments AS e
                    JOIN students AS s ON e.student_id = s.student_id
                    JOIN colleges AS c ON s.college_id = c.college_id
                    WHERE c.college_name = '%s'
                      AND e.score IS NOT NULL
                    GROUP BY e.semester
                    ORDER BY e.semester ASC
                    """.formatted(collegeName).trim();
        }

        if (containsAny(q, "专业") && containsAny(q, "人数", "学生", "研究生", "本科")) {
            String levelFilter = q.contains("研究生") || q.contains("硕士")
                    ? "  AND s.education_level = 'master'\n"
                    : (q.contains("本科") ? "  AND s.education_level = 'undergraduate'\n" : "");
            return ("""
                    SELECT m.major_name, COUNT(*) AS student_count
                    FROM students AS s
                    JOIN majors AS m ON s.major_id = m.major_id
                    WHERE s.student_status = 'enrolled'
                    """ + levelFilter + """
                    GROUP BY m.major_id, m.major_name
                    ORDER BY student_count DESC
                    """).trim();
        }

        if (containsAny(q, "课程", "必修", "选修", "学分")) {
            return """
                    SELECT co.course_name, ROUND(AVG(e.score), 2) AS avg_score, COUNT(DISTINCT e.student_id) AS student_count
                    FROM enrollments AS e
                    JOIN courses AS co ON e.course_id = co.course_id
                    WHERE e.score IS NOT NULL
                    GROUP BY co.course_id, co.course_name
                    ORDER BY avg_score DESC
                    """.trim();
        }

        // Default campus_demo aggregation: undergraduate enrolled students by college
        return """
                SELECT c.college_name, COUNT(*) AS student_count
                FROM students AS s
                JOIN colleges AS c ON s.college_id = c.college_id
                WHERE s.student_status = 'enrolled'
                  AND s.education_level = 'undergraduate'
                GROUP BY c.college_id, c.college_name
                ORDER BY student_count DESC
                """.trim();
    }

    private String generateOrderDemoSql(String q) {
        if (containsAny(q, "趋势", "各月", "按月", "月份", "变化")) {
            return """
                    SELECT SUBSTR(o.order_date, 1, 7) AS order_month, ROUND(SUM(o.total_amount), 2) AS revenue
                    FROM orders AS o
                    WHERE o.order_status IN ('paid', 'shipped')
                    GROUP BY SUBSTR(o.order_date, 1, 7)
                    ORDER BY order_month ASC
                    """.trim();
        }
        if (containsAny(q, "类目", "商品", "品类")) {
            return """
                    SELECT p.category, ROUND(SUM(oi.item_amount), 2) AS revenue, SUM(oi.quantity) AS total_qty
                    FROM orders AS o
                    JOIN order_items AS oi ON o.order_id = oi.order_id
                    JOIN products AS p ON oi.product_id = p.product_id
                    WHERE o.order_status IN ('paid', 'shipped')
                    GROUP BY p.category
                    ORDER BY revenue DESC
                    """.trim();
        }
        return """
                SELECT c.region, COUNT(o.order_id) AS order_count, ROUND(SUM(o.total_amount), 2) AS total_amount
                FROM orders AS o
                JOIN customers AS c ON o.customer_id = c.customer_id
                WHERE o.order_status IN ('paid', 'shipped')
                GROUP BY c.region
                ORDER BY total_amount DESC
                """.trim();
    }

    private static String extractCollegeName(String q) {
        for (String name : List.of("计算机学院", "经济学院", "法学院", "金融学院", "统计与数学学院")) {
            if (q.contains(name)) {
                return name;
            }
        }
        return "计算机学院";
    }

    private static boolean containsAny(String text, String... keywords) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String kw : keywords) {
            if (lower.contains(kw.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private static String stripJsonFence(String content) {
        String trimmed = content == null ? "" : content.trim();
        if (trimmed.startsWith("```")) {
            int firstNl = trimmed.indexOf('\n');
            if (firstNl > 0) {
                trimmed = trimmed.substring(firstNl + 1);
            }
            if (trimmed.endsWith("```")) {
                trimmed = trimmed.substring(0, trimmed.length() - 3);
            }
        }
        return trimmed.trim();
    }

    private static int estimateTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        return Math.max(16, text.length() / 2);
    }

    private static int elapsedMs(long startNanos) {
        return (int) Math.max(2L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
