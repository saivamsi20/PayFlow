package com.payflow.outbox;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Kafka topics (FR-5.4, FR-5.7). */
@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic outboxEventsTopic() {
        return TopicBuilder.name(OutboxRelay.OUTBOX_TOPIC).partitions(6).replicas(1).build();
    }

    @Bean
    public NewTopic retry1mTopic() {
        return TopicBuilder.name(WebhookRetryPolicy.TOPIC_RETRY_1M).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic retry5mTopic() {
        return TopicBuilder.name(WebhookRetryPolicy.TOPIC_RETRY_5M).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic retry30mTopic() {
        return TopicBuilder.name(WebhookRetryPolicy.TOPIC_RETRY_30M).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic retry2hTopic() {
        return TopicBuilder.name(WebhookRetryPolicy.TOPIC_RETRY_2H).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic dlqTopic() {
        return TopicBuilder.name(WebhookRetryPolicy.TOPIC_DLQ).partitions(3).replicas(1).build();
    }

    @Bean
    public NewTopic replayTopic() {
        return TopicBuilder.name(WebhookRetryPolicy.TOPIC_REPLAY).partitions(3).replicas(1).build();
    }
}
