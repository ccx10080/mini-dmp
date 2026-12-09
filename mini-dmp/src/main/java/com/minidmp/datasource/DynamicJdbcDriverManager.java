package com.minidmp.datasource;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 动态 JDBC 驱动插件管理器：
 * 启动时自动扫描 ./drivers/*.jar，并支持运行时上传 Oracle / ClickHouse / Hive 等外部 JDBC 驱动 JAR，
 * 通过 URLClassLoader + DriverShim 动态注册至 DriverManager，无需重启或重新打包主 JAR。
 */
@Service
public class DynamicJdbcDriverManager {

    private static final Logger log = LoggerFactory.getLogger(DynamicJdbcDriverManager.class);
    private static final long MAX_DRIVER_JAR_BYTES = 50L * 1024 * 1024;

    private final Path driversDir;
    private final Set<String> registeredDriverClasses = ConcurrentHashMap.newKeySet();
    private final Map<String, List<String>> jarDriversMap = new ConcurrentHashMap<>();
    private final List<URLClassLoader> managedLoaders = Collections.synchronizedList(new ArrayList<>());
    private volatile boolean uploadEnabled = true;

    public DynamicJdbcDriverManager(@Value("${mini-dmp.drivers.dir:./drivers}") String dir) {
        this.driversDir = Path.of(dir).toAbsolutePath().normalize();
    }

    @Value("${mini-dmp.drivers.upload-enabled:true}")
    public void setUploadEnabled(boolean uploadEnabled) {
        this.uploadEnabled = uploadEnabled;
    }

    @PostConstruct
    public void scanAndLoadDrivers() {
        try {
            Files.createDirectories(driversDir);
            try (Stream<Path> stream = Files.list(driversDir)) {
                stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar"))
                        .forEach(this::loadJarSafely);
            }
        } catch (IOException e) {
            log.warn("Failed to scan JDBC drivers dir {}: {}", driversDir, e.getMessage());
        }
    }

