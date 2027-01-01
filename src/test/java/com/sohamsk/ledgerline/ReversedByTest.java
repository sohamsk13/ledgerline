package com.sohamsk.ledgerline;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/**
 * A reversed transfer used to say only that it was REVERSED: the compensating transfer existed but
 * nothing in the response pointed at it, so a client had to search the list for a reference string to
 * find the row that undid it. The transfer carries its reversal now, the way the domain always has.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReversedByTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private AccountRepository accounts;
    @Autowired
    private TransferRepository transfers;
    @Autowired
    private LedgerEntryRepository entries;
    @Autowired
    private OutboxEventRepository outbox;

    private String alice;
    private String bob;

    @BeforeEach
    void accounts() throws Exception {
        outbox.deleteAll();
        entries.deleteAll();
        transfers.deleteAll();
        accounts.deleteAll();
        alice = createAccount("Alice", 100_000);
        bob = createAccount("Bob", 0);
    }

    private String createAccount(String owner, long opening) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "ownerName", owner, "currency", "INR", "openingBalanceMinor", opening))))
                .andExpect(status().isCreated())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private String send() throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "reversed-by-1")
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "fromAccountId", alice, "toAccountId", bob,
                                "amountMinor", 2_500, "currency", "INR", "reference", "to be undone"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reversedBy").doesNotExist())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    @DisplayName("a reversed transfer points at the transfer that reversed it")
    void reversedTransferCarriesItsReversal() throws Exception {
        String original = send();

        MvcResult reversal = mvc.perform(post("/api/v1/transfers/" + original + "/reverse")
                        .header("X-Caller-Id", "Alice"))
                .andExpect(status().isCreated())
                .andReturn();
        String reversalId = json.readTree(reversal.getResponse().getContentAsString()).get("id").asText();

        mvc.perform(get("/api/v1/transfers/" + original).header("X-Caller-Id", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVERSED"))
                .andExpect(jsonPath("$.reversedBy").value(reversalId));

        // The reversal itself was not reversed, so it points at nothing.
        mvc.perform(get("/api/v1/transfers/" + reversalId).header("X-Caller-Id", "Bob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reversedBy").doesNotExist());
    }

    @Test
    @DisplayName("a transfer put back in force by reversing its reversal points at nothing again")
    void restoredTransferHasNoReversal() throws Exception {
        String original = send();
        MvcResult reversal = mvc.perform(post("/api/v1/transfers/" + original + "/reverse")
                        .header("X-Caller-Id", "Alice"))
                .andExpect(status().isCreated())
                .andReturn();
        String reversalId = json.readTree(reversal.getResponse().getContentAsString()).get("id").asText();

        mvc.perform(post("/api/v1/transfers/" + reversalId + "/reverse").header("X-Caller-Id", "Bob"))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/v1/transfers/" + original).header("X-Caller-Id", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.reversedBy").doesNotExist());
    }

    @Test
    @DisplayName("the transfer list carries the same pointer, so a reversed row can be followed")
    void listRowsCarryTheReversal() throws Exception {
        String original = send();
        MvcResult reversal = mvc.perform(post("/api/v1/transfers/" + original + "/reverse")
                        .header("X-Caller-Id", "Alice"))
                .andExpect(status().isCreated())
                .andReturn();
        String reversalId = json.readTree(reversal.getResponse().getContentAsString()).get("id").asText();

        // Alice sent one transfer and it was reversed, so her list has the original pointing at the
        // reversal. Bob's list has the reversal itself, which was not reversed and points at nothing.
        mvc.perform(get("/api/v1/transfers").header("X-Caller-Id", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("REVERSED"))
                .andExpect(jsonPath("$[0].reversedBy").value(reversalId));

        mvc.perform(get("/api/v1/transfers").header("X-Caller-Id", "Bob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].reversedBy").doesNotExist());
    }
}
