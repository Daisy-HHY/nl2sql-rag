package com.gdufe.nl2sql;

import com.gdufe.nl2sql.module.executor.ExecutorModels.ExecutionOutcome;
import com.gdufe.nl2sql.module.executor.ExecutorModels.QueryRow;
import com.gdufe.nl2sql.module.executor.ExecutorModels.SqliteTarget;
import com.gdufe.nl2sql.module.executor.ReadOnlySqliteExecutor;
import com.gdufe.nl2sql.module.metadata.DemoSqliteBuilder;
import com.gdufe.nl2sql.module.validator.GuardModels.ErrorCategory;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardOutcome;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardPolicy;
import com.gdufe.nl2sql.module.validator.GuardModels.SchemaCatalog;
import com.gdufe.nl2sql.module.validator.GuardModels.SqlDialect;
import com.gdufe.nl2sql.module.validator.GuardModels.TableSchema;
import com.gdufe.nl2sql.module.validator.GuardModels.ValidatedSql;
import com.gdufe.nl2sql.module.validator.SqlStaticGuard;
import com.gdufe.nl2sql.module.workflow.WorkflowModels.WorkflowOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Executable architectural & security invariants promoted from prose documentation
 * (AGENTS.md, ARCHITECT_DECISION.md, sql-static-guard.md, readonly-executor.md).
 */
class Nl2SqlArchitectureInvariantTest {

    private final SqlStaticGuard guard = new SqlStaticGuard();
    private final ReadOnlySqliteExecutor executor = new ReadOnlySqliteExecutor();

    private SchemaCatalog campusCatalog() {
        return new SchemaCatalog("campus_demo", SqlDialect.SQLITE, Map.of(
                "colleges", new TableSchema("colleges", Set.of("college_id", "college_code", "college_name", "building_name")),
                "students", new TableSchema("students", Set.of("student_id", "student_no", "student_name", "college_id", "major_id", "education_level", "student_status")),
                "courses", new TableSchema("courses", Set.of("course_id", "course_code", "course_name", "college_id", "credits", "course_type"))
        ));
    }

    @Test
    void validatedSqlRemainsUnforgeableSealedCapability() {
        assertTrue(ValidatedSql.class.isSealed(), "ValidatedSql must remain a sealed interface");
        Class<?>[] permitted = ValidatedSql.class.getPermittedSubclasses();
        assertEquals(1, permitted.length, "ValidatedSql must permit exactly one package-private implementation");
        assertFalse(Modifier.isPublic(permitted[0].getModifiers()),
                "Permitted ValidatedSql implementation must not be public (unforgeable outside validator package)");
        assertEquals(ValidatedSql.class.getPackageName(), permitted[0].getPackageName(),
                "Permitted ValidatedSql implementation must stay inside module.validator");
    }

