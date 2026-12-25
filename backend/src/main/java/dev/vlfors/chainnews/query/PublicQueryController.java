package dev.vlfors.chainnews.query;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.vlfors.chainnews.events.PublicEventReader;
import dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader;
import dev.vlfors.chainnews.validation.acceptedrelations.PublishedChainReader.Chain;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ETag;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.springframework.web.bind.annotation.RequestMethod.GET;
import static org.springframework.web.bind.annotation.RequestMethod.HEAD;

@RestController
@RequestMapping("/api/v1")
@ConditionalOnProperty(prefix = "chainnews.query", name = "enabled", havingValue = "true")
class PublicQueryController {
    private static final String SUPPORTED = "SUPPORTED_BY_EVIDENCE";
    private static final String CORRELATION_HEADER = "X-Correlation-Id";
    private static final String REVALIDATE = "private, no-cache";
    private static final String NO_STORE = "no-store";

    private final PublicQueryService query;
    private final QueryReadTransaction transactions;

    PublicQueryController(
            PublicEventReader events,
            PublishedChainReader chains,
            QueryReadTransaction transactions,
            @Value("${chainnews.query.cursor-secret:}") String cursorSecret,
            @Value("${chainnews.query.previous-cursor-secret:}") String previousCursorSecret) {
        this.transactions = transactions;
        query = new PublicQueryService(
                events, chains, new QueryCursor(cursorSecret, previousCursorSecret, Clock.systemUTC()));
    }

    @RequestMapping(
            path = "/events",
            method = {GET, HEAD})
    ResponseEntity<?> events(HttpServletRequest request) {
        var input = new QueryParameters(request.getParameterMap()).events();
        var page = transactions.read(startedAt(request), checkDeadline -> query.search(input, checkDeadline));
        return json(request, responsePage(page, EventItem::from));
    }

    @RequestMapping(
            path = "/chains",
            method = {GET, HEAD})
    ResponseEntity<?> chains(HttpServletRequest request) {
        var input = new QueryParameters(request.getParameterMap()).chains();
        var page = transactions.read(startedAt(request), checkDeadline -> query.chains(input, checkDeadline));
        return json(request, responsePage(page, chain -> chainItem(chain, null, null)));
    }

    @RequestMapping(
            path = "/events/{eventId}/chains",
            method = {GET, HEAD})
    ResponseEntity<?> memberships(@PathVariable("eventId") String id, HttpServletRequest request) {
        var input = new QueryParameters(request.getParameterMap()).memberships(id);
        var page = transactions.read(startedAt(request), checkDeadline -> query.chains(input, checkDeadline));
        return json(
                request,
                responsePage(page, chain -> chainItem(chain, participation(chain, input.participant()), null)));
    }

    @RequestMapping(
            path = "/chains/{chainId}",
            method = {GET, HEAD})
    ResponseEntity<?> chain(@PathVariable("chainId") String id, HttpServletRequest request) {
        var chainId = new QueryParameters(request.getParameterMap()).chain(id);
        var chain = transactions.read(startedAt(request), checkDeadline -> query.chain(chainId, checkDeadline));
        var etag = new ETag("chain-v1-" + chain.chainId() + "-" + chain.chainVersion(), true);
        var headers = headers(request, REVALIDATE);
        headers.setETag(etag.formattedTag());
        if (matches(request, etag)) {
            return new ResponseEntity<>(headers, HttpStatus.NOT_MODIFIED);
        }
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (isHead(request)) {
            return new ResponseEntity<>(headers, HttpStatus.OK);
        }
        var steps = IntStream.range(1, chain.eventIds().size())
                .mapToObj(index -> new Step(
                        index, chain.eventIds().get(index - 1), chain.eventIds().get(index)))
                .toList();
        return new ResponseEntity<>(chainItem(chain, null, steps), headers, HttpStatus.OK);
    }

