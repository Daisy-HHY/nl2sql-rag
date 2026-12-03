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

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local-pgcompat")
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
}
