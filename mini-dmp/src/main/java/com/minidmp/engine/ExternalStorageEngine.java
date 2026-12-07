package com.minidmp.engine;

import com.minidmp.datasource.model.DatasourceConfig;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.stereotype.Component;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 轻量级非关系型数据源适配器：
 * 支持 Redis（原生 RESP 协议探活与只读命令）、Kafka（Broker 探活、AdminClient Topic 探测与 Consumer 消息抽样）、对象存储 S3 / MinIO / OSS（HTTP/HTTPS 探活与桶探测）。
 */
@Component
public class ExternalStorageEngine implements QueryEngineAdapter {

    private static final Set<String> SUPPORTED = Set.of("redis", "kafka", "s3", "minio", "oss", "elasticsearch", "es");
    private static final Set<String> REDIS_READONLY_CMDS = Set.of("PING", "DBSIZE", "INFO", "KEYS", "GET", "TYPE", "TTL", "LLEN", "SCARD", "HLEN");

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper = new com.fasterxml.jackson.databind.ObjectMapper();

    private final com.minidmp.config.DuckDbConfig duckDbConfig;

    public ExternalStorageEngine(com.minidmp.config.DuckDbConfig duckDbConfig) {
        this.duckDbConfig = duckDbConfig;
    }

    @Override
    public boolean supports(String engineType) {
        return engineType != null && SUPPORTED.contains(engineType.toLowerCase(Locale.ROOT));
    }

