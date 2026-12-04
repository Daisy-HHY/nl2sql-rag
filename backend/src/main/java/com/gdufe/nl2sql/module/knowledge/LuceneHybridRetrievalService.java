package com.gdufe.nl2sql.module.knowledge;

import com.gdufe.nl2sql.common.ApiException;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.FewShotExample;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.IndexSnapshot;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedColumnEvidence;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedExampleEvidence;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedRuleEvidence;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.RetrievedTableEvidence;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.SaveExampleRequest;
import com.gdufe.nl2sql.module.knowledge.KnowledgeModels.SchemaRetrievalResult;
import com.gdufe.nl2sql.module.metadata.MetadataModels.BusinessRule;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseInfo;
import com.gdufe.nl2sql.module.metadata.MetadataModels.DatabaseSchemaTree;
import com.gdufe.nl2sql.module.metadata.MetadataModels.MetaColumn;
import com.gdufe.nl2sql.module.metadata.MetadataModels.MetaRelation;
import com.gdufe.nl2sql.module.metadata.MetadataModels.MetaTable;
import com.gdufe.nl2sql.module.metadata.MetadataRepository;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.LowerCaseFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.cjk.CJKBigramFilter;
import org.apache.lucene.analysis.standard.StandardTokenizer;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.StoredFields;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.search.TopDocs;
import org.apache.lucene.search.similarities.BM25Similarity;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-Java Apache Lucene 9.12 BM25 + Dense Vector RRF Hybrid Retrieval
 * with Foreign-Key Graph BFS Shortest-Path Completion and Leakage-Safe Few-Shot Retrieval.
 */
