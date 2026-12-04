package com.gdufe.nl2sql;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gdufe.nl2sql.config.Nl2SqlProperties;
import com.gdufe.nl2sql.module.executor.ExecutorModels.ExecutionOutcome;
import com.gdufe.nl2sql.module.executor.ExecutorModels.SqliteTarget;
import com.gdufe.nl2sql.module.executor.ReadOnlySqliteExecutor;
import com.gdufe.nl2sql.module.validator.GuardModels.ErrorCategory;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardOutcome;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardPolicy;
import com.gdufe.nl2sql.module.validator.GuardModels.SchemaCatalog;
import com.gdufe.nl2sql.module.validator.GuardModels.SqlDialect;
import com.gdufe.nl2sql.module.validator.GuardModels.TableSchema;
import com.gdufe.nl2sql.module.validator.SqlStaticGuard;
import com.gdufe.nl2sql.module.workflow.LlmGatewayClient;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.LlmGenerationOutput;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Nl2SqlBackendGuardTest {

    private final SqlStaticGuard guard = new SqlStaticGuard();
    private final ReadOnlySqliteExecutor executor = new ReadOnlySqliteExecutor();

    private SchemaCatalog campusCatalog() {
        return new SchemaCatalog("campus_demo", SqlDialect.SQLITE, Map.of(
                "colleges", new TableSchema("colleges", Set.of("college_id", "college_code", "college_name", "building_name")),
                "students", new TableSchema("students", Set.of("student_id", "student_no", "student_name", "college_id", "major_id", "education_level", "student_status"))
        ));
    }

    @Test
    void approvesValidAggregationAndExtractsAstEvidence() {
        String sql = """
                SELECT c.college_name, COUNT(*) AS student_count
                FROM students AS s
                JOIN colleges AS c ON s.college_id = c.college_id
                WHERE s.student_status = 'enrolled' AND s.education_level = 'undergraduate'
                GROUP BY c.college_id, c.college_name
                ORDER BY student_count DESC
                """;
        GuardOutcome outcome = guard.validate(sql, campusCatalog(), GuardPolicy.DEFAULT);
        GuardOutcome.Approved approved = assertInstanceOf(GuardOutcome.Approved.class, outcome);
        assertTrue(approved.validatedSql().limitApplied());
        assertTrue(approved.validatedSql().evidence().usedTables().containsAll(Set.of("students", "colleges")));
        assertEquals(1, approved.validatedSql().evidence().joinRelations().size());

        Path demoDb = Path.of("..", "prototype", "nl2sql-guard-slice", "data", "campus_demo.sqlite");
        if (Files.isRegularFile(demoDb)) {
            ExecutionOutcome exec = executor.execute(approved.validatedSql(), new SqliteTarget(demoDb), Duration.ofSeconds(5));
            ExecutionOutcome.Succeeded ok = assertInstanceOf(ExecutionOutcome.Succeeded.class, exec);
            assertEquals(5, ok.result().rowCount());
            assertFalse(ok.result().truncated());
        }
    }

    @Test
    void blocksWriteOperationNonRepairable() {
        GuardOutcome outcome = guard.validate("DELETE FROM students WHERE student_id = 1", campusCatalog(), GuardPolicy.DEFAULT);
        GuardOutcome.Rejected rejected = assertInstanceOf(GuardOutcome.Rejected.class, outcome);
        assertFalse(rejected.repairable());
        assertEquals(ErrorCategory.FORBIDDEN_OP, rejected.diagnostics().get(0).category());
    }

    @Test
    void reportsRepairableUnknownColumnWithHint() {
        GuardOutcome outcome = guard.validate("SELECT s.grade FROM students s", campusCatalog(), GuardPolicy.DEFAULT);
        GuardOutcome.Rejected rejected = assertInstanceOf(GuardOutcome.Rejected.class, outcome);
        assertTrue(rejected.repairable());
        assertEquals(ErrorCategory.UNKNOWN_COLUMN, rejected.diagnostics().get(0).category());
    }

    @Test
    void normalizesPipePlaceholderOrNullSqlToClarify() throws Exception {
        LlmGatewayClient client = new LlmGatewayClient(
                new Nl2SqlProperties(),
                new ObjectMapper(),
                RestClient.builder()
        );
        String raw7bOutput = """
                {"action":"SQL|CLARIFY|REJECT","sql":null,"clarification":"需要定义'优秀学生'的评判标准。","suggestions":["请明确平均成绩阈值"]}
                """;
        LlmGenerationOutput out = client.parseStructuredOutput(raw7bOutput, "Qwen/Qwen2.5-7B-Instruct", 100, 30, 500);
        assertEquals("CLARIFY", out.action());
        assertEquals(null, out.sql());
        assertTrue(out.clarification().contains("优秀学生"));
        assertEquals(1, out.suggestions().size());

        String rawNeedClarify = """
                {"status":"NEED_CLARIFICATION","sql":"null","clarification":"缺少统计口径"}
                """;
        LlmGenerationOutput out2 = client.parseStructuredOutput(rawNeedClarify, "Qwen/Qwen2.5-7B-Instruct", 100, 20, 400);
        assertEquals("CLARIFY", out2.action());
        assertEquals(null, out2.sql());
    }

    @Test
    void handlesSqlNullCellsWithoutNpe() {
        String sql = "SELECT SUM(college_id) AS empty_sum, NULL AS null_col FROM colleges WHERE college_id < 0";
        GuardOutcome outcome = guard.validate(sql, campusCatalog(), GuardPolicy.DEFAULT);
        GuardOutcome.Approved approved = assertInstanceOf(GuardOutcome.Approved.class, outcome);
        Path demoDb = Path.of("..", "prototype", "nl2sql-guard-slice", "data", "campus_demo.sqlite");
        if (Files.isRegularFile(demoDb)) {
            ExecutionOutcome exec = executor.execute(approved.validatedSql(), new SqliteTarget(demoDb), Duration.ofSeconds(5));
            ExecutionOutcome.Succeeded ok = assertInstanceOf(ExecutionOutcome.Succeeded.class, exec);
            assertEquals(1, ok.result().rowCount());
            assertEquals(null, ok.result().rows().get(0).values().get(0));
            assertEquals(null, ok.result().rows().get(0).values().get(1));
        }
    }
}
