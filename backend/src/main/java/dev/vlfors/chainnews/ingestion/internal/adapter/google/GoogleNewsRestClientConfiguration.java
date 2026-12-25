package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(GoogleNewsRssProperties.class)
class GoogleNewsRestClientConfiguration {

    @Bean
    RestClient googleNewsRestClient(GoogleNewsRssProperties properties) {
        var httpClient = HttpClient.newBuilder()
                .connectTimeout(properties.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(properties.readTimeout());

        return RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.ACCEPT, "application/rss+xml, application/xml, text/html;q=0.9, */*;q=0.8")
                .defaultHeader(HttpHeaders.USER_AGENT, "ChainNews/0.1 (+news-ingestion)")
                .build();
    }
}
