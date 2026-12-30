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
 * A payee used to have no way to see money that arrived: the transfer list is scoped to the source
 * account, so the transfer that credited them was invisible from the account it credited. These
 * tests pin the received view, and that the default stays the sent list the console already shows.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReceivedTransfersTest {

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

    private void send(String key, long amount) throws Exception {
        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", key)
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "fromAccountId", alice, "toAccountId", bob,
                                "amountMinor", amount, "currency", "INR", "reference", key))))
                .andExpect(status().isCreated());
    }

    @Test
    @DisplayName("the payee sees an incoming transfer in the received list, newest first")
    void payeeSeesWhatArrived() throws Exception {
        send("recv-1", 700);
        send("recv-2", 300);

        mvc.perform(get("/api/v1/transfers")
                        .param("direction", "received")
                        .header("X-Caller-Id", "Bob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].idempotencyKey").value("recv-2"))
                .andExpect(jsonPath("$[1].idempotencyKey").value("recv-1"));
    }

    @Test
    @DisplayName("the default list is still what the caller sent, so the console is unchanged")
    void defaultStaysTheSentList() throws Exception {
        send("recv-3", 500);

        mvc.perform(get("/api/v1/transfers").header("X-Caller-Id", "Bob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));

        mvc.perform(get("/api/v1/transfers").header("X-Caller-Id", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].idempotencyKey").value("recv-3"));
    }

    @Test
    @DisplayName("a direction that is neither sent nor received is refused, not treated as the default")
    void unknownDirectionIsRefused() throws Exception {
        mvc.perform(get("/api/v1/transfers")
                        .param("direction", "both")
                        .header("X-Caller-Id", "Bob"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
    }
}