    @Override
    public boolean testConnection(DatasourceConfig config) {
        String url = safeUrl(config);
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("redis://") || lower.startsWith("rediss://")) {
            return testRedis(url, config.getPassword());
        }
        if (lower.startsWith("kafka://")) {
            return testKafka(url);
        }
        if (lower.startsWith("es://") || lower.startsWith("elasticsearch://")) {
            return testElasticsearch(config, url);
        }
        if (lower.startsWith("s3://") || lower.startsWith("minio://") || lower.startsWith("oss://")
                || lower.startsWith("http://") || lower.startsWith("https://")) {
            return testS3Endpoint(url);
        }
        // Fallback: try TCP host:port probe
        return probeTcpList(url);
    }

    @Override
    public List<Map<String, Object>> executeQuery(DatasourceConfig config, String command) {
        String url = safeUrl(config);
        String lower = url.toLowerCase(Locale.ROOT);
        String cmd = command == null ? "" : command.trim();

        if (lower.startsWith("redis://") || lower.startsWith("rediss://")) {
            return queryRedis(url, config.getPassword(), cmd.isBlank() ? "PING" : cmd);
        }
        if (lower.startsWith("kafka://")) {
            return queryKafka(config, url, cmd);
        }
        if (lower.startsWith("es://") || lower.startsWith("elasticsearch://")) {
            return queryElasticsearch(config, url, cmd);
        }
        return queryS3(config, url, cmd);
    }

    @Override
    public int executeUpdate(DatasourceConfig config, String sql) {
        throw new UnsupportedOperationException("非关系型数据源不支持标准 SQL 写操作");
    }

    // ==================== Redis (RESP Protocol) ====================

    private boolean testRedis(String url, String password) {
        HostPortDb target = parseRedisUrl(url);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(target.host, target.port), 3000);
            socket.setSoTimeout(3000);
            OutputStream out = socket.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            if (password != null && !password.isBlank()) {
                sendResp(out, List.of("AUTH", password));
                String authResp = in.readLine();
                if (authResp == null || authResp.startsWith("-")) {
                    throw new IllegalStateException("Redis AUTH 失败: " + authResp);
                }
            }
            if (target.db > 0) {
                sendResp(out, List.of("SELECT", String.valueOf(target.db)));
                String selResp = in.readLine();
                if (selResp == null || selResp.startsWith("-")) {
                    throw new IllegalStateException("Redis SELECT 失败: " + selResp);
                }
            }
            sendResp(out, List.of("PING"));
            String pong = in.readLine();
            return pong != null && pong.toUpperCase(Locale.ROOT).contains("PONG");
        } catch (Exception e) {
            throw new IllegalStateException("Redis 连接失败 (" + target.host + ":" + target.port + "): " + e.getMessage(), e);
        }
    }

    private List<Map<String, Object>> queryRedis(String url, String password, String rawCmd) {
        String[] parts = rawCmd.trim().split("\\s+");
        String verb = parts[0].toUpperCase(Locale.ROOT);
        if (!REDIS_READONLY_CMDS.contains(verb)) {
            throw new IllegalArgumentException("Redis 调试仅允许只读命令: " + String.join(", ", REDIS_READONLY_CMDS));
        }

        HostPortDb target = parseRedisUrl(url);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(target.host, target.port), 3000);
            socket.setSoTimeout(4000);
            OutputStream out = socket.getOutputStream();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            if (password != null && !password.isBlank()) {
                sendResp(out, List.of("AUTH", password));
                String r = in.readLine();
                if (r == null || r.startsWith("-")) throw new IllegalStateException("Redis AUTH 失败: " + r);
            }
            if (target.db > 0) {
                sendResp(out, List.of("SELECT", String.valueOf(target.db)));
                in.readLine();
            }

            sendResp(out, List.of(parts));
            List<Map<String, Object>> rows = new ArrayList<>();
            String first = in.readLine();
            if (first == null) return rows;

            if (first.startsWith("-")) {
                throw new IllegalStateException("Redis 返回错误: " + first.substring(1));
            } else if (first.startsWith("+") || first.startsWith(":")) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("command", rawCmd);
                row.put("result", first.substring(1));
                rows.add(row);
            } else if (first.startsWith("$")) {
                int len = Integer.parseInt(first.substring(1));
                String val = len < 0 ? "(nil)" : readBulk(in, len);
                if ("INFO".equals(verb)) {
                    for (String line : val.split("\\r?\\n")) {
                        if (line.contains(":")) {
                            int idx = line.indexOf(':');
                            Map<String, Object> row = new LinkedHashMap<>();
                            row.put("metric", line.substring(0, idx));
                            row.put("value", line.substring(idx + 1));
                            rows.add(row);
                            if (rows.size() >= 60) break;
                        }
                    }
                } else {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("command", rawCmd);
                    row.put("value", val);
                    rows.add(row);
                }
            } else if (first.startsWith("*")) {
                int count = Integer.parseInt(first.substring(1));
                int max = Math.min(Math.max(count, 0), 100);
                for (int i = 0; i < max; i++) {
                    String hdr = in.readLine();
                    if (hdr == null) break;
                    String item = hdr.startsWith("$") ? readBulk(in, Integer.parseInt(hdr.substring(1))) : hdr.substring(1);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("index", i + 1);
                    row.put("item", item);
                    rows.add(row);
                }
            }
            return rows;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Redis 命令执行失败: " + e.getMessage(), e);
        }
    }

    private void sendResp(OutputStream out, List<String> args) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("*").append(args.size()).append("\r\n");
        for (String arg : args) {
            byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
            sb.append("$").append(bytes.length).append("\r\n").append(arg).append("\r\n");
        }
        out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private String readBulk(BufferedReader in, int len) throws Exception {
        if (len < 0) return "(nil)";
        char[] buf = new char[len];
        int read = 0;
        while (read < len) {
            int n = in.read(buf, read, len - read);
            if (n < 0) break;
            read += n;
        }
        in.readLine(); // consume trailing CRLF
        return new String(buf, 0, read);
    }

    private HostPortDb parseRedisUrl(String url) {
        try {
            URI uri = URI.create(url.contains("://") ? url : "redis://" + url);
            String host = uri.getHost() != null ? uri.getHost() : "127.0.0.1";
            int port = uri.getPort() > 0 ? uri.getPort() : 6379;
            int db = 0;
            if (uri.getPath() != null && uri.getPath().length() > 1) {
                try {
                    db = Integer.parseInt(uri.getPath().substring(1).split("/")[0]);
                } catch (NumberFormatException ignored) {
                }
            }
            return new HostPortDb(host, port, db);
        } catch (Exception e) {
            return new HostPortDb("127.0.0.1", 6379, 0);
        }
    }

    // ==================== Kafka (TCP Probe + AdminClient + Consumer Sample) ====================

    private boolean testKafka(String url) {
        return probeTcpList(url.replaceFirst("(?i)^kafka://", ""));
    }

    private List<Map<String, Object>> queryKafka(DatasourceConfig config, String url, String cmd) {
        String normalized = cmd == null ? "" : cmd.trim();
        String upper = normalized.toUpperCase(Locale.ROOT);
        if (upper.equals("LIST_TOPICS") || upper.equals("SHOW TOPICS")) {
            return listKafkaTopics(config, url);
        }
        if (upper.startsWith("SAMPLE")) {
            String[] parts = normalized.split("\\s+");
            String topic = parts.length >= 2 ? parts[1] : extractKafkaDefaultTopic(url);
            int limit = parts.length >= 3 ? parsePort(parts[2], 20) : 20;
            return sampleKafkaMessages(config, url, topic, Math.min(Math.max(limit, 1), 100));
        }
        return inspectKafkaBrokers(url);
    }

    private Properties buildKafkaProps(DatasourceConfig config, String url) {
        Properties props = new Properties();
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, extractKafkaBrokers(url));
        props.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, "4000");
        props.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, "5000");
        if (config != null && config.getUsername() != null && !config.getUsername().isBlank()) {
            props.put("security.protocol", "SASL_PLAINTEXT");
            props.put("sasl.mechanism", "PLAIN");
            String pwd = config.getPassword() == null ? "" : config.getPassword();
            props.put("sasl.jaas.config",
                    "org.apache.kafka.common.security.plain.PlainLoginModule required username=\""
                            + config.getUsername().replace("\"", "\\\"") + "\" password=\""
                            + pwd.replace("\"", "\\\"") + "\";");
        }
        return props;
    }

    private List<Map<String, Object>> listKafkaTopics(DatasourceConfig config, String url) {
        Properties props = buildKafkaProps(config, url);
        try (AdminClient admin = AdminClient.create(props)) {
            Set<String> names = admin.listTopics().names().get(5, TimeUnit.SECONDS);
            if (names.isEmpty()) return List.of();
            List<String> sorted = new ArrayList<>(names);
            Collections.sort(sorted);
            List<String> sliced = sorted.size() > 100 ? sorted.subList(0, 100) : sorted;
            Map<String, TopicDescription> descMap = admin.describeTopics(sliced).allTopicNames().get(5, TimeUnit.SECONDS);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (String t : sliced) {
                TopicDescription td = descMap.get(t);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("topic", t);
                row.put("partitions", td != null ? td.partitions().size() : 0);
                row.put("internal", td != null && td.isInternal());
                rows.add(row);
            }
            return rows;
        } catch (Exception e) {
            throw new IllegalStateException("Kafka 拉取 Topic 列表失败: " + e.getMessage(), e);
        }
    }

    private List<Map<String, Object>> sampleKafkaMessages(DatasourceConfig config, String url, String topic, int limit) {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("请指定 Topic，例如：SAMPLE ods_events 20");
        }
        Properties props = buildKafkaProps(config, url);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "mini-dmp-sample-" + UUID.randomUUID().toString().substring(0, 8));
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, String.valueOf(limit));

        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(props)) {
            var infos = consumer.partitionsFor(topic, Duration.ofSeconds(4));
            if (infos == null || infos.isEmpty()) {
                return List.of();
            }
            List<TopicPartition> tps = infos.stream()
                    .map(pi -> new TopicPartition(topic, pi.partition()))
                    .toList();
            consumer.assign(tps);
            Map<TopicPartition, Long> endOffsets = consumer.endOffsets(tps, Duration.ofSeconds(4));
            Map<TopicPartition, Long> beginOffsets = consumer.beginningOffsets(tps, Duration.ofSeconds(4));
            int perPart = Math.max(1, (int) Math.ceil((double) limit / tps.size()));
            for (TopicPartition tp : tps) {
                long end = endOffsets.getOrDefault(tp, 0L);
                long begin = beginOffsets.getOrDefault(tp, 0L);
                long seekTo = Math.max(begin, end - perPart);
                consumer.seek(tp, seekTo);
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            long deadline = System.currentTimeMillis() + 3000;
            while (rows.size() < limit && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> recs = consumer.poll(Duration.ofMillis(600));
                if (recs.isEmpty()) break;
                for (ConsumerRecord<String, String> r : recs) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("partition", r.partition());
                    row.put("offset", r.offset());
                    row.put("timestamp", r.timestamp() > 0 ? Instant.ofEpochMilli(r.timestamp()).toString() : "-");
                    row.put("key", r.key() == null ? "" : r.key());
                    row.put("value", r.value() == null ? "" : r.value());
                    rows.add(row);
                    if (rows.size() >= limit) break;
                }
            }
            return rows;
        } catch (Exception e) {
            throw new IllegalStateException("Kafka 消息抽样失败 (" + topic + "): " + e.getMessage(), e);
        }
    }

    private String extractKafkaBrokers(String url) {
        String clean = url.replaceFirst("(?i)^kafka://", "");
        int slashIdx = clean.indexOf('/');
        return slashIdx >= 0 ? clean.substring(0, slashIdx) : clean;
    }

    private String extractKafkaDefaultTopic(String url) {
        String clean = url.replaceFirst("(?i)^kafka://", "");
        int slashIdx = clean.indexOf('/');
        return slashIdx >= 0 ? clean.substring(slashIdx + 1).trim() : "";
    }

    private List<Map<String, Object>> inspectKafkaBrokers(String url) {
        String clean = url.replaceFirst("(?i)^kafka://", "");
        String pathTopic = "";
        int slashIdx = clean.indexOf('/');
        if (slashIdx >= 0) {
            pathTopic = clean.substring(slashIdx + 1);
            clean = clean.substring(0, slashIdx);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (String rawBroker : clean.split(",")) {
            String broker = rawBroker.trim();
            if (broker.isEmpty()) continue;
            String[] hp = broker.split(":");
            String host = hp[0].trim();
            int port = hp.length > 1 ? parsePort(hp[1].trim(), 9092) : 9092;
            long t0 = System.currentTimeMillis();
            boolean ok = false;
            String msg = "REACHABLE";
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, port), 3000);
                ok = true;
            } catch (Exception e) {
                msg = e.getMessage();
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("broker", host + ":" + port);
            row.put("default_topic", pathTopic.isBlank() ? "-" : pathTopic);
            row.put("reachable", ok ? "UP" : "DOWN");
            row.put("latency_ms", System.currentTimeMillis() - t0);
            row.put("detail", msg);
            rows.add(row);
        }
        return rows;
    }

    private boolean probeTcpList(String brokersCsv) {
        String clean = brokersCsv.contains("/") ? brokersCsv.substring(0, brokersCsv.indexOf('/')) : brokersCsv;
        List<String> errors = new ArrayList<>();
        for (String raw : clean.split(",")) {
            String item = raw.trim();
            if (item.isEmpty()) continue;
            String[] hp = item.split(":");
            String host = hp[0].trim();
            int port = hp.length > 1 ? parsePort(hp[1].trim(), 9092) : 9092;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(host, port), 3000);
                return true;
            } catch (Exception e) {
                errors.add(host + ":" + port + " -> " + e.getMessage());
            }
        }
        throw new IllegalStateException("Broker 节点不可达: " + String.join("; ", errors));
    }

    // ==================== S3 / MinIO / OSS (HTTP Probe + DuckDB Parquet/CSV Preview) ====================

    private List<Map<String, Object>> queryS3(DatasourceConfig config, String url, String cmd) {
        String normalized = cmd == null ? "" : cmd.trim();
        String upper = normalized.toUpperCase(Locale.ROOT);
        if (upper.startsWith("PREVIEW_PARQUET") || upper.startsWith("PREVIEW_CSV")) {
            boolean isParquet = upper.startsWith("PREVIEW_PARQUET");
            String[] parts = normalized.split("\\s+");
            if (parts.length < 2) {
                throw new IllegalArgumentException("请指定文件路径，例如：" + (isParquet ? "PREVIEW_PARQUET s3://bucket/data.parquet 20" : "PREVIEW_CSV s3://bucket/data.csv 20"));
            }
            String filePath = parts[1].trim();
            int limit = parts.length >= 3 ? Math.min(Math.max(parsePort(parts[2], 20), 1), 100) : 20;
            return previewObjectFileViaDuckDb(config, url, filePath, isParquet, limit);
        }
        return inspectS3Endpoint(url);
    }

    private List<Map<String, Object>> previewObjectFileViaDuckDb(
            DatasourceConfig config, String endpointUrl, String filePath, boolean isParquet, int limit) {
        String safePath = filePath.replace("'", "''");
        String fn = isParquet ? "read_parquet" : "read_csv_auto";
        try (java.sql.Connection conn = duckDbConfig != null
                ? duckDbConfig.openConnection()
                : java.sql.DriverManager.getConnection("jdbc:duckdb::memory:");
             java.sql.Statement st = conn.createStatement()) {
            if (filePath.toLowerCase(Locale.ROOT).startsWith("s3://")) {
                String ep = endpointUrl.replaceFirst("(?i)^(s3|minio|oss|https?)://", "");
                int slash = ep.indexOf('/');
                if (slash > 0) ep = ep.substring(0, slash);
                boolean useSsl = endpointUrl.toLowerCase(Locale.ROOT).startsWith("https://");
                try {
                    st.execute("LOAD httpfs");
                } catch (Exception ignored) {
                }
                if (!ep.isBlank()) {
                    st.execute("SET s3_endpoint='" + ep.replace("'", "''") + "'");
                    st.execute("SET s3_url_style='path'");
                    st.execute("SET s3_use_ssl=" + useSsl);
                }
                if (config != null && config.getUsername() != null && !config.getUsername().isBlank()) {
                    st.execute("SET s3_access_key_id='" + config.getUsername().replace("'", "''") + "'");
                }
                if (config != null && config.getPassword() != null && !config.getPassword().isBlank()) {
                    st.execute("SET s3_secret_access_key='" + config.getPassword().replace("'", "''") + "'");
                }
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            try (java.sql.ResultSet rs = st.executeQuery("SELECT * FROM " + fn + "('" + safePath + "') LIMIT " + limit)) {
                java.sql.ResultSetMetaData meta = rs.getMetaData();
                int cols = meta.getColumnCount();
                while (rs.next()) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    for (int i = 1; i <= cols; i++) {
                        row.put(meta.getColumnLabel(i), rs.getObject(i));
                    }
                    rows.add(row);
                }
            }
            return rows;
        } catch (Exception e) {
            throw new IllegalStateException("DuckDB 预览对象存储文件失败 (" + filePath + "): " + e.getMessage(), e);
        }
    }

    private boolean testS3Endpoint(String url) {
        String httpUrl = normalizeS3HttpUrl(url);
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(httpUrl))
                    .timeout(Duration.ofSeconds(4))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<Void> resp = httpClient.send(req, HttpResponse.BodyHandlers.discarding());
            // 200/204/301/400/403/404 all prove the S3/MinIO/OSS HTTP endpoint is alive and responding
            return resp.statusCode() >= 200 && resp.statusCode() < 500;
        } catch (Exception e) {
            throw new IllegalStateException("对象存储端点连接失败 (" + httpUrl + "): " + e.getMessage(), e);
        }
    }

    private List<Map<String, Object>> inspectS3Endpoint(String url) {
        String httpUrl = normalizeS3HttpUrl(url);
        long t0 = System.currentTimeMillis();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("endpoint", httpUrl);
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(httpUrl))
                    .timeout(Duration.ofSeconds(4))
                    .method("HEAD", HttpRequest.BodyPublishers.noBody())
                    .build();
            HttpResponse<Void> resp = httpClient.send(req, HttpResponse.BodyHandlers.discarding());
            row.put("http_status", resp.statusCode());
            row.put("server", resp.headers().firstValue("server").orElse("S3-Compatible"));
            row.put("latency_ms", System.currentTimeMillis() - t0);
            row.put("status", resp.statusCode() < 500 ? "REACHABLE" : "SERVER_ERROR");
        } catch (Exception e) {
            row.put("http_status", 0);
            row.put("server", "-");
            row.put("latency_ms", System.currentTimeMillis() - t0);
            row.put("status", "UNREACHABLE: " + e.getMessage());
        }
        return List.of(row);
    }

    private String normalizeS3HttpUrl(String url) {
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        String stripped = url.replaceFirst("(?i)^(s3|minio|oss)://", "");
        boolean looksLocal = stripped.startsWith("127.") || stripped.startsWith("localhost") || stripped.contains(":9000");
        return (looksLocal ? "http://" : "https://") + stripped;
    }

    // ==================== Elasticsearch (REST API: Health / Indices / Search / Count) ====================

    private boolean testElasticsearch(DatasourceConfig config, String url) {
        String base = normalizeEsBaseUrl(url);
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(base + "/"))
                    .timeout(Duration.ofSeconds(4))
                    .GET();
            applyEsAuth(b, config);
            HttpResponse<String> resp = httpClient.send(b.build(), HttpResponse.BodyHandlers.ofString());
            if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                return true;
            }
            throw new IllegalStateException("HTTP " + resp.statusCode() + ": " + resp.body());
        } catch (Exception e) {
            throw new IllegalStateException("Elasticsearch 连接失败 (" + base + "): " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> queryElasticsearch(DatasourceConfig config, String url, String cmd) {
        String base = normalizeEsBaseUrl(url);
        String defaultIndex = extractEsDefaultIndex(url);
        String normalized = cmd == null ? "" : cmd.trim();
        String upper = normalized.toUpperCase(Locale.ROOT);

        try {
            if (upper.equals("LIST_INDICES") || upper.equals("SHOW INDICES")) {
                String body = sendEsRequest(config, base + "/_cat/indices?format=json&s=index", "GET", null);
                List<Map<String, Object>> raw = objectMapper.readValue(body, List.class);
                List<Map<String, Object>> rows = new ArrayList<>();
                for (Map<String, Object> item : raw) {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("index", item.get("index"));
                    r.put("health", item.get("health"));
                    r.put("status", item.get("status"));
                    r.put("docs_count", item.get("docs.count"));
                    r.put("store_size", item.get("store.size"));
                    r.put("pri", item.get("pri"));
                    r.put("rep", item.get("rep"));
                    rows.add(r);
                    if (rows.size() >= 100) break;
                }
                return rows;
            }

            if (upper.startsWith("COUNT")) {
                String[] parts = normalized.split("\\s+");
                String index = parts.length >= 2 ? parts[1] : defaultIndex;
                String path = (index == null || index.isBlank()) ? "/_count" : "/" + index + "/_count";
                String body = sendEsRequest(config, base + path, "GET", null);
                Map<String, Object> parsed = objectMapper.readValue(body, Map.class);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("index", (index == null || index.isBlank()) ? "_all" : index);
                row.put("count", parsed.get("count"));
                return List.of(row);
            }

            if (upper.startsWith("SEARCH")) {
                String rest = normalized.substring("SEARCH".length()).trim();
                String index = defaultIndex;
                int size = 20;
                String dsl = null;
                int braceIdx = rest.indexOf('{');
                if (braceIdx >= 0) {
                    String before = rest.substring(0, braceIdx).trim();
                    if (!before.isBlank()) index = before.split("\\s+")[0];
                    dsl = rest.substring(braceIdx).trim();
                } else if (!rest.isBlank()) {
                    String[] parts = rest.split("\\s+");
                    index = parts[0];
                    if (parts.length >= 2) size = Math.min(Math.max(parsePort(parts[1], 20), 1), 100);
                }
                if (index == null || index.isBlank()) {
                    throw new IllegalArgumentException("请指定索引名称，例如：SEARCH logs_index 20");
                }
                if (dsl == null || dsl.isBlank()) {
                    dsl = "{\"size\":" + size + ",\"query\":{\"match_all\":{}}}";
                }
                String body = sendEsRequest(config, base + "/" + index + "/_search", "POST", dsl);
                return parseEsSearchResponse(body);
            }

            // 默认：CLUSTER_HEALTH
            String body = sendEsRequest(config, base + "/_cluster/health", "GET", null);
            Map<String, Object> health = objectMapper.readValue(body, Map.class);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("cluster_name", health.get("cluster_name"));
            row.put("status", health.get("status"));
            row.put("nodes", health.get("number_of_nodes"));
            row.put("data_nodes", health.get("number_of_data_nodes"));
            row.put("active_primary_shards", health.get("active_primary_shards"));
            row.put("active_shards", health.get("active_shards"));
            row.put("unassigned_shards", health.get("unassigned_shards"));
            return List.of(row);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Elasticsearch 查询失败: " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> parseEsSearchResponse(String jsonBody) throws Exception {
        Map<String, Object> parsed = objectMapper.readValue(jsonBody, Map.class);
        Map<String, Object> hitsObj = (Map<String, Object>) parsed.get("hits");
        if (hitsObj == null || !(hitsObj.get("hits") instanceof List<?> hitList)) {
            return List.of();
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Object h : hitList) {
            if (!(h instanceof Map<?, ?> hit)) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("_index", hit.get("_index"));
            row.put("_id", hit.get("_id"));
            row.put("_score", hit.get("_score"));
            if (hit.get("_source") instanceof Map<?, ?> src) {
                for (Map.Entry<?, ?> e : src.entrySet()) {
                    Object v = e.getValue();
                    row.put(String.valueOf(e.getKey()), (v instanceof Map || v instanceof List) ? objectMapper.writeValueAsString(v) : v);
                }
            }
            rows.add(row);
        }
        return rows;
    }

    public String normalizeEsBaseUrl(String url) {
        String trimmed = url == null ? "" : url.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("https://") || trimmed.toLowerCase(Locale.ROOT).startsWith("http://")) {
            URI u = URI.create(trimmed);
            int port = u.getPort();
            return u.getScheme() + "://" + u.getHost() + (port > 0 ? ":" + port : "");
        }
        String stripped = trimmed.replaceFirst("(?i)^(elasticsearch|es)://", "");
        int slash = stripped.indexOf('/');
        String hostPort = slash >= 0 ? stripped.substring(0, slash) : stripped;
        if (!hostPort.contains(":")) hostPort = hostPort + ":9200";
        return "http://" + hostPort;
    }

    public String extractEsDefaultIndex(String url) {
        String stripped = (url == null ? "" : url.trim()).replaceFirst("(?i)^(elasticsearch|es|https?)://", "");
        int slash = stripped.indexOf('/');
        return slash >= 0 ? stripped.substring(slash + 1).replaceAll("^/+|/+$", "") : "";
    }

    private String sendEsRequest(DatasourceConfig config, String targetUrl, String method, String jsonBody) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(targetUrl))
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json");
        applyEsAuth(b, config);
        if ("POST".equalsIgnoreCase(method)) {
            b.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody == null ? "{}" : jsonBody, StandardCharsets.UTF_8));
        } else {
            b.GET();
        }
        HttpResponse<String> resp = httpClient.send(b.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            throw new IllegalStateException("ES HTTP " + resp.statusCode() + ": " + resp.body());
        }
        return resp.body();
    }

    private void applyEsAuth(HttpRequest.Builder b, DatasourceConfig config) {
        if (config == null) return;
        String user = config.getUsername();
        String pwd = config.getPassword() == null ? "" : config.getPassword();
        if (user != null && !user.isBlank()) {
            if ("ApiKey".equalsIgnoreCase(user.trim()) && !pwd.isBlank()) {
                b.header("Authorization", "ApiKey " + pwd.trim());
            } else {
                String token = java.util.Base64.getEncoder().encodeToString((user + ":" + pwd).getBytes(StandardCharsets.UTF_8));
                b.header("Authorization", "Basic " + token);
            }
        }
    }

    private String safeUrl(DatasourceConfig config) {
        if (config == null || config.getJdbcUrl() == null || config.getJdbcUrl().isBlank()) {
            throw new IllegalArgumentException("连接地址不能为空");
        }
        return config.getJdbcUrl().trim();
    }

    private int parsePort(String s, int fallback) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private record HostPortDb(String host, int port, int db) {}
}
