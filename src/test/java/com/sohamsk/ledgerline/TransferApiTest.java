package com.sohamsk.ledgerline;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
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

        // Everything older than the cursor is the rest of the list, and nothing repeats.
        mvc.perform(get("/api/v1/transfers")
                        .param("limit", "2")
                        .param("before", cursor)
                        .header("X-Caller-Id", "Pager"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].idempotencyKey").value("page-key-1"));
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
