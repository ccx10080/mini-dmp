package com.minidmp.governance.security.masking;

import com.minidmp.governance.security.spi.DataMaskingStrategy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 双模数据脱敏策略注册中心：
 * 内置 10 套主流脱敏算法，同时支持 SQL 多方言编译期下推（DuckDB / PostgreSQL / MySQL / H2）
 * 与 Java 结果集后置脱敏（全数据源/即席 SQL/开放 API 通用）。
 */
@Component
public class MaskingStrategyRegistry {

    private final Map<String, DataMaskingStrategy> strategies = new LinkedHashMap<>();

    public MaskingStrategyRegistry() {
        registerBuiltins();
    }

    @Autowired(required = false)
    public MaskingStrategyRegistry(List<DataMaskingStrategy> customStrategies) {
        registerBuiltins();
        if (customStrategies != null) {
            for (DataMaskingStrategy s : customStrategies) {
                if (s != null && s.code() != null && !s.code().isBlank()) {
                    strategies.put(s.code().toUpperCase(Locale.ROOT), s);
                }
            }
        }
    }

    public DataMaskingStrategy resolve(String code) {
        if (code == null || code.isBlank()) {
            return strategies.get("NONE");
        }
        return strategies.getOrDefault(code.trim().toUpperCase(Locale.ROOT), strategies.get("NONE"));
    }

    public int strictnessOf(String code) {
        return resolve(code).strictness();
    }

