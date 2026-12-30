/*
 * Copyright 2026 the original author or authors.
 * Licensed under the Apache License, Version 2.0.
 */
package com.alibaba.cloud.ai.dataagent.max.bootstrap;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates a deterministic, realistically distributed demonstration database.
 *
 * <p>Business data is created only when every business table is empty. Metadata
 * initialization is guarded so that a restart never duplicates rows or resets a
 * user's password. All generated identifiers are explicit to make JDBC
 * batching and foreign-key generation efficient on the built-in H2 database.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SeedService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SeedService.class);

    private static final int BATCH_SIZE = 1000;

    private static final int ORDER_BATCH_SIZE = 500;

    private static final int CUSTOMER_COUNT = 3600;

    private static final int PRODUCT_COUNT = 720;

    private static final int CAMPAIGN_COUNT = 216;

    private static final long BUSINESS_SEED = 0x4d41582d42555349L;

    private static final long METADATA_SEED = 0x4d41582d4d455441L;

    private static final List<String> BUSINESS_TABLES = List.of("customer", "product", "sales_order",
            "order_item", "marketing_campaign", "daily_metric");

    private static final List<String> COUNTED_TABLES = List.of("app_user", "auth_session", "model_config",
            "datasource_config", "semantic_metric", "knowledge_document", "chat_session", "chat_message",
            "query_audit", "saved_query", "dashboard_config", "report_config", "alert_rule", "alert_event",
            "query_example", "feature_feedback", "customer", "product", "sales_order", "order_item",
            "marketing_campaign", "daily_metric");

    private static final double[] MONTH_SEASONALITY = { 0.86, 0.82, 1.03, 0.96, 1.07, 1.02, 0.89, 0.94,
            1.06, 1.13, 1.38, 1.55 };

    private static final String[] SEGMENTS = { "战略客户", "企业客户", "成长客户", "小微客户", "个人客户" };

    private static final String[] CHANNELS = { "电商平台", "直营门店", "经销商", "社交零售", "企业直销" };

    private static final double[] CHANNEL_WEIGHTS = { 0.36, 0.25, 0.17, 0.12, 0.10 };

    private static final String[] PAYMENT_METHODS = { "支付宝", "微信支付", "银联支付", "对公转账" };

    private static final String[] SALESPEOPLE = { "王晨", "李晓雯", "陈嘉树", "赵雪", "刘子涵", "周明远", "孙悦",
            "吴浩然", "郑欣怡", "林泽宇", "黄静", "徐立" };

    private static final String[] CATEGORIES = { "数码电子", "家用电器", "服饰鞋包", "美妆个护", "食品饮料", "家居家装" };

    private static final String[] BRANDS = { "云栖", "星河", "山海", "青禾", "澄光", "远帆", "锦瑟", "岚序" };

    private static final String[][] PRODUCT_WORDS = {
            { "智能手表", "降噪耳机", "平板电脑", "机械键盘", "便携音箱", "高清显示器" },
            { "变频空调", "扫地机器人", "空气净化器", "破壁料理机", "智能冰箱", "洗烘一体机" },
            { "轻暖羽绒服", "通勤双肩包", "休闲运动鞋", "羊毛针织衫", "防晒风衣", "帆布托特包" },
            { "修护精华", "温和洁面乳", "保湿面霜", "持久口红", "舒缓面膜", "柔雾粉底" },
            { "高山茶叶", "坚果礼盒", "低糖燕麦", "精品咖啡", "鲜果饮品", "团圆糕点" },
            { "实木书桌", "人体工学椅", "纯棉四件套", "智能台灯", "收纳柜", "乳胶床垫" } };

    private static final List<Region> REGIONS = List.of(
            new Region("华东", 0.30, new String[] { "上海", "杭州", "南京", "苏州", "宁波", "合肥" }),
            new Region("华南", 0.23, new String[] { "广州", "深圳", "厦门", "佛山", "东莞", "南宁" }),
            new Region("华北", 0.19, new String[] { "北京", "天津", "石家庄", "太原", "青岛", "济南" }),
            new Region("华中", 0.13, new String[] { "武汉", "长沙", "郑州", "南昌", "襄阳", "洛阳" }),
            new Region("西南", 0.09, new String[] { "成都", "重庆", "昆明", "贵阳", "绵阳", "遵义" }),
            new Region("西北", 0.06, new String[] { "西安", "兰州", "银川", "西宁", "乌鲁木齐", "咸阳" }));

    private static final MetricSpec[] METRICS = {
            new MetricSpec("revenue", "销售收入", "SUM(net_amount)", "元", 180000),
            new MetricSpec("orders", "订单量", "COUNT(DISTINCT id)", "单", 1500),
            new MetricSpec("customers", "成交客户数", "COUNT(DISTINCT customer_id)", "人", 650),
            new MetricSpec("average_order_value", "客单价", "SUM(net_amount) / NULLIF(COUNT(DISTINCT id), 0)", "元",
                    1800),
            new MetricSpec("quantity", "销售件数", "SUM(quantity)", "件", 4200),
            new MetricSpec("discount_rate", "折扣率", "SUM(discount_amount) / NULLIF(SUM(gross_amount), 0)", "%",
                    0.08) };

    private static final Scope[] SCOPES = { new Scope("all", "全域"), new Scope("east", "华东"),
            new Scope("south", "华南"), new Scope("north", "华北"), new Scope("central", "华中"),
            new Scope("southwest", "西南"), new Scope("northwest", "西北"), new Scope("online", "电商平台"),
            new Scope("retail", "直营门店"), new Scope("distributor", "经销商"), new Scope("social", "社交零售"),
            new Scope("direct", "企业直销") };

    private final JdbcTemplate jdbcTemplate;

    private final boolean seedEnabled;

    private final int seedOrders;

    private final String adminPassword;

    private final String datasourceUrl;

    private final String datasourceUsername;

    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    private LocalDate startDate;

    private LocalDate endDate;

    public SeedService(JdbcTemplate jdbcTemplate, @Value("${max.data.seed-enabled:true}") boolean seedEnabled,
            @Value("${max.data.seed-orders:120000}") int seedOrders,
            @Value("${max.security.bootstrap-admin-password:Admin@123}") String adminPassword,
            @Value("${spring.datasource.url}") String datasourceUrl,
            @Value("${spring.datasource.username:sa}") String datasourceUsername) {
        this.jdbcTemplate = jdbcTemplate;
        this.seedEnabled = seedEnabled;
        this.seedOrders = seedOrders;
        this.adminPassword = adminPassword;
        this.datasourceUrl = datasourceUrl;
        this.datasourceUsername = datasourceUsername;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public synchronized void run(ApplicationArguments args) {
        if (!this.seedEnabled) {
            log.info("Demo data seeding is disabled");
            return;
        }
        if (this.seedOrders < 0) {
            throw new IllegalArgumentException("max.data.seed-orders must not be negative");
        }
        long started = System.nanoTime();
        int currentYear = LocalDate.now().getYear();
        this.startDate = LocalDate.of(currentYear - 2, 1, 1);
        this.endDate = LocalDate.of(currentYear - 1, 12, 31);

        if (businessTablesEmpty()) {
            seedBusinessData();
        }
        else {
            log.info("Business tables are not all empty; business seed skipped");
        }
        seedMetadata();
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        log.info("Demo data seed completed in {} ms; table counts: {}", elapsedMs, tableCounts());
    }

    /** Counts used by {@code GET /api/system/demo-stats}. */
    @Transactional(readOnly = true)
    public Map<String, Long> tableCounts() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : COUNTED_TABLES) {
            counts.put(table, count(table));
        }
        return Collections.unmodifiableMap(counts);
    }

    private boolean businessTablesEmpty() {
        for (String table : BUSINESS_TABLES) {
            if (!isEmpty(table)) {
                return false;
            }
        }
        return true;
    }

    private boolean isEmpty(String table) {
        return count(table) == 0;
    }

    private long count(String table) {
        Long value = this.jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
        return value == null ? 0 : value;
    }

    private void seedBusinessData() {
        SplittableRandom random = new SplittableRandom(BUSINESS_SEED);
        List<CustomerSeed> customers = seedCustomers(random);
        List<ProductSeed> products = seedProducts(random);
        seedOrdersAndItems(random, customers, products);
        seedCampaigns(random);
        seedDailyMetrics(random);
    }

    private List<CustomerSeed> seedCustomers(SplittableRandom random) {
        String[] surnames = { "王", "李", "张", "刘", "陈", "杨", "赵", "黄", "周", "吴", "徐", "孙" };
        String[] nameWords = { "宇轩", "雨桐", "梓涵", "浩然", "欣怡", "子墨", "嘉怡", "明辉", "静怡", "文博", "若曦",
                "志远" };
        List<Object[]> rows = new ArrayList<>(CUSTOMER_COUNT);
        List<CustomerSeed> customers = new ArrayList<>(CUSTOMER_COUNT);
        for (int i = 1; i <= CUSTOMER_COUNT; i++) {
            Region region = pickRegion(random);
            String city = region.cities[random.nextInt(region.cities.length)];
            String name = surnames[random.nextInt(surnames.length)] + nameWords[random.nextInt(nameWords.length)]
                    + String.format(Locale.ROOT, "%04d", i);
            String segment = SEGMENTS[weightedIndex(random, 0.08, 0.24, 0.31, 0.25, 0.12)];
            BigDecimal lifetimeValue = money(800 + random.nextDouble() * 250000
                    * (1 + REGIONS.indexOf(region) * -0.06));
            LocalDateTime createdAt = this.startDate.plusDays(random.nextInt(180)).atTime(9, 0);
            rows.add(new Object[] { i, String.format(Locale.ROOT, "C%08d", i), name, segment, region.name, city,
                    lifetimeValue, createdAt });
            customers.add(new CustomerSeed(i, region));
        }
        batch("INSERT INTO customer (id, customer_code, name, segment, region, city, lifetime_value, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", rows);
        return customers;
    }

    private List<ProductSeed> seedProducts(SplittableRandom random) {
        List<Object[]> rows = new ArrayList<>(PRODUCT_COUNT);
        List<ProductSeed> products = new ArrayList<>(PRODUCT_COUNT);
        for (int i = 1; i <= PRODUCT_COUNT; i++) {
            int categoryIndex = (i - 1) % CATEGORIES.length;
            String category = CATEGORIES[categoryIndex];
            String[] words = PRODUCT_WORDS[categoryIndex];
            String brand = BRANDS[(i - 1) / CATEGORIES.length % BRANDS.length];
            String name = brand + words[((i - 1) / CATEGORIES.length) % words.length] + " "
                    + String.format(Locale.ROOT, "%03d", (i - 1) / (CATEGORIES.length * words.length) + 1);
            BigDecimal unitPrice = money(39 + random.nextDouble() * 8500);
            BigDecimal cost = money(unitPrice.multiply(BigDecimal.valueOf(0.42 + random.nextDouble() * 0.31)));
            boolean active = random.nextDouble() > 0.055;
            rows.add(new Object[] { i, String.format(Locale.ROOT, "SKU%07d", i), name, category, brand, unitPrice,
                    cost, active });
            products.add(new ProductSeed(i, category, unitPrice));
        }
        batch("INSERT INTO product (id, sku, name, category, brand, unit_price, cost, active) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", rows);
        return products;
    }

    private void seedOrdersAndItems(SplittableRandom random, List<CustomerSeed> customers,
            List<ProductSeed> products) {
        Map<String, List<ProductSeed>> byCategory = products.stream()
                .collect(Collectors.groupingBy(ProductSeed::category));
        List<Object[]> orderRows = new ArrayList<>(ORDER_BATCH_SIZE);
        List<Object[]> itemRows = new ArrayList<>(ORDER_BATCH_SIZE * 4);
        long itemId = 1;
        for (int orderId = 1; orderId <= this.seedOrders; orderId++) {
            LocalDate orderDate = pickOrderDate(random);
            CustomerSeed customer = customers.get(random.nextInt(customers.size()));
            Region region = customer.region;
            int channelIndex = weightedIndex(random, CHANNEL_WEIGHTS);
            String channel = CHANNELS[channelIndex];
            int lineCount = 2 + random.nextInt(4);
            BigDecimal gross = BigDecimal.ZERO;
            BigDecimal discountTotal = BigDecimal.ZERO;
            BigDecimal netTotal = BigDecimal.ZERO;
            int quantityTotal = 0;
            for (int line = 0; line < lineCount; line++) {
                ProductSeed product = pickProduct(random, byCategory, orderDate.getMonthValue());
                int quantity = product.category.equals("食品饮料") ? 1 + random.nextInt(8) : 1 + random.nextInt(3);
                double priceFactor = 0.96 + REGIONS.indexOf(region) * 0.008 + channelIndex * 0.006
                        + random.nextDouble() * 0.07;
                BigDecimal unitPrice = money(product.unitPrice.multiply(BigDecimal.valueOf(priceFactor)));
                BigDecimal lineGross = money(unitPrice.multiply(BigDecimal.valueOf(quantity)));
                double discountRate = 0.015 + channelIndex * 0.012 + random.nextDouble() * 0.07;
                BigDecimal lineDiscount = money(lineGross.multiply(BigDecimal.valueOf(discountRate)));
                BigDecimal lineNet = lineGross.subtract(lineDiscount);
                itemRows.add(new Object[] { itemId++, orderId, product.id, quantity, unitPrice, lineDiscount,
                        lineNet });
                gross = gross.add(lineGross);
                discountTotal = discountTotal.add(lineDiscount);
                netTotal = netTotal.add(lineNet);
                quantityTotal += quantity;
            }
            String status = switch (weightedIndex(random, 0.73, 0.12, 0.06, 0.05, 0.04)) {
                case 0 -> "已完成";
                case 1 -> "已发货";
                case 2 -> "待付款";
                case 3 -> "已取消";
                default -> "已退款";
            };
            String orderNo = "SO" + orderDate.getYear() + String.format(Locale.ROOT, "%08d", orderId);
            orderRows.add(new Object[] { orderId, orderNo, customer.id, orderDate, region.name, channel, status,
                    PAYMENT_METHODS[random.nextInt(PAYMENT_METHODS.length)], "CNY", gross, discountTotal, netTotal,
                    quantityTotal, SALESPEOPLE[random.nextInt(SALESPEOPLE.length)] });
            if (orderRows.size() == ORDER_BATCH_SIZE) {
                flushOrders(orderRows, itemRows);
            }
        }
        flushOrders(orderRows, itemRows);
    }

    private void flushOrders(List<Object[]> orderRows, List<Object[]> itemRows) {
        batch("INSERT INTO sales_order (id, order_no, customer_id, order_date, region, channel, status, "
                + "payment_method, currency, gross_amount, discount_amount, net_amount, quantity, salesperson) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", orderRows);
        batch("INSERT INTO order_item (id, order_id, product_id, quantity, unit_price, discount, net_amount) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", itemRows);
        orderRows.clear();
        itemRows.clear();
    }

    private ProductSeed pickProduct(SplittableRandom random, Map<String, List<ProductSeed>> byCategory, int month) {
        double[] weights = new double[CATEGORIES.length];
        for (int i = 0; i < CATEGORIES.length; i++) {
            weights[i] = categorySeasonality(i, month);
        }
        String category = CATEGORIES[weightedIndex(random, weights)];
        List<ProductSeed> choices = byCategory.get(category);
        return choices.get(random.nextInt(choices.size()));
    }

    private double categorySeasonality(int category, int month) {
        return switch (category) {
            case 0 -> (month == 11 || month == 12) ? 1.65 : 1.0;
            case 1 -> (month == 6 || month == 7 || month == 11) ? 1.55 : 0.95;
            case 2 -> (month >= 3 && month <= 5) || (month >= 9 && month <= 11) ? 1.35 : 0.85;
            case 3 -> (month == 3 || month == 6 || month == 11) ? 1.40 : 0.95;
            case 4 -> (month <= 2 || month == 9 || month == 12) ? 1.60 : 0.90;
            default -> (month >= 3 && month <= 6) ? 1.35 : 0.92;
        };
    }

    private LocalDate pickOrderDate(SplittableRandom random) {
        double totalWeight = 0;
        for (int year = 0; year < 2; year++) {
            double trend = year == 0 ? 1.0 : 1.18;
            for (double seasonality : MONTH_SEASONALITY) {
                totalWeight += trend * seasonality;
            }
        }
        double selected = random.nextDouble(totalWeight);
        for (int year = 0; year < 2; year++) {
            double trend = year == 0 ? 1.0 : 1.18;
            for (int month = 1; month <= 12; month++) {
                selected -= trend * MONTH_SEASONALITY[month - 1];
                if (selected < 0) {
                    YearMonth yearMonth = YearMonth.of(this.startDate.getYear() + year, month);
                    return yearMonth.atDay(1 + random.nextInt(yearMonth.lengthOfMonth()));
                }
            }
        }
        return this.endDate;
    }

    private void seedCampaigns(SplittableRandom random) {
        List<Object[]> rows = new ArrayList<>(CAMPAIGN_COUNT);
        String[] themes = { "新春礼遇", "焕新季", "会员召回", "新品首发", "区域增长", "年中盛典", "暑期狂欢", "开学季",
                "国庆回馈", "双十一预热", "年终答谢", "品牌联合" };
        for (int i = 1; i <= CAMPAIGN_COUNT; i++) {
            LocalDate start = randomDate(random);
            LocalDate end = start.plusDays(10 + random.nextInt(36));
            if (end.isAfter(this.endDate)) {
                end = this.endDate;
            }
            String channel = CHANNELS[i % CHANNELS.length];
            BigDecimal budget = money(50000 + random.nextDouble() * 650000);
            BigDecimal spend = money(budget.multiply(BigDecimal.valueOf(0.58 + random.nextDouble() * 0.40)));
            long impressions = 150000 + random.nextLong(4500000);
            long clicks = Math.max(1000, (long) (impressions * (0.018 + random.nextDouble() * 0.06)));
            long conversions = Math.max(30, (long) (clicks * (0.012 + random.nextDouble() * 0.09)));
            String name = String.format(Locale.ROOT, "%d年%s%02d期", start.getYear(), themes[(i - 1) % themes.length],
                    (i - 1) / themes.length + 1);
            rows.add(new Object[] { i, name, channel, start, end, budget, spend, impressions, clicks, conversions });
        }
        batch("INSERT INTO marketing_campaign (id, name, channel, start_date, end_date, budget, spend, "
                + "impressions, clicks, conversions) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedDailyMetrics(SplittableRandom random) {
        List<Object[]> rows = new ArrayList<>(BATCH_SIZE);
        long id = 1;
        int days = (int) ChronoUnit.DAYS.between(this.startDate, this.endDate) + 1;
        double[] regionFactors = { 1.42, 1.20, 1.03, 0.81, 0.67, 0.49 };
        for (int day = 0; day < days; day++) {
            LocalDate date = this.startDate.plusDays(day);
            double yearTrend = date.getYear() == this.startDate.getYear() ? 1.0 : 1.16;
            double seasonality = MONTH_SEASONALITY[date.getMonthValue() - 1];
            double weekday = switch (date.getDayOfWeek()) {
                case SATURDAY, SUNDAY -> 1.12;
                case MONDAY -> 0.91;
                default -> 1.0;
            };
            for (int regionIndex = 0; regionIndex < REGIONS.size(); regionIndex++) {
                Region region = REGIONS.get(regionIndex);
                double noise = 0.88 + random.nextDouble() * 0.24;
                BigDecimal revenue = decimal(128000 * regionFactors[regionIndex] * yearTrend * seasonality * weekday
                        * noise);
                BigDecimal target = decimal(revenue.divide(BigDecimal.valueOf(noise), 8, RoundingMode.HALF_UP)
                        .multiply(BigDecimal.valueOf(1.07)));
                rows.add(new Object[] { id++, date, "revenue", "region=" + region.name, revenue, target });
                BigDecimal orders = decimal(880 * regionFactors[regionIndex] * yearTrend * seasonality * noise);
                rows.add(new Object[] { id++, date, "orders", "region=" + region.name, orders,
                        decimal(orders.multiply(BigDecimal.valueOf(1.05))) });
                BigDecimal margin = decimal(0.245 + regionIndex * 0.006 + (yearTrend - 1) * 0.08
                        + random.nextDouble() * 0.035);
                rows.add(new Object[] { id++, date, "gross_margin", "region=" + region.name, margin,
                        decimal(0.29) });
                BigDecimal conversion = decimal(0.021 + seasonality * 0.008 + random.nextDouble() * 0.012);
                rows.add(new Object[] { id++, date, "conversion_rate", "region=" + region.name, conversion,
                        decimal(0.036) });
                if (rows.size() >= BATCH_SIZE) {
                    flushDailyMetrics(rows);
                }
            }
        }
        flushDailyMetrics(rows);
    }

    private void flushDailyMetrics(List<Object[]> rows) {
        batch("INSERT INTO daily_metric (id, metric_date, metric_code, dimension, metric_value, target_value) "
                + "VALUES (?, ?, ?, ?, ?, ?)", rows);
        rows.clear();
    }

    private void seedMetadata() {
        SplittableRandom random = new SplittableRandom(METADATA_SEED);
        if (isEmpty("app_user")) {
            seedUsers();
        }
        List<Long> userIds = this.jdbcTemplate.queryForList("SELECT id FROM app_user ORDER BY id", Long.class);
        if (userIds.isEmpty()) {
            return;
        }
        Long adminId = this.jdbcTemplate.query("SELECT id FROM app_user WHERE username = 'admin'",
                rs -> rs.next() ? rs.getLong(1) : userIds.get(0));
        if (isEmpty("model_config")) {
            seedModels(adminId);
        }
        if (isEmpty("datasource_config")) {
            seedDatasource();
        }
        if (isEmpty("semantic_metric")) {
            seedSemanticMetrics();
        }
        if (isEmpty("knowledge_document")) {
            seedKnowledgeDocuments();
        }
        if (isEmpty("query_example")) {
            seedQueryExamples();
        }
        if (isEmpty("chat_session") && isEmpty("chat_message")) {
            seedChats(random, userIds);
        }
        if (isEmpty("query_audit")) {
            seedAudits(random, userIds);
        }
        if (isEmpty("saved_query")) {
            seedSavedQueries(userIds);
        }
        if (isEmpty("dashboard_config")) {
            seedDashboards(userIds);
        }
        if (isEmpty("report_config")) {
            seedReports(userIds);
        }
        if (isEmpty("alert_rule") && isEmpty("alert_event")) {
            seedAlerts(random, adminId);
        }
    }

    private void seedUsers() {
        List<Object[]> rows = new ArrayList<>(36);
        rows.add(new Object[] { 1, "admin", "系统管理员", this.passwordEncoder.encode(this.adminPassword), "ADMIN", "*",
                true, this.startDate.atTime(8, 30) });
        rows.add(new Object[] { 2, "analyst", "数据分析师", this.passwordEncoder.encode("Analyst@123"), "ANALYST", "*",
                true, this.startDate.atTime(8, 35) });
        rows.add(new Object[] { 3, "viewer", "业务观察员", this.passwordEncoder.encode("Viewer@123"), "VIEWER", "华东,华南",
                true, this.startDate.atTime(8, 40) });
        for (int i = 4; i <= 36; i++) {
            String role = switch (i % 3) {
                case 0 -> "ADMIN";
                case 1 -> "ANALYST";
                default -> "VIEWER";
            };
            String scope = role.equals("VIEWER") ? REGIONS.get(i % REGIONS.size()).name : "*";
            rows.add(new Object[] { i, String.format(Locale.ROOT, "demo%02d", i - 3), "演示用户" + (i - 3),
                    this.passwordEncoder.encode("MaxDemo@123"), role, scope, i % 11 != 0,
                    this.startDate.plusDays(i).atTime(9, 0) });
        }
        batch("INSERT INTO app_user (id, username, display_name, password_hash, role, region_scope, enabled, "
                + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedModels(long adminId) {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[] { 1, "本地规则分析模型", "local", "max-local-analyst", "local://in-process", null, true,
                true, 0.1, 45, adminId, this.endDate.atTime(9, 0) });
        rows.add(new Object[] { 2, "DeepSeek 对话模型", "deepseek", "deepseek-chat", "https://api.deepseek.com/v1", null,
                false, false, 0.1, 45, adminId, this.endDate.atTime(9, 1) });
        rows.add(new Object[] { 3, "Kimi 长文本模型", "kimi", "moonshot-v1-8k", "https://api.moonshot.cn/v1", null,
                false, false, 0.1, 45, adminId, this.endDate.atTime(9, 2) });
        rows.add(new Object[] { 4, "MiniMax 分析模型", "minimax", "MiniMax-M2", "https://api.minimaxi.com/v1", null,
                false, false, 0.1, 45, adminId, this.endDate.atTime(9, 3) });
        rows.add(new Object[] { 5, "通义千问模型", "qwen", "qwen-plus",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", null, false, false, 0.1, 45, adminId,
                this.endDate.atTime(9, 4) });
        rows.add(new Object[] { 6, "OpenAI 通用模型", "openai", "gpt-4o-mini", "https://api.openai.com/v1", null,
                false, false, 0.1, 45, adminId, this.endDate.atTime(9, 5) });
        batch("INSERT INTO model_config (id, name, provider, model, base_url, api_key_secret, enabled, is_default, "
                + "temperature, timeout_seconds, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                rows);
    }

    private void seedDatasource() {
        batch("INSERT INTO datasource_config (id, name, db_type, jdbc_url, username, password_secret, enabled, "
                + "last_test_status, last_test_message, last_tested_at, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                List.<Object[]>of(new Object[] { 1, "内置 H2 分析库", "H2", this.datasourceUrl, this.datasourceUsername, null, true,
                        "SUCCESS", "内置演示数据源连接正常", this.endDate.atTime(9, 30), this.startDate.atTime(8, 0) }));
    }

    private void seedSemanticMetrics() {
        List<Object[]> rows = new ArrayList<>(METRICS.length * SCOPES.length);
        long id = 1;
        for (MetricSpec metric : METRICS) {
            for (Scope scope : SCOPES) {
                String code = scope.code.equals("all") ? metric.code : metric.code + "_" + scope.code;
                String name = scope.code.equals("all") ? metric.name : metric.name + "（" + scope.name + "）";
                String description = metric.name + "的标准管理口径，适用于" + scope.name
                        + "分析；金额均为人民币不含税净额，按订单业务日期归属。";
                String dimensions = scope.code.equals("all") ? "order_date,region,channel,category"
                        : "order_date," + scope.name;
                rows.add(new Object[] { id++, code, name, description, metric.expression, dimensions, metric.unit,
                        "数据治理组", true, this.startDate.atTime(10, 0) });
            }
        }
        batch("INSERT INTO semantic_metric (id, code, name, description, expression, dimensions, unit, owner, enabled, "
                + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedKnowledgeDocuments() {
        String[] topics = { "销售收入口径", "订单转化漏斗", "区域经营复盘", "渠道效率分析", "品类季节策略", "客户分层运营",
                "促销活动评估", "库存周转协同", "毛利率诊断", "新客获取质量", "月度目标管理", "异常波动排查" };
        String[] categories = { "指标口径", "经营分析", "区域洞察", "渠道运营", "品类策略", "客户运营" };
        List<Object[]> rows = new ArrayList<>(288);
        long id = 1;
        for (int yearOffset = 0; yearOffset < 2; yearOffset++) {
            int year = this.startDate.getYear() + yearOffset;
            for (int month = 1; month <= 12; month++) {
                for (int topicIndex = 0; topicIndex < topics.length; topicIndex++) {
                    String topic = topics[topicIndex];
                    String region = REGIONS.get(topicIndex % REGIONS.size()).name;
                    String content = "## 适用范围\n" + year + "年" + month + "月" + topic + "，重点观察" + region
                            + "及线上、线下渠道。\n\n## 分析口径\n销售收入使用 sales_order.net_amount，"
                            + "按 order_date 归属；订单明细通过 order_item 关联商品品类。"
                            + "同比使用上年同月，环比使用上一完整自然月。\n\n## 业务解读\n"
                            + "结合春节、暑期、双十一和年末旺季判断季节波动，同时区分客户结构、渠道折扣和品类组合的影响。"
                            + "若实际值偏离目标超过百分之八，应下钻至城市、门店及商品明细并记录改进动作。";
                    rows.add(new Object[] { id++, year + "年" + month + "月" + topic + "指南",
                            categories[topicIndex % categories.length], content,
                            topic + "," + region + "," + month + "月,已审核",
                            YearMonth.of(year, month).atEndOfMonth().atTime(16, 0) });
                }
            }
        }
        batch("INSERT INTO knowledge_document (id, title, category, content, tags, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedQueryExamples() {
        List<Object[]> rows = new ArrayList<>(96);
        long id = 1;
        for (int yearOffset = 0; yearOffset < 2; yearOffset++) {
            int year = this.startDate.getYear() + yearOffset;
            for (int month = 1; month <= 12; month++) {
                YearMonth ym = YearMonth.of(year, month);
                LocalDate first = ym.atDay(1);
                LocalDate next = ym.plusMonths(1).atDay(1);
                String[] questions = { year + "年" + month + "月各地区销售收入是多少？",
                        year + "年" + month + "月各渠道订单和净收入对比",
                        year + "年" + month + "月各品类销售件数与收入排名",
                        year + "年" + month + "月销售额最高的十种商品" };
                String[] sql = {
                        "SELECT region, SUM(net_amount) AS revenue FROM sales_order WHERE order_date >= DATE '" + first
                                + "' AND order_date < DATE '" + next + "' GROUP BY region ORDER BY revenue DESC",
                        "SELECT channel, COUNT(*) AS orders, SUM(net_amount) AS revenue FROM sales_order "
                                + "WHERE order_date >= DATE '" + first + "' AND order_date < DATE '" + next
                                + "' GROUP BY channel ORDER BY revenue DESC",
                        "SELECT p.category, SUM(oi.quantity) AS units, SUM(oi.net_amount) AS revenue "
                                + "FROM order_item oi JOIN sales_order o ON o.id = oi.order_id "
                                + "JOIN product p ON p.id = oi.product_id WHERE o.order_date >= DATE '" + first
                                + "' AND o.order_date < DATE '" + next
                                + "' GROUP BY p.category ORDER BY revenue DESC",
                        "SELECT p.name, SUM(oi.net_amount) AS revenue FROM order_item oi "
                                + "JOIN sales_order o ON o.id = oi.order_id JOIN product p ON p.id = oi.product_id "
                                + "WHERE o.order_date >= DATE '" + first + "' AND o.order_date < DATE '" + next
                                + "' GROUP BY p.name ORDER BY revenue DESC LIMIT 10" };
                for (int type = 0; type < questions.length; type++) {
                    rows.add(new Object[] { id++, questions[type], sql[type], "销售,月度," + (type + 1), true,
                            20 + (int) id * 7 % 460, ym.atEndOfMonth().atTime(17, 0) });
                }
            }
        }
        batch("INSERT INTO query_example (id, question, sql_text, tags, verified, usage_count, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedChats(SplittableRandom random, List<Long> userIds) {
        List<Object[]> sessions = new ArrayList<>(72);
        List<Object[]> messages = new ArrayList<>(360);
        String[] questions = { "本季度华东地区收入趋势如何？", "双十一期间哪个品类增长最快？", "各渠道客单价有什么差异？",
                "上月销售目标完成情况", "华南区域收入下降的原因", "高价值客户主要购买哪些商品？" };
        long messageId = 1;
        for (int i = 1; i <= 72; i++) {
            String sessionId = uuid("chat-session", i);
            LocalDateTime created = randomDate(random).atTime(9 + i % 8, i % 60);
            sessions.add(new Object[] { sessionId, userIds.get((i - 1) % userIds.size()), questions[i % questions.length],
                    "Max Analyst", created, created.plusMinutes(24) });
            for (int j = 0; j < 5; j++) {
                boolean user = j % 2 == 0;
                String question = j == 0 ? questions[i % questions.length] : "请继续按区域和渠道拆解，并说明异常波动。";
                String content = user ? question
                        : "已完成数据核验。华东与华南贡献主要收入，年末月份受促销和品类结构推动明显增长；"
                                + "建议结合订单明细继续观察折扣率变化。";
                String sql = user ? null
                        : "SELECT region, channel, SUM(net_amount) AS revenue FROM sales_order "
                                + "GROUP BY region, channel ORDER BY revenue DESC";
                String result = user ? null
                        : "{\"columns\":[\"region\",\"channel\",\"revenue\"],\"rows\":[[\"华东\",\"电商平台\",1286500.25]]}";
                messages.add(new Object[] { messageId++, sessionId, user ? "user" : "assistant", content, sql, result,
                        user ? null : uuid("chat-trace", i * 10 + j), j == 4 ? (i % 3) - 1 : 0,
                        created.plusMinutes(j * 5L) });
            }
        }
        batch("INSERT INTO chat_session (id, user_id, title, agent_name, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?)", sessions);
        batch("INSERT INTO chat_message (id, session_id, role, content, sql_text, result_json, trace_id, feedback, "
                + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", messages);
    }

    private void seedAudits(SplittableRandom random, List<Long> userIds) {
        List<Object[]> rows = new ArrayList<>(720);
        String[] providers = { "local", "deepseek", "kimi", "minimax", "qwen", "openai" };
        String[] questions = { "统计近一个月各区域净收入", "比较各渠道订单量与客单价", "查询销售排名前十的商品",
                "分析各品类月度增长趋势", "查看目标完成率较低的区域" };
        for (int i = 1; i <= 720; i++) {
            int kind = random.nextInt(100);
            String status = kind < 86 ? "SUCCESS" : kind < 95 ? "ERROR" : "TIMEOUT";
            boolean success = status.equals("SUCCESS");
            rows.add(new Object[] { i, uuid("audit-trace", i), userIds.get((i - 1) % userIds.size()),
                    questions[i % questions.length],
                    "SELECT region, SUM(net_amount) AS revenue FROM sales_order GROUP BY region ORDER BY revenue DESC",
                    status, success ? 6 + random.nextInt(95) : 0, 35 + random.nextLong(success ? 1800 : 8000),
                    providers[i % providers.length], success ? null : status.equals("TIMEOUT") ? "查询超过执行时限" : "生成的字段不存在",
                    randomDate(random).atTime(8 + random.nextInt(12), random.nextInt(60)) });
        }
        batch("INSERT INTO query_audit (id, trace_id, user_id, question, sql_text, status, row_count, duration_ms, "
                + "model_provider, error_message, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedSavedQueries(List<Long> userIds) {
        List<Object[]> rows = new ArrayList<>(96);
        String[] names = { "区域月度收入", "渠道转化对比", "品类销售排行", "客户复购分析", "商品销售明细", "订单折扣监控" };
        String[] sql = {
                "SELECT region, DATE_TRUNC('MONTH', order_date) AS \"month\", SUM(net_amount) FROM sales_order "
                        + "GROUP BY region, DATE_TRUNC('MONTH', order_date) ORDER BY \"month\", region",
                "SELECT channel, COUNT(*) AS orders, SUM(net_amount) AS revenue FROM sales_order GROUP BY channel",
                "SELECT p.category, SUM(oi.net_amount) AS revenue FROM order_item oi JOIN product p ON p.id=oi.product_id "
                        + "GROUP BY p.category ORDER BY revenue DESC",
                "SELECT customer_id, COUNT(*) AS orders FROM sales_order GROUP BY customer_id HAVING COUNT(*) > 1",
                "SELECT p.sku, p.name, oi.quantity, oi.net_amount FROM order_item oi JOIN product p ON p.id=oi.product_id",
                "SELECT order_no, discount_amount / NULLIF(gross_amount, 0) AS discount_rate FROM sales_order" };
        for (int i = 1; i <= 96; i++) {
            int type = (i - 1) % names.length;
            rows.add(new Object[] { i, userIds.get((i - 1) % userIds.size()), names[type] + "模板 " + (i - 1) / 6,
                    sql[type], "由数据团队验证的" + names[type] + "常用查询，可按业务日期补充过滤条件。", i % 2 == 0,
                    this.startDate.plusDays(i * 7L % 700).atTime(14, 0) });
        }
        batch("INSERT INTO saved_query (id, user_id, name, sql_text, description, is_shared, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedDashboards(List<Long> userIds) {
        List<Object[]> rows = new ArrayList<>(60);
        String[] names = { "经营驾驶舱", "区域增长看板", "渠道效率看板", "品类结构看板", "客户价值看板", "活动效果看板" };
        for (int i = 1; i <= 60; i++) {
            String layout = "{\"version\":1,\"title\":\"" + names[(i - 1) % names.length]
                    + "\",\"widgets\":[{\"type\":\"line\",\"metric\":\"revenue\",\"x\":0,\"y\":0,\"w\":12,\"h\":6},"
                    + "{\"type\":\"bar\",\"metric\":\"orders\",\"x\":0,\"y\":6,\"w\":6,\"h\":5}]}";
            rows.add(new Object[] { i, userIds.get((i - 1) % userIds.size()), names[(i - 1) % names.length] + " " + i,
                    layout, i % 3 != 0, this.startDate.plusDays(i * 11L).atTime(11, 0) });
        }
        batch("INSERT INTO dashboard_config (id, user_id, name, layout_json, is_shared, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedReports(List<Long> userIds) {
        List<Object[]> rows = new ArrayList<>(144);
        String[] subjects = { "经营月报", "区域复盘", "渠道专题", "品类洞察", "客户分析", "促销总结" };
        long id = 1;
        for (int yearOffset = 0; yearOffset < 2; yearOffset++) {
            int year = this.startDate.getYear() + yearOffset;
            for (int month = 1; month <= 12; month++) {
                for (String subject : subjects) {
                    String title = year + "年" + month + "月" + subject;
                    String content = "# " + title + "\n\n本月收入与订单量保持季节性变化，华东、华南仍是主要贡献区域。"
                            + "报告依据销售订单及明细生成，建议后续关注折扣率、复购率与重点品类库存。";
                    rows.add(new Object[] { id, userIds.get((int) (id - 1) % userIds.size()), title, "MARKDOWN", content,
                            "READY", month == 1 ? "0 0 9 1 * ?" : null,
                            YearMonth.of(year, month).atEndOfMonth().atTime(18, 0) });
                    id++;
                }
            }
        }
        batch("INSERT INTO report_config (id, user_id, title, format, content, status, schedule_cron, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?)", rows);
    }

    private void seedAlerts(SplittableRandom random, long adminId) {
        List<Object[]> rules = new ArrayList<>(72);
        List<Object[]> events = new ArrayList<>(216);
        long eventId = 1;
        String[] channels = { "IN_APP", "EMAIL", "WEBHOOK" };
        MetricSpec[] alertMetrics = { METRICS[0], METRICS[1] };
        for (long ruleId = 1; ruleId <= 72; ruleId++) {
            MetricSpec metric = alertMetrics[(int) (ruleId - 1) % alertMetrics.length];
            Scope scope = SCOPES[(int) ((ruleId - 1) / alertMetrics.length) % SCOPES.length];
            int series = (int) ((ruleId - 1) / (SCOPES.length * alertMetrics.length)) + 1;
            BigDecimal threshold = decimal(metric.threshold * (0.85 + random.nextDouble() * 0.3));
            rules.add(new Object[] { ruleId, scope.name + metric.name + "异常预警 " + series, metric.code, "<", threshold,
                    channels[(int) ruleId % 3], ruleId % 9 != 0, adminId,
                    this.startDate.plusDays(ruleId).atTime(10, 0) });
            for (int event = 0; event < 3; event++) {
                double factor = 0.72 + random.nextDouble() * 0.62;
                String status = switch (event) {
                    case 0 -> "OPEN";
                    case 1 -> "ACKNOWLEDGED";
                    default -> "RESOLVED";
                };
                events.add(new Object[] { eventId++, ruleId, decimal(threshold.multiply(BigDecimal.valueOf(factor))),
                        status, this.endDate.minusDays((ruleId * 3 + event) % 700).atTime(15, event * 10) });
            }
        }
        batch("INSERT INTO alert_rule (id, name, metric_code, operator, threshold_value, channel, enabled, created_by, "
                + "created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", rules);
        batch("INSERT INTO alert_event (id, rule_id, actual_value, status, created_at) VALUES (?, ?, ?, ?, ?)",
                events);
    }

    private Region pickRegion(SplittableRandom random) {
        double selected = random.nextDouble();
        for (Region region : REGIONS) {
            selected -= region.weight;
            if (selected < 0) {
                return region;
            }
        }
        return REGIONS.get(REGIONS.size() - 1);
    }

    private LocalDate randomDate(SplittableRandom random) {
        int days = (int) ChronoUnit.DAYS.between(this.startDate, this.endDate) + 1;
        return this.startDate.plusDays(random.nextInt(days));
    }

    private int weightedIndex(SplittableRandom random, double... weights) {
        double total = 0;
        for (double weight : weights) {
            total += weight;
        }
        double selected = random.nextDouble(total);
        for (int i = 0; i < weights.length; i++) {
            selected -= weights[i];
            if (selected < 0) {
                return i;
            }
        }
        return weights.length - 1;
    }

    private String uuid(String kind, int index) {
        return UUID.nameUUIDFromBytes((kind + "-" + index).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private BigDecimal money(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal decimal(double value) {
        return BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP);
    }

    private BigDecimal decimal(BigDecimal value) {
        return value.setScale(4, RoundingMode.HALF_UP);
    }

    private void batch(String sql, List<Object[]> rows) {
        if (rows.isEmpty()) {
            return;
        }
        this.jdbcTemplate.batchUpdate(sql, rows, BATCH_SIZE, (PreparedStatement statement, Object[] row) -> {
            for (int i = 0; i < row.length; i++) {
                Object value = row[i];
                int parameter = i + 1;
                if (value == null) {
                    statement.setObject(parameter, null);
                }
                else if (value instanceof LocalDate date) {
                    statement.setDate(parameter, java.sql.Date.valueOf(date));
                }
                else if (value instanceof LocalDateTime dateTime) {
                    statement.setTimestamp(parameter, Timestamp.valueOf(dateTime));
                }
                else {
                    statement.setObject(parameter, value);
                }
            }
        });
    }

    private record Region(String name, double weight, String[] cities) {
    }

    private record CustomerSeed(int id, Region region) {
    }

    private record ProductSeed(int id, String category, BigDecimal unitPrice) {
    }

    private record MetricSpec(String code, String name, String expression, String unit, double threshold) {
    }

    private record Scope(String code, String name) {
    }

}