@Service
public class LuceneHybridRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(LuceneHybridRetrievalService.class);
    private static final int RRF_K = 60;
    private static final double W_BM25 = 0.5;
    private static final double W_VEC = 0.5;
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter TAG_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final JdbcClient jdbc;
    private final MetadataRepository metadataRepository;
    private final VectorEmbeddingService embeddingService;
    private final Analyzer analyzer = createBilingualAnalyzer();
    private final AtomicInteger versionSeq = new AtomicInteger(1);

    private final Map<Long, SchemaIndexBundle> schemaIndices = new ConcurrentHashMap<>();
    private volatile ExampleIndexBundle exampleIndex;

    public LuceneHybridRetrievalService(
            JdbcClient jdbc,
            MetadataRepository metadataRepository,
            VectorEmbeddingService embeddingService
    ) {
        this.jdbc = jdbc;
        this.metadataRepository = metadataRepository;
        this.embeddingService = embeddingService;
    }

    public synchronized IndexSnapshot rebuildSchemaIndex(Long databaseId) {
        DatabaseSchemaTree tree = metadataRepository.getSchemaTree(databaseId);
        List<BusinessRule> rules = metadataRepository.listBusinessRules(databaseId).stream()
                .filter(r -> r.status() == 1)
                .toList();

        ByteBuffersDirectory dir = new ByteBuffersDirectory();
        Map<String, double[]> tableVectors = new LinkedHashMap<>();
        Map<String, double[]> columnVectors = new LinkedHashMap<>();
        Map<String, double[]> ruleVectors = new LinkedHashMap<>();
        Map<String, MetaTable> tableMap = new LinkedHashMap<>();
        Map<String, ColumnHolder> columnMap = new LinkedHashMap<>();
        Map<Long, BusinessRule> ruleMap = new LinkedHashMap<>();

        int docCount = 0;
        List<String> tableKeys = new ArrayList<>();
        List<String> tableCardTexts = new ArrayList<>();
        List<String> colKeys = new ArrayList<>();
        List<String> colCardTexts = new ArrayList<>();
        List<String> ruleKeys = new ArrayList<>();
        List<String> ruleCardTexts = new ArrayList<>();

        IndexWriterConfig iwc = new IndexWriterConfig(analyzer);
        iwc.setSimilarity(new BM25Similarity());
        try (IndexWriter writer = new IndexWriter(dir, iwc)) {
            for (MetaTable table : tree.tables()) {
                if (!table.isVisible()) {
                    continue;
                }
                tableMap.put(table.tableName(), table);
                String tableCard = buildTableCardText(table);
                Document doc = new Document();
                doc.add(new StringField("docType", "TABLE", Field.Store.YES));
                doc.add(new StringField("docId", table.tableName(), Field.Store.YES));
                doc.add(new TextField("content", preprocessText(tableCard), Field.Store.NO));
                writer.addDocument(doc);
                tableKeys.add(table.tableName());
                tableCardTexts.add(tableCard);
                docCount++;

                for (MetaColumn col : table.columns()) {
                    if (!col.isVisible()) {
                        continue;
                    }
                    String colKey = table.tableName() + "." + col.columnName();
                    columnMap.put(colKey, new ColumnHolder(table.tableName(), col));
                    String colCard = buildColumnCardText(table, col);
                    Document colDoc = new Document();
                    colDoc.add(new StringField("docType", "COLUMN", Field.Store.YES));
                    colDoc.add(new StringField("docId", colKey, Field.Store.YES));
                    colDoc.add(new TextField("content", preprocessText(colCard), Field.Store.NO));
                    writer.addDocument(colDoc);
                    colKeys.add(colKey);
                    colCardTexts.add(colCard);
                    docCount++;
                }
            }

            for (BusinessRule rule : rules) {
                ruleMap.put(rule.id(), rule);
                String ruleCard = rule.ruleName() + " " + rule.keywords() + " " + rule.ruleContent() + " " + rule.relatedTables();
                Document ruleDoc = new Document();
                ruleDoc.add(new StringField("docType", "RULE", Field.Store.YES));
                ruleDoc.add(new StringField("docId", String.valueOf(rule.id()), Field.Store.YES));
                ruleDoc.add(new TextField("content", preprocessText(ruleCard), Field.Store.NO));
                writer.addDocument(ruleDoc);
                ruleKeys.add(String.valueOf(rule.id()));
                ruleCardTexts.add(ruleCard);
                docCount++;
            }
            writer.commit();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to build Lucene schema index for db=" + databaseId, e);
        }

        List<String> allCardTexts = new ArrayList<>(tableCardTexts.size() + colCardTexts.size() + ruleCardTexts.size());
        allCardTexts.addAll(tableCardTexts);
        allCardTexts.addAll(colCardTexts);
        allCardTexts.addAll(ruleCardTexts);
        List<double[]> allVecs = embeddingService.embedBatch(allCardTexts);
        int cursor = 0;
        for (String key : tableKeys) {
            tableVectors.put(key, allVecs.get(cursor++));
        }
        for (String key : colKeys) {
            columnVectors.put(key, allVecs.get(cursor++));
        }
        for (String key : ruleKeys) {
            ruleVectors.put(key, allVecs.get(cursor++));
        }

        String versionTag = "schema_" + tree.database().dbCode() + "_" + LocalDateTime.now().format(TAG_FMT)
                + "_v" + versionSeq.getAndIncrement();
        SchemaIndexBundle bundle = new SchemaIndexBundle(
                versionTag,
                dir,
                tree,
                tableMap,
                columnMap,
                ruleMap,
                tableVectors,
                columnVectors,
                ruleVectors
        );
        schemaIndices.put(databaseId, bundle);

        return persistSnapshot(databaseId, tree.database().dbName(), "SCHEMA", versionTag, docCount, "mem://lucene/" + versionTag);
    }

    public synchronized IndexSnapshot rebuildExampleIndex() {
        List<FewShotExample> approvedSafe = listExamples(null, null).stream()
                .filter(FewShotExample::isApproved)
                .filter(ex -> isSafeTrainSplit(ex.datasetSplit()))
                .toList();

        ByteBuffersDirectory dir = new ByteBuffersDirectory();
        Map<Long, FewShotExample> exampleMap = new LinkedHashMap<>();
        Map<String, double[]> vectors = new LinkedHashMap<>();

        List<String> exKeys = new ArrayList<>(approvedSafe.size());
        List<String> exCards = new ArrayList<>(approvedSafe.size());
        IndexWriterConfig iwc = new IndexWriterConfig(analyzer);
        iwc.setSimilarity(new BM25Similarity());
        try (IndexWriter writer = new IndexWriter(dir, iwc)) {
            for (FewShotExample ex : approvedSafe) {
                exampleMap.put(ex.id(), ex);
                String card = ex.question() + " " + ex.schemaHint() + " " + ex.sourceDbCode();
                Document doc = new Document();
                doc.add(new StringField("docType", "EXAMPLE", Field.Store.YES));
                doc.add(new StringField("docId", String.valueOf(ex.id()), Field.Store.YES));
                doc.add(new TextField("content", preprocessText(card), Field.Store.NO));
                writer.addDocument(doc);
                exKeys.add(String.valueOf(ex.id()));
                exCards.add(card);
            }
            writer.commit();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to build Lucene example index", e);
        }
        List<double[]> exVecs = embeddingService.embedBatch(exCards);
        for (int i = 0; i < exKeys.size(); i++) {
            vectors.put(exKeys.get(i), exVecs.get(i));
        }

        String versionTag = "example_curated_" + LocalDateTime.now().format(TAG_FMT)
                + "_v" + versionSeq.getAndIncrement();
        exampleIndex = new ExampleIndexBundle(versionTag, dir, exampleMap, vectors);
        return persistSnapshot(null, "全局审核示例库（严禁混入 Dev/Test）", "EXAMPLE", versionTag, approvedSafe.size(), "mem://lucene/" + versionTag);
    }

    public synchronized List<IndexSnapshot> rebuildAllIndices(Long optionalDbId, boolean rebuildExamples) {
        List<IndexSnapshot> created = new ArrayList<>();
        if (optionalDbId != null) {
            created.add(rebuildSchemaIndex(optionalDbId));
        } else {
            for (DatabaseInfo db : metadataRepository.listDatabases()) {
                created.add(rebuildSchemaIndex(db.id()));
            }
        }
        if (rebuildExamples) {
            created.add(rebuildExampleIndex());
        }
        return created;
    }

    public SchemaRetrievalResult retrieveSchema(Long databaseId, String question, boolean enableSchemaRetrieval) {
        return retrieveSchema(databaseId, question, enableSchemaRetrieval, "HYBRID", true);
    }

    public SchemaRetrievalResult retrieveSchema(
            Long databaseId,
            String question,
            boolean enableSchemaRetrieval,
            String schemaRetrievalMode,
            boolean enableFkCompletion
    ) {
        long startNanos = System.nanoTime();
        String mode = normalizeRetrievalMode(schemaRetrievalMode);
        String tableSourceTag = switch (mode) {
            case "BM25" -> "BM25";
            case "VECTOR" -> "VECTOR";
            default -> "HYBRID_RRF";
        };
        SchemaIndexBundle existing = schemaIndices.get(databaseId);
        if (existing == null) {
            rebuildSchemaIndex(databaseId);
            existing = schemaIndices.get(databaseId);
        }
        final SchemaIndexBundle bundle = existing;

        if (!enableSchemaRetrieval) {
            List<RetrievedTableEvidence> allTables = bundle.tableMap().values().stream()
                    .map(t -> new RetrievedTableEvidence(t.tableName(), t.displayName(), "HYBRID_RRF", 1.0))
                    .toList();
            List<RetrievedColumnEvidence> allCols = bundle.columnMap().values().stream()
                    .limit(12)
                    .map(ch -> new RetrievedColumnEvidence(ch.tableName(), ch.column().columnName(), ch.column().displayName(), 1.0))
                    .toList();
            List<RetrievedRuleEvidence> allRules = bundle.ruleMap().values().stream()
                    .map(r -> new RetrievedRuleEvidence(r.id(), r.ruleName(), r.ruleContent()))
                    .toList();
            String context = buildSchemaPromptContext(bundle.tree(), allTables.stream().map(RetrievedTableEvidence::tableName).toList(), allRules);
            return new SchemaRetrievalResult(bundle.versionTag(), allTables, allCols, allRules, context, elapsedMs(startNanos));
        }

        double[] qVec = "BM25".equals(mode) ? null : embeddingService.embed(question);

        // 1. Ranking for Tables (HYBRID_RRF / BM25 / VECTOR)
        Map<String, Double> tableRrf = fuseByMode(bundle.directory(), "TABLE", question, qVec, bundle.tableVectors(), 10, mode);
        List<Map.Entry<String, Double>> sortedTables = tableRrf.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                        .thenComparing(Map.Entry::getKey))
                .toList();

        // Adaptive anchor count: keep Top-2 for small demo DBs (<=5 tables),
        // expand to Top-4 (+ FK BFS bridges, capped at 7) for larger Spider/BIRD schemas (>5 tables).
        int totalVisibleTables = bundle.tableMap().size();
        int anchorLimit = totalVisibleTables <= 5 ? 2 : Math.min(4, sortedTables.size());
        int softCap = totalVisibleTables <= 5 ? 3 : Math.min(7, totalVisibleTables);

        List<String> anchors = new ArrayList<>();
        for (int i = 0; i < Math.min(anchorLimit, sortedTables.size()); i++) {
            anchors.add(sortedTables.get(i).getKey());
        }

        Map<String, RetrievedTableEvidence> finalTables = new LinkedHashMap<>();
        for (String anchor : anchors) {
            MetaTable mt = bundle.tableMap().get(anchor);
            if (mt != null) {
                finalTables.put(anchor, new RetrievedTableEvidence(
                        mt.tableName(),
                        mt.displayName(),
                        tableSourceTag,
                        round4(tableRrf.getOrDefault(anchor, 0.0))
                ));
            }
        }

        // Real BFS shortest-path completion over undirected meta_relation graph (toggleable for RQ1 ablation)
        if (enableFkCompletion && anchors.size() >= 2) {
            List<String> bridgeTables = findShortestPathBridges(anchors, bundle.tree().relations(), tableRrf);
            for (String bridge : bridgeTables) {
                if (finalTables.size() >= softCap && totalVisibleTables > 5) {
                    break;
                }
                if (!finalTables.containsKey(bridge)) {
                    MetaTable mt = bundle.tableMap().get(bridge);
                    if (mt != null) {
                        double baseScore = tableRrf.getOrDefault(bridge, 0.015);
                        finalTables.put(bridge, new RetrievedTableEvidence(
                                mt.tableName(),
                                mt.displayName(),
                                "FK_PATH_COMPLETION",
                                round4(Math.max(baseScore, 0.016))
                        ));
                    }
                }
            }
        }

        // If anchors were already connected, include next candidate if relevant and bridge it via FK BFS
        int nextIdx = anchorLimit;
        int expandTarget = totalVisibleTables <= 5 ? 3 : 5;
        if (finalTables.size() < expandTarget && sortedTables.size() > nextIdx) {
            Map.Entry<String, Double> extra = sortedTables.get(nextIdx);
            double extraThreshold = "HYBRID".equals(mode) ? 0.010 : 0.005;
            if (!finalTables.containsKey(extra.getKey()) && extra.getValue() >= extraThreshold) {
                MetaTable mt = bundle.tableMap().get(extra.getKey());
                if (mt != null) {
                    finalTables.put(extra.getKey(), new RetrievedTableEvidence(
                            mt.tableName(),
                            mt.displayName(),
                            tableSourceTag,
                            round4(extra.getValue())
                    ));
                    if (enableFkCompletion) {
                        List<String> expandedAnchors = new ArrayList<>(anchors);
                        expandedAnchors.add(extra.getKey());
                        for (String bridge : findShortestPathBridges(expandedAnchors, bundle.tree().relations(), tableRrf)) {
                            if (finalTables.size() >= softCap && totalVisibleTables > 5) {
                                break;
                            }
                            if (!finalTables.containsKey(bridge)) {
                                MetaTable bridgeTbl = bundle.tableMap().get(bridge);
                                if (bridgeTbl != null) {
                                    double baseScore = tableRrf.getOrDefault(bridge, 0.015);
                                    finalTables.put(bridge, new RetrievedTableEvidence(
                                            bridgeTbl.tableName(),
                                            bridgeTbl.displayName(),
                                            "FK_PATH_COMPLETION",
                                            round4(Math.max(baseScore, 0.016))
                                    ));
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Ranking for Columns (filtered to selected tables)
        Map<String, Double> colRrf = fuseByMode(bundle.directory(), "COLUMN", question, qVec, bundle.columnVectors(), 20, mode);
        List<RetrievedColumnEvidence> topCols = colRrf.entrySet().stream()
                .filter(e -> {
                    ColumnHolder ch = bundle.columnMap().get(e.getKey());
                    return ch != null && finalTables.containsKey(ch.tableName());
                })
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(6)
                .map(e -> {
                    ColumnHolder ch = bundle.columnMap().get(e.getKey());
                    return new RetrievedColumnEvidence(
                            ch.tableName(),
                            ch.column().columnName(),
                            ch.column().displayName(),
                            round4(e.getValue())
                    );
                })
                .toList();

        // 3. Ranking for Business Rules
        Map<String, Double> ruleRrf = fuseByMode(bundle.directory(), "RULE", question, qVec, bundle.ruleVectors(), 5, mode);
        List<RetrievedRuleEvidence> matchedRules = new ArrayList<>();
        for (Map.Entry<String, Double> e : ruleRrf.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(3)
                .toList()) {
            Long rid = Long.parseLong(e.getKey());
            BusinessRule rule = bundle.ruleMap().get(rid);
            if (rule != null && ruleMatchesQuestion(rule, question, e.getValue())) {
                matchedRules.add(new RetrievedRuleEvidence(rule.id(), rule.ruleName(), rule.ruleContent()));
            }
        }

        List<RetrievedTableEvidence> tableList = new ArrayList<>(finalTables.values());
        String promptContext = buildSchemaPromptContext(
                bundle.tree(),
                tableList.stream().map(RetrievedTableEvidence::tableName).toList(),
                matchedRules
        );

        return new SchemaRetrievalResult(
                bundle.versionTag(),
                tableList,
                topCols,
                matchedRules,
                promptContext,
                elapsedMs(startNanos)
        );
    }

    /**
     * Bounded Search-Augmented Reasoning (ADR-004): when static guard reports UNKNOWN_TABLE or UNKNOWN_COLUMN,
     * expand the retrieved schema subset with matching missing tables (up to 2) + FK bridges.
     */
    public SchemaRetrievalResult expandSchemaForRepair(
            Long databaseId,
            SchemaRetrievalResult current,
            String offendingToken,
            String repairQuery,
            boolean enableFkCompletion
    ) {
        SchemaIndexBundle bundle = schemaIndices.get(databaseId);
        if (bundle == null || current == null) {
            return current;
        }
        Set<String> selected = new LinkedHashSet<>();
        Map<String, RetrievedTableEvidence> merged = new LinkedHashMap<>();
        for (RetrievedTableEvidence t : current.tables()) {
            selected.add(t.tableName());
            merged.put(t.tableName(), t);
        }
        if (selected.size() >= bundle.tableMap().size()) {
            return current;
        }

        String token = offendingToken == null ? "" : offendingToken.trim().toLowerCase(Locale.ROOT);
        int dot = token.lastIndexOf('.');
        String bareToken = dot >= 0 ? token.substring(dot + 1) : token;
        List<String> added = new ArrayList<>();

        // 1. Direct match by table name or column name across non-selected tables
        if (!bareToken.isBlank()) {
            for (MetaTable mt : bundle.tableMap().values()) {
                if (selected.contains(mt.tableName())) {
                    continue;
                }
                boolean matchesTable = mt.tableName().toLowerCase(Locale.ROOT).contains(bareToken)
                        || bareToken.contains(mt.tableName().toLowerCase(Locale.ROOT));
                boolean matchesCol = mt.columns().stream()
                        .anyMatch(c -> c.isVisible() && c.columnName().equalsIgnoreCase(bareToken));
                if (matchesTable || matchesCol) {
                    added.add(mt.tableName());
                    if (added.size() >= 2) {
                        break;
                    }
                }
            }
        }

        // 2. If direct lookup found nothing, pull top-1 next candidate from BM25+Vector on repair query
        if (added.isEmpty() && repairQuery != null && !repairQuery.isBlank()) {
            double[] qVec = embeddingService.embed(repairQuery);
            Map<String, Double> rrf = fuseRrf(bundle.directory(), "TABLE", repairQuery, qVec, bundle.tableVectors(), 10);
            for (Map.Entry<String, Double> e : rrf.entrySet().stream()
                    .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                    .toList()) {
                if (!selected.contains(e.getKey()) && e.getValue() > 0.005) {
                    added.add(e.getKey());
                    if (added.size() >= 2) {
                        break;
                    }
                }
            }
        }

        if (added.isEmpty()) {
            return current;
        }
        for (String tbl : added) {
            MetaTable mt = bundle.tableMap().get(tbl);
            if (mt != null) {
                selected.add(tbl);
                merged.put(tbl, new RetrievedTableEvidence(mt.tableName(), mt.displayName(), "REPAIR_EXPANSION", 0.015));
            }
        }
        if (enableFkCompletion && selected.size() >= 2) {
            for (String bridge : findShortestPathBridges(new ArrayList<>(selected), bundle.tree().relations(), Map.of())) {
                if (!merged.containsKey(bridge)) {
                    MetaTable mt = bundle.tableMap().get(bridge);
                    if (mt != null) {
                        selected.add(bridge);
                        merged.put(bridge, new RetrievedTableEvidence(mt.tableName(), mt.displayName(), "FK_PATH_COMPLETION", 0.015));
                    }
                }
            }
        }
        List<RetrievedTableEvidence> updatedTables = new ArrayList<>(merged.values());
        String updatedContext = buildSchemaPromptContext(
                bundle.tree(),
                updatedTables.stream().map(RetrievedTableEvidence::tableName).toList(),
                current.rules()
        );
        return new SchemaRetrievalResult(
                current.indexVersion(),
                updatedTables,
                current.columns(),
                current.rules(),
                updatedContext,
                current.latencyMs()
        );
    }

    public List<RetrievedExampleEvidence> retrieveExamples(
            String sourceDbCode,
            String question,
            boolean enableExampleRetrieval,
            String excludeQuestionId
    ) {
        return retrieveExamples(sourceDbCode, question, enableExampleRetrieval, excludeQuestionId, "SIMILAR", 3, null);
    }

    public List<RetrievedExampleEvidence> retrieveExamples(
            String sourceDbCode,
            String question,
            boolean enableExampleRetrieval,
            String excludeQuestionId,
            String exampleSelectionMode,
            int topKExamples
    ) {
        return retrieveExamples(sourceDbCode, question, enableExampleRetrieval, excludeQuestionId, exampleSelectionMode, topKExamples, null);
    }

    public List<RetrievedExampleEvidence> retrieveExamples(
            String sourceDbCode,
            String question,
            boolean enableExampleRetrieval,
            String excludeQuestionId,
            String exampleSelectionMode,
            int topKExamples,
            String exampleDatasetSplit
    ) {
        if (!enableExampleRetrieval || topKExamples <= 0) {
            return List.of();
        }
        int limit = Math.max(1, Math.min(8, topKExamples));
        ExampleIndexBundle bundle = exampleIndex;
        if (bundle == null) {
            rebuildExampleIndex();
            bundle = exampleIndex;
        }
        if (bundle.exampleMap().isEmpty()) {
            return List.of();
        }

        // Strict cross-dataset split isolation:
        // - If exampleDatasetSplit is explicitly specified (e.g. SPIDER_TRAIN / BIRD_TRAIN), restrict strictly to it.
        // - Otherwise for built-in Chinese demo DBs, restrict to DEMO_CURATED so benchmark examples never pollute UI.
        String effectiveSplit = (exampleDatasetSplit != null && !exampleDatasetSplit.isBlank())
                ? exampleDatasetSplit.trim().toUpperCase(Locale.ROOT)
                : (("campus_demo".equalsIgnoreCase(sourceDbCode) || "order_demo".equalsIgnoreCase(sourceDbCode))
                ? "DEMO_CURATED"
                : null);

        Map<String, double[]> eligibleVectors = new LinkedHashMap<>();
        List<FewShotExample> eligiblePool = new ArrayList<>();
        for (FewShotExample ex : bundle.exampleMap().values()) {
            if (!ex.isApproved() || !isSafeTrainSplit(ex.datasetSplit())) {
                continue;
            }
            if (effectiveSplit != null && !effectiveSplit.equalsIgnoreCase(ex.datasetSplit())) {
                continue;
            }
            if (isExcludedExample(ex, excludeQuestionId)) {
                continue;
            }
            eligiblePool.add(ex);
            String key = String.valueOf(ex.id());
            double[] vec = bundle.vectors().get(key);
            if (vec != null) {
                eligibleVectors.put(key, vec);
            }
        }
        if (eligiblePool.isEmpty()) {
            return List.of();
        }

        // RANDOM mode for RQ2 ablation (deterministic per question so reproducible)
        if ("RANDOM".equalsIgnoreCase(exampleSelectionMode)) {
            Collections.shuffle(eligiblePool, new Random((question == null ? "" : question).hashCode()));
            List<RetrievedExampleEvidence> randomOut = new ArrayList<>();
            for (int i = 0; i < Math.min(limit, eligiblePool.size()); i++) {
                FewShotExample ex = eligiblePool.get(i);
                randomOut.add(new RetrievedExampleEvidence(ex.id(), ex.sourceDbCode(), ex.datasetSplit(), ex.question(), 0.50));
            }
            return randomOut;
        }

        double[] qVec = embeddingService.embed(question);
        Map<String, Double> rrf = fuseRrf(bundle.directory(), "EXAMPLE", question, qVec, eligibleVectors, Math.max(40, limit * 10));

        List<RetrievedExampleEvidence> out = new ArrayList<>();
        for (Map.Entry<String, Double> entry : rrf.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .toList()) {
            if (!eligibleVectors.containsKey(entry.getKey())) {
                continue;
            }
            Long exId = Long.parseLong(entry.getKey());
            FewShotExample ex = bundle.exampleMap().get(exId);
            if (ex == null) {
                continue;
            }
            double cosine = embeddingService.cosineSimilarity(qVec, eligibleVectors.get(entry.getKey()));
            double adjusted = sourceDbCode != null && sourceDbCode.equalsIgnoreCase(ex.sourceDbCode())
                    ? Math.min(0.99, Math.max(cosine, 0.55) * 0.7 + entry.getValue() * 12.0)
                    : Math.min(0.95, Math.max(0.0, cosine) * 0.6 + entry.getValue() * 8.0);
            if (adjusted >= 0.25) {
                out.add(new RetrievedExampleEvidence(
                        ex.id(),
                        ex.sourceDbCode(),
                        ex.datasetSplit(),
                        ex.question(),
                        round2(adjusted)
                ));
            }
            if (out.size() >= limit) {
                break;
            }
        }
        return out;
    }

    public String buildExamplePromptSection(List<RetrievedExampleEvidence> examples) {
        if (examples == null || examples.isEmpty()) {
            return "";
        }
        ExampleIndexBundle bundle = exampleIndex;
        StringBuilder sb = new StringBuilder();
        sb.append("Reference Few-Shot Examples (Verified SQL):\n");
        for (RetrievedExampleEvidence ev : examples) {
            FewShotExample full = bundle == null ? null : bundle.exampleMap().get(ev.exampleId());
            if (full == null) {
                full = findExampleById(ev.exampleId());
            }
            sb.append("- Q: ").append(ev.question()).append(" [db=").append(ev.sourceDb()).append("]\n");
            if (full != null && full.sqlText() != null && !full.sqlText().isBlank()) {
                sb.append("  SQL: ").append(full.sqlText().trim()).append('\n');
            }
        }
        return sb.toString();
    }

    public List<FewShotExample> listExamples(String datasetSplit, String sourceDbCode) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, dataset_split, source_db_code, question, sql_text, schema_hint, difficulty, is_approved, created_at
                FROM kb_fewshot_example
                WHERE 1=1
                """);
        Map<String, Object> params = new LinkedHashMap<>();
        if (datasetSplit != null && !datasetSplit.isBlank()) {
            sql.append(" AND dataset_split = :split");
            params.put("split", datasetSplit.trim());
        }
        if (sourceDbCode != null && !sourceDbCode.isBlank()) {
            sql.append(" AND source_db_code = :dbCode");
            params.put("dbCode", sourceDbCode.trim());
        }
        sql.append(" ORDER BY id ASC");

        JdbcClient.StatementSpec spec = jdbc.sql(sql.toString());
        for (Map.Entry<String, Object> p : params.entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        return spec.query((rs, n) -> new FewShotExample(
                rs.getLong("id"),
                rs.getString("dataset_split"),
                rs.getString("source_db_code"),
                rs.getString("question"),
                rs.getString("sql_text"),
                nonNull(rs.getString("schema_hint"), ""),
                nonNull(rs.getString("difficulty"), "MEDIUM"),
                rs.getInt("is_approved") == 1,
                formatTs(rs.getTimestamp("created_at"))
        )).list();
    }

    public FewShotExample createExample(SaveExampleRequest req) {
        String split = req.datasetSplit().trim().toUpperCase(Locale.ROOT);
        if (!isSafeTrainSplit(split)) {
            throw ApiException.badRequest("防泄漏校验拒绝：示例库严禁写入 DEV/TEST 评测集划分 (" + split + ")");
        }
        int approved = (req.isApproved() == null || req.isApproved()) ? 1 : 0;
        jdbc.sql("""
                        INSERT INTO kb_fewshot_example (dataset_split, source_db_code, question, sql_text, schema_hint, difficulty, is_approved, created_at)
                        VALUES (:split, :dbCode, :question, :sqlText, :hint, :diff, :approved, NOW())
                        """)
                .param("split", split)
                .param("dbCode", req.sourceDbCode().trim())
                .param("question", req.question().trim())
                .param("sqlText", req.sqlText().trim())
                .param("hint", nonNull(req.schemaHint(), ""))
                .param("diff", nonNull(req.difficulty(), "MEDIUM").toUpperCase(Locale.ROOT))
                .param("approved", approved)
                .update();

        List<FewShotExample> all = listExamples(null, null);
        rebuildExampleIndex();
        return all.get(all.size() - 1);
    }

    public FewShotExample updateExample(Long exampleId, SaveExampleRequest req) {
        String split = req.datasetSplit().trim().toUpperCase(Locale.ROOT);
        if (!isSafeTrainSplit(split)) {
            throw ApiException.badRequest("防泄漏校验拒绝：示例库严禁写入 DEV/TEST 评测集划分 (" + split + ")");
        }
        int approved = (req.isApproved() == null || req.isApproved()) ? 1 : 0;
        int updated = jdbc.sql("""
                        UPDATE kb_fewshot_example
                        SET dataset_split = :split,
                            source_db_code = :dbCode,
                            question = :question,
                            sql_text = :sqlText,
                            schema_hint = :hint,
                            difficulty = :diff,
                            is_approved = :approved
                        WHERE id = :id
                        """)
                .param("split", split)
                .param("dbCode", req.sourceDbCode().trim())
                .param("question", req.question().trim())
                .param("sqlText", req.sqlText().trim())
                .param("hint", nonNull(req.schemaHint(), ""))
                .param("diff", nonNull(req.difficulty(), "MEDIUM").toUpperCase(Locale.ROOT))
                .param("approved", approved)
                .param("id", exampleId)
                .update();
        if (updated == 0) {
            throw ApiException.notFound("示例记录不存在: " + exampleId);
        }
        rebuildExampleIndex();
        FewShotExample refreshed = findExampleById(exampleId);
        if (refreshed == null) {
            throw ApiException.notFound("示例记录不存在: " + exampleId);
        }
        return refreshed;
    }

    public synchronized Map<String, Object> bulkUpsertExamples(
            String datasetSplit,
            List<SaveExampleRequest> items,
            boolean replaceSplit,
            Set<String> forbiddenDbCodes
    ) {
        String split = datasetSplit == null ? "" : datasetSplit.trim().toUpperCase(Locale.ROOT);
        if (!isSafeTrainSplit(split)) {
            throw ApiException.badRequest("防泄漏校验拒绝：批量导入严禁写入 DEV/TEST 评测集划分 (" + split + ")");
        }
        Set<String> blockedDbs = new LinkedHashSet<>();
        if (forbiddenDbCodes != null) {
            for (String code : forbiddenDbCodes) {
                if (code != null && !code.isBlank()) {
                    blockedDbs.add(code.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        for (SaveExampleRequest item : items) {
            String dbCode = item.sourceDbCode() == null ? "" : item.sourceDbCode().trim().toLowerCase(Locale.ROOT);
            if (blockedDbs.contains(dbCode)) {
                throw ApiException.badRequest("防泄漏校验拒绝：训练集示例库禁止包含验证/测试库 (" + item.sourceDbCode() + ")");
            }
        }
        int deleted = 0;
        if (replaceSplit) {
            deleted = jdbc.sql("DELETE FROM kb_fewshot_example WHERE dataset_split = :split")
                    .param("split", split)
                    .update();
        }
        int inserted = 0;
        for (SaveExampleRequest item : items) {
            int approved = (item.isApproved() == null || item.isApproved()) ? 1 : 0;
            jdbc.sql("""
                            INSERT INTO kb_fewshot_example (dataset_split, source_db_code, question, sql_text, schema_hint, difficulty, is_approved, created_at)
                            VALUES (:split, :dbCode, :question, :sqlText, :hint, :diff, :approved, NOW())
                            """)
                    .param("split", split)
                    .param("dbCode", item.sourceDbCode().trim())
                    .param("question", item.question().trim())
                    .param("sqlText", item.sqlText().trim())
                    .param("hint", nonNull(item.schemaHint(), ""))
                    .param("diff", nonNull(item.difficulty(), "MEDIUM").toUpperCase(Locale.ROOT))
                    .param("approved", approved)
                    .update();
            inserted++;
        }
        IndexSnapshot snap = rebuildExampleIndex();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("datasetSplit", split);
        out.put("deleted", deleted);
        out.put("inserted", inserted);
        out.put("activeSnapshot", snap.versionTag());
        out.put("totalIndexedDocs", snap.docCount());
        return out;
    }

    public IndexSnapshot deleteExample(Long exampleId) {
        int removed = jdbc.sql("DELETE FROM kb_fewshot_example WHERE id = :id")
                .param("id", exampleId)
                .update();
        if (removed == 0) {
            throw ApiException.notFound("示例记录不存在: " + exampleId);
        }
        return rebuildExampleIndex();
    }

    public List<IndexSnapshot> listSnapshots() {
        return jdbc.sql("""
                        SELECT s.id, s.database_id, COALESCE(d.db_name, '全局审核示例库（严禁混入 Dev/Test）') AS db_name,
                               s.index_type, s.version_tag, s.embedding_model, s.doc_count, s.is_active, s.created_at
                        FROM kb_index_snapshot s
                        LEFT JOIN ds_database d ON s.database_id = d.id
                        ORDER BY s.is_active DESC, s.id DESC
                        """)
                .query((rs, n) -> {
                    long dbIdRaw = rs.getLong("database_id");
                    Long dbId = rs.wasNull() ? null : dbIdRaw;
                    return new IndexSnapshot(
                            rs.getLong("id"),
                            dbId,
                            rs.getString("db_name"),
                            rs.getString("index_type"),
                            rs.getString("version_tag"),
                            rs.getString("embedding_model"),
                            rs.getInt("doc_count"),
                            rs.getInt("is_active") == 1,
                            formatTs(rs.getTimestamp("created_at"))
                    );
                })
                .list();
    }

    public FewShotExample findExampleById(Long id) {
        return jdbc.sql("""
                        SELECT id, dataset_split, source_db_code, question, sql_text, schema_hint, difficulty, is_approved, created_at
                        FROM kb_fewshot_example
                        WHERE id = :id
                        """)
                .param("id", id)
                .query((rs, n) -> new FewShotExample(
                        rs.getLong("id"),
                        rs.getString("dataset_split"),
                        rs.getString("source_db_code"),
                        rs.getString("question"),
                        rs.getString("sql_text"),
                        nonNull(rs.getString("schema_hint"), ""),
                        nonNull(rs.getString("difficulty"), "MEDIUM"),
                        rs.getInt("is_approved") == 1,
                        formatTs(rs.getTimestamp("created_at"))
                ))
                .optional()
                .orElse(null);
    }

    private IndexSnapshot persistSnapshot(
            Long databaseId,
            String dbName,
            String indexType,
            String versionTag,
            int docCount,
            String indexPath
    ) {
        if (databaseId == null) {
            jdbc.sql("UPDATE kb_index_snapshot SET is_active = 0 WHERE database_id IS NULL AND index_type = :type")
                    .param("type", indexType)
                    .update();
        } else {
            jdbc.sql("UPDATE kb_index_snapshot SET is_active = 0 WHERE database_id = :dbId AND index_type = :type")
                    .param("dbId", databaseId)
                    .param("type", indexType)
                    .update();
        }

        String embModel = embeddingService.activeEmbeddingModel();
        jdbc.sql("""
                        INSERT INTO kb_index_snapshot (database_id, index_type, version_tag, embedding_model, doc_count, index_path, is_active, created_at)
                        VALUES (:dbId, :type, :tag, :model, :cnt, :path, 1, NOW())
                        """)
                .param("dbId", databaseId)
                .param("type", indexType)
                .param("tag", versionTag)
                .param("model", embModel)
                .param("cnt", docCount)
                .param("path", indexPath)
                .update();

        return jdbc.sql("""
                        SELECT id, created_at FROM kb_index_snapshot WHERE version_tag = :tag
                        """)
                .param("tag", versionTag)
                .query((rs, n) -> new IndexSnapshot(
                        rs.getLong("id"),
                        databaseId,
                        dbName,
                        indexType,
                        versionTag,
                        embModel,
                        docCount,
                        true,
                        formatTs(rs.getTimestamp("created_at"))
                ))
                .single();
    }

    private Map<String, Double> fuseByMode(
            ByteBuffersDirectory directory,
            String docType,
            String question,
            double[] queryVec,
            Map<String, double[]> candidateVectors,
            int topK,
            String mode
    ) {
        if ("BM25".equals(mode)) {
            Map<String, Integer> bm25Ranks = searchBm25Ranks(directory, docType, question, Math.max(topK * 2, 20));
            Map<String, Double> scores = new LinkedHashMap<>();
            for (String id : candidateVectors.keySet()) {
                Integer r = bm25Ranks.get(id);
                scores.put(id, r == null ? 0.0 : (1.0 / (RRF_K + r)));
            }
            return scores;
        }
        if ("VECTOR".equals(mode)) {
            List<Map.Entry<String, Double>> vecScored = new ArrayList<>();
            for (Map.Entry<String, double[]> entry : candidateVectors.entrySet()) {
                double sim = queryVec == null ? 0.0 : embeddingService.cosineSimilarity(queryVec, entry.getValue());
                vecScored.add(Map.entry(entry.getKey(), sim));
            }
            vecScored.sort(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry::getKey));
            Map<String, Double> scores = new LinkedHashMap<>();
            int rank = 1;
            for (Map.Entry<String, Double> entry : vecScored) {
                scores.put(entry.getKey(), entry.getValue() > 0.01 ? (1.0 / (RRF_K + rank++)) : 0.0);
            }
            return scores;
        }
        return fuseRrf(directory, docType, question, queryVec, candidateVectors, topK);
    }

    private static String normalizeRetrievalMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return "HYBRID";
        }
        String u = raw.trim().toUpperCase(Locale.ROOT);
        if ("BM25".equals(u) || "VECTOR".equals(u)) {
            return u;
        }
        return "HYBRID";
    }

    private static boolean isExcludedExample(FewShotExample ex, String excludeQuestionId) {
        if (excludeQuestionId == null || excludeQuestionId.isBlank()) {
            return false;
        }
        return excludeQuestionId.equalsIgnoreCase(String.valueOf(ex.id()))
                || excludeQuestionId.trim().equalsIgnoreCase(ex.question().trim());
    }

    /**
     * Combines Lucene 9.12 BM25 rank and dense cosine similarity rank via Reciprocal Rank Fusion.
     */
    private Map<String, Double> fuseRrf(
            ByteBuffersDirectory directory,
            String docType,
            String question,
            double[] queryVec,
            Map<String, double[]> candidateVectors,
            int topK
    ) {
        Map<String, Integer> bm25Ranks = searchBm25Ranks(directory, docType, question, Math.max(topK * 2, 20));

        List<Map.Entry<String, Double>> vecScored = new ArrayList<>();
        for (Map.Entry<String, double[]> entry : candidateVectors.entrySet()) {
            double sim = embeddingService.cosineSimilarity(queryVec, entry.getValue());
            vecScored.add(Map.entry(entry.getKey(), sim));
        }
        vecScored.sort(Map.Entry.<String, Double>comparingByValue().reversed().thenComparing(Map.Entry::getKey));

        Map<String, Integer> vecRanks = new HashMap<>();
        int rank = 1;
        for (Map.Entry<String, Double> entry : vecScored) {
            if (entry.getValue() > 0.01) {
                vecRanks.put(entry.getKey(), rank++);
            }
        }

        Set<String> allIds = new LinkedHashSet<>();
        allIds.addAll(bm25Ranks.keySet());
        allIds.addAll(vecRanks.keySet());
        if (allIds.isEmpty()) {
            allIds.addAll(candidateVectors.keySet());
        }

        Map<String, Double> rrfScores = new LinkedHashMap<>();
        for (String id : allIds) {
            double score = 0.0;
            Integer bRank = bm25Ranks.get(id);
            if (bRank != null) {
                score += W_BM25 / (RRF_K + bRank);
                // Tiny deterministic tie-breaker preferring stronger exact lexical BM25 rank
                // when rank-swap sums (e.g., 3+4 vs 4+3) produce an exact RRF tie (preserves 4-decimal RRF).
                score += 1e-6 / bRank;
            }
            Integer vRank = vecRanks.get(id);
            if (vRank != null) {
                score += W_VEC / (RRF_K + vRank);
            }
            rrfScores.put(id, score);
        }
        if ("TABLE".equals(docType)) {
            log.debug("TABLE retrieval question='{}' bm25Ranks={} vecRanks={} rrf={}", question, bm25Ranks, vecRanks, rrfScores);
        }
        return rrfScores;
    }

    private Map<String, Integer> searchBm25Ranks(
            ByteBuffersDirectory directory,
            String docType,
            String queryText,
            int maxHits
    ) {
        Map<String, Integer> ranks = new LinkedHashMap<>();
        List<String> terms = tokenizeQuery(preprocessText(queryText));
        if (terms.isEmpty()) {
            return ranks;
        }

        try (DirectoryReader reader = DirectoryReader.open(directory)) {
            IndexSearcher searcher = new IndexSearcher(reader);
            searcher.setSimilarity(new BM25Similarity());

            BooleanQuery.Builder contentQuery = new BooleanQuery.Builder();
            for (String term : terms) {
                contentQuery.add(new TermQuery(new Term("content", term)), BooleanClause.Occur.SHOULD);
            }

            BooleanQuery fullQuery = new BooleanQuery.Builder()
                    .add(new TermQuery(new Term("docType", docType)), BooleanClause.Occur.FILTER)
                    .add(contentQuery.build(), BooleanClause.Occur.MUST)
                    .build();

            TopDocs topDocs = searcher.search(fullQuery, maxHits);
            StoredFields storedFields = searcher.storedFields();
            int rank = 1;
            for (ScoreDoc sd : topDocs.scoreDocs) {
                Document doc = storedFields.document(sd.doc);
                String docId = doc.get("docId");
                if (docId != null) {
                    ranks.put(docId, rank++);
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Lucene BM25 search failed", e);
        }
        return ranks;
    }

    /**
     * Undirected BFS shortest-path completion over meta_relation.
     * Ties between equal-length paths are broken by higher RRF score so the most relevant bridge table wins.
     */
    private List<String> findShortestPathBridges(
            List<String> anchors,
            List<MetaRelation> relations,
            Map<String, Double> rrfScores
    ) {
        Map<String, List<String>> adj = new HashMap<>();
        for (MetaRelation rel : relations) {
            adj.computeIfAbsent(rel.fromTable(), k -> new ArrayList<>()).add(rel.toTable());
            adj.computeIfAbsent(rel.toTable(), k -> new ArrayList<>()).add(rel.fromTable());
        }
        for (List<String> neighbors : adj.values()) {
            neighbors.sort(Comparator.comparingDouble((String t) -> rrfScores.getOrDefault(t, 0.0)).reversed()
                    .thenComparing(Comparator.naturalOrder()));
        }

        Set<String> anchorSet = new LinkedHashSet<>(anchors);
        Set<String> bridges = new LinkedHashSet<>();

        for (int i = 0; i < anchors.size(); i++) {
            for (int j = i + 1; j < anchors.size(); j++) {
                String start = anchors.get(i);
                String goal = anchors.get(j);
                List<String> path = bfsShortestPath(start, goal, adj);
                if (path.size() > 2) {
                    for (int k = 1; k < path.size() - 1; k++) {
                        String mid = path.get(k);
                        if (!anchorSet.contains(mid)) {
                            bridges.add(mid);
                        }
                    }
                }
            }
        }
        return new ArrayList<>(bridges);
    }

    private List<String> bfsShortestPath(String start, String goal, Map<String, List<String>> adj) {
        if (start.equals(goal)) {
            return List.of(start);
        }
        Queue<String> queue = new ArrayDeque<>();
        Map<String, String> parent = new HashMap<>();
        queue.add(start);
        parent.put(start, "");

        while (!queue.isEmpty()) {
            String cur = queue.poll();
            for (String next : adj.getOrDefault(cur, List.of())) {
                if (!parent.containsKey(next)) {
                    parent.put(next, cur);
                    if (next.equals(goal)) {
                        List<String> path = new ArrayList<>();
                        String node = goal;
                        while (!node.isEmpty()) {
                            path.add(0, node);
                            node = parent.getOrDefault(node, "");
                        }
                        return path;
                    }
                    queue.add(next);
                }
            }
        }
        return List.of();
    }

    private boolean ruleMatchesQuestion(BusinessRule rule, String question, double rrfScore) {
        if (rrfScore >= 0.015) {
            return true;
        }
        if (rule.keywords() != null && !rule.keywords().isBlank()) {
            String qLower = question.toLowerCase(Locale.ROOT);
            for (String kw : rule.keywords().split("[,，、\\s]+")) {
                String trimmed = kw.trim().toLowerCase(Locale.ROOT);
                if (trimmed.length() >= 2 && qLower.contains(trimmed)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String buildTableCardText(MetaTable table) {
        StringBuilder sb = new StringBuilder();
        // Boost table identity (tableName & displayName) so primary entity concepts outweigh FK references
        sb.append(table.tableName()).append(' ')
                .append(table.displayName()).append(' ')
                .append(table.displayName()).append(' ')
                .append(table.displayName()).append(' ')
                .append(table.businessDesc()).append(' ');
        for (MetaColumn col : table.columns()) {
            if (!col.isVisible()) {
                continue;
            }
            sb.append(col.columnName()).append(' ')
                    .append(col.displayName()).append(' ');
            // Avoid leaking target-table names from FK column descriptions into bridge-table scoring
            if (col.foreignKeyRef() == null || col.foreignKeyRef().isBlank()) {
                sb.append(col.businessDesc()).append(' ');
            }
            if (col.enumDict() != null) {
                for (Map.Entry<String, String> e : col.enumDict().entrySet()) {
                    sb.append(e.getKey()).append(' ').append(e.getValue()).append(' ');
                }
            }
            if (col.sampleValues() != null) {
                for (String sv : col.sampleValues()) {
                    sb.append(sv).append(' ');
                }
            }
        }
        return sb.toString();
    }

    private static String buildColumnCardText(MetaTable table, MetaColumn col) {
        StringBuilder sb = new StringBuilder();
        sb.append(table.tableName()).append(' ')
                .append(table.displayName()).append(' ')
                .append(col.columnName()).append(' ')
                .append(col.displayName()).append(' ')
                .append(col.businessDesc()).append(' ');
        if (col.enumDict() != null) {
            for (Map.Entry<String, String> e : col.enumDict().entrySet()) {
                sb.append(e.getKey()).append(' ').append(e.getValue()).append(' ');
            }
        }
        if (col.sampleValues() != null) {
            for (String sv : col.sampleValues()) {
                sb.append(sv).append(' ');
            }
        }
        return sb.toString();
    }

    private static String buildSchemaPromptContext(
            DatabaseSchemaTree tree,
            List<String> selectedTables,
            List<RetrievedRuleEvidence> rules
    ) {
        Set<String> tableSet = new LinkedHashSet<>(selectedTables);
        StringBuilder sb = new StringBuilder();
        sb.append("Database: ").append(tree.database().dbCode()).append(" (").append(tree.database().dbName()).append(")\n");
        sb.append("Tables:\n");
        for (MetaTable t : tree.tables()) {
            if (!tableSet.isEmpty() && !tableSet.contains(t.tableName())) {
                continue;
            }
            sb.append("- ").append(t.tableName()).append(" (").append(t.displayName()).append("): ");
            List<String> colDesc = new ArrayList<>();
            for (MetaColumn c : t.columns()) {
                if (!c.isVisible()) {
                    continue;
                }
                StringBuilder cb = new StringBuilder();
                cb.append(c.columnName()).append(' ').append(c.dataType());
                if (c.displayName() != null && !c.displayName().equals(c.columnName())) {
                    cb.append("[").append(c.displayName()).append("]");
                }
                if (c.enumDict() != null && !c.enumDict().isEmpty()) {
                    cb.append(" enum=").append(c.enumDict());
                }
                colDesc.add(cb.toString());
            }
            sb.append(String.join(", ", colDesc)).append('\n');
        }
        sb.append("Foreign Keys:\n");
        for (MetaRelation r : tree.relations()) {
            if (tableSet.isEmpty() || (tableSet.contains(r.fromTable()) && tableSet.contains(r.toTable()))) {
                sb.append("- ").append(r.fromTable()).append('.').append(r.fromColumn())
                        .append(" = ").append(r.toTable()).append('.').append(r.toColumn()).append('\n');
            }
        }
        if (!rules.isEmpty()) {
            sb.append("Business Rules:\n");
            for (RetrievedRuleEvidence r : rules) {
                sb.append("- ").append(r.ruleName()).append(": ").append(r.content()).append('\n');
            }
        }
        return sb.toString();
    }

    private List<String> tokenizeQuery(String text) {
        List<String> tokens = new ArrayList<>();
        try (TokenStream ts = analyzer.tokenStream("content", text)) {
            CharTermAttribute termAttr = ts.addAttribute(CharTermAttribute.class);
            ts.reset();
            while (ts.incrementToken()) {
                String token = termAttr.toString();
                if (!token.isBlank()) {
                    tokens.add(token);
                }
            }
            ts.end();
        } catch (IOException ignored) {
            // Return whatever tokens were extracted
        }
        return tokens;
    }

    private static Analyzer createBilingualAnalyzer() {
        return new Analyzer() {
            @Override
            protected TokenStreamComponents createComponents(String fieldName) {
                Tokenizer source = new StandardTokenizer();
                TokenStream stream = new LowerCaseFilter(source);
                stream = new CJKBigramFilter(stream, CJKBigramFilter.HAN, false);
                return new TokenStreamComponents(source, stream);
            }
        };
    }

    private static String preprocessText(String text) {
        if (text == null) {
            return "";
        }
        return text + " " + text.replace('_', ' ');
    }

    public static boolean isSafeTrainSplit(String split) {
        if (split == null || split.isBlank()) {
            return false;
        }
        String upper = split.trim().toUpperCase(Locale.ROOT);
        return !upper.contains("DEV") && !upper.contains("TEST");
    }

    private static double round4(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(1L, (System.nanoTime() - startNanos) / 1_000_000L);
    }

    private static String formatTs(Timestamp ts) {
        return ts == null ? "-" : ts.toLocalDateTime().format(TS_FMT);
    }

    private static String nonNull(String val, String fallback) {
        return (val == null || val.isBlank()) ? fallback : val;
    }

    private record ColumnHolder(String tableName, MetaColumn column) {}

    private record SchemaIndexBundle(
            String versionTag,
            ByteBuffersDirectory directory,
            DatabaseSchemaTree tree,
            Map<String, MetaTable> tableMap,
            Map<String, ColumnHolder> columnMap,
            Map<Long, BusinessRule> ruleMap,
            Map<String, double[]> tableVectors,
            Map<String, double[]> columnVectors,
            Map<String, double[]> ruleVectors
    ) {}

    private record ExampleIndexBundle(
            String versionTag,
            ByteBuffersDirectory directory,
            Map<Long, FewShotExample> exampleMap,
            Map<String, double[]> vectors
    ) {}
}
