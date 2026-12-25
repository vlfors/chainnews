package dev.vlfors.chainnews.ingestion.internal.application;

import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSource;
import dev.vlfors.chainnews.ingestion.internal.application.port.NewsSourceException;
import dev.vlfors.chainnews.ingestion.internal.application.source.NewsSourceType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Component
public class NewsSourceRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(NewsSourceRegistry.class);

    private final Map<NewsSourceType, NewsSource> sources;

    public NewsSourceRegistry(List<NewsSource> sources) {
        var registered = new EnumMap<NewsSourceType, NewsSource>(NewsSourceType.class);
        for (var source : sources) {
            var previous = registered.putIfAbsent(source.type(), source);
            if (previous != null) {
                throw new IllegalStateException("More than one news source is registered for " + source.type());
            }
        }
        this.sources = Map.copyOf(registered);
        LOG.info("Registered news source adapters types={}", registered.keySet());
    }

    public NewsSource require(NewsSourceType type) {
        var source = sources.get(type);
        if (source == null) {
            throw new NewsSourceException("No news source implementation is registered for " + type);
        }
        return source;
    }
}