    @ExceptionHandler(QueryFailure.class)
    ResponseEntity<?> queryError(QueryFailure failure, HttpServletRequest request) {
        HttpStatus status = switch (failure.code()) {
            case INVALID_REQUEST, INVALID_CURSOR -> HttpStatus.BAD_REQUEST;
            case EVENT_NOT_FOUND, CHAIN_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case SERVICE_OVERLOADED -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return problem(request, status, failure.code().name());
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<?> readError(HttpServletRequest request) {
        return problem(request, HttpStatus.SERVICE_UNAVAILABLE, "UPSTREAM_READ_UNAVAILABLE");
    }

    private static boolean matches(HttpServletRequest request, ETag expected) {
        return Collections.list(request.getHeaders(HttpHeaders.IF_NONE_MATCH)).stream()
                .flatMap(value -> ETag.parse(value).stream())
                .anyMatch(candidate -> candidate.isWildcard() || candidate.compare(expected, false));
    }

    private static HttpHeaders headers(HttpServletRequest request, String cacheControl) {
        var headers = new HttpHeaders();
        headers.setCacheControl(cacheControl);
        if (request.getAttribute(QueryHttpFilter.CORRELATION_ID) == null) {
            headers.set(CORRELATION_HEADER, UUID.randomUUID().toString());
        }
        return headers;
    }

    private static ResponseEntity<?> json(HttpServletRequest request, Object value) {
        var headers = headers(request, NO_STORE);
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new ResponseEntity<>(isHead(request) ? null : value, headers, HttpStatus.OK);
    }

    private static ResponseEntity<?> problem(HttpServletRequest request, HttpStatus status, String code) {
        var headers = headers(request, NO_STORE);
        headers.setContentType(MediaType.APPLICATION_PROBLEM_JSON);
        var body = new Problem("about:blank", status.getReasonPhrase(), status.value(), code);
        return new ResponseEntity<>(isHead(request) ? null : body, headers, status);
    }

    private static boolean isHead(HttpServletRequest request) {
        return "HEAD".equals(request.getMethod());
    }

    private static long startedAt(HttpServletRequest request) {
        Object startedAt = request.getAttribute(QueryHttpFilter.STARTED_AT_NANOS);
        return startedAt instanceof Long value ? value : System.nanoTime();
    }

    private static <T, V> Page<V> responsePage(PublicQueryService.Page<T> page, Function<T, V> mapper) {
        return new Page<>(
                page.items().stream().map(mapper).toList(), page.nextCursor(), page.nextCursor() != null, Map.of());
    }

    private static ChainItem chainItem(Chain chain, Participation participation, List<Step> steps) {
        var events = chain.eventIds();
        return new ChainItem(
                chain.chainId(),
                chain.chainVersion(),
                chain.firstPublishedAt(),
                events.getFirst(),
                events.getLast(),
                events.size() - 1,
                SUPPORTED,
                steps,
                participation);
    }

    private static Participation participation(Chain chain, UUID eventId) {
        int position = chain.eventIds().indexOf(eventId);
        String role = position == 0 ? "SOURCE" : position == chain.eventIds().size() - 1 ? "TARGET" : "INTERMEDIATE";
        return new Participation(role, position);
    }

    record Page<T>(List<T> items, String nextCursor, boolean hasMore, Map<String, Object> meta) {}

    record EventItem(
            UUID eventId,
            String type,
            String lifecycleStatus,
            PublicEventReader.EventTime occurredAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) String displayLabel,
            List<PublicEventReader.Entity> primaryEntities) {
        static EventItem from(PublicEventReader.Event event) {
            return new EventItem(
                    event.eventId(),
                    event.type(),
                    event.lifecycleStatus(),
                    event.occurredAt(),
                    event.displayLabel(),
                    event.primaryEntities());
        }
    }

    record ChainItem(
            UUID chainId,
            long chainVersion,
            Instant firstPublishedAt,
            UUID sourceEventId,
            UUID targetEventId,
            int stepCount,
            String confirmation,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Step> steps,
            @JsonInclude(JsonInclude.Include.NON_NULL) Participation participation) {}

    record Step(int position, UUID fromEventId, UUID toEventId) {}

    record Participation(String role, int position) {}

    record Problem(String type, String title, int status, String code) {}
}
