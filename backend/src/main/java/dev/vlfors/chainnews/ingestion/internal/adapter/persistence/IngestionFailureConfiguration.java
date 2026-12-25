package dev.vlfors.chainnews.ingestion.internal.adapter.persistence;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IngestionFailureProperties.class)
class IngestionFailureConfiguration {}
