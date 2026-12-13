package com.minidmp.governance.security.discovery;

import com.minidmp.governance.security.spi.SensitiveDataDetector;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 敏感数据自动发现识别器注册中心（SPI 微内核）：
 * 内置 10 套主流敏感数据识别器，采用「列名语义 + 采样值正则/校验和」双信号融合打分，
 * 同时支持通过 Spring Bean 注入自定义 {@link SensitiveDataDetector} 实现。
 */
@Component
public class SensitiveDetectorRegistry {

    private final Map<String, SensitiveDataDetector> detectors = new LinkedHashMap<>();
    private final Map<String, String> recommendedMasks = new LinkedHashMap<>();

    public SensitiveDetectorRegistry() {
        registerBuiltins();
    }

    @Autowired(required = false)
    public SensitiveDetectorRegistry(List<SensitiveDataDetector> customDetectors) {
        registerBuiltins();
        if (customDetectors != null) {
            for (SensitiveDataDetector d : customDetectors) {
                if (d != null && d.code() != null && !d.code().isBlank()) {
                    String code = d.code().toUpperCase(Locale.ROOT);
                    detectors.put(code, d);
                    recommendedMasks.putIfAbsent(code, "MASK_ALL");
                }
            }
        }
    }

    public List<SensitiveDataDetector> allDetectors() {
        return List.copyOf(detectors.values());
    }

    public String recommendedMaskStrategy(String detectorCode) {
        if (detectorCode == null) return "MASK_ALL";
        return recommendedMasks.getOrDefault(detectorCode.toUpperCase(Locale.ROOT), "MASK_ALL");
    }

