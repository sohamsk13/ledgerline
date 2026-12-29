package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.domain.OutboxStatus;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OutboxReplayTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private OutboxEventRepository outbox;

    @Test
    @DisplayName("the outbox list refuses a limit below one instead of clamping it")
    void outboxRejectsANonPositiveLimit() throws Exception {
        for (String limit : java.util.List.of("0", "-5")) {
            mvc.perform(get("/api/v1/outbox").param("limit", limit))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_request"));
        }
    }

    @BeforeEach
    void reset() {
        outbox.deleteAll();
    }

    private OutboxEvent dead() {
        OutboxEvent event = new OutboxEvent(UUID.randomUUID(), "transfer.completed", "{\"id\":\"t-1\"}");
        for (int attempt = 0; attempt < 5; attempt++) {
            event.markFailed("broker down", Instant.now(), 5);
        }
        return outbox.saveAndFlush(event);
    }

    private OutboxEvent pending() {
        return outbox.saveAndFlush(new OutboxEvent(UUID.randomUUID(), "transfer.completed", "{\"id\":\"t-2\"}"));
    }

    @Test
    @DisplayName("a dead event is listed, and replaying it clears the failure state")
    void deadEventIsListedAndReplayable() throws Exception {
        OutboxEvent event = dead();

        mvc.perform(get("/api/v1/outbox"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(event.getId().toString()))
                .andExpect(jsonPath("$[0].status").value("DEAD"))
                .andExpect(jsonPath("$[0].attempts").value(5))
                .andExpect(jsonPath("$[0].lastError").value("broker down"));

        mvc.perform(post("/api/v1/outbox/" + event.getId() + "/replay"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.attempts").value(0))
                .andExpect(jsonPath("$.nextAttemptAt").doesNotExist())
                .andExpect(jsonPath("$.lastError").doesNotExist());

        OutboxEvent replayed = outbox.findById(event.getId()).orElseThrow();
        assertThat(replayed.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(replayed.getAttempts()).isZero();
    }

    @Test
    @DisplayName("only a dead event can be replayed")
    void liveEventCannotBeReplayed() throws Exception {
        OutboxEvent event = pending();

        mvc.perform(post("/api/v1/outbox/" + event.getId() + "/replay"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("outbox_not_replayable"));

        assertThat(outbox.findById(event.getId()).orElseThrow().getStatus()).isEqualTo(OutboxStatus.PENDING);
    }

    @Test
    @DisplayName("an unknown event is a 404")
    void unknownEventIsNotFound() throws Exception {
        mvc.perform(post("/api/v1/outbox/" + UUID.randomUUID() + "/replay"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("outbox_event_not_found"));
    }

    @Test
    @DisplayName("the listing filters by state and honours the limit")
    void listingFiltersAndBounds() throws Exception {
        dead();
        dead();
        pending();

        mvc.perform(get("/api/v1/outbox"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        mvc.perform(get("/api/v1/outbox").param("limit", "1"))
                .andExpect(jsonPath("$.length()").value(1));

        mvc.perform(get("/api/v1/outbox").param("status", "PENDING"))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("PENDING"));
    }

    @Test
    @DisplayName("the outbox list walks back with a cursor instead of stopping at the newest page")
    void outboxListPagesWithACursor() throws Exception {
        java.util.List<String> created = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            created.add(dead().getId().toString());
        }

        // The full list, oldest first, is the order the cursor has to reproduce.
        java.util.List<String> seen = new java.util.ArrayList<>();
        String before = null;
        String beforeId = null;
        for (int page = 0; page < 5; page++) {
            var request = get("/api/v1/outbox").param("limit", "1");
            if (before != null) {
                request = request.param("before", before).param("beforeId", beforeId);
            }
            String body = mvc.perform(request)
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            var rows = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
            if (rows.isEmpty()) {
                break;
            }
            var row = rows.get(0);
            seen.add(row.get("id").asText());
            before = row.get("createdAt").asText();
            beforeId = row.get("id").asText();
        }

        assertThat(seen).hasSize(3);
        assertThat(seen).containsExactlyInAnyOrderElementsOf(created);
    }

    @Test
    @DisplayName("a cursor missing one of its two fields is refused rather than guessed")
    void outboxCursorNeedsBothFields() throws Exception {
        OutboxEvent event = dead();

        mvc.perform(get("/api/v1/outbox").param("before", event.getCreatedAt().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
        mvc.perform(get("/api/v1/outbox").param("beforeId", event.getId().toString()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
    }
}
