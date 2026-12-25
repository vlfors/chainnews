package dev.vlfors.chainnews.events.internal.adapter.retrieval;

import dev.vlfors.chainnews.events.internal.application.port.EventMentionCandidateRetriever;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.CandidateRetrievalPolicy;
import dev.vlfors.chainnews.events.internal.application.resolution.retrieval.RetrieveCandidateMentions;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(CandidateRetrievalProperties.class)
class EventCandidateRetrievalConfiguration {

    @Bean
    CandidateRetrievalPolicy candidateRetrievalPolicy(CandidateRetrievalProperties properties) {
        return new CandidateRetrievalPolicy(
                CandidateRetrievalPolicy.VERSION,
                properties.eventLimit(),
                properties.mentionPoolLimit(),
                properties.minimumSimilarity());
    }

    @Bean
    RetrieveCandidateMentions retrieveCandidateMentions(
            CandidateRetrievalPolicy policy, EventMentionCandidateRetriever retriever) {
        return new RetrieveCandidateMentions(policy, retriever);
    }
}
