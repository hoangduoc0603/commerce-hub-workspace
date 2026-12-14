package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.kafka.core.ConsumerFactory;

// Đọc MemberChanged trên topic thật (Kafka Testcontainers) theo key, như consumer ở service khác sẽ đọc (G1-07).
// Value đọc thành chuỗi JSON thô: test kiểm đúng tên trường trên dây, không qua record Java của producer.
// Không consumer group: tự gán mọi partition, đọc từ đầu, không commit offset (giống bản sao Member, ADR-0008).
// Mọi test trong context dùng chung topic, nên luôn lọc theo key workspaceId:accountId.
final class MemberEvents {

    private static final Duration WAIT = Duration.ofSeconds(15);

    private final ConsumerFactory<?, ?> consumerFactory;

    MemberEvents(ConsumerFactory<?, ?> consumerFactory) {
        this.consumerFactory = consumerFactory;
    }

    static String key(UUID workspaceId, UUID accountId) {
        return workspaceId + ":" + accountId;
    }

    // Chờ có ít nhất một record mang key, rồi đọc tiếp tới end offset lúc đó để gom cả bản trùng (nếu có).
    // Hết WAIT mà chưa có record nào thì trả danh sách rỗng: nơi gọi tự kiểm số lượng.
    List<ConsumerRecord<String, String>> await(String key) {
        return await(key, 1);
    }

    // Như trên, nhưng chờ tới khi có ít nhất atLeast record mang key. Cùng key thì cùng partition: thứ tự trong danh
    // sách là thứ tự gửi.
    List<ConsumerRecord<String, String>> await(String key, int atLeast) {
        return await(key, atLeast, WAIT);
    }

    // Như trên, với thời gian chờ riêng (case 5: chờ sau khi broker nhận ghi lại).
    List<ConsumerRecord<String, String>> await(String key, int atLeast, Duration wait) {
        try (Consumer<String, String> consumer = open()) {
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            Instant deadline = Instant.now().plus(wait);
            while (found.size() < atLeast && Instant.now().isBefore(deadline)) {
                pollInto(consumer, key, found);
            }
            if (!found.isEmpty()) {
                Map<TopicPartition, Long> end = consumer.endOffsets(consumer.assignment());
                while (!reached(consumer, end) && Instant.now().isBefore(deadline.plus(WAIT))) {
                    pollInto(consumer, key, found);
                }
            }
            return found;
        }
    }

    // Chứng minh "không có event" mà không ngủ một khoảng cố định: chờ record của một thay đổi xảy ra SAU (barrier),
    // rồi đọc tới end offset. Cùng một producer gửi theo thứ tự gọi send(), nên nếu ghostKey đã được gửi thì nó tới
    // broker trước barrier. Khác partition thì Kafka không hứa thứ tự đọc, vì vậy đọc tới end offset chứ không dừng ở
    // barrier.
    void assertNotPublished(String ghostKey, String barrierKey) {
        try (Consumer<String, String> consumer = open()) {
            List<ConsumerRecord<String, String>> barrier = new ArrayList<>();
            List<ConsumerRecord<String, String>> ghosts = new ArrayList<>();
            Instant deadline = Instant.now().plus(WAIT);
            while (barrier.isEmpty() && Instant.now().isBefore(deadline)) {
                pollInto(consumer, barrierKey, barrier, ghostKey, ghosts);
            }
            assertThat(barrier).as("MemberChanged barrier với key %s", barrierKey).isNotEmpty();
            Map<TopicPartition, Long> end = consumer.endOffsets(consumer.assignment());
            while (!reached(consumer, end) && Instant.now().isBefore(deadline.plus(WAIT))) {
                pollInto(consumer, barrierKey, barrier, ghostKey, ghosts);
            }
            assertThat(ghosts).as("MemberChanged với key %s", ghostKey).isEmpty();
        }
    }

    ConsumerRecord<String, String> awaitSingle(String key) {
        List<ConsumerRecord<String, String>> records = await(key);
        assertThat(records).as("MemberChanged với key %s", key).hasSize(1);
        return records.getFirst();
    }

    @SuppressWarnings("unchecked")
    private Consumer<String, String> open() {
        Consumer<String, String> consumer = (Consumer<String, String>) consumerFactory.createConsumer(null, null, null,
                propertiesOverride());
        List<TopicPartition> partitions = consumer.partitionsFor(TestcontainersConfiguration.MEMBERS_TOPIC).stream()
                .map(info -> new TopicPartition(info.topic(), info.partition()))
                .toList();
        consumer.assign(partitions);
        consumer.seekToBeginning(partitions);
        return consumer;
    }

    private static java.util.Properties propertiesOverride() {
        java.util.Properties properties = new java.util.Properties();
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        return properties;
    }

    private static void pollInto(Consumer<String, String> consumer, String key,
                                 List<ConsumerRecord<String, String>> found) {
        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
            if (key.equals(record.key())) {
                found.add(record);
            }
        }
    }

    private static void pollInto(Consumer<String, String> consumer, String key,
                                 List<ConsumerRecord<String, String>> found,
                                 String otherKey, List<ConsumerRecord<String, String>> others) {
        for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(200))) {
            if (key.equals(record.key())) {
                found.add(record);
            } else if (otherKey.equals(record.key())) {
                others.add(record);
            }
        }
    }

    private static boolean reached(Consumer<String, String> consumer, Map<TopicPartition, Long> end) {
        return end.entrySet().stream().allMatch(e -> consumer.position(e.getKey()) >= e.getValue());
    }
}
