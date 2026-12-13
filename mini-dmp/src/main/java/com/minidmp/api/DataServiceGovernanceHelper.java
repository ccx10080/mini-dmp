package com.minidmp.api;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 数据服务网关治理内核：
 * - HMAC-SHA256 防重放签名验签 & AppSecret 校验
 * - IP 白名单校验
 * - 1 秒滑动窗口 QPS 限流（API 级 + App 级）
 * - 按日调用配额统计
 * - 按 API 独立 TTL 结果缓存与按 API 精准失效
 */
public class DataServiceGovernanceHelper {

    public record CachedApiResult(List<Map<String, Object>> rows, int total, String compiledSql, String hitPreAgg, long expiresAtMs) {}

    private final ConcurrentHashMap<String, Deque<Long>> rateWindows = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicInteger> dailyQuotaCounters = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CachedApiResult> resultCache = new ConcurrentHashMap<>();

    public String computeHmacSha256(String secret, String method, String apiPath, String timestamp) {
        try {
            String canonical = method.toUpperCase() + "\n" + apiPath + "\n" + timestamp;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 计算失败", e);
        }
    }

    public boolean verifySignature(String secret, String method, String apiPath, String timestamp, String providedSignature) {
        if (secret == null || timestamp == null || providedSignature == null) return false;
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            throw new SecurityException("X-Timestamp 格式非法，必须为秒级 Unix 时间戳");
        }
        long nowSec = Instant.now().getEpochSecond();
        if (Math.abs(nowSec - ts) > 300) {
            throw new SecurityException("请求签名已过期或时钟偏差超过 300 秒（防重放拦截）");
        }
        String expected = computeHmacSha256(secret, method, apiPath, timestamp.trim());
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                providedSignature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8)
        );
    }

    public boolean isIpAllowed(String whitelistCsv, String clientIp) {
        if (whitelistCsv == null || whitelistCsv.isBlank()) return true;
        if (clientIp == null || clientIp.isBlank()) return false;
        String ip = clientIp.trim();
        for (String token : whitelistCsv.split("[,;\\s]+")) {
            String rule = token.trim();
            if (rule.isEmpty()) continue;
            if ("*".equals(rule) || rule.equals(ip)) return true;
            if (rule.endsWith("*") && ip.startsWith(rule.substring(0, rule.length() - 1))) return true;
            if ("127.0.0.1".equals(rule) && ("0:0:0:0:0:0:0:1".equals(ip) || "::1".equals(ip))) return true;
        }
        return false;
    }

    public void checkAndAcquireQps(String bucketKey, int maxQps, String label) {
        if (maxQps <= 0) return;
        long now = System.currentTimeMillis();
        Deque<Long> window = rateWindows.computeIfAbsent(bucketKey, k -> new ArrayDeque<>());
        synchronized (window) {
            while (!window.isEmpty() && now - window.peekFirst() >= 1000L) {
                window.pollFirst();
            }
            if (window.size() >= maxQps) {
                throw new ResponseStatusException(
                        HttpStatus.TOO_MANY_REQUESTS,
                        label + " 触发 QPS 限流保护（上限 " + maxQps + " req/s），请稍后重试"
                );
            }
            window.addLast(now);
        }
    }

    public int checkAndIncrementDailyQuota(String appId, int dailyQuota) {
        String key = LocalDate.now() + ":" + appId;
        AtomicInteger counter = dailyQuotaCounters.computeIfAbsent(key, k -> new AtomicInteger(0));
        int next = counter.incrementAndGet();
        if (dailyQuota > 0 && next > dailyQuota) {
            counter.decrementAndGet();
            throw new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "应用今日调用配额已用尽（上限 " + dailyQuota + " 次/日）"
            );
        }
        return next;
    }

    public int getTodayUsage(String appId) {
        AtomicInteger counter = dailyQuotaCounters.get(LocalDate.now() + ":" + appId);
        return counter == null ? 0 : counter.get();
    }

    public CachedApiResult getCache(String cacheKey) {
        CachedApiResult entry = resultCache.get(cacheKey);
        if (entry == null) return null;
        if (System.currentTimeMillis() > entry.expiresAtMs()) {
            resultCache.remove(cacheKey);
            return null;
        }
        return entry;
    }

    public void putCache(String cacheKey, List<Map<String, Object>> rows, int total,
                         String compiledSql, String hitPreAgg, int ttlSec) {
        if (ttlSec <= 0) return;
        if (resultCache.size() > 2000) {
            long now = System.currentTimeMillis();
            resultCache.entrySet().removeIf(e -> e.getValue().expiresAtMs() < now);
        }
        resultCache.put(cacheKey, new CachedApiResult(
                rows, total, compiledSql, hitPreAgg, System.currentTimeMillis() + ttlSec * 1000L
        ));
    }

    public int evictCacheByApi(String apiId) {
        String prefix = apiId + "|";
        int[] removed = {0};
        resultCache.keySet().removeIf(k -> {
            if (k.startsWith(prefix)) {
                removed[0]++;
                return true;
            }
            return false;
        });
        return removed[0];
    }

    public int countCacheByApi(String apiId) {
        String prefix = apiId + "|";
        long now = System.currentTimeMillis();
        int count = 0;
        for (Map.Entry<String, CachedApiResult> e : resultCache.entrySet()) {
            if (e.getKey().startsWith(prefix) && e.getValue().expiresAtMs() >= now) {
                count++;
            }
        }
        return count;
    }
}
