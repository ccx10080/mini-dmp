package com.minidmp.security;

import com.minidmp.api.GlobalExceptionHandler;
import com.minidmp.common.SqlIdentifierValidator;
import com.minidmp.datasource.DynamicJdbcDriverManager;
import org.junit.jupiter.api.Test;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.ResponseEntity;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 第一阶段安全加固与全局异常处理回归单测：
 * 1. 只读 SQL AST 门禁（放行合法 SELECT/WITH/SHOW/DESC，拦截多语句、写 CTE、注释绕过与 DML/DDL）
 * 2. SQL 标识符白名单与敏感凭据脱敏
 * 3. 全局异常处理器（HTTP 状态码 + 统一契约 + 密码脱敏）
 * 4. 动态 JDBC 驱动上传门禁（开关控制、ZIP 魔数校验、SPI 声明校验）
 */
class SecurityHardeningTest {

    @Test
    void testReadOnlySqlValidation() {
        // 合法只读查询放行
        assertDoesNotThrow(() -> SqlIdentifierValidator.validateReadOnlySql("SELECT * FROM ods.orders LIMIT 10"));
        assertDoesNotThrow(() -> SqlIdentifierValidator.validateReadOnlySql("WITH cte AS (SELECT id FROM ods.orders) SELECT * FROM cte"));
        assertDoesNotThrow(() -> SqlIdentifierValidator.validateReadOnlySql("SHOW TABLES"));
        assertDoesNotThrow(() -> SqlIdentifierValidator.validateReadOnlySql("DESC ods.orders"));
        assertDoesNotThrow(() -> SqlIdentifierValidator.validateReadOnlySql("-- comment\nSELECT 1"));

        // 拦截多语句拼接、写 CTE、注释绕过写操作与 DDL/DML
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.validateReadOnlySql("SELECT 1; DROP TABLE ods.orders"));
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.validateReadOnlySql("WITH d AS (DELETE FROM ods.orders RETURNING *) SELECT * FROM d"));
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.validateReadOnlySql("/* trick */ DELETE FROM ods.orders"));
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.validateReadOnlySql("UPDATE ods.orders SET status='X'"));
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.validateReadOnlySql("SHOW TABLES; DROP TABLE x"));
    }

    @Test
    void testIdentifierValidationAndCredentialRedaction() {
        assertEquals("ods.orders_2026", SqlIdentifierValidator.requireSafeTableName("ods.orders_2026", "targetTable"));
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.requireSafeTableName("ods.orders; DROP TABLE x", "targetTable"));
        assertThrows(IllegalArgumentException.class,
                () -> SqlIdentifierValidator.requireSafeIdentifier("id OR 1=1", "pkCol"));

        String raw = "ATTACH 'postgresql://10.0.0.1:5432/db?user=admin&password=SuperSecret123&sslmode=disable'";
        String redacted = SqlIdentifierValidator.redactCredentials(raw);
        assertFalse(redacted.contains("SuperSecret123"));
        assertTrue(redacted.contains("password=******"));
    }

    @Test
    void testGlobalExceptionHandlerContractAndRedaction() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();

        ResponseEntity<Map<String, Object>> badReq = handler.handleBadRequest(
                new IllegalArgumentException("参数错误 password=mySecret999"));
        assertEquals(400, badReq.getStatusCode().value());
        assertEquals("BAD_REQUEST", badReq.getBody().get("code"));
        assertFalse(String.valueOf(badReq.getBody().get("message")).contains("mySecret999"));
        assertNotNull(badReq.getBody().get("trace_id"));

        ResponseEntity<Map<String, Object>> forbidden = handler.handleForbidden(new SecurityException("越权访问"));
        assertEquals(403, forbidden.getStatusCode().value());
        assertEquals("FORBIDDEN", forbidden.getBody().get("code"));

        ResponseEntity<Map<String, Object>> notFound = handler.handleNotFound(new EmptyResultDataAccessException(1));
        assertEquals(404, notFound.getStatusCode().value());
        assertEquals("NOT_FOUND", notFound.getBody().get("code"));

        ResponseEntity<Map<String, Object>> err500 = handler.handleUnexpected(
                new IllegalStateException("连接失败 token=abc123xyz"));
        assertEquals(500, err500.getStatusCode().value());
        assertEquals("INTERNAL_ERROR", err500.getBody().get("code"));
        assertFalse(String.valueOf(err500.getBody().get("message")).contains("abc123xyz"));
    }

    @Test
    void testDynamicDriverUploadSecurityGuards() throws Exception {
        String tmpDir = "/tmp/dmp_ut_sec_drivers_" + UUID.randomUUID().toString().substring(0, 8);
        DynamicJdbcDriverManager mgr = new DynamicJdbcDriverManager(tmpDir);

        // 1. 禁用上传开关时直接 403 SecurityException
        mgr.setUploadEnabled(false);
        assertThrows(SecurityException.class, () -> mgr.uploadDriverJar("fake.jar", new byte[]{0x50, 0x4B, 0x03, 0x04}));

        // 2. 开启后仍拦截非 ZIP 魔数与缺少 SPI 声明的伪造 JAR
        mgr.setUploadEnabled(true);
        assertThrows(IllegalArgumentException.class, () -> mgr.uploadDriverJar("not_a_zip.jar", "plain text".getBytes(StandardCharsets.UTF_8)));

        ByteArrayOutputStream zipNoSpi = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(zipNoSpi)) {
            zos.putNextEntry(new ZipEntry("com/evil/Payload.class"));
            zos.write(new byte[]{1, 2, 3});
            zos.closeEntry();
        }
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> mgr.uploadDriverJar("evil.jar", zipNoSpi.toByteArray()));
        assertTrue(ex.getMessage().contains("META-INF/services/java.sql.Driver"));

        mgr.closeClassLoaders();
    }

    @Test
    void testEtlExportSandboxBlocksPathTraversal() {
        com.minidmp.etl.EtlStreamEngine engine = new com.minidmp.etl.EtlStreamEngine(null, null, null, null);
        engine.setExportSandboxDir("/tmp/dmp_sandbox_exports");

        assertTrue(engine.resolveSafeExportPath("orders.parquet").startsWith("/tmp/dmp_sandbox_exports"));
        assertTrue(engine.resolveSafeExportPath("/tmp/allowed_test.parquet").startsWith("/tmp"));
        assertThrows(SecurityException.class, () -> engine.resolveSafeExportPath("/etc/passwd"));
        assertThrows(SecurityException.class, () -> engine.resolveSafeExportPath("../../etc/shadow"));
    }
}
