package com.gdufe.nl2sql.common;

import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.Locale;

/**
 * Detects whether the active Spring DataSource is PostgreSQL (native JSONB casting)
 * or an in-memory test database (H2 PostgreSQL-compat mode).
 */
@Component
public class DbDialectHelper {

    private final boolean postgres;

    public DbDialectHelper(DataSource dataSource) {
        boolean detectedPg = true;
        try (Connection c = dataSource.getConnection()) {
            String product = c.getMetaData().getDatabaseProductName();
            detectedPg = product != null && product.toLowerCase(Locale.ROOT).contains("postgresql");
        } catch (Exception ignored) {
            detectedPg = true;
        }
        this.postgres = detectedPg;
    }

    public boolean isPostgres() {
        return postgres;
    }

    public String jsonParam(String paramName) {
        return postgres ? "CAST(:" + paramName + " AS jsonb)" : ":" + paramName;
    }
}
