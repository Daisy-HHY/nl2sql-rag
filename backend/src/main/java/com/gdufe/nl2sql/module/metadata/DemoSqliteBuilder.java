package com.gdufe.nl2sql.module.metadata;

import org.springframework.stereotype.Component;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Statement;

/**
 * Generates deterministic read-only demonstration SQLite databases (campus_demo & order_demo).
 * Uses coprime moduli (% 5 vs % 7) per Gardener Rule so every college has balanced undergraduates.
 */
@Component
public class DemoSqliteBuilder {

    public Path ensureCampusDemo(Path dataDir) throws Exception {
        Files.createDirectories(dataDir);
        Path dbFile = dataDir.resolve("campus_demo.sqlite").toAbsolutePath().normalize();
        if (Files.isRegularFile(dbFile) && Files.size(dbFile) > 4096) {
            return dbFile;
        }
        Files.deleteIfExists(dbFile);
        String jdbc = "jdbc:sqlite:" + dbFile.toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(jdbc)) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA foreign_keys = ON");
                st.execute("""
                        CREATE TABLE colleges (
                            college_id INTEGER PRIMARY KEY,
                            college_code TEXT NOT NULL UNIQUE,
                            college_name TEXT NOT NULL,
                            building_name TEXT
                        )""");
                st.execute("""
                        CREATE TABLE majors (
                            major_id INTEGER PRIMARY KEY,
                            college_id INTEGER NOT NULL REFERENCES colleges(college_id),
                            major_name TEXT NOT NULL,
                            degree_type TEXT NOT NULL
                        )""");
                st.execute("""
                        CREATE TABLE students (
                            student_id INTEGER PRIMARY KEY,
                            student_no TEXT NOT NULL UNIQUE,
                            student_name TEXT NOT NULL,
                            gender TEXT NOT NULL,
                            college_id INTEGER NOT NULL REFERENCES colleges(college_id),
                            major_id INTEGER NOT NULL REFERENCES majors(major_id),
                            enroll_year INTEGER NOT NULL,
                            education_level TEXT NOT NULL,
                            student_status TEXT NOT NULL
                        )""");
                st.execute("""
                        CREATE TABLE courses (
                            course_id INTEGER PRIMARY KEY,
                            course_code TEXT NOT NULL UNIQUE,
                            course_name TEXT NOT NULL,
                            college_id INTEGER NOT NULL REFERENCES colleges(college_id),
                            credits REAL NOT NULL,
                            course_type TEXT NOT NULL
                        )""");
                st.execute("""
                        CREATE TABLE enrollments (
                            enrollment_id INTEGER PRIMARY KEY,
                            student_id INTEGER NOT NULL REFERENCES students(student_id),
                            course_id INTEGER NOT NULL REFERENCES courses(course_id),
                            semester TEXT NOT NULL,
                            score REAL,
                            status TEXT NOT NULL
                        )""");
            }

            String[][] colleges = {
                    {"1", "CS", "计算机学院", "博学楼A"},
                    {"2", "ECON", "经济学院", "经世楼B"},
                    {"3", "LAW", "法学院", "明法楼C"},
                    {"4", "FIN", "金融学院", "润德楼D"},
                    {"5", "STAT", "统计与数学学院", "数理楼E"}
            };
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO colleges VALUES (?,?,?,?)")) {
                for (String[] c : colleges) {
                    ps.setInt(1, Integer.parseInt(c[0]));
                    ps.setString(2, c[1]);
                    ps.setString(3, c[2]);
                    ps.setString(4, c[3]);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            String[][] majors = {
                    {"1", "1", "计算机科学与技术", "工学"}, {"2", "1", "软件工程", "工学"}, {"3", "1", "数据科学与大数据技术", "工学"},
                    {"4", "2", "经济学", "经济学"}, {"5", "2", "国际经济与贸易", "经济学"}, {"6", "2", "数字经济", "经济学"},
                    {"7", "3", "法学", "法学"}, {"8", "3", "知识产权", "法学"}, {"9", "3", "纪检监察", "法学"},
                    {"10", "4", "金融学", "经济学"}, {"11", "4", "金融工程", "经济学"}, {"12", "4", "保险学", "经济学"},
                    {"13", "5", "应用统计学", "理学"}, {"14", "5", "信息与计算科学", "理学"}, {"15", "5", "经济统计学", "经济学"}
            };
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO majors VALUES (?,?,?,?)")) {
                for (String[] m : majors) {
                    ps.setInt(1, Integer.parseInt(m[0]));
                    ps.setInt(2, Integer.parseInt(m[1]));
                    ps.setString(3, m[2]);
                    ps.setString(4, m[3]);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            String[] surnames = {"陈", "林", "黄", "张", "李", "王", "吴", "刘", "周", "郑"};
            String[] given = {"思远", "嘉欣", "明哲", "宇航", "梓涵", "若曦", "浩然", "书瑶", "俊杰", "语桐"};
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO students VALUES (?,?,?,?,?,?,?,?,?)")) {
                for (int i = 1; i <= 260; i++) {
                    int collegeId = ((i - 1) % 5) + 1;
                    int majorId = (collegeId - 1) * 3 + ((i % 3) + 1);
                    String edu = (i % 7 == 0) ? "master" : "undergraduate";
                    String status = (i % 13 == 0) ? "graduated" : (i % 29 == 0 ? "suspended" : "enrolled");
                    ps.setInt(1, i);
                    ps.setString(2, String.format("2024%04d", i));
                    ps.setString(3, surnames[i % surnames.length] + given[(i * 3) % given.length]);
                    ps.setString(4, (i % 2 == 0) ? "F" : "M");
                    ps.setInt(5, collegeId);
                    ps.setInt(6, majorId);
                    ps.setInt(7, 2021 + (i % 4));
                    ps.setString(8, edu);
                    ps.setString(9, status);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            String[][] courses = {
                    {"1", "CS101", "数据库系统原理", "1", "4.0", "required"},
                    {"2", "CS102", "数据结构与算法", "1", "4.0", "required"},
                    {"3", "CS201", "自然语言处理导论", "1", "3.0", "elective"},
                    {"4", "EC101", "宏观经济学", "2", "3.0", "required"},
                    {"5", "EC102", "计量经济学", "2", "3.5", "required"},
                    {"6", "LW101", "民法总论", "3", "3.0", "required"},
                    {"7", "FN101", "公司金融", "4", "3.5", "required"},
                    {"8", "ST101", "概率论与数理统计", "5", "4.0", "required"}
            };
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO courses VALUES (?,?,?,?,?,?)")) {
                for (String[] c : courses) {
                    ps.setInt(1, Integer.parseInt(c[0]));
                    ps.setString(2, c[1]);
                    ps.setString(3, c[2]);
                    ps.setInt(4, Integer.parseInt(c[3]));
                    ps.setDouble(5, Double.parseDouble(c[4]));
                    ps.setString(6, c[5]);
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            String[] semesters = {"2024-Spring", "2024-Summer", "2024-Fall", "2025-Spring"};
            double[] semBase = {81.2, 83.0, 84.6, 86.1};
            int eid = 1;
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO enrollments VALUES (?,?,?,?,?,?)")) {
                for (int sid = 1; sid <= 245; sid++) {
                    for (int sIdx = 0; sIdx < semesters.length; sIdx++) {
                        int courseId = ((sid + sIdx) % courses.length) + 1;
                        boolean isNullScore = (eid % 23 == 0);
                        String status = (eid % 19 == 0) ? "retake" : "normal";
                        double score = semBase[sIdx] + ((sid * 7 + sIdx * 3) % 11 - 5) * 0.8;
                        ps.setInt(1, eid++);
                        ps.setInt(2, sid);
                        ps.setInt(3, courseId);
                        ps.setString(4, semesters[sIdx]);
                        if (isNullScore) {
                            ps.setObject(5, null);
                        } else {
                            ps.setDouble(5, Math.round(score * 10.0) / 10.0);
                        }
                        ps.setString(6, status);
                        ps.addBatch();
                    }
                }
                ps.executeBatch();
            }
            conn.commit();
        }
        return dbFile;
    }

    public Path ensureOrderDemo(Path dataDir) throws Exception {
        Files.createDirectories(dataDir);
        Path dbFile = dataDir.resolve("order_demo.sqlite").toAbsolutePath().normalize();
        if (Files.isRegularFile(dbFile) && Files.size(dbFile) > 4096) {
            return dbFile;
        }
        Files.deleteIfExists(dbFile);
        String jdbc = "jdbc:sqlite:" + dbFile.toString().replace('\\', '/');
        try (Connection conn = DriverManager.getConnection(jdbc)) {
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA foreign_keys = ON");
                st.execute("""
                        CREATE TABLE customers (
                            customer_id INTEGER PRIMARY KEY,
                            customer_name TEXT NOT NULL,
                            region TEXT NOT NULL,
                            member_level TEXT NOT NULL,
                            registered_at TEXT NOT NULL
                        )""");
                st.execute("""
                        CREATE TABLE products (
                            product_id INTEGER PRIMARY KEY,
                            product_name TEXT NOT NULL,
                            category TEXT NOT NULL,
                            unit_price REAL NOT NULL,
                            stock_qty INTEGER NOT NULL
                        )""");
                st.execute("""
                        CREATE TABLE orders (
                            order_id INTEGER PRIMARY KEY,
                            customer_id INTEGER NOT NULL REFERENCES customers(customer_id),
                            order_date TEXT NOT NULL,
                            order_status TEXT NOT NULL,
                            total_amount REAL NOT NULL
                        )""");
                st.execute("""
                        CREATE TABLE order_items (
                            item_id INTEGER PRIMARY KEY,
                            order_id INTEGER NOT NULL REFERENCES orders(order_id),
                            product_id INTEGER NOT NULL REFERENCES products(product_id),
                            quantity INTEGER NOT NULL,
                            item_amount REAL NOT NULL
                        )""");
            }

            String[] regions = {"华南", "华东", "华北", "西南"};
            String[] levels = {"standard", "silver", "gold"};
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO customers VALUES (?,?,?,?,?)")) {
                for (int i = 1; i <= 120; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, "客户" + String.format("%03d", i));
                    ps.setString(3, regions[i % regions.length]);
                    ps.setString(4, levels[i % levels.length]);
                    ps.setString(5, "2024-" + String.format("%02d", (i % 12) + 1) + "-10");
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            String[][] products = {
                    {"1", "无线机械键盘", "数码", "399.0", "120"},
                    {"2", "降噪耳机Pro", "数码", "899.0", "85"},
                    {"3", "数据库系统概念", "图书", "118.0", "200"},
                    {"4", "人体工学支架", "办公", "249.0", "160"},
                    {"5", "智能护眼台灯", "家居", "329.0", "110"},
                    {"6", "便携固态硬盘1TB", "数码", "599.0", "95"}
            };
            try (PreparedStatement ps = conn.prepareStatement("INSERT INTO products VALUES (?,?,?,?,?)")) {
                for (String[] p : products) {
                    ps.setInt(1, Integer.parseInt(p[0]));
                    ps.setString(2, p[1]);
                    ps.setString(3, p[2]);
                    ps.setDouble(4, Double.parseDouble(p[3]));
                    ps.setInt(5, Integer.parseInt(p[4]));
                    ps.addBatch();
                }
                ps.executeBatch();
            }

            String[] statuses = {"paid", "shipped", "paid", "shipped", "cancelled"};
            int itemId = 1;
            try (PreparedStatement pOrder = conn.prepareStatement("INSERT INTO orders VALUES (?,?,?,?,?)");
                 PreparedStatement pItem = conn.prepareStatement("INSERT INTO order_items VALUES (?,?,?,?,?)")) {
                for (int oid = 1; oid <= 240; oid++) {
                    int cid = ((oid - 1) % 120) + 1;
                    int pid = ((oid - 1) % products.length) + 1;
                    int qty = (oid % 3) + 1;
                    double price = Double.parseDouble(products[pid - 1][3]);
                    double amt = price * qty;
                    String date = "2025-" + String.format("%02d", ((oid - 1) % 6) + 1) + "-" + String.format("%02d", ((oid % 25) + 1));
                    pOrder.setInt(1, oid);
                    pOrder.setInt(2, cid);
                    pOrder.setString(3, date);
                    pOrder.setString(4, statuses[oid % statuses.length]);
                    pOrder.setDouble(5, amt);
                    pOrder.addBatch();

                    pItem.setInt(1, itemId++);
                    pItem.setInt(2, oid);
                    pItem.setInt(3, pid);
                    pItem.setInt(4, qty);
                    pItem.setDouble(5, amt);
                    pItem.addBatch();
                }
                pOrder.executeBatch();
                pItem.executeBatch();
            }
            conn.commit();
        }
        return dbFile;
    }
}
