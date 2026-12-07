package com.minidmp.env;

/**
 * 线程级多环境上下文（DEV / TEST / PROD），默认 PROD 以保证向后兼容。
 */
public final class EnvironmentContext {

    public static final String DEFAULT_ENV = "PROD";
    private static final ThreadLocal<String> CURRENT = ThreadLocal.withInitial(() -> DEFAULT_ENV);

    private EnvironmentContext() {
    }

    public static String currentEnv() {
        String v = CURRENT.get();
        return (v == null || v.isBlank()) ? DEFAULT_ENV : v;
    }

    public static void setEnv(String envCode) {
        if (envCode == null || envCode.isBlank()) {
            CURRENT.set(DEFAULT_ENV);
            return;
        }
        String norm = envCode.trim().toUpperCase();
        if ("DEV".equals(norm) || "TEST".equals(norm) || "PROD".equals(norm)) {
            CURRENT.set(norm);
        } else {
            CURRENT.set(DEFAULT_ENV);
        }
    }

    public static void clear() {
        CURRENT.remove();
    }
}
