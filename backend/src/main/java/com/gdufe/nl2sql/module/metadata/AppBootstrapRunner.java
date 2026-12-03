package com.gdufe.nl2sql.module.metadata;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gdufe.nl2sql.common.DbDialectHelper;
import com.gdufe.nl2sql.config.Nl2SqlProperties;
import com.gdufe.nl2sql.module.knowledge.LuceneHybridRetrievalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Idempotent bootstrap runner that prepares read-only demo SQLite databases,
 * seeds default users, registers data sources, syncs physical JDBC metadata,
 * applies Chinese semantic annotations, seeds business rules & few-shot examples,
 * and builds initial Apache Lucene hybrid indices.
 */
@Component
public class AppBootstrapRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AppBootstrapRunner.class);

    private final Nl2SqlProperties properties;
    private final DemoSqliteBuilder demoSqliteBuilder;
    private final JdbcClient jdbc;
    private final DbDialectHelper dialect;
    private final ObjectMapper objectMapper;
    private final JdbcMetadataSyncService syncService;
    private final LuceneHybridRetrievalService retrievalService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AppBootstrapRunner(
            Nl2SqlProperties properties,
            DemoSqliteBuilder demoSqliteBuilder,
            JdbcClient jdbc,
            DbDialectHelper dialect,
            ObjectMapper objectMapper,
            JdbcMetadataSyncService syncService,
            LuceneHybridRetrievalService retrievalService
    ) {
        this.properties = properties;
        this.demoSqliteBuilder = demoSqliteBuilder;
        this.jdbc = jdbc;
        this.dialect = dialect;
        this.objectMapper = objectMapper;
        this.syncService = syncService;
        this.retrievalService = retrievalService;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        Path dataDir = Path.of(properties.getDemo().getDataDir()).toAbsolutePath().normalize();
        Path campusDb = demoSqliteBuilder.ensureCampusDemo(dataDir);
        Path orderDb = demoSqliteBuilder.ensureOrderDemo(dataDir);

        seedUserIfAbsent("admin", "demo-password", "系统管理员", "ADMIN");
        seedUserIfAbsent("analyst", "demo-password", "业务查询员", "USER");

        Long campusId = upsertDatabase(
                "campus_demo",
                "校园学生与选课库",
                "SQLITE",
                campusDb.toString(),
                "模拟 5 个学院、专业、学生、课程与选课记录（含重修/未出分/多表外键），只读隔离运行"
        );
        Long orderId = upsertDatabase(
                "order_demo",
                "小型电商订单库",
                "SQLITE",
                orderDb.toString(),
                "客户、商品、订单与订单明细 4 表结构，用于验证跨业务域切换与严格 Schema 隔离"
        );

        syncIfEmpty(campusId);
        syncIfEmpty(orderId);

        annotateCampusMetadata(campusId);
        annotateOrderMetadata(orderId);

        seedDefaultRules(campusId, orderId);
        seedDefaultExamples();

        retrievalService.rebuildAllIndices(null, true);
        log.info("NL2SQL bootstrap complete (campusDb={}, orderDb={})", campusDb, orderDb);
    }

    private void seedUserIfAbsent(String username, String rawPassword, String displayName, String role) {
        Integer count = jdbc.sql("SELECT COUNT(*) FROM sys_user WHERE username = :u")
                .param("u", username)
                .query(Integer.class)
                .single();
        if (count == 0) {
            jdbc.sql("""
                            INSERT INTO sys_user (username, password_hash, display_name, role, status, created_at, updated_at)
                            VALUES (:u, :pw, :dn, :role, 1, NOW(), NOW())
                            """)
                    .param("u", username)
                    .param("pw", passwordEncoder.encode(rawPassword))
                    .param("dn", displayName)
                    .param("role", role)
                    .update();
        }
    }

    private Long upsertDatabase(String dbCode, String dbName, String dbType, String connRef, String desc) {
        Long existing = jdbc.sql("SELECT id FROM ds_database WHERE db_code = :code")
                .param("code", dbCode)
                .query(Long.class)
                .optional()
                .orElse(null);
        if (existing != null) {
            jdbc.sql("UPDATE ds_database SET connection_ref = :ref, updated_at = NOW() WHERE id = :id")
                    .param("ref", connRef)
                    .param("id", existing)
                    .update();
            return existing;
        }
        jdbc.sql("""
                        INSERT INTO ds_database (db_code, db_name, db_type, connection_ref, readonly_user, description, is_benchmark, status, created_at, updated_at)
                        VALUES (:code, :name, :type, :ref, 'readonly_uri', :desc, 0, 1, NOW(), NOW())
                        """)
                .param("code", dbCode)
                .param("name", dbName)
                .param("type", dbType)
                .param("ref", connRef)
                .param("desc", desc)
                .update();
        return jdbc.sql("SELECT id FROM ds_database WHERE db_code = :code")
                .param("code", dbCode)
                .query(Long.class)
                .single();
    }

    private void syncIfEmpty(Long databaseId) {
        Integer tblCount = jdbc.sql("SELECT COUNT(*) FROM meta_table WHERE database_id = :dbId")
                .param("dbId", databaseId)
                .query(Integer.class)
                .single();
        if (tblCount == 0) {
            syncService.syncDatabase(databaseId);
        }
    }

    private void annotateCampusMetadata(Long dbId) {
        annotateTable(dbId, "colleges", "学院表", "学校下属各教学学院基础信息，每行代表一个学院");
        annotateColumn(dbId, "colleges", "college_id", "学院ID", "主键标识", null, null);
        annotateColumn(dbId, "colleges", "college_code", "学院编码", "唯一英文编码", null, List.of("CS", "ECON", "LAW", "FIN", "STAT"));
        annotateColumn(dbId, "colleges", "college_name", "学院名称", "中文全称", null, List.of("计算机学院", "经济学院", "法学院", "金融学院", "统计与数学学院"));
        annotateColumn(dbId, "colleges", "building_name", "办公教学楼", "所属楼栋名称", null, null);

        annotateTable(dbId, "majors", "专业表", "各学院开设的本科与研究生专业目录");
        annotateColumn(dbId, "majors", "major_id", "专业ID", "主键标识", null, null);
        annotateColumn(dbId, "majors", "college_id", "所属学院ID", "关联 colleges.college_id", null, null);
        annotateColumn(dbId, "majors", "major_name", "专业名称", "专业中文全称", null, List.of("计算机科学与技术", "软件工程", "经济学", "金融学"));
        annotateColumn(dbId, "majors", "degree_type", "学位类型", "工学/经济学/法学/理学", null, null);

        annotateTable(dbId, "students", "学生表", "全校合成学生学籍档案，区分培养层次与学籍状态");
        annotateColumn(dbId, "students", "student_id", "学生ID", "主键标识", null, null);
        annotateColumn(dbId, "students", "student_no", "学号", "唯一学号", null, null);
        annotateColumn(dbId, "students", "student_name", "姓名", "合成中文姓名", null, null);
        annotateColumn(dbId, "students", "gender", "性别", "性别编码（M男/F女）", orderedMap("M", "男", "F", "女"), null);
        annotateColumn(dbId, "students", "college_id", "学院ID", "外键指向学院表", null, null);
        annotateColumn(dbId, "students", "major_id", "专业ID", "外键指向专业表", null, null);
        annotateColumn(dbId, "students", "enroll_year", "入学年份", "年级/入学年份", null, List.of("2021", "2022", "2023", "2024"));
        annotateColumn(dbId, "students", "education_level", "培养层次", "本科生或硕士生枚举值",
                orderedMap("undergraduate", "本科生", "master", "硕士研究生"), null);
        annotateColumn(dbId, "students", "student_status", "学籍状态", "在读/毕业/休学状态码",
                orderedMap("enrolled", "在读", "graduated", "已毕业", "suspended", "休学"), null);

        annotateTable(dbId, "courses", "课程表", "各学院开设课程目录与学分属性");
        annotateColumn(dbId, "courses", "course_id", "课程ID", "主键标识", null, null);
        annotateColumn(dbId, "courses", "course_code", "课程号", "唯一课程代码", null, null);
        annotateColumn(dbId, "courses", "course_name", "课程名称", "中文课程名称", null, List.of("数据库系统原理", "数据结构与算法", "宏观经济学"));
        annotateColumn(dbId, "courses", "college_id", "开课学院ID", "外键指向学院表", null, null);
        annotateColumn(dbId, "courses", "credits", "学分", "课程学分数值", null, null);
        annotateColumn(dbId, "courses", "course_type", "课程类别", "必修课/选修课",
                orderedMap("required", "必修课", "elective", "选修课"), null);

        annotateTable(dbId, "enrollments", "选课记录表", "学生分学期选课与成绩明细，允许同一课程重修及未出分 NULL 成绩");
        annotateColumn(dbId, "enrollments", "enrollment_id", "选课ID", "主键标识", null, null);
        annotateColumn(dbId, "enrollments", "student_id", "学生ID", "外键指向学生表", null, null);
        annotateColumn(dbId, "enrollments", "course_id", "课程ID", "外键指向课程表", null, null);
        annotateColumn(dbId, "enrollments", "semester", "学期", "格式如 2024-Spring / 2024-Fall", null,
                List.of("2024-Spring", "2024-Summer", "2024-Fall", "2025-Spring"));
        annotateColumn(dbId, "enrollments", "score", "成绩", "百分制成绩（平均成绩/均分），在修课程可为空", null, null);
        annotateColumn(dbId, "enrollments", "status", "修读状态", "正常/重修/退课状态",
                orderedMap("normal", "正常", "retake", "重修", "dropped", "退课"), null);
    }

    private void annotateOrderMetadata(Long dbId) {
        annotateTable(dbId, "customers", "客户表", "电商注册客户与会员等级档案");
        annotateColumn(dbId, "customers", "customer_id", "客户ID", "主键标识", null, null);
        annotateColumn(dbId, "customers", "customer_name", "客户姓名", "客户名称", null, null);
        annotateColumn(dbId, "customers", "region", "所在区域", "华南/华东/华北/西南", null, List.of("华南", "华东", "华北", "西南"));
        annotateColumn(dbId, "customers", "member_level", "会员等级", "普通/银卡/金卡会员",
                orderedMap("standard", "普通", "silver", "银卡", "gold", "金卡"), null);
        annotateColumn(dbId, "customers", "registered_at", "注册日期", "YYYY-MM-DD", null, null);

        annotateTable(dbId, "products", "商品表", "SKU 类目、单价与库存");
        annotateColumn(dbId, "products", "product_id", "商品ID", "主键标识", null, null);
        annotateColumn(dbId, "products", "product_name", "商品名称", "中文商品名", null, List.of("无线机械键盘", "降噪耳机Pro", "数据库系统概念"));
        annotateColumn(dbId, "products", "category", "商品类目", "数码/图书/办公/家居", null, List.of("数码", "图书", "办公", "家居"));
        annotateColumn(dbId, "products", "unit_price", "单价", "人民币单价（元）", null, null);
        annotateColumn(dbId, "products", "stock_qty", "库存数量", "当前可用库存件数", null, null);

        annotateTable(dbId, "orders", "订单表", "客户下单主表与金额汇总");
        annotateColumn(dbId, "orders", "order_id", "订单ID", "主键标识", null, null);
        annotateColumn(dbId, "orders", "customer_id", "客户ID", "关联客户表", null, null);
        annotateColumn(dbId, "orders", "order_date", "下单日期", "YYYY-MM-DD", null, null);
        annotateColumn(dbId, "orders", "order_status", "订单状态", "已支付/已发货/已取消",
                orderedMap("paid", "已支付", "shipped", "已发货", "cancelled", "已取消"), null);
        annotateColumn(dbId, "orders", "total_amount", "订单总额", "实付总额（元）", null, null);

        annotateTable(dbId, "order_items", "订单明细表", "订单内逐条商品购买数量与小计");
        annotateColumn(dbId, "order_items", "item_id", "明细ID", "主键标识", null, null);
        annotateColumn(dbId, "order_items", "order_id", "订单ID", "关联订单表", null, null);
        annotateColumn(dbId, "order_items", "product_id", "商品ID", "关联商品表", null, null);
        annotateColumn(dbId, "order_items", "quantity", "购买数量", "件数", null, null);
        annotateColumn(dbId, "order_items", "item_amount", "明细金额", "商品行小计金额（元）", null, null);
    }

    private void annotateTable(Long dbId, String tableName, String displayName, String desc) {
        jdbc.sql("""
                        UPDATE meta_table
                        SET display_name = CASE WHEN display_name IS NULL OR display_name = '' THEN :dn ELSE display_name END,
                            business_desc = CASE WHEN business_desc IS NULL OR business_desc = '' THEN :desc ELSE business_desc END
                        WHERE database_id = :dbId AND table_name = :t
                        """)
                .param("dn", displayName)
                .param("desc", desc)
                .param("dbId", dbId)
                .param("t", tableName)
                .update();
    }

    private void annotateColumn(
            Long dbId,
            String tableName,
            String colName,
            String displayName,
            String desc,
            Map<String, String> enumDict,
            List<String> sampleValues
    ) {
        Long tableId = jdbc.sql("SELECT id FROM meta_table WHERE database_id = :dbId AND table_name = :t")
                .param("dbId", dbId)
                .param("t", tableName)
                .query(Long.class)
                .optional()
                .orElse(null);
        if (tableId == null) {
            return;
        }
        String enumJson = enumDict == null ? null : toJson(enumDict);
        String sampleJson = sampleValues == null ? null : toJson(sampleValues);
        String sql = """
                UPDATE meta_column
                SET display_name = CASE WHEN display_name IS NULL OR display_name = '' THEN :dn ELSE display_name END,
                    business_desc = CASE WHEN business_desc IS NULL OR business_desc = '' THEN :desc ELSE business_desc END,
                    enum_dict_json = COALESCE(enum_dict_json, %s),
                    sample_values_json = COALESCE(sample_values_json, %s)
                WHERE table_id = :tid AND column_name = :c
                """.formatted(dialect.jsonParam("enumJson"), dialect.jsonParam("sampleJson"));
        jdbc.sql(sql)
                .param("dn", displayName)
                .param("desc", desc)
                .param("enumJson", enumJson)
                .param("sampleJson", sampleJson)
                .param("tid", tableId)
                .param("c", colName)
                .update();
    }

    private void seedDefaultRules(Long campusId, Long orderId) {
        Integer campusRules = jdbc.sql("SELECT COUNT(*) FROM kb_business_rule WHERE database_id = :dbId")
                .param("dbId", campusId)
                .query(Integer.class)
                .single();
        if (campusRules == 0) {
            insertRule(campusId, "在读本科生统计口径", "在读, 本科生, 在校本科生",
                    "过滤条件必须同时满足 student_status = 'enrolled' AND education_level = 'undergraduate'", "students");
            insertRule(campusId, "平均成绩有效记录口径", "平均分, 均分, 平均成绩, 成绩趋势",
                    "聚合 AVG(score) 前必须附加 score IS NOT NULL，排除在修未出分记录", "enrollments");
            insertRule(campusId, "重修选课去重口径", "选课人数, 实选人数, 去重",
                    "按学生人头统计选课规模时使用 COUNT(DISTINCT student_id)，防止重修记录重复计数", "enrollments");
        }

        Integer orderRules = jdbc.sql("SELECT COUNT(*) FROM kb_business_rule WHERE database_id = :dbId")
                .param("dbId", orderId)
                .query(Integer.class)
                .single();
        if (orderRules == 0) {
            insertRule(orderId, "有效成交订单口径", "成交额, GMV, 销售额, 订单总额",
                    "仅统计 order_status IN ('paid', 'shipped') 的订单，排除已取消订单", "orders");
        }
    }

    private void insertRule(Long dbId, String name, String keywords, String content, String tables) {
        jdbc.sql("""
                        INSERT INTO kb_business_rule (database_id, rule_name, keywords, rule_content, related_tables, status, updated_at)
                        VALUES (:dbId, :name, :kw, :content, :tables, 1, NOW())
                        """)
                .param("dbId", dbId)
                .param("name", name)
                .param("kw", keywords)
                .param("content", content)
                .param("tables", tables)
                .update();
    }

    private void seedDefaultExamples() {
        Integer count = jdbc.sql("SELECT COUNT(*) FROM kb_fewshot_example")
                .query(Integer.class)
                .single();
        if (count > 0) {
            return;
        }
        insertExample(
                "DEMO_CURATED",
                "campus_demo",
                "统计每个专业的在读研究生人数，按人数降序排列",
                "SELECT m.major_name, COUNT(*) AS cnt FROM students s JOIN majors m ON s.major_id = m.major_id WHERE s.student_status = 'enrolled' AND s.education_level = 'master' GROUP BY m.major_id, m.major_name ORDER BY cnt DESC",
                "students(major_id, student_status, education_level), majors(major_id, major_name)",
                "MEDIUM"
        );
        insertExample(
                "DEMO_CURATED",
                "campus_demo",
                "按学期统计每门必修课的平均成绩",
                "SELECT e.semester, c.course_name, ROUND(AVG(e.score), 2) AS avg_score FROM enrollments e JOIN courses c ON e.course_id = c.course_id WHERE e.score IS NOT NULL GROUP BY e.semester, c.course_id, c.course_name ORDER BY e.semester ASC",
                "enrollments(course_id, semester, score), courses(course_id, course_name)",
                "MEDIUM"
        );
        insertExample(
                "DEMO_CURATED",
                "order_demo",
                "统计华南区域金卡会员2025年各商品类目的成交总额",
                "SELECT p.category, SUM(oi.item_amount) AS revenue FROM orders o JOIN customers c ON o.customer_id = c.customer_id JOIN order_items oi ON o.order_id = oi.order_id JOIN products p ON oi.product_id = p.product_id WHERE c.region = '华南' AND c.member_level = 'gold' AND o.order_status IN ('paid', 'shipped') GROUP BY p.category ORDER BY revenue DESC",
                "orders, customers, order_items, products",
                "HARD"
        );
        insertExample(
                "SPIDER_TRAIN",
                "concert_singer",
                "Show name, country, age for all singers ordered by age from the oldest to the youngest.",
                "SELECT name, country, age FROM singer ORDER BY age DESC",
                "singer(name, country, age)",
                "EASY"
        );
    }

    private void insertExample(
            String split,
            String dbCode,
            String question,
            String sqlText,
            String hint,
            String difficulty
    ) {
        jdbc.sql("""
                        INSERT INTO kb_fewshot_example (dataset_split, source_db_code, question, sql_text, schema_hint, difficulty, is_approved, created_at)
                        VALUES (:split, :dbCode, :q, :sql, :hint, :diff, 1, NOW())
                        """)
                .param("split", split)
                .param("dbCode", dbCode)
                .param("q", question)
                .param("sql", sqlText)
                .param("hint", hint)
                .param("diff", difficulty)
                .update();
    }

    private static Map<String, String> orderedMap(String... kv) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            map.put(kv[i], kv[i + 1]);
        }
        return map;
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return null;
        }
    }
}
