package dev.vlfors.chainnews.ingestion.internal.adapter.google;

import dev.vlfors.chainnews.ingestion.internal.domain.NewsQuery;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

@Component
public class GoogleNewsUrlBuilder {

    public URI build(NewsQuery request) {

        var language = request.language();
        var country = request.country();

        return UriComponentsBuilder.fromUriString("https://news.google.com/rss/search")
                .queryParam("q", request.query())
                .queryParam("hl", "%s-%s".formatted(language, country))
                .queryParam("gl", country)
                .queryParam("ceid", "%s:%s".formatted(country, language))
                .build()
                .encode()
                .toUri();
    }
}
