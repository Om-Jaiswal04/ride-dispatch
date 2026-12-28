package com.ridedispatch.common.test;

import static org.assertj.core.api.Assertions.assertThat;

import com.ridedispatch.common.events.Topics;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Guards against configuration drift between code and local infrastructure:
 * test images must equal the Compose images, and the topic bootstrap script must create exactly the topics
 * (and dead-letter topics) declared in {@link Topics}.
 */
class InfraDriftTest {

    /** Gradle runs tests with the module directory (platform/common-test) as working directory. */
    private static final Path REPO_ROOT = Path.of("").toAbsolutePath().resolve("../..").normalize();

    private static final Pattern SERVICE = Pattern.compile("^  ([a-z0-9-]+):\\s*$");
    private static final Pattern IMAGE = Pattern.compile("^    image:\\s*(\\S+)\\s*$");
    private static final Pattern CREATE = Pattern.compile("^create\\s+(\\S+)\\s+(\\d+)\\b.*$");
    private static final Pattern DLT_SPEC = Pattern.compile("([a-z.0-9]+):(\\d+)");

    @Test
    void testImagesMatchDockerCompose() throws IOException {
        Map<String, String> images = composeImages();

        assertThat(DockerImageNames.of(images.get("postgres"))).isEqualTo(ContainerImages.POSTGRES.asCanonicalNameString());
        assertThat(DockerImageNames.of(images.get("redis"))).isEqualTo(ContainerImages.REDIS.asCanonicalNameString());
        assertThat(DockerImageNames.of(images.get("kafka"))).isEqualTo(ContainerImages.KAFKA.asCanonicalNameString());
        assertThat(images.get("kafka-init")).as("kafka-init must use the broker image").isEqualTo(images.get("kafka"));
    }

    @Test
    void topicScriptCreatesExactlyTheDeclaredTopicsWithMatchingDeadLetterPartitions() throws IOException {
        Map<String, Integer> created = new LinkedHashMap<>();
        Map<String, Integer> deadLetters = new LinkedHashMap<>();
        for (String line : Files.readAllLines(REPO_ROOT.resolve("infra/kafka/create-topics.sh"))) {
            Matcher create = CREATE.matcher(line.strip());
            if (create.matches()) {
                created.put(create.group(1), Integer.parseInt(create.group(2)));
            }
            if (line.strip().startsWith("for spec in")) {
                Matcher spec = DLT_SPEC.matcher(line);
                while (spec.find()) {
                    deadLetters.put(spec.group(1), Integer.parseInt(spec.group(2)));
                }
            }
        }

        assertThat(created.keySet()).containsExactlyInAnyOrderElementsOf(declaredTopics());
        assertThat(deadLetters).isNotEmpty();
        deadLetters.forEach((topic, partitions) -> {
            assertThat(created).as("DLT source topic %s must exist", topic).containsKey(topic);
            assertThat(partitions).as("DLT partitions for %s must equal source partitions", topic)
                    .isEqualTo(created.get(topic));
        });
        assertThat(deadLetters).as("compacted surge topic has no DLT").doesNotContainKey(Topics.SURGE);
    }

    private static Map<String, String> composeImages() throws IOException {
        Map<String, String> images = new LinkedHashMap<>();
        String current = null;
        boolean inServices = false;
        for (String line : Files.readAllLines(REPO_ROOT.resolve("infra/docker-compose.yml"))) {
            if (!line.startsWith(" ") && !line.isBlank()) {
                inServices = line.startsWith("services:");
                current = null;
                continue;
            }
            if (!inServices) {
                continue;
            }
            Matcher service = SERVICE.matcher(line);
            if (service.matches()) {
                current = service.group(1);
                continue;
            }
            Matcher image = IMAGE.matcher(line);
            if (current != null && image.matches()) {
                images.put(current, image.group(1));
            }
        }
        assertThat(images).containsKeys("postgres", "redis", "kafka", "kafka-init");
        return images;
    }

    private static List<String> declaredTopics() {
        List<String> topics = new ArrayList<>();
        for (Field field : Topics.class.getDeclaredFields()) {
            int m = field.getModifiers();
            if (Modifier.isPublic(m) && Modifier.isStatic(m) && field.getType() == String.class) {
                try {
                    topics.add((String) field.get(null));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
        return topics;
    }

    /** Normalizes a Compose image reference the same way Testcontainers does. */
    private static final class DockerImageNames {

        static String of(String composeImage) {
            return org.testcontainers.utility.DockerImageName.parse(composeImage).asCanonicalNameString();
        }
    }
}
