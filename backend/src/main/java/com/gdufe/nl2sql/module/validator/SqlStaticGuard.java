package com.gdufe.nl2sql.module.validator;

import org.springframework.stereotype.Component;

import com.gdufe.nl2sql.module.validator.GuardModels.AstEvidence;
import com.gdufe.nl2sql.module.validator.GuardModels.ErrorCategory;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardDiagnostic;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardOutcome;
import com.gdufe.nl2sql.module.validator.GuardModels.GuardPolicy;
import com.gdufe.nl2sql.module.validator.GuardModels.JoinRelation;
import com.gdufe.nl2sql.module.validator.GuardModels.SchemaCatalog;
import com.gdufe.nl2sql.module.validator.GuardModels.TableSchema;
import com.gdufe.nl2sql.module.validator.GuardModels.ValidatedSqlImpl;
import net.sf.jsqlparser.JSQLParserException;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.ExpressionVisitorAdapter;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.Statements;
import net.sf.jsqlparser.statement.select.AllColumns;
import net.sf.jsqlparser.statement.select.AllTableColumns;
import net.sf.jsqlparser.statement.select.FromItem;
import net.sf.jsqlparser.statement.select.GroupByElement;
import net.sf.jsqlparser.statement.select.Join;
import net.sf.jsqlparser.statement.select.Limit;
import net.sf.jsqlparser.statement.select.OrderByElement;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.select.SelectItem;
import net.sf.jsqlparser.statement.select.SetOperationList;
import net.sf.jsqlparser.statement.select.WithItem;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4-layer JSqlParser static SQL guard and AST evidence extractor.
 *
 * Layer 1: Single SELECT statement only; block multi-statement and write/system ops.
 * Layer 2: Schema whitelist + alias scope validation (including SELECT aliases in ORDER BY).
 * Layer 3: Cartesian product detection + preview LIMIT enforcement/clamping.
 * Layer 4: AST actual evidence extraction (separated from RAG retrieval evidence).
 */
@Component
public final class SqlStaticGuard {

    private static final Set<String> FORBIDDEN_LEADING_KEYWORDS = Set.of(
            "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "CREATE", "TRUNCATE",
            "REPLACE", "PRAGMA", "ATTACH", "DETACH", "VACUUM", "REINDEX",
            "GRANT", "REVOKE", "MERGE", "CALL", "EXEC", "EXECUTE", "LOAD"
    );

