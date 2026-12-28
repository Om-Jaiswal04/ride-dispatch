package com.ridedispatch.common.test;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Properties;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Starts every shared container and proves the auto-configured Spring clients reach it through
 * {@code @ServiceConnection}. Skipped (not failed) on machines without Docker; always runs in CI.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(classes = ContainersSmokeTest.SmokeApp.class)
class ContainersSmokeTest {

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({PostgresContainerConfig.class, RedisContainerConfig.class, KafkaContainerConfig.class})
    static class SmokeApp {
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private KafkaAdmin kafkaAdmin;

    @Autowired
    private KafkaTemplate<String, String> kafka;

    @Test
    void postgresIsReachableAndPinnedVersion() {
        assertThat(jdbc.queryForObject("SHOW server_version", String.class)).startsWith("17.12");
    }

    @Test
    void redisIsReachableAndPinnedVersion() {
        redis.opsForValue().set("smoke", "ok");
        assertThat(redis.opsForValue().get("smoke")).isEqualTo("ok");
        Properties info = redis.execute(connection -> connection.serverCommands().info("server"), true);
        assertThat(info).isNotNull();
        assertThat(info.getProperty("redis_version")).isEqualTo("8.4.10");
    }

    @Test
    void kafkaAcceptsWritesOnAnExplicitlyCreatedTopic() throws Exception {
        try (AdminClient admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            assertThat(admin.describeCluster().nodes().get(30, TimeUnit.SECONDS)).hasSize(1);
            admin.createTopics(java.util.List.of(new NewTopic("smoke.v1", 1, (short) 1))).all().get(30, TimeUnit.SECONDS);
        }

        SendResult<String, String> result = kafka.send("smoke.v1", "key", "value").get(30, TimeUnit.SECONDS);

        assertThat(result.getRecordMetadata().topic()).isEqualTo("smoke.v1");
        assertThat(result.getRecordMetadata().offset()).isZero();
    }
}
