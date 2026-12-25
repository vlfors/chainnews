package dev.vlfors.chainnews.graph.internal.adapter.configuration;

import dev.vlfors.chainnews.events.graphprojection.EventGraphSnapshotExport;
import dev.vlfors.chainnews.graph.internal.application.port.GraphClock;
import dev.vlfors.chainnews.graph.internal.application.port.GraphProjectionStore;
import dev.vlfors.chainnews.graph.internal.application.port.GraphRebuildStore;
import dev.vlfors.chainnews.graph.internal.application.port.HypothesisClaimQuotes;
import dev.vlfors.chainnews.graph.internal.application.port.ReplayProgress;
import dev.vlfors.chainnews.graph.internal.application.port.ProjectionNotificationBarrier;
import dev.vlfors.chainnews.graph.internal.application.rebuild.FinishGraphReplay;
import dev.vlfors.chainnews.graph.internal.application.projection.ProjectGraphChanges;
import dev.vlfors.chainnews.graph.internal.application.rebuild.RebuildGraphProjection;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveEventRelationExport;
import dev.vlfors.chainnews.validation.acceptedrelations.ActiveMediatedCausalPathExport;
import dev.vlfors.chainnews.causality.modelreviews.CausalModelReviewExport;
import dev.vlfors.chainnews.validation.hypotheses.RelationHypothesisExport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Instant;

@Configuration(proxyBeanMethods = false)
public class GraphProjectionConfiguration {
    @Bean
    ProjectGraphChanges projectGraphChanges(GraphProjectionStore store) {
        return new ProjectGraphChanges(store);
    }

    @Bean
    GraphClock graphClock() {
        return Instant::now;
    }

    @Bean
    RebuildGraphProjection rebuildGraphProjection(
            EventGraphSnapshotExport events,
            ActiveEventRelationExport relations,
            ActiveMediatedCausalPathExport paths,
            GraphProjectionStore store,
            ProjectGraphChanges projector,
            GraphRebuildStore rebuilds,
            ReplayProgress replay,
            GraphClock clock,
            ProjectionNotificationBarrier notificationBarrier,
            CausalModelReviewExport reviews,
            RelationHypothesisExport hypotheses,
            HypothesisClaimQuotes claimQuotes) {
        return new RebuildGraphProjection(
                events,
                relations,
                paths,
                store,
                projector,
                rebuilds,
                replay,
                clock,
                notificationBarrier,
                reviews,
                hypotheses,
                claimQuotes);
    }

    @Bean
    FinishGraphReplay finishGraphReplay(GraphRebuildStore rebuilds, ReplayProgress replay, GraphClock clock) {
        return new FinishGraphReplay(rebuilds, replay, clock);
    }
}
