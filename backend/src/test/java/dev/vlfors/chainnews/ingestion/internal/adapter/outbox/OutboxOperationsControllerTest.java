package dev.vlfors.chainnews.ingestion.internal.adapter.outbox;

import dev.vlfors.chainnews.ProductionHttpSecurityConfiguration;
import dev.vlfors.chainnews.ingestion.internal.application.RequeueDeadOutboxEvent;
import dev.vlfors.chainnews.ingestion.internal.application.port.OutboxRequeueResult;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OutboxOperationsControllerTest {

    private static final UUID EVENT_ID = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final String REQUEUE_PATH = "/api/v1/admin/outbox-events/" + EVENT_ID + "/requeue";

    @Nested
    @WebMvcTest(
            controllers = OutboxOperationsController.class,
            properties = "chainnews.ingestion.outbox.requeue-enabled=true")
    @EnableConfigurationProperties(OutboxProperties.class)
    @Import(OutboxSecurityConfiguration.class)
    class EnabledRoute {

        @Autowired
        MockMvc mockMvc;

        @MockitoBean
        RequeueDeadOutboxEvent requeue;

        @Test
        void requiresAuthentication() throws Exception {
            mockMvc.perform(post(REQUEUE_PATH)).andExpect(status().isUnauthorized());

            verifyNoInteractions(requeue);
        }

        @Test
        void requiresOutboxOperatorRole() throws Exception {
            mockMvc.perform(post(REQUEUE_PATH).with(user("viewer").roles("VIEWER")))
                    .andExpect(status().isForbidden());

            verifyNoInteractions(requeue);
        }

        @Test
        void returnsAcceptedForDeadEvent() throws Exception {
            when(requeue.execute(EVENT_ID)).thenReturn(OutboxRequeueResult.REQUEUED);

            mockMvc.perform(post(REQUEUE_PATH).with(operator()))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.eventId").value(EVENT_ID.toString()))
                    .andExpect(jsonPath("$.result").value("REQUEUED"));
        }

        @Test
        void returnsNotFoundForUnknownEvent() throws Exception {
            when(requeue.execute(EVENT_ID)).thenReturn(OutboxRequeueResult.NOT_FOUND);

            mockMvc.perform(post(REQUEUE_PATH).with(operator()))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.result").value("NOT_FOUND"));
        }

        @Test
        void returnsConflictForEventThatIsNotDead() throws Exception {
            when(requeue.execute(EVENT_ID)).thenReturn(OutboxRequeueResult.NOT_DEAD);

            mockMvc.perform(post(REQUEUE_PATH).with(operator()))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.result").value("EVENT_NOT_DEAD"));
        }
    }

    @Nested
    @WebMvcTest(
            controllers = OutboxOperationsController.class,
            properties = "chainnews.ingestion.outbox.requeue-enabled=false")
    @EnableConfigurationProperties(OutboxProperties.class)
    @Import(OutboxSecurityConfiguration.class)
    class DisabledRoute {

        @Autowired
        MockMvc mockMvc;

        @MockitoBean
        RequeueDeadOutboxEvent requeue;

        @Test
        void isNotRegistered() throws Exception {
            mockMvc.perform(post(REQUEUE_PATH)).andExpect(status().isNotFound());

            verifyNoInteractions(requeue);
        }

        @Test
        void allowsStatelessIngestionPostWithoutCsrfToken() throws Exception {
            mockMvc.perform(post("/api/v1/ingestion/google-news")).andExpect(status().isNotFound());
        }

        @Test
        void allowsStatelessManualArticlePostWithoutCsrfToken() throws Exception {
            mockMvc.perform(post("/api/v1/articles")).andExpect(status().isNotFound());
        }
    }

    @Nested
    @WebMvcTest(
            controllers = OutboxOperationsController.class,
            properties = "chainnews.ingestion.outbox.requeue-enabled=true")
    @ActiveProfiles("prod")
    @EnableConfigurationProperties(OutboxProperties.class)
    @Import({OutboxSecurityConfiguration.class, ProductionHttpSecurityConfiguration.class})
    class ProductionRoute {

        @Autowired
        MockMvc mockMvc;

        @MockitoBean
        RequeueDeadOutboxEvent requeue;

        @Test
        void isForbiddenEvenWhenEnabled() throws Exception {
            mockMvc.perform(post(REQUEUE_PATH)).andExpect(status().isForbidden());
            mockMvc.perform(post(REQUEUE_PATH).with(operator())).andExpect(status().isForbidden());

            verifyNoInteractions(requeue);
        }
    }

    private static RequestPostProcessor operator() {
        return user("outbox-operator").roles("OUTBOX_OPERATOR");
    }
}
