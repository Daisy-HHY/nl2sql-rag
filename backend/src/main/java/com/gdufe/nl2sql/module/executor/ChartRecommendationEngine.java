package com.gdufe.nl2sql.module.executor;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Deterministic rule-based visualization recommender (bar / line / unsupported).
 * Never executes LLM-generated chart scripts or code.
 */
@Component
public class ChartRecommendationEngine {

    private static final Pattern TIME_COL_PATTERN = Pattern.compile(
            ".*(semester|month|year|date|time|quarter|week|period|day|学期|月|年|日期|时间).*",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TIME_VALUE_PATTERN = Pattern.compile(
            "^\\d{4}([-/](Spring|Summer|Fall|Winter|Q[1-4]|\\d{2}))?([-/.]\\d{2})?$",
            Pattern.CASE_INSENSITIVE
    );

    public record ResultColumn(String name, String label, String dataType) {}

    public record ChartRecommendation(
            boolean supported,
            String chartType,
            String xField,
            List<String> yFields,
            String title,
            String unit,
            String note
    ) {
        public static ChartRecommendation unsupported(String note) {
            return new ChartRecommendation(false, null, null, null, null, null, note);
        }
    }

    public ChartRecommendation recommend(
            String question,
            List<ResultColumn> columns,
            List<Map<String, Object>> rows,
            boolean truncated,
            int previewLimit
    ) {
        if (columns == null || rows == null || rows.size() < 2) {
            return ChartRecommendation.unsupported("返回结果少于 2 行，仅以数据表展示");
        }
        if (columns.size() < 2) {
            return ChartRecommendation.unsupported("结果列不足 2 列（缺少维度列或数值指标列），仅展示明细表");
        }
        if (rows.size() > 50) {
            return ChartRecommendation.unsupported("结果行数超过 50 行，图表可读性较低，请使用数据表查看");
        }

        ResultColumn xCol = null;
        ResultColumn yCol = null;
        for (ResultColumn col : columns) {
            if (xCol == null && ("STRING".equals(col.dataType()) || "DATE".equals(col.dataType()))) {
                xCol = col;
            } else if (yCol == null && "NUMBER".equals(col.dataType())) {
                yCol = col;
            }
        }

        if (xCol == null || yCol == null) {
            return ChartRecommendation.unsupported("未同时识别出类别/时间维度列与数值度量列，跳过图表渲染");
        }

        boolean isTimeSeries = isTimeDimension(question, xCol, rows);
        String chartType = isTimeSeries ? "line" : "bar";
        String unit = inferUnit(yCol.name(), yCol.label(), question);
        String chartLabel = isTimeSeries ? "折线图" : "柱状图";
        String title = buildTitle(question, xCol.label(), yCol.label(), chartLabel);
        String note = truncated ? ("基于前 " + previewLimit + " 行预览数据生成") : null;

        return new ChartRecommendation(
                true,
                chartType,
                xCol.name(),
                List.of(yCol.name()),
                title,
                unit,
                note
        );
    }

    private boolean isTimeDimension(String question, ResultColumn xCol, List<Map<String, Object>> rows) {
        if (TIME_COL_PATTERN.matcher(xCol.name()).matches() || TIME_COL_PATTERN.matcher(xCol.label()).matches()) {
            return true;
        }
        if (question != null && (question.contains("趋势") || question.contains("变化") || question.contains("走势"))) {
            return true;
        }
        int matchedValues = 0;
        for (Map<String, Object> row : rows) {
            Object v = row.get(xCol.name());
            if (v != null && TIME_VALUE_PATTERN.matcher(String.valueOf(v).trim()).matches()) {
                matchedValues++;
            }
        }
        return matchedValues >= Math.max(2, rows.size() / 2);
    }

    private static String inferUnit(String colName, String colLabel, String question) {
        String combined = (colName + " " + colLabel + " " + (question == null ? "" : question)).toLowerCase(Locale.ROOT);
        if (combined.contains("score") || combined.contains("成绩") || combined.contains("均分")) {
            return "分";
        }
        if (combined.contains("amount") || combined.contains("revenue") || combined.contains("price")
                || combined.contains("成交") || combined.contains("销售") || combined.contains("总额")) {
            return "元";
        }
        if (combined.contains("student") || combined.contains("人数")) {
            return "人";
        }
        if (combined.contains("rate") || combined.contains("ratio") || combined.contains("占比")) {
            return "%";
        }
        return "";
    }

    private static String buildTitle(String question, String xLabel, String yLabel, String chartLabel) {
        if (question != null && !question.isBlank() && question.length() <= 32) {
            return question + "（规则推荐：" + chartLabel + "）";
        }
        return xLabel + " × " + yLabel + "（规则推荐：" + chartLabel + "）";
    }
}
