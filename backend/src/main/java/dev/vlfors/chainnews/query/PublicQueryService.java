package dev.vlfors.chainnews.query;

import dev.vlfors.chainnews.events.PublicEventReader;
import dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader;
import dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader.Chain;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

final class PublicQueryService {
    private static final int MAX_CHAIN_BATCHES = 4;

    private final PublicEventReader events;
    private final PublishedChainReader chains;
    private final QueryCursor cursors;

    PublicQueryService(PublicEventReader events, PublishedChainReader chains, QueryCursor cursors) {
        this.events = events;
        this.chains = chains;
        this.cursors = cursors;
    }

    Page<PublicEventReader.Event> search(QueryParameters.EventSearch input, Runnable checkDeadline) {
        var page = input.page();
        var state = cursors.open(page.token(), page.scope());
        var query = input.search().query();
        if (query != null) {
            checkDeadline.run();
            if (!events.validSearchTerms(query)) {
                throw new QueryFailure(QueryFailure.Code.INVALID_REQUEST);
            }
        }
        checkDeadline.run();
        var after = state.after();
        var rows = events.search(
                input.search(),
                after == null ? null : new PublicEventReader.Position(after.time(), after.id()),
                page.limit() + 1);
        return page(rows, page, state, event -> new QueryCursor.Position(event.createdAt(), event.eventId()));
    }

    Page<Chain> chains(QueryParameters.ChainSearch input, Runnable checkDeadline) {
        var page = input.page();
        var state = cursors.open(page.token(), page.scope());
        UUID participant = input.participant();
        if (participant != null) {
            checkDeadline.run();
            if (!events.visibleEvents(Set.of(participant)).contains(participant)) {
                throw new QueryFailure(QueryFailure.Code.EVENT_NOT_FOUND);
            }
        }
        int requested = page.limit() + 1;
        var after = state.after();
        var visible = new ArrayList<Chain>(requested);
        for (int batch = 0; batch < MAX_CHAIN_BATCHES; batch++) {
            checkDeadline.run();
            var rows = chains.list(
                    input.source(),
                    input.target(),
                    participant,
                    input.role(),
                    after == null ? null : new PublishedChainReader.Position(after.time(), after.id()),
                    requested);
            visible.addAll(visibleChains(rows, checkDeadline));
            if (visible.size() >= requested || rows.size() < requested) {
                return page(visible, page, state, PublicQueryService::position);
            }
            after = position(rows.getLast());
        }
        throw new QueryFailure(QueryFailure.Code.SERVICE_OVERLOADED);
    }

    Chain chain(UUID id, Runnable checkDeadline) {
        checkDeadline.run();
        var chain = chains.find(id).orElseThrow(() -> new QueryFailure(QueryFailure.Code.CHAIN_NOT_FOUND));
        if (visibleChains(List.of(chain), checkDeadline).isEmpty()) {
            throw new QueryFailure(QueryFailure.Code.CHAIN_NOT_FOUND);
        }
        return chain;
    }

    private List<Chain> visibleChains(List<Chain> rows, Runnable checkDeadline) {
        if (rows.isEmpty()) {
            return List.of();
        }
        var nodes = new HashSet<UUID>();
        var evidence = new HashSet<PublicEventReader.Evidence>();
        for (Chain chain : rows) {
            nodes.addAll(chain.eventIds());
            chain.evidence().stream().map(PublicQueryService::publicEvidence).forEach(evidence::add);
        }
        checkDeadline.run();
        var visibleNodes = events.visibleEvents(nodes);
        if (visibleNodes.isEmpty() || evidence.isEmpty()) {
            return List.of();
        }
        checkDeadline.run();
        var visibleEvidence = events.publicEvidence(evidence);
        return rows.stream()
                .filter(chain -> visibleNodes.containsAll(chain.eventIds()))
                .filter(chain -> !chain.evidence().isEmpty()
                        && chain.evidence().stream()
                                .map(PublicQueryService::publicEvidence)
                                .allMatch(visibleEvidence::contains))
                .toList();
    }

    private <T> Page<T> page(
            List<T> rows,
            QueryParameters.Page input,
            QueryCursor.State state,
            Function<T, QueryCursor.Position> positions) {
        boolean hasMore = rows.size() > input.limit();
        List<T> items = List.copyOf(rows.subList(0, Math.min(rows.size(), input.limit())));
        String next = hasMore ? cursors.next(state, input.scope(), positions.apply(items.getLast())) : null;
        return new Page<>(items, next);
    }

    private static QueryCursor.Position position(Chain chain) {
        return new QueryCursor.Position(chain.firstPublishedAt(), chain.chainId());
    }

    private static PublicEventReader.Evidence publicEvidence(PublishedChainReader.Evidence evidence) {
        return new PublicEventReader.Evidence(evidence.mentionId(), evidence.articleId(), evidence.eventId());
    }

    record Page<T>(List<T> items, String nextCursor) {}
}
