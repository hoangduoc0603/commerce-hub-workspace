package io.github.hoangduoc0603.commercehub.workspace;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

// Producer của workspace (G1-07 bước 1, docs/standards/kafka.md mục Producer). Kiểm cấu hình mà ProducerFactory THẬT
// SỰ truyền cho kafka-clients, không kiểm chuỗi trong application.yaml. Cùng cấu hình context với JpaSettingsTests nên
// dùng chung context và container.
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class KafkaProducerSettingsTests {

    @Autowired
    ProducerFactory<?, ?> producerFactory;

    @Autowired
    KafkaProperties kafkaProperties;

    // getConfigurationProperties() chỉ chứa khóa được đặt, không chứa mặc định của kafka-clients. Mặc định của
    // kafka-clients 4.x đã là acks=all và idempotence bật, nên test này đỏ khi chỉ dựa vào mặc định: đúng ý chuẩn,
    // cấu hình xung đột phải nổ ConfigException lúc khởi động thay vì âm thầm tắt idempotence.
    @Test
    void durabilitySettingsAreExplicit() {
        Map<String, Object> config = producerFactory.getConfigurationProperties();
        assertThat(config).containsEntry(ProducerConfig.ACKS_CONFIG, "all");
        assertThat(String.valueOf(config.get(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG))).isEqualTo("true");
    }

    @Test
    void keyIsStringAndValueIsJackson3Json() {
        Map<String, Object> config = producerFactory.getConfigurationProperties();
        assertThat(config.get(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG))
                .isEqualTo(org.apache.kafka.common.serialization.StringSerializer.class);
        assertThat(config.get(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG)).isEqualTo(JacksonJsonSerializer.class);
    }

    // Kiểm hiệu ứng, không kiểm tên khóa: dựng serializer giống cách kafka-clients làm (constructor rỗng rồi
    // configure với toàn bộ cấu hình producer), serialize một record, xem header.
    @Test
    void valueSerializerAddsNoTypeHeader() {
        try (JacksonJsonSerializer<Object> serializer = new JacksonJsonSerializer<>()) {
            serializer.configure(producerFactory.getConfigurationProperties(), false);
            RecordHeaders headers = new RecordHeaders();

            serializer.serialize("workspace.members", headers, new Sample(UUID.randomUUID(), 1));

            // Spring Kafka mặc định thêm __TypeId__ (tên class Java): consumer ở service khác không có class đó, và
            // tên class của producer rò vào contract.
            assertThat(headers.toArray()).isEmpty();
        }
    }

    // Topic do GitOps sở hữu (KafkaTopic trong gitops, ticket 06), service không tự tạo.
    @Test
    void adminDoesNotCreateTopics() {
        assertThat(kafkaProperties.getAdmin().isAutoCreate()).isFalse();
    }

    record Sample(UUID id, long version) {
    }
}
