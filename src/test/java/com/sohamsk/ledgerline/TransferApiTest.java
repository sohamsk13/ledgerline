package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TransferApiTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private JdbcTemplate jdbc;

    private String fromId;
    private String toId;

    @BeforeEach
    void accounts() throws Exception {
        fromId = createAccount("Alice", 100_000);
        toId = createAccount("Bob", 0);
    }

    private String createAccount(String owner, long opening) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "ownerName", owner, "currency", "INR", "openingBalanceMinor", opening))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode body = json.readTree(result.getResponse().getContentAsString());
        return body.get("id").asText();
    }

    private String transferBody(long amount) throws Exception {
        return json.writeValueAsString(Map.of(
                "fromAccountId", fromId,
                "toAccountId", toId,
                "amountMinor", amount,
                "currency", "INR",
                "reference", "api-test"));
    }

    @Test
    void transfersListPagesBackwardsFromACursor() throws Exception {
        // A caller of its own, so the page only holds the transfers this test sent.
        String from = createAccount("Pager", 100_000);
        String to = createAccount("PagerTarget", 0);
        for (int i = 1; i <= 3; i++) {
            mvc.perform(post("/api/v1/transfers")
                            .header("Idempotency-Key", "page-key-" + i)
                            .header("X-Caller-Id", "Pager")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "fromAccountId", from,
                                    "toAccountId", to,
                                    "amountMinor", 100L * i,
                                    "currency", "INR",
                                    "reference", "page-test"))))
                    .andExpect(status().isCreated());
        }

        // The first page is the newest two, and its last entry is the cursor for the next one.
        MvcResult firstPage = mvc.perform(get("/api/v1/transfers")
                        .param("limit", "2")
                        .header("X-Caller-Id", "Pager"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].idempotencyKey").value("page-key-3"))
                .andExpect(jsonPath("$[1].idempotencyKey").value("page-key-2"))
                .andReturn();
        String cursor = json.readTree(firstPage.getResponse().getContentAsString())
                .get(1)
                .get("createdAt")
                .asText();
        String cursorId = json.readTree(firstPage.getResponse().getContentAsString())
                .get(1)
                .get("id")
                .asText();

        // Everything older than the cursor is the rest of the list, and nothing repeats.
        mvc.perform(get("/api/v1/transfers")
                        .param("limit", "2")
                        .param("before", cursor)
                        .param("beforeId", cursorId)
                        .header("X-Caller-Id", "Pager"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].idempotencyKey").value("page-key-1"));
    }

    @Test
    void accountsRejectACurrencyThatIsNotIso4217() throws Exception {
        // A three-letter code the JDK does not know used to be stored as given, and the console then
        // threw while formatting any balance on that account.
        mvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "ownerName", "BadCurrency",
                                "currency", "ABC",
                                "openingBalanceMinor", 0))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
    }

    @Test
    void transfersRejectANonPositiveLimit() throws Exception {
        // A limit below one used to be clamped to a single row, so a caller who asked for nothing
        // got one row back and no sign that the request was wrong.
        for (String limit : List.of("0", "-5")) {
            mvc.perform(get("/api/v1/transfers")
                            .param("limit", limit)
                            .header("X-Caller-Id", "Pager"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_request"));
        }
    }

    @Test
    void transfersAnswerMalformedParametersInTheDocumentedShape() throws Exception {
        // A parameter Spring cannot convert never reaches the controller, so without an explicit
        // handler it answers with its own error body and no stable code for a client to branch on.
        for (String[] query : new String[][] {{"limit", "abc"}, {"before", "yesterday"}}) {
            mvc.perform(get("/api/v1/transfers")
                            .param(query[0], query[1])
                            .header("X-Caller-Id", "Pager"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_request"));
        }
    }

    @Test
    void transfersPageThroughRowsThatShareATimestamp() throws Exception {
        // A caller of its own, so the page only holds the transfers this test sent.
        String from = createAccount("Ties", 100_000);
        String to = createAccount("TiesTarget", 0);
        List<String> sent = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            MvcResult created = mvc.perform(post("/api/v1/transfers")
                            .header("Idempotency-Key", "tie-key-" + i)
                            .header("X-Caller-Id", "Ties")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "fromAccountId", from,
                                    "toAccountId", to,
                                    "amountMinor", 100L * i,
                                    "currency", "INR",
                                    "reference", "tie-test"))))
                    .andExpect(status().isCreated())
                    .andReturn();
            sent.add(json.readTree(created.getResponse().getContentAsString()).get("id").asText());
        }

        // The two newest share an instant. A boundary drawn on the timestamp alone would drop the
        // second of them: the page after it would start at the oldest transfer instead.
        Instant shared = Instant.now();
        for (String id : List.of(sent.get(2), sent.get(1))) {
            jdbc.update("update transfers set created_at = ? where id = ?", Timestamp.from(shared),
                    UUID.fromString(id));
        }

        Set<String> seen = new LinkedHashSet<>();
        String before = null;
        String beforeId = null;
        for (int page = 0; page < 5; page++) {
            var request = get("/api/v1/transfers").param("limit", "1").header("X-Caller-Id", "Ties");
            if (before != null) {
                request = request.param("before", before).param("beforeId", beforeId);
            }

            MvcResult result = mvc.perform(request).andExpect(status().isOk()).andReturn();
            JsonNode body = json.readTree(result.getResponse().getContentAsString());
            if (body.isEmpty()) {
                break;
            }

            JsonNode entry = body.get(0);
            seen.add(entry.get("id").asText());
            before = entry.get("createdAt").asText();
            beforeId = entry.get("id").asText();
        }

        assertThat(seen).containsExactlyInAnyOrderElementsOf(sent);
    }

    @Test
    void transferIsCreatedThenReplayed() throws Exception {
        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "api-key-1")
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody(1_500)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.replayed").value(false));

        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "api-key-1")
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody(1_500)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true));
    }

    @Test
    void insufficientFundsIsAConflict() throws Exception {
        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "api-key-2")
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody(999_999)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("insufficient_funds"));
    }

    @Test
    void missingIdempotencyKeyIsRejected() throws Exception {
        mvc.perform(post("/api/v1/transfers")
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody(100)))
                .andExpect(status().isBadRequest());
    }
}
