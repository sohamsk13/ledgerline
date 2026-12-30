package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import java.util.ArrayList;
import java.util.List;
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

/**
 * The account directory was the last list in the API that came back whole: every account, no limit
 * and no way to ask for the rest of a long one. These tests pin the page and its cursor, and that the
 * order the console lists is unchanged.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AccountDirectoryTest {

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

    @BeforeEach
    void reset() throws Exception {
        outbox.deleteAll();
        entries.deleteAll();
        transfers.deleteAll();
        accounts.deleteAll();
        for (String owner : List.of("Cid", "Ann", "Bob")) {
            mvc.perform(post("/api/v1/accounts")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of(
                                    "ownerName", owner, "currency", "INR", "openingBalanceMinor", 0))))
                    .andExpect(status().isCreated());
        }
    }

    @Test
    @DisplayName("the directory pages by owner name and walks on with the cursor")
    void directoryPages() throws Exception {
        String first = mvc.perform(get("/api/v1/accounts").param("limit", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].ownerName").value("Ann"))
                .andExpect(jsonPath("$[1].ownerName").value("Bob"))
                .andReturn().getResponse().getContentAsString();

        var rows = json.readTree(first);
        String cursorName = rows.get(1).get("ownerName").asText();
        String cursorId = rows.get(1).get("id").asText();

        mvc.perform(get("/api/v1/accounts")
                        .param("limit", "2")
                        .param("before", cursorName)
                        .param("beforeId", cursorId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].ownerName").value("Cid"));
    }

    @Test
    @DisplayName("two accounts with the same owner name are both reachable through the cursor")
    void cursorBreaksTiesOnTheId() throws Exception {
        mvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "ownerName", "Bob", "currency", "INR", "openingBalanceMinor", 0))))
                .andExpect(status().isCreated());

        List<String> seen = new ArrayList<>();
        String before = null;
        String beforeId = null;
        for (int page = 0; page < 6; page++) {
            var request = get("/api/v1/accounts").param("limit", "1");
            if (before != null) {
                request = request.param("before", before).param("beforeId", beforeId);
            }
            var rows = json.readTree(mvc.perform(request).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString());
            if (rows.isEmpty()) {
                break;
            }
            seen.add(rows.get(0).get("id").asText());
            before = rows.get(0).get("ownerName").asText();
            beforeId = rows.get(0).get("id").asText();
        }

        assertThat(seen).hasSize(4);
        assertThat(seen).doesNotHaveDuplicates();
    }

    @Test
    @DisplayName("half a cursor, or a limit below one, is refused rather than guessed")
    void badCursorsAreRefused() throws Exception {
        mvc.perform(get("/api/v1/accounts").param("before", "Bob"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
        mvc.perform(get("/api/v1/accounts").param("limit", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"));
    }
}
