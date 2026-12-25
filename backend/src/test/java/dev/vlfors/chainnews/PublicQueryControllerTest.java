package dev.vlfors.chainnews.query;

import dev.vlfors.chainnews.events.PublicEventReader;
import dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class PublicQueryControllerTest {
    private static final Instant PUBLISHED = Instant.parse("2026-11-17T08:45:00Z");
    private static final UUID START = UUID.fromString("758821ca-7087-4e3f-b54d-d381a394b68a");
    private static final UUID MIDDLE = UUID.fromString("8cd432c3-e8b9-46b7-992b-f8c19bb84fa5");
    private static final UUID END = UUID.fromString("e4818b16-b60d-4a33-bde5-24e20370dfca");
    private static final UUID CHAIN_ID = UUID.fromString("5db96d25-01ff-44f9-80b2-4ec08ac29448");
    private static final PublishedChainReader.Evidence EVIDENCE = new PublishedChainReader.Evidence(
            UUID.fromString("eef6d839-102a-4468-b86d-0cee7ee44ddf"),
            UUID.fromString("5bbdafd7-4add-4af0-a994-220ed782908c"),
            MIDDLE);
    private static final PublishedChainReader.Chain CHAIN =
            new PublishedChainReader.Chain(CHAIN_ID, 3L, PUBLISHED, List.of(START, MIDDLE, END), List.of(EVIDENCE));

    private final PublicEventReader events = mock(PublicEventReader.class);
    private final PublishedChainReader chains = mock(PublishedChainReader.class);
    private final QueryReadTransaction transactions = mock(QueryReadTransaction.class);
    private MockMvc mvc;

    @BeforeEach
    void wireController() {
        when(transactions.read(anyLong(), any())).thenAnswer(call -> {
            Function<Runnable, Object> work = call.getArgument(1);
            return work.apply(() -> {});
        });
        var controller = new PublicQueryController(
                events, chains, transactions, "draft-test-cursor-secret-32-bytes-or-more", "");
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void returnsOnlyPublicEventFieldsWithNoStore() throws Exception {
        when(events.validSearchTerms("bitcoin")).thenReturn(true);
        var event = new PublicEventReader.Event(MIDDLE, "FUND_FLOW", "OCCURRED", null, "Bitcoin", List.of(), PUBLISHED);
        when(events.search(any(), isNull(), eq(21))).thenReturn(List.of(event));

        mvc.perform(get("/api/v1/events").queryParam("q", " bitcoin "))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Correlation-Id"))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items[0].eventId").value(MIDDLE.toString()))
                .andExpect(jsonPath("$.items[0].lifecycleStatus").value("OCCURRED"))
                .andExpect(jsonPath("$.items[0].createdAt").doesNotExist())
                .andExpect(content().json("""
                        {"items":[{"occurredAt":null}],"nextCursor":null,"hasMore":false,"meta":{}}
                        """));
    }

    @Test
    void rejectsDuplicateParametersAndIncompleteDatesBeforeDatabaseWork() throws Exception {
        mvc.perform(get("/api/v1/events").queryParam("limit", "5", "10"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        mvc.perform(get("/api/v1/events").queryParam("from", "2026-11-01T00:00:00Z"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/chains/1-1-1-1-1")).andExpect(status().isBadRequest());
        verifyNoInteractions(transactions);
    }

    @Test
    void rejectsQueriesWithoutUsableLexemes() throws Exception {
        mvc.perform(get("/api/v1/events").queryParam("q", "???"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void signsCursorAndRejectsItForDifferentFilters() throws Exception {
        when(events.validSearchTerms("cold")).thenReturn(true);
        when(events.search(any(), isNull(), eq(2)))
                .thenReturn(List.of(
                        new PublicEventReader.Event(MIDDLE, "FUND_FLOW", "OCCURRED", null, null, List.of(), PUBLISHED),
                        new PublicEventReader.Event(START, "FUND_FLOW", "OCCURRED", null, null, List.of(), PUBLISHED)));
        var firstPage = mvc.perform(
                        get("/api/v1/events").queryParam("q", "cold").queryParam("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(true))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String cursor = tools.jackson.databind.json.JsonMapper.shared()
                .readTree(firstPage)
                .get("nextCursor")
                .asString();
        assertThat(cursor).doesNotContain("cold");
        mvc.perform(get("/api/v1/events")
                        .queryParam("q", "warm")
                        .queryParam("limit", "1")
                        .queryParam("cursor", cursor))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_CURSOR"));
    }

    @Test
    void resolvesTheIntermediateParticipantAndDistinguishesEmptyAndHidden() throws Exception {
        allowPublicData();
        when(chains.list(
                        isNull(),
                        isNull(),
                        eq(MIDDLE),
                        eq(PublishedChainReader.ParticipationRole.INTERMEDIATE),
                        isNull(),
                        anyInt()))
                .thenReturn(List.of(CHAIN));
        String url = "/api/v1/events/" + MIDDLE + "/chains";
        mvc.perform(get(url).queryParam("role", "INTERMEDIATE"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.items[0].participation.role").value("INTERMEDIATE"))
                .andExpect(jsonPath("$.items[0].participation.position").value(1))
                .andExpect(jsonPath("$.items[0].steps").doesNotExist());
        mvc.perform(get(url).queryParam("role", "TARGET"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        when(events.visibleEvents(Set.of(MIDDLE))).thenReturn(Set.of());
        mvc.perform(get(url))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("EVENT_NOT_FOUND"));
    }

    @Test
    void detailRevalidatesBeforeHonoringEtagIncludingForHead() throws Exception {
        allowPublicData();
        when(chains.find(CHAIN_ID)).thenReturn(Optional.of(CHAIN));
        String url = "/api/v1/chains/" + CHAIN_ID;
        String etag = mvc.perform(get(url))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-cache"))
                .andExpect(jsonPath("$.steps[0].toEventId").value(MIDDLE.toString()))
                .andReturn()
                .getResponse()
                .getHeader(HttpHeaders.ETAG);
        assertThat(etag).startsWith("W/\"");
        mvc.perform(head(url).header(HttpHeaders.IF_NONE_MATCH, "\"different\", " + etag.substring(2)))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, etag))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-cache"))
                .andExpect(content().string(""));

        when(events.publicEvidence(anySet())).thenReturn(Set.of());
        mvc.perform(get(url).header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotFound())
                .andExpect(header().doesNotExist(HttpHeaders.ETAG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.code").value("CHAIN_NOT_FOUND"));
    }

    @Test
    void databaseFailureNeverProducesNotModified() throws Exception {
        when(chains.find(CHAIN_ID)).thenThrow(new DataAccessResourceFailureException("private SQL detail"));
        mvc.perform(get("/api/v1/chains/" + CHAIN_ID).header(HttpHeaders.IF_NONE_MATCH, "*"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().doesNotExist(HttpHeaders.ETAG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(content().json("""
                        {"type":"about:blank","title":"Service Unavailable","status":503,
                         "code":"UPSTREAM_READ_UNAVAILABLE"}
                        """));
    }

    @Test
    void filtersHiddenChainCandidatesBeforeComputingHasMore() throws Exception {
        allowPublicData();
        var earlier = new PublishedChainReader.Chain(
                START, 1, PUBLISHED.minusSeconds(1), List.of(START, MIDDLE, END), List.of(EVIDENCE));
        var hidden = new PublishedChainReader.Chain(
                END, 1, PUBLISHED.plusSeconds(1), List.of(START, MIDDLE, END), List.of());
        when(chains.list(isNull(), isNull(), isNull(), isNull(), isNull(), eq(2)))
                .thenReturn(List.of(hidden, CHAIN));
        when(chains.list(
                        isNull(),
                        isNull(),
                        isNull(),
                        isNull(),
                        eq(new PublishedChainReader.Position(PUBLISHED, CHAIN_ID)),
                        eq(2)))
                .thenReturn(List.of(earlier));
        mvc.perform(get("/api/v1/chains").queryParam("limit", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].chainId").value(CHAIN_ID.toString()))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").isString());
    }

    private void allowPublicData() {
        when(events.visibleEvents(anySet())).thenAnswer(call -> call.getArgument(0));
        when(events.publicEvidence(anySet())).thenAnswer(call -> call.getArgument(0));
    }
}
