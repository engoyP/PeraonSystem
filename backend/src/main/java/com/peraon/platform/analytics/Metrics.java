package com.peraon.platform.analytics;

import com.peraon.platform.core.Actor;
import com.peraon.platform.core.HttpError;
import com.peraon.platform.masterdata.ProductionReferences;
import com.peraon.platform.quality.QualityAccess;
import com.peraon.platform.quality.QualityService;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Metrics {
    public static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Pattern RECENT_DAYS = Pattern.compile("(?:最近|近|过去)\\s*(\\d{1,3})\\s*天");
    private static final String PERIOD = " q.created_at>=:start AND q.created_at<:end";
    private static final String NOTE = "按北京时间的异常提交日期统计。同一单在每个所选分类各计一次。结案时长为提交至结案的平均小时数。逾期为未验证且截止日早于今天的改善措施。缺少同期完整检验数量，当前无法计算全厂不良率。";
    private final JdbcClient db;
    private final QualityAccess access;

    public Metrics(JdbcClient db, QualityAccess access) {
        this.db = db;
        this.access = access;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Report query(Actor actor, LocalDate from, LocalDate to, String product, String category, String question) {
        actor.require("analytics.read");
        actor.require("quality.read");
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        if (to == null) to = today;
        if (from == null) from = to.minusDays(days(question) - 1);
        if (from.getYear() < 2000 || to.getYear() > 2100 || from.isAfter(to) || ChronoUnit.DAYS.between(from, to) > 365) {
            throw HttpError.bad("请选择有效日期，统计范围最多 366 天");
        }
        Map<String, Object> params = new HashMap<>();
        String predicate = access.predicate(actor, "q", params);
        if (question != null) {
            if (blank(product)) product = inferProduct(question, predicate, params);
            if (blank(category)) category = inferCategory(question);
        }
        String where = " WHERE " + predicate + " AND " + PERIOD;
        params.put("start", from.atStartOfDay(BUSINESS_ZONE).toOffsetDateTime());
        params.put("end", to.plusDays(1).atStartOfDay(BUSINESS_ZONE).toOffsetDateTime());
        if (!blank(product)) {
            where += " AND " + ProductionReferences.TICKET_PRODUCT_MATCH;
            params.put("product", product.strip());
        }
        if (!blank(category)) {
            where += " AND " + QualityService.CATEGORY_MATCH;
            params.put("category", category.strip());
        }
        Totals totals = db.sql("""
                SELECT count(*) AS total, count(*) FILTER (WHERE q.closed_at IS NOT NULL) AS closed,
                       round((avg(extract(epoch FROM (q.closed_at-q.created_at)))/3600)::numeric,1) AS average_close_hours
                FROM quality_ticket q
                """ + where).params(params).query(Totals.class).single();
        long overdue = db.sql("""
                SELECT count(*) FROM quality_ticket q JOIN quality_measure m ON m.ticket_id=q.id
                """ + where + " AND q.status='IMPROVEMENT' AND m.status<>'VERIFIED' AND m.due_date<:today")
                .params(params).param("today", today).query(Long.class).single();
        List<Category> categories = db.sql("""
                SELECT coalesce(d.label,c.code) AS label,count(DISTINCT q.id) AS count
                FROM quality_ticket q CROSS JOIN LATERAL (
                    SELECT q.category_code AS code
                    UNION SELECT unnest(p.categories) FROM quality_problem p WHERE p.ticket_id=q.id
                ) c LEFT JOIN dictionary_entry d ON d.kind='category' AND d.code=c.code
                """ + where + (blank(category) ? "" : " AND c.code=:category") + " GROUP BY 1 ORDER BY count DESC,label LIMIT 25")
                .params(params).query(Category.class).list();
        List<DayCount> nonEmpty = db.sql("""
                SELECT (q.created_at AT TIME ZONE 'Asia/Shanghai')::date AS date,count(*) AS count
                FROM quality_ticket q
                """ + where + " GROUP BY 1 ORDER BY 1").params(params).query(DayCount.class).list();
        Map<LocalDate, Long> counts = new HashMap<>();
        for (DayCount row : nonEmpty) counts.put(row.date(), row.count());
        List<DayCount> trend = from.datesUntil(to.plusDays(1)).map(d -> new DayCount(d, counts.getOrDefault(d, 0L))).toList();
        String href = "/app/quality?from=" + from + "&to=" + to;
        if (!blank(product)) href += "&product=" + url(product.strip());
        if (!blank(category)) href += "&category=" + url(category.strip());
        return new Report(from, to, totals.total(), totals.closed(), totals.averageCloseHours(), overdue,
                categories, trend, href, new Filters(blank(product) ? "" : product.strip(), blank(category) ? "" : category.strip()), NOTE);
    }

    private String inferProduct(String question, String predicate, Map<String, Object> scope) {
        return db.sql("""
                SELECT DISTINCT q.product_code AS code,
                """ + ProductionReferences.PRODUCT_NAME + """
                 AS label FROM quality_ticket q
                LEFT JOIN production_reference pr ON pr.id=q.product_ref_id
                WHERE nullif(q.product_code,'') IS NOT NULL AND
                """ + predicate + " ORDER BY q.product_code LIMIT 1000").params(scope).query(Option.class).list()
                .stream().flatMap(row -> java.util.stream.Stream.of(row.code(), row.label()))
                .filter(value -> matchLength(question, value) > 0)
                .max(Comparator.comparingInt(String::length)).orElse(null);
    }

    private String inferCategory(String question) {
        return db.sql("SELECT code,label FROM dictionary_entry WHERE kind='category'").query(Option.class).list().stream()
                .filter(row -> matched(question, row)).max(Comparator.comparingInt(row -> matchLength(question, row)))
                .map(Option::code).orElse(null);
    }

    private static boolean matched(String question, Option row) { return matchLength(question, row) > 0; }

    private static int matchLength(String question, Option row) {
        int labelLength = matchLength(question, row.label());
        if (labelLength == 0 && row.label() != null) {
            for (String part : row.label().split("[\\s/－—-]+")) labelLength = Math.max(labelLength, matchLength(question, part));
        }
        return Math.max(labelLength, matchLength(question, row.code()));
    }

    private static int matchLength(String question, String word) {
        if (word == null || word.length() < 2) return 0;
        return question.toLowerCase(java.util.Locale.ROOT).contains(word.toLowerCase(java.util.Locale.ROOT)) ? word.length() : 0;
    }

    private static int days(String question) {
        if (question == null) return 30;
        var match = RECENT_DAYS.matcher(question);
        return match.find() ? Math.clamp(Integer.parseInt(match.group(1)), 1, 366) : 30;
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String url(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8); }

    public record Option(String code, String label) {}
    public record Totals(long total, long closed, Double averageCloseHours) {}
    public record Category(String label, long count) {}
    public record DayCount(LocalDate date, long count) {}
    public record Filters(String product, String category) {}
    public record Report(LocalDate from, LocalDate to, long total, long closed, Double averageCloseHours, long overdueMeasures,
                         List<Category> byCategory, List<DayCount> trend, String detailsHref, Filters filters, String note) {}
}
