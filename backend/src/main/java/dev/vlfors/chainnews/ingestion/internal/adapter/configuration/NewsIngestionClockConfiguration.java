package dev.vlfors.chainnews.ingestion.internal.adapter.configuration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
class NewsIngestionClockConfiguration {

    @Bean
    Clock newsIngestionClock() {
        return Clock.systemUTC();
    }
}
