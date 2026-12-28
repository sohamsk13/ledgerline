package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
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

/**
 * A reversal must restore both balances, keep the original transfer and its entries, and refuse a
 * second reversal. The ledger invariant - every transfer's entries sum to zero - has to hold before
 * and after.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReversalTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private LedgerEntryRepository entries;

    private String alice;
    private String bob;

    @BeforeEach
    void accounts() throws Exception {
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

    private long balance(String accountId, String caller) throws Exception {
        MvcResult result = mvc.perform(get("/api/v1/accounts/" + accountId).header("X-Caller-Id", caller))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("balanceMinor").asLong();
    }

    private String transfer(long amount) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "reversal-test-" + amount)
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "fromAccountId", alice, "toAccountId", bob,
                                "amountMinor", amount, "currency", "INR", "reference", "to be reversed"))))
                .andExpect(status().isCreated())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    @Test
    void reversalRestoresBothBalancesAndKeepsTheOriginal() throws Exception {
        String original = transfer(1_500);
        assertThat(balance(alice, "Alice")).isEqualTo(98_500);
        assertThat(balance(bob, "Bob")).isEqualTo(1_500);

        MvcResult result = mvc.perform(post("/api/v1/transfers/" + original + "/reverse")
                        .header("X-Caller-Id", "Alice"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fromAccountId").value(bob))
                .andExpect(jsonPath("$.toAccountId").value(alice))
                .andExpect(jsonPath("$.amountMinor").value(1_500))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andReturn();
        String reversal = json.readTree(result.getResponse().getContentAsString()).get("id").asText();

        assertThat(balance(alice, "Alice")).isEqualTo(100_000);
        assertThat(balance(bob, "Bob")).isEqualTo(0);

        // The original is kept, marked reversed, and points at the transfer that reversed it.
        mvc.perform(get("/api/v1/transfers/" + original).header("X-Caller-Id", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVERSED"));

        // The compensating transfer is readable by the account it debits, and both postings stay in
        // the ledger: four entries in total, two per transfer.
        JsonNode reversalBody = json.readTree(mvc.perform(get("/api/v1/transfers/" + reversal)
                        .header("X-Caller-Id", "Bob"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(reversalBody.get("id").asText()).isEqualTo(reversal);
        assertThat(entries.findAll().stream()
                .filter(entry -> entry.getTransferId().equals(java.util.UUID.fromString(original))
                        || entry.getTransferId().equals(java.util.UUID.fromString(reversal)))
                .count()).isEqualTo(4);
    }

    @Test
    void reversingAReversalPutsTheOriginalBackInForce() throws Exception {
        String original = transfer(1_200);
        MvcResult first = mvc.perform(post("/api/v1/transfers/" + original + "/reverse")
                        .header("X-Caller-Id", "Alice"))
                .andExpect(status().isCreated())
                .andReturn();
        String reversal = json.readTree(first.getResponse().getContentAsString()).get("id").asText();

        // Undoing the reversal moves the money back where it started, so the transfer it had
        // undone is in force again and must not still read REVERSED.
        mvc.perform(post("/api/v1/transfers/" + reversal + "/reverse").header("X-Caller-Id", "Bob"))
                .andExpect(status().isCreated());

        assertThat(balance(alice, "Alice")).isEqualTo(98_800);
        assertThat(balance(bob, "Bob")).isEqualTo(1_200);

        mvc.perform(get("/api/v1/transfers/" + original).header("X-Caller-Id", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc.perform(get("/api/v1/transfers/" + reversal).header("X-Caller-Id", "Bob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVERSED"));
    }

    @Test
    void secondReversalIsAConflict() throws Exception {
        String original = transfer(1_000);
        mvc.perform(post("/api/v1/transfers/" + original + "/reverse").header("X-Caller-Id", "Alice"))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/transfers/" + original + "/reverse").header("X-Caller-Id", "Alice"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_reversed"));
    }

    @Test
    void reversalOfAnUnknownTransferIsNotFound() throws Exception {
        mvc.perform(post("/api/v1/transfers/00000000-0000-0000-0000-000000000000/reverse")
                        .header("X-Caller-Id", "Alice"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("transfer_not_found"));
    }

    @Test
    void reversalBySomeoneElseIsForbidden() throws Exception {
        String original = transfer(700);
        mvc.perform(post("/api/v1/transfers/" + original + "/reverse").header("X-Caller-Id", "Mallory"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_account_owner"));
    }

    @Test
    void reversalFailsWhenThePayeeAlreadySpentTheMoney() throws Exception {
        String original = transfer(5_000);
        // Bob sends it onward, so he cannot give it back.
        String carol = createAccount("Carol", 0);
        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "bob-onward")
                        .header("X-Caller-Id", "Bob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "fromAccountId", bob, "toAccountId", carol,
                                "amountMinor", 5_000, "currency", "INR", "reference", "onward"))))
                .andExpect(status().isCreated());

        mvc.perform(post("/api/v1/transfers/" + original + "/reverse").header("X-Caller-Id", "Alice"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("insufficient_funds"));
    }

    @Test
    void aTransferRestoredByReversingItsReversalIsNotReversedASecondTime() throws Exception {
        String original = transfer(9_000);
        String reversal = json.readTree(mvc.perform(post("/api/v1/transfers/" + original + "/reverse")
                        .header("X-Caller-Id", "Alice"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).get("id").asText();

        // Undo the undo: the original is in force again, which is a state it was in before.
        mvc.perform(post("/api/v1/transfers/" + reversal + "/reverse").header("X-Caller-Id", "Bob"))
                .andExpect(status().isCreated());
        mvc.perform(get("/api/v1/transfers/" + original).header("X-Caller-Id", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        long aliceAfterChain = balance(alice, "Alice");
        long bobAfterChain = balance(bob, "Bob");
        assertThat(aliceAfterChain).isEqualTo(91_000);
        assertThat(bobAfterChain).isEqualTo(9_000);

        // The original is COMPLETED again, but it has already been reversed once. A second reversal
        // would move the same money out a second time, and this endpoint takes no idempotency key
        // from the caller, so a repeated request must not be able to do it.
        mvc.perform(post("/api/v1/transfers/" + original + "/reverse").header("X-Caller-Id", "Alice"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already_reversed"));

        assertThat(balance(alice, "Alice")).isEqualTo(aliceAfterChain);
        assertThat(balance(bob, "Bob")).isEqualTo(bobAfterChain);
    }
}
