package dev.vlfors.chainnews.ingestion.internal.adapter.configuration;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NewsSourcesProperties.class)
class NewsSourcePropertiesConfiguration {}
