package dev.vlfors.chainnews.query;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.UUID;

import static dev.vlfors.chainnews.query.QueryRateLimitStore.Family.CHAIN_DETAIL;
import static dev.vlfors.chainnews.query.QueryRateLimitStore.Family.CHAINS;
import static dev.vlfors.chainnews.query.QueryRateLimitStore.Family.EVENTS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class QueryHttpFilterTest {
    private final QueryRateLimitStore store = mock(QueryRateLimitStore.class);
    private final ObjectMapper json = new ObjectMapper();
    private final QueryHttpFilter filter = new QueryHttpFilter(store, json, "synthetic-test-key-for-query-http");

    @Test
    void groupsListRequestsAndCountsHeadAndConditionalReads() throws Exception {
        var downstream = mock(FilterChain.class);
        var catalog = request("HEAD", "/api/v1/chains");
        var memberships = request("GET", "/api/v1/events/event-id/chains");
        var detail = request("GET", "/api/v1/chains/chain-id");
        detail.addHeader("If-None-Match", "W/\"previous\"");
        var search = request("GET", "/api/v1/%65vents");

        for (var request : new MockHttpServletRequest[] {catalog, memberships, detail, search}) {
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, downstream);
            verify(downstream).doFilter(request, response);
            assertThat(request.getAttribute(QueryHttpFilter.CORRELATION_ID))
                    .isEqualTo(UUID.fromString(response.getHeader("X-Correlation-Id")));
            assertThat(request.getAttribute(QueryHttpFilter.STARTED_AT_NANOS)).isInstanceOf(Long.class);
        }

        verify(store, times(2)).admit(any(byte[].class), eq(CHAINS));
        verify(store).admit(any(byte[].class), eq(CHAIN_DETAIL));
        verify(store).admit(any(byte[].class), eq(EVENTS));
    }

    @Test
    void rateLimitReturnsUncacheableProblemAndRetryAfter() throws Exception {
        when(store.admit(any(byte[].class), eq(EVENTS))).thenReturn(2);
        var downstream = mock(FilterChain.class);
        var response = new MockHttpServletResponse();

        filter.doFilter(request("GET", "/api/v1/events"), response, downstream);

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("2");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(json.readTree(response.getContentAsByteArray()).get("code").asString())
                .isEqualTo("RATE_LIMIT_EXCEEDED");
        verifyNoInteractions(downstream);
    }

    @Test
    void headRejectionHasNoBody() throws Exception {
        when(store.admit(any(byte[].class), eq(CHAINS))).thenReturn(1);
        var response = new MockHttpServletResponse();

        filter.doFilter(request("HEAD", "/api/v1/chains"), response, mock(FilterChain.class));

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("1");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getContentAsByteArray()).isEmpty();
    }

    @Test
    void postgresTimeoutFailsClosed() throws Exception {
        when(store.admit(any(byte[].class), eq(CHAIN_DETAIL))).thenThrow(new QueryTimeoutException("internal SQL"));
        var response = new MockHttpServletResponse();
        var downstream = mock(FilterChain.class);

        filter.doFilter(request("GET", "/api/v1/chains/chain-id"), response, downstream);

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(response.getContentAsString())
                .contains("UPSTREAM_READ_UNAVAILABLE")
                .doesNotContain("internal SQL");
        verifyNoInteractions(downstream);
    }

    @Test
    void usesRemoteIpv6PrefixAndIgnoresForwardingHeaders() throws Exception {
        var first = request("GET", "/api/v1/chains");
        first.setRemoteAddr("2001:db8:1:2::11");
        first.addHeader("X-Forwarded-For", "192.0.2.1");
        var second = request("GET", "/api/v1/chains");
        second.setRemoteAddr("2001:db8:1:2::22");
        second.addHeader("Forwarded", "for=192.0.2.2");
        var third = request("GET", "/api/v1/chains");
        third.setRemoteAddr("2001:db8:1:3::11");

        var downstream = mock(FilterChain.class);
        for (var request : new MockHttpServletRequest[] {first, second, third}) {
            filter.doFilter(request, new MockHttpServletResponse(), downstream);
        }

        var keys = ArgumentCaptor.forClass(byte[].class);
        verify(store, times(3)).admit(keys.capture(), eq(CHAINS));
        assertThat(keys.getAllValues().get(0))
                .hasSize(32)
                .containsExactly(keys.getAllValues().get(1));
        assertThat(keys.getAllValues().get(2)).isNotEqualTo(keys.getAllValues().get(0));
    }

    @Test
    void rejectsOversizedQueryWithoutTouchingPostgres() throws Exception {
        var request = request("GET", "/api/v1/events");
        request.setQueryString("q=" + "a".repeat(2048));
        var response = new MockHttpServletResponse();
        var downstream = mock(FilterChain.class);

        filter.doFilter(request, response, downstream);

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        verifyNoInteractions(store, downstream);
    }

    @Test
    void bulkheadRejectsNinthRequestBeforeTheQuotaStore() throws Exception {
        var overflow = new MockHttpServletResponse();
        enterBulkhead(1, overflow);

        assertThat(overflow.getStatus()).isEqualTo(503);
        assertThat(overflow.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(json.readTree(overflow.getContentAsByteArray()).get("code").asString())
                .isEqualTo("SERVICE_OVERLOADED");
        verify(store, times(8)).admit(any(byte[].class), eq(EVENTS));
    }

    @Test
    void leavesOtherRoutesAndMethodsToTheirHandlers() throws Exception {
        var downstream = mock(FilterChain.class);
        var admin = request("GET", "/api/v1/admin/paid-runs");
        var mutation = request("POST", "/api/v1/chains");

        for (var request : new MockHttpServletRequest[] {admin, mutation}) {
            var response = new MockHttpServletResponse();
            filter.doFilter(request, response, downstream);
            verify(downstream).doFilter(request, response);
            assertThat(response.getHeader("X-Correlation-Id")).isNull();
        }
        verifyNoInteractions(store);
    }

    private void enterBulkhead(int depth, MockHttpServletResponse overflow) throws ServletException, IOException {
        if (depth == 9) {
            filter.doFilter(request("GET", "/api/v1/events"), overflow, mock(FilterChain.class));
            return;
        }
        filter.doFilter(
                request("GET", "/api/v1/events"),
                new MockHttpServletResponse(),
                (request, response) -> enterBulkhead(depth + 1, overflow));
    }

    private static MockHttpServletRequest request(String method, String path) {
        var request = new MockHttpServletRequest(method, path);
        request.setRemoteAddr("192.0.2.5");
        return request;
    }
}
