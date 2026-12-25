package dev.vlfors.chainnews.events.internal.adapter.retrieval;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Tunable candidate retrieval values; semantic behavior is versioned in code.
 */
@ConfigurationProperties("chainnews.events.retrieval")
public record CandidateRetrievalProperties(Integer eventLimit, Integer mentionPoolLimit, Double minimumSimilarity) {

    static final int DEFAULT_EVENT_LIMIT = 10;
    static final int DEFAULT_MENTION_POOL_LIMIT = 100;
    static final double DEFAULT_MINIMUM_SIMILARITY = 0.70;

    public CandidateRetrievalProperties {
        eventLimit = eventLimit == null ? DEFAULT_EVENT_LIMIT : eventLimit;
        mentionPoolLimit = mentionPoolLimit == null ? DEFAULT_MENTION_POOL_LIMIT : mentionPoolLimit;
        minimumSimilarity = minimumSimilarity == null ? DEFAULT_MINIMUM_SIMILARITY : minimumSimilarity;
    }
}