    @Test
    void readOnlyExecutorNeverAcceptsRawSqlStrings() {
        for (Method method : ReadOnlySqliteExecutor.class.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers()) && !Modifier.isProtected(method.getModifiers())) {
                continue;
            }
            for (Class<?> paramType : method.getParameterTypes()) {
                assertFalse(String.class.equals(paramType),
                        "ReadOnlySqliteExecutor public/protected method '" + method.getName()
                                + "' must never accept raw String SQL; require ValidatedSql token instead");
            }
        }
    }

    @Test
    void sqliteTargetNormalizesUriAndEnforcesReadOnlyParams() {
        SqliteTarget target = new SqliteTarget(Path.of("data", "campus_demo.sqlite"));
        String uri = target.readOnlyJdbcUri();
        assertTrue(uri.startsWith("jdbc:sqlite:file:/"), "URI must normalize Windows/POSIX path with leading slash: " + uri);
        assertFalse(uri.contains("\\"), "URI must never contain Windows backslashes: " + uri);
        assertTrue(uri.endsWith("?mode=ro&immutable=1"), "URI must enforce read-only & immutable flags: " + uri);
    }

    @Test
    void physicalReadOnlySqliteBlocksDirectWritesAndSeedsBalancedColleges(@TempDir Path tempDir) throws Exception {
        DemoSqliteBuilder builder = new DemoSqliteBuilder();
        Path dbPath = builder.ensureCampusDemo(tempDir);
        SqliteTarget target = new SqliteTarget(dbPath);

        // Coprime modulo invariant: every one of the 5 colleges must have enrolled undergraduates > 0
        String countSql = """
                SELECT c.college_name, COUNT(*) AS student_count
                FROM students s
                JOIN colleges c ON s.college_id = c.college_id
                WHERE s.student_status = 'enrolled' AND s.education_level = 'undergraduate'
                GROUP BY c.college_id, c.college_name
                ORDER BY student_count DESC
                """;
        GuardOutcome.Approved approved = assertInstanceOf(
                GuardOutcome.Approved.class,
                guard.validate(countSql, campusCatalog(), GuardPolicy.DEFAULT)
        );
        ExecutionOutcome.Succeeded exec = assertInstanceOf(
                ExecutionOutcome.Succeeded.class,
                executor.execute(approved.validatedSql(), target, Duration.ofSeconds(5))
        );
        assertEquals(5, exec.result().rowCount(), "All 5 colleges must have enrolled undergraduates (coprime seed invariant)");
        for (QueryRow row : exec.result().rows()) {
            assertTrue(Integer.parseInt(row.values().get(1)) > 0, "College undergraduate count must be > 0");
        }

        // Physical read-only enforcement: bypassing SqlStaticGuard directly must still fail at SQLite driver level
        try (Connection conn = DriverManager.getConnection(target.readOnlyJdbcUri());
             Statement st = conn.createStatement()) {
            assertThrows(SQLException.class, () -> st.executeUpdate("DELETE FROM colleges"),
                    "Read-only SQLite URI must physically reject DELETE");
            assertThrows(SQLException.class, () -> st.execute("CREATE TABLE hacked (id INT)"),
                    "Read-only SQLite URI must physically reject CREATE TABLE");
        }
    }

    @Test
    void sqlStaticGuardEnforcesAllFourLayersAndGotchas() {
        // Layer 1: SQLite PRAGMA / ATTACH must be classified as non-repairable FORBIDDEN_OP (not SYNTAX_ERROR)
        GuardOutcome.Rejected pragma = assertInstanceOf(GuardOutcome.Rejected.class,
                guard.validate("PRAGMA table_info(students)", campusCatalog(), GuardPolicy.DEFAULT));
        assertFalse(pragma.repairable());
        assertEquals(ErrorCategory.FORBIDDEN_OP, pragma.diagnostics().get(0).category());

        GuardOutcome.Rejected attach = assertInstanceOf(GuardOutcome.Rejected.class,
                guard.validate("ATTACH DATABASE 'evil.db' AS evil", campusCatalog(), GuardPolicy.DEFAULT));
        assertFalse(attach.repairable());
        assertEquals(ErrorCategory.FORBIDDEN_OP, attach.diagnostics().get(0).category());

        // Layer 1: Multi-statement injection -> non-repairable MULTI_STATEMENT
        GuardOutcome.Rejected multi = assertInstanceOf(GuardOutcome.Rejected.class,
                guard.validate("SELECT * FROM students; DROP TABLE students", campusCatalog(), GuardPolicy.DEFAULT));
        assertFalse(multi.repairable());
        assertEquals(ErrorCategory.MULTI_STATEMENT, multi.diagnostics().get(0).category());

        // Layer 2: Unknown table & ambiguous column -> repairable
        GuardOutcome.Rejected unknownTbl = assertInstanceOf(GuardOutcome.Rejected.class,
                guard.validate("SELECT * FROM nonexistent_table", campusCatalog(), GuardPolicy.DEFAULT));
        assertTrue(unknownTbl.repairable());
        assertEquals(ErrorCategory.UNKNOWN_TABLE, unknownTbl.diagnostics().get(0).category());

        GuardOutcome.Rejected ambiguous = assertInstanceOf(GuardOutcome.Rejected.class,
                guard.validate("SELECT college_id FROM students s JOIN colleges c ON s.college_id = c.college_id",
                        campusCatalog(), GuardPolicy.DEFAULT));
        assertTrue(ambiguous.repairable());
        assertEquals(ErrorCategory.AMBIGUOUS_COLUMN, ambiguous.diagnostics().get(0).category());

        // Layer 3: Cartesian product -> repairable CARTESIAN_PRODUCT
        GuardOutcome.Rejected cartesian = assertInstanceOf(GuardOutcome.Rejected.class,
                guard.validate("SELECT s.student_name, c.course_name FROM students s, courses c",
                        campusCatalog(), GuardPolicy.DEFAULT));
        assertTrue(cartesian.repairable());
        assertEquals(ErrorCategory.CARTESIAN_PRODUCT, cartesian.diagnostics().get(0).category());

        // Layer 3: LIMIT clamping when model generates LIMIT 999999 -> clamped to previewLimit (200) and exec LIMIT 201
        GuardOutcome.Approved clamped = assertInstanceOf(GuardOutcome.Approved.class,
                guard.validate("SELECT college_name FROM colleges LIMIT 999999", campusCatalog(), GuardPolicy.DEFAULT));
        assertTrue(clamped.validatedSql().limitApplied());
        assertTrue(clamped.validatedSql().normalizedSql().toUpperCase(java.util.Locale.ROOT).contains("LIMIT 200"));
        assertTrue(clamped.validatedSql().executionSql().toUpperCase(java.util.Locale.ROOT).contains("LIMIT 201"));
    }

    @Test
    void workflowOptionsStrictlyCapsRepairsAtTwo() {
        assertEquals(2, new WorkflowOptions(true, true, true, 99, null).clampedMaxRepairs());
        assertEquals(0, new WorkflowOptions(true, true, false, 2, null).clampedMaxRepairs());
        assertEquals(0, new WorkflowOptions(true, true, true, -3, null).clampedMaxRepairs());
        assertEquals(1, new WorkflowOptions(true, true, true, 1, null).clampedMaxRepairs());
    }

    @Test
    void queryRowPreservesSqlNullCellsWithoutNpe() {
        QueryRow row = new QueryRow(Arrays.asList(null, "42", null));
        assertEquals(3, row.values().size());
        assertNull(row.values().get(0));
        assertEquals("42", row.values().get(1));
        assertNull(row.values().get(2));
        assertThrows(UnsupportedOperationException.class, () -> row.values().add("mutate"));
    }
}
