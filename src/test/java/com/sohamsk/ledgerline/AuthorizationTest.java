package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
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

/**
 * A caller may only move and read money on accounts they own. The source account is the one that
 * gets checked: a caller who does not own it is refused before any balance is touched, so a refusal
 * also cannot be used to learn how much is in it.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AuthorizationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;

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

    private String body(String from, String to, long amount) throws Exception {
        return json.writeValueAsString(Map.of(
                "fromAccountId", from,
                "toAccountId", to,
                "amountMinor", amount,
                "currency", "INR",
                "reference", "auth-test"));
    }

    @Test
    void movingMoneyOutOfSomeoneElsesAccountIsForbidden() throws Exception {
        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "auth-key-1")
                        .header("X-Caller-Id", "Bob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(alice, bob, 1_000)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_account_owner"));

        mvc.perform(get("/api/v1/accounts/" + alice).header("X-Caller-Id", "Alice"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceMinor").value(100_000));
        mvc.perform(get("/api/v1/accounts/" + bob).header("X-Caller-Id", "Bob"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balanceMinor").value(0));
    }

    @Test
    void ownerCanMoveTheirOwnMoney() throws Exception {
        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "auth-key-2")
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(alice, bob, 25_000)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void replayingSomeoneElsesIdempotencyKeyIsForbidden() throws Exception {
        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "auth-key-3")
                        .header("X-Caller-Id", "Alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(alice, bob, 1_000)))
                .andExpect(status().isCreated());

        // Same key, same body, different caller: the replay would hand Bob the details of Alice's
        // transfer, so ownership is checked before the key is even looked up.
        mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "auth-key-3")
                        .header("X-Caller-Id", "Bob")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(alice, bob, 1_000)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_account_owner"));
    }

    @Test
    void readingAnotherOwnersAccountIsForbidden() throws Exception {
        mvc.perform(get("/api/v1/accounts/" + alice).header("X-Caller-Id", "Bob"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("not_account_owner"));
    }

    @Test
    void missingCallerHeaderIsRejected() throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/transfers")
                        .header("Idempotency-Key", "auth-key-4")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body(alice, bob, 1_000)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("missing_header"))
                .andReturn();
        JsonNode error = json.readTree(result.getResponse().getContentAsString());
        assertThat(error.get("message").asText()).contains("X-Caller-Id");
    }
}
