package com.minidmp.config;

import com.hazelcast.config.Config;
import com.hazelcast.config.EvictionConfig;
import com.hazelcast.config.EvictionPolicy;
import com.hazelcast.config.ExecutorConfig;
import com.hazelcast.config.JoinConfig;
import com.hazelcast.config.MapConfig;
import com.hazelcast.config.MaxSizePolicy;
import com.hazelcast.core.Hazelcast;
import com.hazelcast.core.HazelcastInstance;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class HazelcastConfig {

    public static final String METRIC_QUERY_CACHE = "metric-query-cache";
    public static final String CLUSTER_NODE_METRICS = "dmp-cluster-node-metrics";
    public static final String CLUSTER_DRAINING_NODES = "dmp-cluster-draining-nodes";
    public static final String CLUSTER_SOURCE_CONCURRENCY = "dmp-cluster-source-concurrency";
    public static final String CLUSTER_WORKER_EXECUTOR = "dmp-cluster-worker-executor";

    @Bean(destroyMethod = "shutdown")
    public HazelcastInstance hazelcastInstance(
            @Value("${mini-dmp.hazelcast.cluster-name:mini-dmp-cluster}") String clusterName,
            @Value("${mini-dmp.hazelcast.cache-ttl-seconds:300}") int ttlSeconds,
            @Value("${mini-dmp.hazelcast.cache-max-entries:500}") int maxCacheEntries,
            @Value("${mini-dmp.hazelcast.jet-enabled:true}") boolean jetEnabled,
            @Value("${mini-dmp.hazelcast.multicast-enabled:false}") boolean multicastEnabled,
            @Value("${mini-dmp.hazelcast.tcp-members:}") String tcpMembers) {

        Config config = new Config();
        config.setClusterName(clusterName);
        config.getJetConfig().setEnabled(jetEnabled);

        JoinConfig join = config.getNetworkConfig().getJoin();
        join.getMulticastConfig().setEnabled(multicastEnabled);

        if (tcpMembers != null && !tcpMembers.isBlank()) {
            join.getTcpIpConfig().setEnabled(true);
            for (String member : tcpMembers.split(",")) {
                String trimmed = member.trim();
                if (!trimmed.isEmpty()) {
                    join.getTcpIpConfig().addMember(trimmed);
                }
            }
        }

        MapConfig cacheConfig = new MapConfig(METRIC_QUERY_CACHE);
        cacheConfig.setTimeToLiveSeconds(ttlSeconds);
        cacheConfig.setEvictionConfig(new EvictionConfig()
                .setEvictionPolicy(EvictionPolicy.LRU)
                .setMaxSizePolicy(MaxSizePolicy.PER_NODE)
                .setSize(Math.max(maxCacheEntries, 50)));
        config.addMapConfig(cacheConfig);

        // 节点心跳自动过期（20秒无心跳自动剔除失联节点）
        MapConfig nodeMetricsConfig = new MapConfig(CLUSTER_NODE_METRICS);
        nodeMetricsConfig.setTimeToLiveSeconds(20);
        config.addMapConfig(nodeMetricsConfig);

        // 跨机分布式任务执行线程池
        ExecutorConfig executorConfig = new ExecutorConfig(CLUSTER_WORKER_EXECUTOR);
        executorConfig.setPoolSize(16);
        executorConfig.setQueueCapacity(256);
        config.addExecutorConfig(executorConfig);

        return Hazelcast.newHazelcastInstance(config);
    }
}