    public List<Map<String, Object>> listMetadata() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (DataMaskingStrategy s : strategies.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", s.code());
            m.put("displayName", s.displayName());
            m.put("samplePreview", s.samplePreview());
            m.put("strictness", s.strictness());
            out.add(m);
        }
        return out;
    }

    private void register(DataMaskingStrategy strategy) {
        strategies.put(strategy.code().toUpperCase(Locale.ROOT), strategy);
    }

    private void registerBuiltins() {
        register(new DataMaskingStrategy() {
            @Override public String code() { return "NONE"; }
            @Override public String displayName() { return "白名单放行（不脱敏）"; }
            @Override public String samplePreview() { return "原样明文返回"; }
            @Override public int strictness() { return 0; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) { return rawExpr; }
            @Override public Object maskValue(Object rawVal, String customExpr) { return rawVal; }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "MASK_ALL"; }
            @Override public String displayName() { return "首字保留掩码"; }
            @Override public String samplePreview() { return "上海静安旗舰店 → 上***"; }
            @Override public int strictness() { return 70; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                String c = castVarchar(rawExpr, dialect);
                return "CONCAT(LEFT(" + c + ", 1), '***')";
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                if (rawVal == null) return null;
                String s = String.valueOf(rawVal);
                return s.isEmpty() ? "" : s.substring(0, 1) + "***";
            }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "MASK_PHONE"; }
            @Override public String displayName() { return "手机号中间 4 位掩码"; }
            @Override public String samplePreview() { return "13812345678 → 138****5678"; }
            @Override public int strictness() { return 60; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                String c = castVarchar(rawExpr, dialect);
                return "CONCAT(LEFT(" + c + ", 3), '****', RIGHT(" + c + ", 4))";
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                if (rawVal == null) return null;
                String s = String.valueOf(rawVal).trim();
                if (s.length() <= 4) return "****";
                if (s.length() < 8) return s.substring(0, 2) + "****" + s.substring(s.length() - 2);
                return s.substring(0, 3) + "****" + s.substring(s.length() - 4);
            }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "MASK_IDCARD"; }
            @Override public String displayName() { return "身份证中间 10 位掩码"; }
            @Override public String samplePreview() { return "310101199001011234 → 3101**********1234"; }
            @Override public int strictness() { return 75; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                String c = castVarchar(rawExpr, dialect);
                return "CONCAT(LEFT(" + c + ", 4), '**********', RIGHT(" + c + ", 4))";
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                if (rawVal == null) return null;
                String s = String.valueOf(rawVal).trim();
                if (s.length() <= 8) return "**********";
                return s.substring(0, 4) + "**********" + s.substring(s.length() - 4);
            }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "MASK_EMAIL"; }
            @Override public String displayName() { return "电子邮箱前缀掩码"; }
            @Override public String samplePreview() { return "alice.wang@corp.com → al***@corp.com"; }
            @Override public int strictness() { return 55; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                String c = castVarchar(rawExpr, dialect);
                return "CONCAT(LEFT(" + c + ", 2), '***', SUBSTRING(" + c + ", POSITION('@' IN " + c + ")))";
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                if (rawVal == null) return null;
                String s = String.valueOf(rawVal).trim();
                int at = s.indexOf('@');
                if (at <= 0) return s.length() <= 2 ? "***" : s.substring(0, 2) + "***";
                String prefix = at <= 2 ? s.substring(0, 1) : s.substring(0, 2);
                return prefix + "***" + s.substring(at);
            }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "MASK_BANKCARD"; }
            @Override public String displayName() { return "银行卡号中间掩码"; }
            @Override public String samplePreview() { return "6222021234567890123 → 6222***********0123"; }
            @Override public int strictness() { return 75; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                String c = castVarchar(rawExpr, dialect);
                return "CONCAT(LEFT(" + c + ", 4), '***********', RIGHT(" + c + ", 4))";
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                if (rawVal == null) return null;
                String s = String.valueOf(rawVal).trim();
                if (s.length() <= 8) return "***********";
                return s.substring(0, 4) + "***********" + s.substring(s.length() - 4);
            }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "HASH_SHA256"; }
            @Override public String displayName() { return "SHA-256 不可逆哈希"; }
            @Override public String samplePreview() { return "user_001 → 9f86d081884c7d65..."; }
            @Override public int strictness() { return 85; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                String c = castVarchar(rawExpr, dialect);
                String d = dialect == null ? "duckdb" : dialect.toLowerCase(Locale.ROOT);
                if (d.contains("mysql")) {
                    return "SHA2(" + c + ", 256)";
                }
                if (d.contains("postgres")) {
                    return "md5(" + c + ")";
                }
                return "sha256(" + c + ")";
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                if (rawVal == null) return null;
                try {
                    MessageDigest md = MessageDigest.getInstance("SHA-256");
                    byte[] digest = md.digest(String.valueOf(rawVal).getBytes(StandardCharsets.UTF_8));
                    return HexFormat.of().formatHex(digest);
                } catch (Exception e) {
                    return "HASH_ERR";
                }
            }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "NUMERIC_NOISE"; }
            @Override public String displayName() { return "数值百位泛化脱敏"; }
            @Override public String samplePreview() { return "12845.67 → 12800"; }
            @Override public int strictness() { return 50; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                return "ROUND(CAST(" + rawExpr + " AS DOUBLE) / 100.0) * 100";
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                if (rawVal == null) return null;
                if (rawVal instanceof Number n) {
                    return Math.round(n.doubleValue() / 100.0) * 100L;
                }
                try {
                    double d = Double.parseDouble(String.valueOf(rawVal).trim());
                    return Math.round(d / 100.0) * 100L;
                } catch (Exception e) {
                    return "***";
                }
            }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "NULLIFY"; }
            @Override public String displayName() { return "置空屏蔽 (NULL)"; }
            @Override public String samplePreview() { return "任意明文 → NULL"; }
            @Override public int strictness() { return 100; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                return "CAST(NULL AS VARCHAR)";
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                return null;
            }
        });

        register(new DataMaskingStrategy() {
            @Override public String code() { return "CUSTOM"; }
            @Override public String displayName() { return "自定义脱敏表达式"; }
            @Override public String samplePreview() { return "按自定义 SQL 表达式动态改写"; }
            @Override public int strictness() { return 80; }
            @Override public String rewriteSql(String rawExpr, String dialect, String customExpr) {
                if (customExpr != null && !customExpr.isBlank()) {
                    return customExpr.replace("{{col}}", rawExpr);
                }
                return rawExpr;
            }
            @Override public Object maskValue(Object rawVal, String customExpr) {
                if (rawVal == null) return null;
                String s = String.valueOf(rawVal);
                return s.length() <= 2 ? "***" : s.substring(0, 1) + "***" + s.substring(s.length() - 1);
            }
        });
    }

    private String castVarchar(String rawExpr, String dialect) {
        String d = dialect == null ? "duckdb" : dialect.toLowerCase(Locale.ROOT);
        if (d.contains("mysql")) {
            return "CAST(" + rawExpr + " AS CHAR)";
        }
        return "CAST(" + rawExpr + " AS VARCHAR)";
    }
}