    private static final Pattern FORBIDDEN_FUNC_PATTERN =
            Pattern.compile("\\b(LOAD_FILE|INTO\\s+OUTFILE|INTO\\s+DUMPFILE)\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern LEADING_WORD_PATTERN =
            Pattern.compile("^\\s*(?:--[^\\n]*\\n|/\\*.*?\\*/\\s*)*([A-Za-z_]+)", Pattern.DOTALL);

    public GuardOutcome validate(String rawSql, SchemaCatalog catalog, GuardPolicy policy) {
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(policy, "policy");

        if (rawSql == null || rawSql.isBlank()) {
            return rejected(rawSql, List.of(GuardDiagnostic.of(
                    ErrorCategory.SYNTAX_ERROR, "", "SQL statement is empty.", "Provide a single SELECT query.")));
        }

        String trimmed = stripTrailingSemicolon(rawSql.trim());

        // Layer 1a: Pre-parse guard for multi-statement injection & SQLite/MySQL system commands
        if (containsUnquotedSemicolon(trimmed)) {
            return rejected(rawSql, List.of(GuardDiagnostic.of(
                    ErrorCategory.MULTI_STATEMENT,
                    ";",
                    "Multiple SQL statements separated by ';' are forbidden.",
                    "Submit exactly one read-only SELECT query without chained statements."
            )));
        }

        Matcher leadingMatcher = LEADING_WORD_PATTERN.matcher(trimmed);
        if (leadingMatcher.find()) {
            String firstKeyword = leadingMatcher.group(1).toUpperCase(Locale.ROOT);
            if (FORBIDDEN_LEADING_KEYWORDS.contains(firstKeyword)) {
                return rejected(rawSql, List.of(GuardDiagnostic.of(
                        ErrorCategory.FORBIDDEN_OP,
                        firstKeyword,
                        "Non-read-only or system statement '" + firstKeyword + "' is strictly forbidden.",
                        "Only single read-only SELECT queries are permitted."
                )));
            }
        }

        Matcher funcMatcher = FORBIDDEN_FUNC_PATTERN.matcher(trimmed);
        if (funcMatcher.find()) {
            String token = funcMatcher.group(1).toUpperCase(Locale.ROOT);
            return rejected(rawSql, List.of(GuardDiagnostic.of(
                    ErrorCategory.FORBIDDEN_OP,
                    token,
                    "Dangerous file/IO SQL operation '" + token + "' is strictly forbidden.",
                    "Remove file I/O clauses and return a plain SELECT query."
            )));
        }

        // Layer 1b: JSqlParser parseStatements check
        Statements statements;
        try {
            statements = CCJSqlParserUtil.parseStatements(trimmed);
        } catch (JSQLParserException e) {
            return rejected(rawSql, List.of(GuardDiagnostic.of(
                    ErrorCategory.SYNTAX_ERROR,
                    "",
                    "SQL syntax error: " + conciseMessage(e),
                    "Fix SQL syntax for " + catalog.dialect().name() + " SELECT dialect."
            )));
        }

        List<Statement> stmtList = statements;
        if (stmtList.isEmpty()) {
            return rejected(rawSql, List.of(GuardDiagnostic.of(
                    ErrorCategory.SYNTAX_ERROR, "", "No executable SQL statement parsed.", "Provide a valid SELECT statement.")));
        }
        if (stmtList.size() > 1) {
            return rejected(rawSql, List.of(GuardDiagnostic.of(
                    ErrorCategory.MULTI_STATEMENT,
                    ";",
                    "Detected " + stmtList.size() + " statements; only a single SELECT statement is allowed.",
                    "Keep only one SELECT query."
            )));
        }

        Statement singleStmt = stmtList.get(0);
        if (!(singleStmt instanceof Select select)) {
            String stmtKind = singleStmt.getClass().getSimpleName().toUpperCase(Locale.ROOT);
            return rejected(rawSql, List.of(GuardDiagnostic.of(
                    ErrorCategory.FORBIDDEN_OP,
                    stmtKind,
                    "Statement type '" + stmtKind + "' is forbidden; only SELECT is allowed.",
                    "Rewrite as a read-only SELECT query."
            )));
        }

        // Layer 2 & 3 & 4: Scope validation, Cartesian check, AST evidence collection
        List<GuardDiagnostic> diagnostics = new ArrayList<>();
        EvidenceAccumulator evidenceAcc = new EvidenceAccumulator();
        Map<String, Set<String>> cteSchemas = new LinkedHashMap<>();

        List<WithItem> withItems = select.getWithItemsList();
        if (withItems != null) {
            for (WithItem withItem : withItems) {
                if (withItem.getSelect() != null) {
                    validateSelectBody(withItem.getSelect(), catalog, policy, cteSchemas, diagnostics, evidenceAcc);
                    if (withItem.getAlias() != null && withItem.getAlias().getName() != null) {
                        String cteName = normalizeId(withItem.getAlias().getName());
                        cteSchemas.put(cteName, extractSelectOutputColumns(withItem.getSelect()));
                    }
                }
            }
        }

        validateSelectBody(select, catalog, policy, cteSchemas, diagnostics, evidenceAcc);

        if (!diagnostics.isEmpty()) {
            return rejected(rawSql, diagnostics);
        }

        // Capture validated pre-LIMIT SQL for benchmark EX/TSA evaluation fidelity
        String originalSql = select.toString();

        // Layer 3b: LIMIT normalization & execution SQL construction (previewLimit + 1 for exact truncation)
        LimitDecision limitDecision = enforcePreviewLimit(select, policy.previewLimit());
        String normalizedSql = select.toString();

        // Clone AST via clean re-parse of normalizedSql for executionSql with previewLimit + 1
        // when effectiveLimit == previewLimit, so ReadOnlySqliteExecutor can prove truncated accurately.
        String executionSql = buildExecutionSql(normalizedSql, limitDecision.effectiveLimit(), policy.previewLimit());

        AstEvidence evidence = evidenceAcc.build();
        return new GuardOutcome.Approved(new ValidatedSqlImpl(
                originalSql,
                normalizedSql,
                executionSql,
                limitDecision.limitApplied(),
                policy.previewLimit(),
                evidence
        ));
    }

    private void validateSelectBody(
            Select select,
            SchemaCatalog catalog,
            GuardPolicy policy,
            Map<String, Set<String>> cteSchemas,
            List<GuardDiagnostic> diagnostics,
            EvidenceAccumulator evidenceAcc
    ) {
        if (select instanceof PlainSelect plainSelect) {
            validatePlainSelect(plainSelect, catalog, policy, cteSchemas, diagnostics, evidenceAcc);
        } else if (select instanceof SetOperationList setOp) {
            for (Select part : setOp.getSelects()) {
                validateSelectBody(part, catalog, policy, cteSchemas, diagnostics, evidenceAcc);
            }
        } else if (select instanceof ParenthesedSelect parenthesed) {
            validateSelectBody(parenthesed.getSelect(), catalog, policy, cteSchemas, diagnostics, evidenceAcc);
        } else {
            diagnostics.add(GuardDiagnostic.of(
                    ErrorCategory.SYNTAX_ERROR,
                    select.getClass().getSimpleName(),
                    "Unsupported SELECT structure: " + select.getClass().getSimpleName(),
                    "Use standard SELECT / UNION / CTE query structure."
            ));
        }
    }

    private void validatePlainSelect(
            PlainSelect ps,
            SchemaCatalog catalog,
            GuardPolicy policy,
            Map<String, Set<String>> cteSchemas,
            List<GuardDiagnostic> diagnostics,
            EvidenceAccumulator evidenceAcc
    ) {
        // aliasOrTable -> physicalTableOrCteName
        Map<String, String> scopeAliases = new LinkedHashMap<>();
        // aliasOrTable -> available columns
        Map<String, Set<String>> scopeColumns = new LinkedHashMap<>();
        List<String> physicalTablesInFrom = new ArrayList<>();

        registerFromItem(ps.getFromItem(), catalog, policy, cteSchemas, scopeAliases, scopeColumns,
                physicalTablesInFrom, diagnostics, evidenceAcc);

        List<Join> joins = ps.getJoins();
        boolean hasUnconstrainedJoin = false;
        if (joins != null) {
            for (Join join : joins) {
                registerFromItem(join.getRightItem(), catalog, policy, cteSchemas, scopeAliases, scopeColumns,
                        physicalTablesInFrom, diagnostics, evidenceAcc);

                boolean hasOn = join.getOnExpressions() != null && !join.getOnExpressions().isEmpty();
                boolean hasUsing = join.getUsingColumns() != null && !join.getUsingColumns().isEmpty();
                if (join.isCross() || (join.isSimple() && !hasOn && !hasUsing)
                        || (!join.isSimple() && !join.isNatural() && !hasOn && !hasUsing)) {
                    hasUnconstrainedJoin = true;
                }
            }
        }

        // Collect SELECT output aliases (legal inside ORDER BY / GROUP BY)
        Set<String> selectAliases = new LinkedHashSet<>();
        List<SelectItem<?>> selectItems = ps.getSelectItems();
        if (selectItems != null) {
            for (SelectItem<?> item : selectItems) {
                if (item.getAlias() != null && item.getAlias().getName() != null) {
                    selectAliases.add(normalizeId(item.getAlias().getName()));
                }
            }
        }

        // Validate SELECT items
        if (selectItems != null) {
            for (SelectItem<?> item : selectItems) {
                Expression expr = item.getExpression();
                if (expr instanceof AllColumns) {
                    for (Map.Entry<String, String> entry : scopeAliases.entrySet()) {
                        if (catalog.findTable(entry.getValue()) != null) {
                            evidenceAcc.usedTables.add(entry.getValue());
                        }
                    }
                } else if (expr instanceof AllTableColumns allTableCols) {
                    String qualifier = normalizeId(allTableCols.getTable().getName());
                    if (!scopeAliases.containsKey(qualifier)) {
                        diagnostics.add(GuardDiagnostic.of(
                                ErrorCategory.UNKNOWN_TABLE,
                                qualifier,
                                "Unknown table or alias '" + qualifier + "' in SELECT " + qualifier + ".*.",
                                "Use one of tables/aliases in scope: " + scopeAliases.keySet()
                        ));
                    }
                } else if (expr != null) {
                    validateExpression(expr, ClauseKind.SELECT, scopeAliases, scopeColumns,
                            selectAliases, catalog, policy, cteSchemas, diagnostics, evidenceAcc);
                }
            }
        }

        // Validate JOIN ON & USING
        int joinEdgeCountBeforeWhere = evidenceAcc.joinRelations.size();
        if (joins != null) {
            for (Join join : joins) {
                if (join.getOnExpressions() != null) {
                    for (Expression onExpr : join.getOnExpressions()) {
                        validateExpression(onExpr, ClauseKind.JOIN_ON, scopeAliases, scopeColumns,
                                Set.of(), catalog, policy, cteSchemas, diagnostics, evidenceAcc);
                    }
                }
                if (join.getUsingColumns() != null) {
                    for (Column usingCol : join.getUsingColumns()) {
                        String colName = normalizeId(usingCol.getColumnName());
                        for (String alias : scopeAliases.keySet()) {
                            Set<String> cols = scopeColumns.get(alias);
                            if (cols != null && cols.contains(colName)) {
                                evidenceAcc.usedColumns.add(scopeAliases.get(alias) + "." + colName);
                            }
                        }
                    }
                }
            }
        }

        // Validate WHERE
        if (ps.getWhere() != null) {
            validateExpression(ps.getWhere(), ClauseKind.WHERE, scopeAliases, scopeColumns,
                    Set.of(), catalog, policy, cteSchemas, diagnostics, evidenceAcc);
        }

        // Layer 3a: Cartesian product check (multi-table join without ON/USING and without WHERE join predicate)
        int joinEdgeCountAfterWhere = evidenceAcc.joinRelations.size();
        if (policy.blockCartesian() && hasUnconstrainedJoin && physicalTablesInFrom.size() > 1
                && joinEdgeCountAfterWhere == joinEdgeCountBeforeWhere) {
            diagnostics.add(GuardDiagnostic.of(
                    ErrorCategory.CARTESIAN_PRODUCT,
                    String.join(", ", physicalTablesInFrom),
                    "Detected potential Cartesian product across tables " + physicalTablesInFrom + " without join condition.",
                    "Use explicit JOIN ... ON <left_col> = <right_col> linking the tables."
            ));
        }

        // Validate GROUP BY
        GroupByElement groupBy = ps.getGroupBy();
        if (groupBy != null && groupBy.getGroupByExpressionList() != null) {
            for (Object exprObj : groupBy.getGroupByExpressionList()) {
                if (exprObj instanceof Expression expr) {
                    validateExpression(expr, ClauseKind.GROUP_BY, scopeAliases, scopeColumns,
                            selectAliases, catalog, policy, cteSchemas, diagnostics, evidenceAcc);
                }
            }
        }

        // Validate HAVING
        if (ps.getHaving() != null) {
            validateExpression(ps.getHaving(), ClauseKind.HAVING, scopeAliases, scopeColumns,
                    selectAliases, catalog, policy, cteSchemas, diagnostics, evidenceAcc);
        }

        // Validate ORDER BY (SELECT aliases allowed!)
        List<OrderByElement> orderBys = ps.getOrderByElements();
        if (orderBys != null) {
            for (OrderByElement orderBy : orderBys) {
                if (orderBy.getExpression() != null) {
                    validateExpression(orderBy.getExpression(), ClauseKind.ORDER_BY, scopeAliases, scopeColumns,
                            selectAliases, catalog, policy, cteSchemas, diagnostics, evidenceAcc);
                }
            }
        }
    }

    private void registerFromItem(
            FromItem fromItem,
            SchemaCatalog catalog,
            GuardPolicy policy,
            Map<String, Set<String>> cteSchemas,
            Map<String, String> scopeAliases,
            Map<String, Set<String>> scopeColumns,
            List<String> physicalTablesInFrom,
            List<GuardDiagnostic> diagnostics,
            EvidenceAccumulator evidenceAcc
    ) {
        if (fromItem == null) {
            return;
        }
        if (fromItem instanceof Table table) {
            String rawName = normalizeId(table.getName());
            String alias = table.getAlias() != null && table.getAlias().getName() != null
                    ? normalizeId(table.getAlias().getName())
                    : rawName;

            if (cteSchemas.containsKey(rawName)) {
                scopeAliases.put(alias, rawName);
                scopeColumns.put(alias, cteSchemas.get(rawName));
                physicalTablesInFrom.add(rawName);
                return;
            }

            TableSchema schema = catalog.findTable(rawName);
            if (schema == null) {
                List<String> candidates = closestMatches(rawName, catalog.tableNames(), 3);
                diagnostics.add(GuardDiagnostic.of(
                        ErrorCategory.UNKNOWN_TABLE,
                        rawName,
                        "Table '" + rawName + "' does not exist in database '" + catalog.dbCode() + "'.",
                        candidates.isEmpty()
                                ? "Available tables: " + catalog.tableNames()
                                : "Did you mean: " + candidates + "? Available tables: " + catalog.tableNames()
                ));
                return;
            }

            scopeAliases.put(alias, schema.tableName());
            scopeColumns.put(alias, schema.columns());
            physicalTablesInFrom.add(schema.tableName());
            evidenceAcc.usedTables.add(schema.tableName());
        } else if (fromItem instanceof ParenthesedSelect subSelect) {
            validateSelectBody(subSelect.getSelect(), catalog, policy, cteSchemas, diagnostics, evidenceAcc);
            if (subSelect.getAlias() != null && subSelect.getAlias().getName() != null) {
                String alias = normalizeId(subSelect.getAlias().getName());
                scopeAliases.put(alias, alias);
                scopeColumns.put(alias, extractSelectOutputColumns(subSelect.getSelect()));
                physicalTablesInFrom.add(alias);
            }
        }
    }

    private enum ClauseKind {
        SELECT, WHERE, JOIN_ON, GROUP_BY, HAVING, ORDER_BY
    }

    private void validateExpression(
            Expression rootExpr,
            ClauseKind clause,
            Map<String, String> scopeAliases,
            Map<String, Set<String>> scopeColumns,
            Set<String> allowedAliases,
            SchemaCatalog catalog,
            GuardPolicy policy,
            Map<String, Set<String>> cteSchemas,
            List<GuardDiagnostic> diagnostics,
            EvidenceAccumulator evidenceAcc
    ) {
        rootExpr.accept(new ExpressionVisitorAdapter() {
            @Override
            public void visit(EqualsTo equalsTo) {
                if ((clause == ClauseKind.JOIN_ON || clause == ClauseKind.WHERE)
                        && equalsTo.getLeftExpression() instanceof Column leftCol
                        && equalsTo.getRightExpression() instanceof Column rightCol) {
                    String leftResolved = tryResolveQualified(leftCol, scopeAliases, scopeColumns);
                    String rightResolved = tryResolveQualified(rightCol, scopeAliases, scopeColumns);
                    if (leftResolved != null && rightResolved != null) {
                        String[] lp = leftResolved.split("\\.");
                        String[] rp = rightResolved.split("\\.");
                        if (!lp[0].equals(rp[0])) {
                            evidenceAcc.joinRelations.add(new JoinRelation(lp[0], lp[1], rp[0], rp[1]));
                        }
                    }
                }
                super.visit(equalsTo);
            }

            @Override
            public void visit(Column column) {
                String colName = normalizeId(column.getColumnName());
                if (column.getTable() != null && column.getTable().getName() != null) {
                    String qualifier = normalizeId(column.getTable().getName());
                    String resolvedTable = scopeAliases.get(qualifier);
                    if (resolvedTable == null) {
                        // Also allow direct physical table name if unaliased
                        if (scopeAliases.containsValue(qualifier)) {
                            resolvedTable = qualifier;
                        } else {
                            diagnostics.add(GuardDiagnostic.of(
                                    ErrorCategory.UNKNOWN_TABLE,
                                    qualifier,
                                    "Unknown table or alias '" + qualifier + "' referenced by '" + qualifier + "." + colName + "'.",
                                    "Valid aliases/tables in current FROM/JOIN scope: " + scopeAliases.keySet()
                            ));
                            return;
                        }
                    }
                    Set<String> cols = scopeColumns.get(qualifier);
                    if (cols == null) {
                        TableSchema ts = catalog.findTable(resolvedTable);
                        cols = ts == null ? Set.of() : ts.columns();
                    }
                    if (!cols.isEmpty() && !cols.contains(colName)) {
                        List<String> hints = closestMatches(colName, cols, 3);
                        diagnostics.add(GuardDiagnostic.of(
                                ErrorCategory.UNKNOWN_COLUMN,
                                qualifier + "." + colName,
                                "Column '" + colName + "' does not exist on table '" + resolvedTable + "'.",
                                hints.isEmpty()
                                        ? "Valid columns on '" + resolvedTable + "': " + cols
                                        : "Did you mean: " + hints + " on '" + resolvedTable + "'?"
                        ));
                        return;
                    }
                    recordColumnEvidence(resolvedTable + "." + colName, clause, evidenceAcc);
                } else {
                    // Unqualified column reference
                    if (allowedAliases.contains(colName)) {
                        if (clause == ClauseKind.ORDER_BY) {
                            evidenceAcc.orderByColumns.add(colName);
                        } else if (clause == ClauseKind.GROUP_BY) {
                            evidenceAcc.groupByColumns.add(colName);
                        }
                        return;
                    }

                    List<String> matchedTables = new ArrayList<>();
                    Set<String> allColsInScope = new LinkedHashSet<>();
                    for (Map.Entry<String, Set<String>> entry : scopeColumns.entrySet()) {
                        allColsInScope.addAll(entry.getValue());
                        if (entry.getValue().contains(colName)) {
                            matchedTables.add(scopeAliases.get(entry.getKey()));
                        }
                    }

                    if (matchedTables.isEmpty()) {
                        if (!scopeColumns.isEmpty()) {
                            List<String> hints = closestMatches(colName, allColsInScope, 3);
                            diagnostics.add(GuardDiagnostic.of(
                                    ErrorCategory.UNKNOWN_COLUMN,
                                    colName,
                                    "Column '" + colName + "' was not found in any table in scope " + scopeAliases.values() + ".",
                                    hints.isEmpty()
                                            ? "Check column names in selected schema."
                                            : "Closest matching columns in scope: " + hints
                            ));
                        }
                    } else if (matchedTables.size() > 1) {
                        diagnostics.add(GuardDiagnostic.of(
                                ErrorCategory.AMBIGUOUS_COLUMN,
                                colName,
                                "Column '" + colName + "' is ambiguous across tables " + matchedTables + ".",
                                "Qualify with a table alias (e.g., " + matchedTables.get(0) + "." + colName + ")."
                        ));
                    } else {
                        recordColumnEvidence(matchedTables.get(0) + "." + colName, clause, evidenceAcc);
                    }
                }
            }

            @Override
            public void visit(ParenthesedSelect subSelect) {
                validateSelectBody(subSelect.getSelect(), catalog, policy, cteSchemas, diagnostics, evidenceAcc);
            }
        });
    }

    private String tryResolveQualified(
            Column column,
            Map<String, String> scopeAliases,
            Map<String, Set<String>> scopeColumns
    ) {
        String colName = normalizeId(column.getColumnName());
        if (column.getTable() != null && column.getTable().getName() != null) {
            String q = normalizeId(column.getTable().getName());
            String physical = scopeAliases.get(q);
            return physical == null ? null : physical + "." + colName;
        }
        String found = null;
        for (Map.Entry<String, Set<String>> entry : scopeColumns.entrySet()) {
            if (entry.getValue().contains(colName)) {
                if (found != null) {
                    return null;
                }
                found = scopeAliases.get(entry.getKey()) + "." + colName;
            }
        }
        return found;
    }

    private void recordColumnEvidence(String qualifiedCol, ClauseKind clause, EvidenceAccumulator acc) {
        acc.usedColumns.add(qualifiedCol);
        switch (clause) {
            case WHERE, HAVING -> acc.filterColumns.add(qualifiedCol);
            case GROUP_BY -> acc.groupByColumns.add(qualifiedCol);
            case ORDER_BY -> acc.orderByColumns.add(qualifiedCol);
            case SELECT, JOIN_ON -> { /* already captured in usedColumns / joinRelations */ }
        }
    }

    private Set<String> extractSelectOutputColumns(Select select) {
        Set<String> cols = new LinkedHashSet<>();
        if (select instanceof PlainSelect ps && ps.getSelectItems() != null) {
            for (SelectItem<?> item : ps.getSelectItems()) {
                if (item.getAlias() != null && item.getAlias().getName() != null) {
                    cols.add(normalizeId(item.getAlias().getName()));
                } else if (item.getExpression() instanceof Column col) {
                    cols.add(normalizeId(col.getColumnName()));
                }
            }
        }
        return cols;
    }

    private record LimitDecision(boolean limitApplied, int effectiveLimit) {}

    private LimitDecision enforcePreviewLimit(Select select, int previewLimit) {
        Limit current = select.getLimit();
        if (current == null || current.getRowCount() == null) {
            Limit newLimit = new Limit();
            newLimit.setRowCount(new LongValue(previewLimit));
            select.setLimit(newLimit);
            return new LimitDecision(true, previewLimit);
        }
        if (current.getRowCount() instanceof LongValue lv) {
            long requested = lv.getValue();
            if (requested > previewLimit) {
                current.setRowCount(new LongValue(previewLimit));
                return new LimitDecision(true, previewLimit);
            }
            return new LimitDecision(false, (int) Math.max(1L, requested));
        }
        current.setRowCount(new LongValue(previewLimit));
        return new LimitDecision(true, previewLimit);
    }

    private String buildExecutionSql(String normalizedSql, int effectiveLimit, int previewLimit) {
        if (effectiveLimit < previewLimit) {
            return normalizedSql;
        }
        try {
            Statement parsed = CCJSqlParserUtil.parse(normalizedSql);
            if (parsed instanceof Select copy && copy.getLimit() != null) {
                copy.getLimit().setRowCount(new LongValue(previewLimit + 1L));
                return copy.toString();
            }
        } catch (JSQLParserException ignored) {
            // Fallback to normalizedSql
        }
        return normalizedSql;
    }

    private static GuardOutcome rejected(String rawSql, List<GuardDiagnostic> diagnostics) {
        boolean allRepairable = diagnostics.stream().allMatch(GuardDiagnostic::repairable);
        return new GuardOutcome.Rejected(diagnostics, allRepairable, rawSql == null ? "" : rawSql);
    }

    private static String stripTrailingSemicolon(String sql) {
        int end = sql.length();
        while (end > 0 && Character.isWhitespace(sql.charAt(end - 1))) {
            end--;
        }
        if (end > 0 && sql.charAt(end - 1) == ';') {
            end--;
        }
        return sql.substring(0, end).trim();
    }

    private static boolean containsUnquotedSemicolon(String sql) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == ';' && !inSingle && !inDouble) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeId(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = raw.trim();
        if ((cleaned.startsWith("`") && cleaned.endsWith("`"))
                || (cleaned.startsWith("\"") && cleaned.endsWith("\""))
                || (cleaned.startsWith("[") && cleaned.endsWith("]"))) {
            cleaned = cleaned.substring(1, cleaned.length() - 1);
        }
        return cleaned.toLowerCase(Locale.ROOT);
    }

