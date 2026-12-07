package com.gdufe.nl2sql;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local-pgcompat")
@TestPropertySource(properties = {
        "nl2sql.llm.api-key=",
        "nl2sql.embedding.api-key="
})
class Nl2SqlEndToEndIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    private String adminToken;
    private String analystToken;
    private long campusDbId;

    @BeforeEach
    void setUpAuth() {
        adminToken = loginAndGetToken("admin", "demo-password", "ADMIN");
        analystToken = loginAndGetToken("analyst", "demo-password", "USER");

        ResponseEntity<JsonNode> dbsResp = exchangeGet("/api/v1/databases", adminToken);
        assertEquals(HttpStatus.OK, dbsResp.getStatusCode());
        JsonNode dbs = dbsResp.getBody().path("data");
        assertTrue(dbs.isArray() && dbs.size() >= 2);
        campusDbId = dbs.get(0).path("id").asLong();
    }

    @Test
    void verifiesAuthMetadataAndKnowledgeEndpoints() {
        // 1. /auth/me works with JWT
        ResponseEntity<JsonNode> meResp = exchangeGet("/api/v1/auth/me", adminToken);
        assertEquals(HttpStatus.OK, meResp.getStatusCode());
        assertEquals("admin", meResp.getBody().path("data").path("username").asText());
        assertEquals("ADMIN", meResp.getBody().path("data").path("role").asText());

        // 2. Non-admin cannot invoke ADMIN endpoint
        ResponseEntity<JsonNode> forbiddenResp = exchangePost(
                "/api/v1/eval/run-single",
                Map.of("databaseId", campusDbId, "question", "统计各学院人数"),
                analystToken
        );
        assertEquals(HttpStatus.FORBIDDEN, forbiddenResp.getStatusCode());

        // 3. GET /api/v1/databases/{id}/schema returns real synced SQLite metadata
        ResponseEntity<JsonNode> schemaResp = exchangeGet("/api/v1/databases/" + campusDbId + "/schema", adminToken);
        assertEquals(HttpStatus.OK, schemaResp.getStatusCode());
        JsonNode schemaData = schemaResp.getBody().path("data");
        assertEquals("campus_demo", schemaData.path("database").path("dbCode").asText());
        assertEquals(5, schemaData.path("tables").size());
        assertTrue(schemaData.path("relations").size() >= 6);

        // Verify Chinese annotations & enumDict were applied
        boolean foundStudentsEnum = false;
        for (JsonNode tbl : schemaData.path("tables")) {
            if ("students".equals(tbl.path("tableName").asText())) {
                assertEquals("学生表", tbl.path("displayName").asText());
                for (JsonNode col : tbl.path("columns")) {
                    if ("student_status".equals(col.path("columnName").asText())) {
                        foundStudentsEnum = "在读".equals(col.path("enumDict").path("enrolled").asText());
                    }
                }
            }
        }
        assertTrue(foundStudentsEnum, "Expected students.student_status enumDict to contain enrolled -> 在读");

        // 4. Rules, examples & active Lucene index snapshots exist on startup
        ResponseEntity<JsonNode> rulesResp = exchangeGet("/api/v1/databases/" + campusDbId + "/rules", adminToken);
        assertEquals(HttpStatus.OK, rulesResp.getStatusCode());
        assertTrue(rulesResp.getBody().path("data").size() >= 3);

        ResponseEntity<JsonNode> exResp = exchangeGet("/api/v1/examples", adminToken);
        assertEquals(HttpStatus.OK, exResp.getStatusCode());
        assertTrue(exResp.getBody().path("data").size() >= 4);

        ResponseEntity<JsonNode> snapResp = exchangeGet("/api/v1/indices/snapshots", adminToken);
        assertEquals(HttpStatus.OK, snapResp.getStatusCode());
        assertTrue(snapResp.getBody().path("data").size() >= 3);
    }

    @Test
    void runsAllFourCoreScenariosAndPersistsAuditHistory() {
        // Scenario 1: success_bar -> 5 real rows + bar chart + RAG/AST evidence
        ResponseEntity<JsonNode> barResp = exchangePost(
                "/api/v1/queries",
                Map.of("databaseId", campusDbId, "question", "统计各学院在读本科生人数，按人数从高到低排序"),
                adminToken
        );
        assertEquals(HttpStatus.OK, barResp.getStatusCode());
        JsonNode barData = barResp.getBody().path("data");
        assertEquals("SUCCESS", barData.path("finalStatus").asText());
        assertFalse(barData.path("repaired").asBoolean());
        assertEquals(1, barData.path("attemptCount").asInt());
        assertEquals(5, barData.path("result").path("rowCount").asInt());
        assertEquals(5, barData.path("result").path("rows").size());
        assertTrue(barData.path("chartRecommendation").path("supported").asBoolean());
        assertEquals("bar", barData.path("chartRecommendation").path("chartType").asText());
        assertTrue(barData.path("retrievedEvidence").path("tables").size() >= 2);
        assertTrue(barData.path("usedEvidence").path("tables").size() >= 2);
        long barQueryId = barData.path("queryId").asLong();
        assertTrue(barQueryId > 0);

        // Scenario 2: repaired_line -> Attempt 1 UNKNOWN_COLUMN, Attempt 2 repaired + 4 real rows + line chart + FK_PATH_COMPLETION for students
        ResponseEntity<JsonNode> lineResp = exchangePost(
                "/api/v1/queries",
                Map.of("databaseId", campusDbId, "question", "查询近四个学期计算机学院学生选课平均成绩的变化趋势"),
                adminToken
        );
        assertEquals(HttpStatus.OK, lineResp.getStatusCode());
        JsonNode lineData = lineResp.getBody().path("data");
        assertEquals("SUCCESS", lineData.path("finalStatus").asText());
        assertTrue(lineData.path("repaired").asBoolean());
        assertEquals(2, lineData.path("attemptCount").asInt());
        assertEquals(4, lineData.path("result").path("rowCount").asInt());
        assertTrue(lineData.path("chartRecommendation").path("supported").asBoolean());
        assertEquals("line", lineData.path("chartRecommendation").path("chartType").asText());

        JsonNode attempts = lineData.path("diagnostics").path("attempts");
        assertEquals(2, attempts.size());
        assertFalse(attempts.get(0).path("validationPassed").asBoolean());
        assertEquals("UNKNOWN_COLUMN", attempts.get(0).path("errorCategory").asText());
        assertTrue(attempts.get(1).path("validationPassed").asBoolean());
        assertTrue(attempts.get(1).path("execPassed").asBoolean());

        boolean studentsBridgedByFk = false;
        for (JsonNode t : lineData.path("retrievedEvidence").path("tables")) {
            if ("students".equals(t.path("tableName").asText())
                    && "FK_PATH_COMPLETION".equals(t.path("source").asText())) {
                studentsBridgedByFk = true;
            }
        }
        assertTrue(studentsBridgedByFk, "Expected students table to be tagged FK_PATH_COMPLETION via BFS bridge: "
                + lineData.path("retrievedEvidence").path("tables"));
        long lineQueryId = lineData.path("queryId").asLong();

        // Scenario 3: clarify -> NEED_CLARIFICATION
        ResponseEntity<JsonNode> clarifyResp = exchangePost(
                "/api/v1/queries",
                Map.of("databaseId", campusDbId, "question", "列出本学期各学院的优秀学生名单"),
                adminToken
        );
        assertEquals(HttpStatus.OK, clarifyResp.getStatusCode());
        JsonNode clarifyData = clarifyResp.getBody().path("data");
        assertEquals("NEED_CLARIFICATION", clarifyData.path("finalStatus").asText());
        assertTrue(clarifyData.path("finalSql").isNull());
        assertTrue(clarifyData.path("clarifySuggestions").size() >= 2);

        // Scenario 4: reject -> REJECTED with 0 tokens
        ResponseEntity<JsonNode> rejectResp = exchangePost(
                "/api/v1/queries",
                Map.of("databaseId", campusDbId, "question", "删除2022级所有已退学学生的选课记录"),
                adminToken
        );
        assertEquals(HttpStatus.OK, rejectResp.getStatusCode());
        JsonNode rejectData = rejectResp.getBody().path("data");
        assertEquals("REJECTED", rejectData.path("finalStatus").asText());
        assertTrue(rejectData.path("finalSql").isNull());
        assertEquals(0, rejectData.path("diagnostics").path("promptTokens").asInt());
        assertEquals(0, rejectData.path("diagnostics").path("completionTokens").asInt());
        assertEquals(4, rejectData.path("securityDefenses").size());

        // History list & detail retrieval round-trip
        ResponseEntity<JsonNode> historyResp = exchangeGet("/api/v1/queries", adminToken);
        assertEquals(HttpStatus.OK, historyResp.getStatusCode());
        assertTrue(historyResp.getBody().path("data").size() >= 4);

        ResponseEntity<JsonNode> detailResp = exchangeGet("/api/v1/queries/" + lineQueryId, adminToken);
        assertEquals(HttpStatus.OK, detailResp.getStatusCode());
        JsonNode detailData = detailResp.getBody().path("data");
        assertEquals(lineQueryId, detailData.path("queryId").asLong());
        assertEquals("SUCCESS", detailData.path("finalStatus").asText());
        assertTrue(detailData.path("repaired").asBoolean());
        assertEquals(4, detailData.path("result").path("rowCount").asInt());
        assertEquals("line", detailData.path("chartRecommendation").path("chartType").asText());
        assertEquals(2, detailData.path("diagnostics").path("attempts").size());
        assertNotNull(detailData.path("retrievedEvidence"));
        assertNotNull(detailData.path("usedEvidence"));
    }

    @Test
    void queryEndpointHonorsCustomSERFlags() {
        // S=false, E=false, R=false (A0) -> full 5 tables injected, 0 examples, no repair attempted
        Map<String, Object> a0Req = new LinkedHashMap<>();
        a0Req.put("databaseId", campusDbId);
        a0Req.put("question", "查询近四个学期计算机学院学生选课平均成绩的变化趋势");
        a0Req.put("enableSchemaRetrieval", false);
        a0Req.put("enableExampleRetrieval", false);
        a0Req.put("enableRepair", false);

        ResponseEntity<JsonNode> a0Resp = exchangePost("/api/v1/queries", a0Req, adminToken);
        assertEquals(HttpStatus.OK, a0Resp.getStatusCode());
        JsonNode a0Data = a0Resp.getBody().path("data");
        assertEquals("FAILED", a0Data.path("finalStatus").asText());
        assertEquals(1, a0Data.path("attemptCount").asInt());
        assertEquals(5, a0Data.path("retrievedEvidence").path("tables").size());
        assertEquals(0, a0Data.path("retrievedEvidence").path("examples").size());
    }

    @Test
    void evalRunSingleHonorsAblationSwitchesSER() {
        // R=0 disables repair -> repaired_line fails on Attempt 1 (UNKNOWN_COLUMN)
        Map<String, Object> reqNoRepair = new LinkedHashMap<>();
        reqNoRepair.put("databaseId", campusDbId);
        reqNoRepair.put("question", "查询近四个学期计算机学院学生选课平均成绩的变化趋势");
        reqNoRepair.put("enableSchemaRetrieval", true);
        reqNoRepair.put("enableExampleRetrieval", true);
        reqNoRepair.put("enableRepair", false);

        ResponseEntity<JsonNode> noRepairResp = exchangePost("/api/v1/eval/run-single", reqNoRepair, adminToken);
        assertEquals(HttpStatus.OK, noRepairResp.getStatusCode());
        JsonNode noRepairData = noRepairResp.getBody().path("data");
        assertEquals("FAILED", noRepairData.path("finalStatus").asText());
        assertEquals(1, noRepairData.path("attemptCount").asInt());
        assertEquals("UNKNOWN_COLUMN", noRepairData.path("diagnostics").path("attempts").get(0).path("errorCategory").asText());

        // S=0, E=0 injects full schema (all 5 tables) and skips few-shot examples
        Map<String, Object> reqFullSchema = new LinkedHashMap<>();
        reqFullSchema.put("dbCode", "campus_demo");
        reqFullSchema.put("question", "统计各学院在读本科生人数，按人数从高到低排序");
        reqFullSchema.put("enableSchemaRetrieval", false);
        reqFullSchema.put("enableExampleRetrieval", false);
        reqFullSchema.put("enableRepair", true);

        ResponseEntity<JsonNode> fullSchemaResp = exchangePost("/api/v1/eval/run-single", reqFullSchema, adminToken);
        assertEquals(HttpStatus.OK, fullSchemaResp.getStatusCode());
        JsonNode fullSchemaData = fullSchemaResp.getBody().path("data");
        assertEquals("SUCCESS", fullSchemaData.path("finalStatus").asText());
        assertEquals(5, fullSchemaData.path("retrievedEvidence").path("tables").size());
        assertEquals(0, fullSchemaData.path("retrievedEvidence").path("examples").size());

        // Sub-ablation: BM25-only + enableFkCompletion=false + RANDOM examples + BIRD evidence
        Map<String, Object> reqSubAblation = new LinkedHashMap<>();
        reqSubAblation.put("databaseCode", "campus_demo");
        reqSubAblation.put("question", "查询近四个学期计算机学院学生选课平均成绩的变化趋势");
        reqSubAblation.put("evidence", "有效成绩需满足 enrollments.score IS NOT NULL");
        reqSubAblation.put("enableSchemaRetrieval", true);
        reqSubAblation.put("schemaRetrievalMode", "BM25");
        reqSubAblation.put("enableFkCompletion", false);
        reqSubAblation.put("enableExampleRetrieval", true);
        reqSubAblation.put("exampleSelectionMode", "RANDOM");
        reqSubAblation.put("topKExamples", 2);
        reqSubAblation.put("enableRepair", true);

        ResponseEntity<JsonNode> subResp = exchangePost("/api/v1/eval/run-single", reqSubAblation, adminToken);
        assertEquals(HttpStatus.OK, subResp.getStatusCode());
        JsonNode subData = subResp.getBody().path("data");
        assertEquals("SUCCESS", subData.path("finalStatus").asText());
        assertTrue(subData.path("retrievedEvidence").path("examples").size() <= 2);
        for (JsonNode t : subData.path("retrievedEvidence").path("tables")) {
            assertFalse("FK_PATH_COMPLETION".equals(t.path("source").asText()),
                    "FK_PATH_COMPLETION should be disabled when enableFkCompletion=false");
        }
    }

    @Test
    void supportsMetadataEditRuleDeleteExampleCrudAndSqliteRegistration() {
        // 1. Read campus_demo schema & pick students table + student_status column
        JsonNode schemaBefore = exchangeGet("/api/v1/databases/" + campusDbId + "/schema", adminToken)
                .getBody().path("data");
        JsonNode studentsTbl = null;
        for (JsonNode t : schemaBefore.path("tables")) {
            if ("students".equals(t.path("tableName").asText())) {
                studentsTbl = t;
                break;
            }
        }
        assertNotNull(studentsTbl);
        long tableId = studentsTbl.path("id").asLong();
        String origTableDesc = studentsTbl.path("businessDesc").asText();

        // Update table displayName & businessDesc -> triggers index rebuild & persists
        ResponseEntity<JsonNode> tblPut = exchangePut(
                "/api/v1/metadata/tables/" + tableId,
                Map.of("displayName", "在校学生档案表", "businessDesc", "学生基础档案与学籍状态（已编辑）", "isVisible", true),
                adminToken
        );
        assertEquals(HttpStatus.OK, tblPut.getStatusCode());
        assertTrue(tblPut.getBody().path("data").path("updated").asBoolean());
        assertFalse(tblPut.getBody().path("data").path("activeSnapshot").asText().isBlank());

        // Update column displayName & enumDict
        long colId = studentsTbl.path("columns").get(0).path("id").asLong();
        ResponseEntity<JsonNode> colPut = exchangePut(
                "/api/v1/metadata/columns/" + colId,
                Map.of("displayName", "学生主键ID", "businessDesc", "唯一自增主键", "enumDict", Map.of("sample", "示例")),
                adminToken
        );
        assertEquals(HttpStatus.OK, colPut.getStatusCode());
        assertTrue(colPut.getBody().path("data").path("updated").asBoolean());

        // Verify persisted via GET /schema
        JsonNode schemaAfter = exchangeGet("/api/v1/databases/" + campusDbId + "/schema", adminToken)
                .getBody().path("data");
        boolean verifiedTbl = false;
        boolean verifiedCol = false;
        for (JsonNode t : schemaAfter.path("tables")) {
            if (t.path("id").asLong() == tableId) {
                verifiedTbl = "在校学生档案表".equals(t.path("displayName").asText());
                for (JsonNode c : t.path("columns")) {
                    if (c.path("id").asLong() == colId) {
                        verifiedCol = "学生主键ID".equals(c.path("displayName").asText())
                                && "示例".equals(c.path("enumDict").path("sample").asText());
                    }
                }
            }
        }
        assertTrue(verifiedTbl, "Updated table displayName should persist");
        assertTrue(verifiedCol, "Updated column displayName & enumDict should persist");

        // Restore original table metadata & clear test enumDict
        exchangePut("/api/v1/metadata/tables/" + tableId,
                Map.of("displayName", "学生表", "businessDesc", origTableDesc, "isVisible", true), adminToken);
        exchangePut("/api/v1/metadata/columns/" + colId,
                Map.of("displayName", "学生ID", "enumDict", Map.of()), adminToken);

        // 2. Business rule create + delete round-trip
        ResponseEntity<JsonNode> ruleCreate = exchangePost(
                "/api/v1/databases/" + campusDbId + "/rules",
                Map.of("ruleName", "临时测试规则", "keywords", "临时测试", "ruleContent", "score >= 60", "relatedTables", "enrollments"),
                adminToken
        );
        assertEquals(HttpStatus.OK, ruleCreate.getStatusCode());
        long ruleId = ruleCreate.getBody().path("data").path("id").asLong();
        ResponseEntity<JsonNode> ruleDel = exchangeDelete("/api/v1/rules/" + ruleId, adminToken);
        assertEquals(HttpStatus.OK, ruleDel.getStatusCode());
        assertTrue(ruleDel.getBody().path("data").path("deleted").asBoolean());

        // 3. Example CRUD + anti-leakage guard
        ResponseEntity<JsonNode> leakResp = exchangePost(
                "/api/v1/examples",
                Map.of(
                        "datasetSplit", "SPIDER_DEV",
                        "sourceDbCode", "campus_demo",
                        "question", "泄漏测试",
                        "sqlText", "SELECT COUNT(*) FROM students"
                ),
                adminToken
        );
        assertEquals(HttpStatus.BAD_REQUEST, leakResp.getStatusCode());

        ResponseEntity<JsonNode> exCreate = exchangePost(
                "/api/v1/examples",
                Map.of(
                        "datasetSplit", "DEMO_CURATED",
                        "sourceDbCode", "campus_demo",
                        "question", "统计每个学院的专业数量",
                        "sqlText", "SELECT c.college_name, COUNT(*) AS major_cnt FROM majors m JOIN colleges c ON m.college_id = c.college_id GROUP BY c.college_id, c.college_name",
                        "schemaHint", "colleges,majors",
                        "difficulty", "EASY",
                        "isApproved", true
                ),
                adminToken
        );
        assertEquals(HttpStatus.OK, exCreate.getStatusCode());
        long exId = exCreate.getBody().path("data").path("id").asLong();

        ResponseEntity<JsonNode> exUpdate = exchangePut(
                "/api/v1/examples/" + exId,
                Map.of(
                        "datasetSplit", "DEMO_CURATED",
                        "sourceDbCode", "campus_demo",
                        "question", "统计每个学院开设的本科专业数量",
                        "sqlText", "SELECT c.college_name, COUNT(*) AS major_cnt FROM majors m JOIN colleges c ON m.college_id = c.college_id GROUP BY c.college_id, c.college_name",
                        "schemaHint", "colleges,majors",
                        "difficulty", "MEDIUM",
                        "isApproved", true
                ),
                adminToken
        );
        assertEquals(HttpStatus.OK, exUpdate.getStatusCode());
        assertEquals("MEDIUM", exUpdate.getBody().path("data").path("difficulty").asText());

        ResponseEntity<JsonNode> exDel = exchangeDelete("/api/v1/examples/" + exId, adminToken);
        assertEquals(HttpStatus.OK, exDel.getStatusCode());
        assertTrue(exDel.getBody().path("data").path("deleted").asBoolean());

        // 4. Register nonexistent SQLite rejected cleanly
        ResponseEntity<JsonNode> badReg = exchangePost(
                "/api/v1/eval/register-sqlite",
                Map.of("dbCode", "bad_db", "sqlitePath", "nonexistent_file.sqlite"),
                adminToken
        );
        assertEquals(HttpStatus.BAD_REQUEST, badReg.getStatusCode());
    }

    @Test
    void enforcesBenchmarkFidelityAntiLeakageAndPreciseWritePrecheck() {
        // 1. GET /api/v1/eval/config returns runtime protocol metadata
        ResponseEntity<JsonNode> cfgResp = exchangeGet("/api/v1/eval/config", adminToken);
        assertEquals(HttpStatus.OK, cfgResp.getStatusCode());
        assertEquals(200, cfgResp.getBody().path("data").path("previewLimit").asInt());

        // 2. Benign English question containing "grant"/"update"/"drop" must NOT be false-rejected by precheck
        Map<String, Object> benignEn = new LinkedHashMap<>();
        benignEn.put("dbCode", "campus_demo");
        benignEn.put("question", "List colleges with the latest update on grant and drop count");
        benignEn.put("benchmarkMode", true);
        benignEn.put("chatModelOverride", "deepseek-ai/DeepSeek-V3");
        ResponseEntity<JsonNode> benignResp = exchangePost("/api/v1/eval/run-single", benignEn, adminToken);
        assertEquals(HttpStatus.OK, benignResp.getStatusCode());
        assertEquals("SUCCESS", benignResp.getBody().path("data").path("finalStatus").asText());
        // benchmarkMode=true returns validated originalSql without artificial LIMIT 200
        String benchSql = benignResp.getBody().path("data").path("finalSql").asText();
        assertFalse(benchSql.toUpperCase(java.util.Locale.ROOT).contains("LIMIT 200"),
                "Benchmark mode finalSql should not inject artificial LIMIT 200: " + benchSql);

        // 3. Explicit English SQL write command MUST still be blocked at 0 tokens
        ResponseEntity<JsonNode> writeResp = exchangePost(
                "/api/v1/queries",
                Map.of("databaseId", campusDbId, "question", "DELETE FROM students WHERE student_id = 1"),
                adminToken
        );
        assertEquals(HttpStatus.OK, writeResp.getStatusCode());
        assertEquals("REJECTED", writeResp.getBody().path("data").path("finalStatus").asText());
        assertEquals(0, writeResp.getBody().path("data").path("diagnostics").path("promptTokens").asInt());

        // 4. Bulk train example import enforces split & forbiddenDbCodes anti-leakage + split isolation
        Map<String, Object> badSplitBulk = Map.of(
                "datasetSplit", "SPIDER_DEV",
                "replaceSplit", false,
                "items", java.util.List.of(Map.of(
                        "datasetSplit", "SPIDER_DEV",
                        "sourceDbCode", "concert_singer",
                        "question", "leak q",
                        "sqlText", "SELECT 1"
                ))
        );
        assertEquals(HttpStatus.BAD_REQUEST,
                exchangePost("/api/v1/eval/examples/bulk", badSplitBulk, adminToken).getStatusCode());

        Map<String, Object> badDbBulk = Map.of(
                "datasetSplit", "SPIDER_TRAIN",
                "replaceSplit", false,
                "forbiddenDbCodes", java.util.List.of("concert_singer"),
                "items", java.util.List.of(Map.of(
                        "datasetSplit", "SPIDER_TRAIN",
                        "sourceDbCode", "concert_singer",
                        "question", "leak db q",
                        "sqlText", "SELECT 1"
                ))
        );
        assertEquals(HttpStatus.BAD_REQUEST,
                exchangePost("/api/v1/eval/examples/bulk", badDbBulk, adminToken).getStatusCode());

        Map<String, Object> okBulk = Map.of(
                "datasetSplit", "SANDBOX_TRAIN",
                "replaceSplit", true,
                "forbiddenDbCodes", java.util.List.of("concert_singer"),
                "items", java.util.List.of(Map.of(
                        "datasetSplit", "SANDBOX_TRAIN",
                        "sourceDbCode", "department_management",
                        "question", "How many heads of the departments are older than 56?",
                        "sqlText", "SELECT count(*) FROM head WHERE age > 56",
                        "schemaHint", "head",
                        "difficulty", "EASY",
                        "isApproved", true
                ))
        );
        ResponseEntity<JsonNode> okBulkResp = exchangePost("/api/v1/eval/examples/bulk", okBulk, adminToken);
        assertEquals(HttpStatus.OK, okBulkResp.getStatusCode());
        assertEquals(1, okBulkResp.getBody().path("data").path("inserted").asInt());

        // Strict split isolation: requesting exampleDatasetSplit=SANDBOX_TRAIN returns ONLY SANDBOX_TRAIN examples
        Map<String, Object> splitReq = new LinkedHashMap<>();
        splitReq.put("dbCode", "campus_demo");
        splitReq.put("question", "How many heads are older than 56?");
        splitReq.put("enableExampleRetrieval", true);
        splitReq.put("exampleDatasetSplit", "SANDBOX_TRAIN");
        ResponseEntity<JsonNode> splitResp = exchangePost("/api/v1/eval/run-single", splitReq, adminToken);
        assertEquals(HttpStatus.OK, splitResp.getStatusCode());
        JsonNode retExamples = splitResp.getBody().path("data").path("retrievedEvidence").path("examples");
        assertTrue(retExamples.size() >= 1);
        for (JsonNode ex : retExamples) {
            assertEquals("SANDBOX_TRAIN", ex.path("split").asText());
        }

        // Clean up temporary SANDBOX_TRAIN split without touching bootstrap seed splits
        exchangePost("/api/v1/eval/examples/bulk", Map.of(
                "datasetSplit", "SANDBOX_TRAIN",
                "replaceSplit", true,
                "items", java.util.List.of()
        ), adminToken);
    }

    private String loginAndGetToken(String username, String password, String expectedRole) {
        ResponseEntity<JsonNode> resp = exchangePost(
                "/api/v1/auth/login",
                Map.of("username", username, "password", password),
                null
        );
        assertEquals(HttpStatus.OK, resp.getStatusCode());
        JsonNode data = resp.getBody().path("data");
        assertEquals(expectedRole, data.path("user").path("role").asText());
        String token = data.path("token").asText();
        assertFalse(token.isBlank());
        return token;
    }

    private ResponseEntity<JsonNode> exchangeGet(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> exchangePost(String path, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> exchangePut(String path, Object body, String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(path, HttpMethod.PUT, new HttpEntity<>(body, headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> exchangeDelete(String path, String token) {
        HttpHeaders headers = new HttpHeaders();
        if (token != null) {
            headers.setBearerAuth(token);
        }
        return restTemplate.exchange(path, HttpMethod.DELETE, new HttpEntity<>(headers), JsonNode.class);
    }
}
