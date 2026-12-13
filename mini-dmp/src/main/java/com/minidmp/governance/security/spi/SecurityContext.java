package com.minidmp.governance.security.spi;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 统一数据安全访问上下文（PDP/PEP 共享的请求主体信息）：
 * 支持多角色（逗号分隔，如 "analyst,regional_manager"）与 ABAC 动态属性（region/dept/tenant 等）。
 */
public record SecurityContext(
        String userId,
        List<String> roles,
        Map<String, String> attributes,
        String channel
) {
    public static SecurityContext of(String userId, String rawRoleHeader, Map<String, String> attrs, String channel) {
        String cleanUser = (userId == null || userId.isBlank()) ? "anonymous" : decodeSafe(userId).trim();
        List<String> parsedRoles;
        if (rawRoleHeader == null || rawRoleHeader.isBlank()) {
            parsedRoles = List.of();
        } else {
            String decoded = decodeSafe(rawRoleHeader);
            parsedRoles = Arrays.stream(decoded.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .distinct()
                    .toList();
        }
        Map<String, String> cleanAttrs = new LinkedHashMap<>();
        if (attrs != null) {
            attrs.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null && !v.isBlank()) {
                    cleanAttrs.put(k.trim(), decodeSafe(v).trim());
                }
            });
        }
        String cleanChannel = (channel == null || channel.isBlank()) ? "SEMANTIC" : channel.trim().toUpperCase();
        return new SecurityContext(cleanUser, parsedRoles, Collections.unmodifiableMap(cleanAttrs), cleanChannel);
    }

    public boolean hasRoles() {
        return roles != null && !roles.isEmpty();
    }

    public String primaryRole() {
        return hasRoles() ? roles.get(0) : "";
    }

    private static String decodeSafe(String raw) {
        try {
            return URLDecoder.decode(raw, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return raw;
        }
    }
}