    public Map<String, Object> uploadDriverJar(String originalFileName, byte[] content) {
        if (!uploadEnabled) {
            throw new SecurityException("管理员已禁用运行时 JDBC 驱动上传，请将驱动 JAR 离线放置到 ./drivers 目录后重启");
        }
        if (originalFileName == null || !originalFileName.toLowerCase().endsWith(".jar")) {
            throw new IllegalArgumentException("仅支持上传 .jar 格式的 JDBC 驱动文件");
        }
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("上传的驱动文件为空");
        }
        if (content.length > MAX_DRIVER_JAR_BYTES) {
            throw new IllegalArgumentException("驱动 JAR 体积超过 50MB 上限");
        }
        verifyJdbcDriverJarPayload(content);
        String safeName = Path.of(originalFileName).getFileName().toString().replaceAll("[^a-zA-Z0-9._-]", "_");
        try {
            Files.createDirectories(driversDir);
            Path target = driversDir.resolve(safeName).normalize();
            if (!target.startsWith(driversDir)) {
                throw new IllegalArgumentException("非法的驱动文件名");
            }
            Files.write(target, content);
            List<String> loaded = loadJar(target);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("fileName", safeName);
            out.put("sizeBytes", content.length);
            out.put("driversLoaded", loaded);
            out.put("path", target.toString());
            return out;
        } catch (IOException e) {
            throw new IllegalStateException("保存驱动 JAR 失败: " + e.getMessage(), e);
        }
    }

    public Map<String, Object> listDrivers() {
        List<Map<String, Object>> pluginJars = new ArrayList<>();
        try {
            if (Files.exists(driversDir)) {
                try (Stream<Path> stream = Files.list(driversDir)) {
                    stream.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar"))
                            .sorted()
                            .forEach(p -> {
                                String name = p.getFileName().toString();
                                long size = 0;
                                try {
                                    size = Files.size(p);
                                } catch (IOException ignored) {
                                }
                                Map<String, Object> row = new LinkedHashMap<>();
                                row.put("fileName", name);
                                row.put("sizeKb", Math.max(1, size / 1024));
                                row.put("driverClasses", jarDriversMap.getOrDefault(name, List.of()));
                                pluginJars.add(row);
                            });
                }
            }
        } catch (IOException ignored) {
        }

        List<Map<String, Object>> activeDrivers = new ArrayList<>();
        for (Driver d : Collections.list(DriverManager.getDrivers())) {
            String cls = d instanceof DriverShim shim ? shim.delegate.getClass().getName() : d.getClass().getName();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("driverClass", cls);
            row.put("version", d.getMajorVersion() + "." + d.getMinorVersion());
            row.put("source", d instanceof DriverShim ? "PLUGIN_JAR" : "BUILTIN");
            activeDrivers.add(row);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("driversDir", driversDir.toString());
        out.put("pluginJars", pluginJars);
        out.put("activeDrivers", activeDrivers);
        return out;
    }

    private void loadJarSafely(Path jarPath) {
        try {
            loadJar(jarPath);
        } catch (Exception e) {
            log.warn("Failed to load JDBC driver JAR {}: {}", jarPath.getFileName(), e.getMessage());
        }
    }

    private void verifyJdbcDriverJarPayload(byte[] content) {
        if (content.length < 4 || content[0] != 0x50 || content[1] != 0x4B || content[2] != 0x03 || content[3] != 0x04) {
            throw new IllegalArgumentException("上传文件不是合法的 JAR/ZIP 归档格式");
        }
        boolean hasDriverService = false;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if ("META-INF/services/java.sql.Driver".equals(entry.getName())) {
                    hasDriverService = true;
                    break;
                }
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("解析驱动 JAR 失败，文件可能已损坏");
        }
        if (!hasDriverService) {
            throw new IllegalArgumentException("上传的 JAR 缺少 META-INF/services/java.sql.Driver 声明，拒绝加载非 JDBC 驱动包");
        }
    }

    private List<String> loadJar(Path jarPath) throws IOException {
        URL jarUrl = jarPath.toUri().toURL();
        URLClassLoader loader = new URLClassLoader(new URL[]{jarUrl}, this.getClass().getClassLoader());
        ServiceLoader<Driver> drivers = ServiceLoader.load(Driver.class, loader);
        List<String> loaded = new ArrayList<>();
        for (Driver driver : drivers) {
            String className = driver.getClass().getName();
            if (registeredDriverClasses.add(className)) {
                try {
                    DriverManager.registerDriver(new DriverShim(driver));
                    log.info("Dynamically registered JDBC driver {} from {}", className, jarPath.getFileName());
                } catch (SQLException e) {
                    log.warn("Failed to register driver {}: {}", className, e.getMessage());
                }
            }
            loaded.add(className);
        }
        if (loaded.isEmpty()) {
            loader.close();
        } else {
            managedLoaders.add(loader);
        }
        jarDriversMap.put(jarPath.getFileName().toString(), loaded);
        return loaded;
    }

    @PreDestroy
    public void closeClassLoaders() {
        synchronized (managedLoaders) {
            for (URLClassLoader loader : managedLoaders) {
                try {
                    loader.close();
                } catch (IOException ignored) {
                }
            }
            managedLoaders.clear();
        }
    }

    /**
     * DriverManager 要求注册的 Driver 必须由当前应用 ClassLoader 加载，
     * 因此通过 DriverShim 代理外部 URLClassLoader 加载的真实 JDBC Driver。
     */
    public static final class DriverShim implements Driver {
        private final Driver delegate;

        public DriverShim(Driver delegate) {
            this.delegate = delegate;
        }

        @Override
        public Connection connect(String url, Properties info) throws SQLException {
            return delegate.connect(url, info);
        }

        @Override
        public boolean acceptsURL(String url) throws SQLException {
            return delegate.acceptsURL(url);
        }

        @Override
        public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException {
            return delegate.getPropertyInfo(url, info);
        }

        @Override
        public int getMajorVersion() {
            return delegate.getMajorVersion();
        }

        @Override
        public int getMinorVersion() {
            return delegate.getMinorVersion();
        }

        @Override
        public boolean jdbcCompliant() {
            return delegate.jdbcCompliant();
        }

        @Override
        public java.util.logging.Logger getParentLogger() throws SQLFeatureNotSupportedException {
            return delegate.getParentLogger();
        }
    }
}
