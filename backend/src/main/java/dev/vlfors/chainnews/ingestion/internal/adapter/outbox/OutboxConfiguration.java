package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties({OutboxProperties.class, OutboxRetentionProperties.class})
class OutboxConfiguration {}
