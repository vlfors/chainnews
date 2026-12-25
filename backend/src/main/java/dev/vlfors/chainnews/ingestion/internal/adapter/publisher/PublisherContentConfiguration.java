package dev.vlfors.chainnews.ingestion.internal.adapter.publisher;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PublisherContentProperties.class)
class PublisherContentConfiguration {}