    private static String conciseMessage(Throwable e) {
        String msg = e.getMessage();
        if (msg == null || msg.isBlank()) {
            return e.getClass().getSimpleName();
        }
        int nl = msg.indexOf('\n');
        return nl > 0 ? msg.substring(0, nl).trim() : msg.trim();
    }

    private static List<String> closestMatches(String target, Set<String> candidates, int maxCount) {
        return candidates.stream()
                .map(c -> Map.entry(c, levenshtein(target, c)))
                .filter(e -> e.getValue() <= Math.max(3, target.length() / 2 + 1))
                .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue)
                        .thenComparing(Map.Entry::getKey))
                .limit(maxCount)
                .map(Map.Entry::getKey)
                .toList();
    }

    private static int levenshtein(String a, String b) {
        int[][] dp = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            dp[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            dp[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                dp[i][j] = Math.min(Math.min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost);
            }
        }
        return dp[a.length()][b.length()];
    }

    private static final class EvidenceAccumulator {
        final Set<String> usedTables = new LinkedHashSet<>();
        final Set<String> usedColumns = new LinkedHashSet<>();
        final Set<String> filterColumns = new LinkedHashSet<>();
        final Set<String> groupByColumns = new LinkedHashSet<>();
        final Set<String> orderByColumns = new LinkedHashSet<>();
        final Set<JoinRelation> joinRelations = new LinkedHashSet<>();

        AstEvidence build() {
            return new AstEvidence(
                    List.copyOf(usedTables),
                    List.copyOf(usedColumns),
                    List.copyOf(filterColumns),
                    List.copyOf(groupByColumns),
                    List.copyOf(orderByColumns),
                    List.copyOf(joinRelations)
            );
        }
    }
}