    public List<Map<String, Object>> listMetadata() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (SensitiveDataDetector d : detectors.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", d.code());
            m.put("displayName", d.displayName());
            m.put("category", d.category());
            m.put("defaultLevel", d.defaultLevel());
            m.put("recommendedMask", recommendedMaskStrategy(d.code()));
            out.add(m);
        }
        return out;
    }

    private void register(SensitiveDataDetector detector, String recommendedMask) {
        String code = detector.code().toUpperCase(Locale.ROOT);
        detectors.put(code, detector);
        recommendedMasks.put(code, recommendedMask);
    }

    private void registerBuiltins() {
        // 1. 中国大陆手机号
        register(new RegexHybridDetector(
                "CN_MOBILE", "中国大陆手机号", "PII", "L3",
                List.of("phone", "mobile", "tel", "cellphone", "contact_phone", "手机号", "电话"),
                Pattern.compile("^1[3-9]\\d{9}$"),
                0.30, 0.72
        ), "MASK_PHONE");

        // 2. 中国大陆 18 位身份证号
        register(new RegexHybridDetector(
                "CN_IDCARD", "居民身份证号", "PII", "L4",
                List.of("id_card", "idcard", "identity_no", "cert_no", "citizen_id", "身份证"),
                Pattern.compile("^[1-9]\\d{5}(19|20)\\d{2}(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])\\d{3}[\\dXx]$"),
                0.25, 0.78
        ), "MASK_IDCARD");

        // 3. 电子邮箱
        register(new RegexHybridDetector(
                "EMAIL", "电子邮箱", "PII", "L2",
                List.of("email", "e_mail", "mail_addr", "邮箱"),
                Pattern.compile("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$"),
                0.30, 0.72
        ), "MASK_EMAIL");

        // 4. 银行卡号（正则 + Luhn 校验和）
        register(new SensitiveDataDetector() {
            private final Pattern pattern = Pattern.compile("^[1-9]\\d{15,18}$");
            private final List<String> keywords = List.of("bank_card", "card_no", "bank_acct", "acct_no", "银行卡", "卡号");

            @Override public String code() { return "BANK_CARD"; }
            @Override public String displayName() { return "银行卡号"; }
            @Override public String category() { return "FINANCIAL"; }
            @Override public String defaultLevel() { return "L4"; }

            @Override
            public DetectionResult detect(String columnName, String dataType, List<Object> sampleValues) {
                boolean nameHit = matchesKeyword(columnName, keywords);
                List<String> nonNull = extractStrings(sampleValues);
                int hits = 0;
                for (String s : nonNull) {
                    String clean = s.replaceAll("[\\s-]", "");
                    if (pattern.matcher(clean).matches() && passesLuhn(clean)) {
                        hits++;
                    }
                }
                return fuseSignals(nameHit, hits, nonNull.size(), 0.25, 0.76, "Luhn 银行卡号特征");
            }
        }, "MASK_BANKCARD");

        // 5. 个人姓名
        register(new RegexHybridDetector(
                "PERSON_NAME", "个人姓名", "PII", "L2",
                List.of("real_name", "cust_name", "customer_name", "user_name", "full_name", "contact_name", "person_name", "姓名", "联系人"),
                Pattern.compile("^([\\u4e00-\\u9fa5]{2,4}|[A-Z][a-z]+\\s[A-Z][a-z]+)$"),
                0.50, 0.68, true
        ), "MASK_ALL");

        // 6. 详细地址
        register(new RegexHybridDetector(
                "ADDRESS", "家庭/收货地址", "PII", "L3",
                List.of("address", "home_addr", "shipping_addr", "delivery_addr", "detail_addr", "地址"),
                Pattern.compile(".*(省|市|区|县).*(路|街|道|巷|号|栋|室|广场|大厦).*"),
                0.30, 0.72
        ), "MASK_ALL");

        // 7. IP 地址
        register(new RegexHybridDetector(
                "IP_ADDRESS", "IP 地址", "NETWORK", "L2",
                List.of("ip_addr", "client_ip", "remote_ip", "login_ip", "source_ip", "ip_address"),
                Pattern.compile("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$"),
                0.35, 0.70
        ), "MASK_ALL");

        // 8. 密码 / 密钥 / Token（纯高危元数据命名识别）
        register(new SensitiveDataDetector() {
            private final List<String> keywords = List.of(
                    "password", "passwd", "pwd", "secret", "api_key", "access_key", "private_key", "auth_token", "密码", "密钥");

            @Override public String code() { return "CREDENTIAL_SECRET"; }
            @Override public String displayName() { return "密码 / 密钥凭证"; }
            @Override public String category() { return "SECRET"; }
            @Override public String defaultLevel() { return "L4"; }

            @Override
            public DetectionResult detect(String columnName, String dataType, List<Object> sampleValues) {
                boolean nameHit = matchesKeyword(columnName, keywords);
                if (!nameHit) {
                    return new DetectionResult(false, 0.0, 0, sampleValues == null ? 0 : sampleValues.size(), "");
                }
                int nonNullCount = extractStrings(sampleValues).size();
                return new DetectionResult(true, 0.92, nonNullCount, nonNullCount, "高危凭据列名语义命中");
            }
        }, "NULLIFY");

        // 9. 薪资 / 核心财务敏感金额
        register(new SensitiveDataDetector() {
            private final List<String> keywords = List.of(
                    "salary", "wage", "payroll", "bonus", "net_income", "base_pay", "薪资", "工资", "月薪", "年薪");

            @Override public String code() { return "SALARY_AMOUNT"; }
            @Override public String displayName() { return "薪资 / 核心收入金额"; }
            @Override public String category() { return "FINANCIAL"; }
            @Override public String defaultLevel() { return "L3"; }

            @Override
            public DetectionResult detect(String columnName, String dataType, List<Object> sampleValues) {
                boolean nameHit = matchesKeyword(columnName, keywords);
                if (!nameHit) {
                    return new DetectionResult(false, 0.0, 0, sampleValues == null ? 0 : sampleValues.size(), "");
                }
                String dt = dataType == null ? "" : dataType.toUpperCase(Locale.ROOT);
                boolean numericType = dt.contains("INT") || dt.contains("DEC") || dt.contains("NUM")
                        || dt.contains("DOUBLE") || dt.contains("FLOAT") || dt.contains("REAL");
                List<String> nonNull = extractStrings(sampleValues);
                int numericHits = 0;
                for (String s : nonNull) {
                    try {
                        Double.parseDouble(s);
                        numericHits++;
                    } catch (Exception ignored) {
                    }
                }
                double conf = numericType || (numericHits > 0 && numericHits >= nonNull.size() * 0.6) ? 0.88 : 0.72;
                return new DetectionResult(true, conf, numericHits, nonNull.size(),
                        "财务薪资列名命中" + (numericHits > 0 ? " + 数值采样确认(" + numericHits + "/" + nonNull.size() + ")" : ""));
            }
        }, "NUMERIC_NOISE");

        // 10. 统一社会信用代码
        register(new RegexHybridDetector(
                "SOCIAL_CREDIT_CODE", "统一社会信用代码", "CORPORATE", "L3",
                List.of("credit_code", "uscc", "tax_no", "license_no", "org_code", "信用代码", "税号"),
                Pattern.compile("^[0-9A-HJ-NPQRTUWXY]{2}\\d{6}[0-9A-HJ-NPQRTUWXY]{10}$"),
                0.30, 0.75
        ), "MASK_ALL");
    }

    private static boolean matchesKeyword(String columnName, List<String> keywords) {
        if (columnName == null || columnName.isBlank()) return false;
        String lower = columnName.toLowerCase(Locale.ROOT);
        for (String kw : keywords) {
            if (lower.contains(kw)) return true;
        }
        return false;
    }

    private static List<String> extractStrings(List<Object> samples) {
        List<String> out = new ArrayList<>();
        if (samples == null) return out;
        for (Object o : samples) {
            if (o != null) {
                String s = String.valueOf(o).trim();
                if (!s.isEmpty()) out.add(s);
            }
        }
        return out;
    }

    private static boolean passesLuhn(String digits) {
        int sum = 0;
        boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (alt) {
                n *= 2;
                if (n > 9) n -= 9;
            }
            sum += n;
            alt = !alt;
        }
        return sum % 10 == 0;
    }

    private static SensitiveDataDetector.DetectionResult fuseSignals(
            boolean nameHit, int hits, int total, double minHitRate, double nameOnlyConf, String label) {
        if (total > 0 && hits > 0) {
            double rate = (double) hits / total;
            if (rate >= minHitRate) {
                double conf = Math.min(0.99, 0.55 + 0.35 * rate + (nameHit ? 0.12 : 0.0));
                String reason = (nameHit ? "列名语义 + " : "") + label + "命中 " + hits + "/" + total
                        + " (" + Math.round(rate * 100) + "%)";
                return new SensitiveDataDetector.DetectionResult(true, round2(conf), hits, total, reason);
            }
        }
        if (nameHit) {
            return new SensitiveDataDetector.DetectionResult(true, nameOnlyConf, hits, total, "列名语义命中");
        }
        return new SensitiveDataDetector.DetectionResult(false, 0.0, hits, total, "");
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    private record RegexHybridDetector(
            String code,
            String displayName,
            String category,
            String defaultLevel,
            List<String> keywords,
            Pattern pattern,
            double minHitRate,
            double nameOnlyConf,
            boolean requireNameForMatch
    ) implements SensitiveDataDetector {

        RegexHybridDetector(String code, String displayName, String category, String defaultLevel,
                            List<String> keywords, Pattern pattern, double minHitRate, double nameOnlyConf) {
            this(code, displayName, category, defaultLevel, keywords, pattern, minHitRate, nameOnlyConf, false);
        }

        @Override
        public DetectionResult detect(String columnName, String dataType, List<Object> sampleValues) {
            boolean nameHit = matchesKeyword(columnName, keywords);
            if (requireNameForMatch && !nameHit) {
                return new DetectionResult(false, 0.0, 0, sampleValues == null ? 0 : sampleValues.size(), "");
            }
            List<String> nonNull = extractStrings(sampleValues);
            int hits = 0;
            for (String s : nonNull) {
                if (pattern.matcher(s).matches()) {
                    hits++;
                }
            }
            return fuseSignals(nameHit, hits, nonNull.size(), minHitRate, nameOnlyConf, "采样值正则");
        }
    }
}
