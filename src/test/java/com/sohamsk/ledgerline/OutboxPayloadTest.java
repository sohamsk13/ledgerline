package com.sohamsk.ledgerline;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sohamsk.ledgerline.api.AccountResponse;
import com.sohamsk.ledgerline.api.TransferRequest;
import com.sohamsk.ledgerline.api.TransferResponse;
import com.sohamsk.ledgerline.domain.OutboxEvent;
import com.sohamsk.ledgerline.domain.TransferStatus;
import com.sohamsk.ledgerline.repo.AccountRepository;
import com.sohamsk.ledgerline.repo.LedgerEntryRepository;
import com.sohamsk.ledgerline.repo.OutboxEventRepository;
import com.sohamsk.ledgerline.repo.TransferRepository;
import com.sohamsk.ledgerline.service.TransferService;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * The outbox payload is the whole of what a consumer gets, so it has to be a real JSON document and
 * it has to carry what the transfer was for. It used to be assembled from strings and dropped the
 * reference entirely.
 */
@SpringBootTest
@ActiveProfiles("test")
class OutboxPayloadTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired
    private TransferService service;
    @Autowired
    private AccountRepository accounts;
    @Autowired
    private TransferRepository transfers;
    @Autowired
    private LedgerEntryRepository entries;
    @Autowired
    private OutboxEventRepository outbox;

    private AccountResponse alice;
    private AccountResponse bob;

    @BeforeEach
    void reset() {
        outbox.deleteAll();
        entries.deleteAll();
        transfers.deleteAll();
        accounts.deleteAll();
        alice = service.createAccount("Alice", "INR", 100_000);
        bob = service.createAccount("Bob", "INR", 0);
    }

    private JsonNode payloadOf(String eventType) throws Exception {
        List<OutboxEvent> events = outbox.findAll().stream()
                .filter(event -> event.getEventType().equals(eventType))
                .toList();
        assertThat(events).as("events of type %s", eventType).hasSize(1);
        return JSON.readTree(events.get(0).getPayload());
    }

    @Test
    @DisplayName("the event carries the reference, and a quote in it does not break the document")
    void payloadCarriesTheReferenceSafely() throws Exception {
        String reference = "invoice \"42\" \\ final";
        TransferResponse transfer = service.transfer(
                new TransferRequest(alice.id(), bob.id(), 1_500, "INR", reference), "payload-1");

        JsonNode payload = payloadOf("transfer.completed");

        assertThat(payload.get("transferId").asText()).isEqualTo(transfer.id().toString());
        assertThat(payload.get("fromAccountId").asText()).isEqualTo(alice.id().toString());
        assertThat(payload.get("toAccountId").asText()).isEqualTo(bob.id().toString());
        assertThat(payload.get("amountMinor").asLong()).isEqualTo(1_500);
        assertThat(payload.get("currency").asText()).isEqualTo("INR");
        assertThat(payload.get("reference").asText()).isEqualTo(reference);
    }

    @Test
    @DisplayName("a reversal's event says which transfer it undid")
    void reversalPayloadCarriesItsReference() throws Exception {
        TransferResponse transfer = service.transfer(
                new TransferRequest(alice.id(), bob.id(), 800, "INR", "to undo"), "payload-2");
        service.reverse(transfer.id());

        JsonNode payload = payloadOf("transfer.reversed");

        assertThat(payload.get("reference").asText()).isEqualTo("reversal of " + transfer.id());
        assertThat(payload.get("amountMinor").asLong()).isEqualTo(800);
        assertThat(payload.get("reverses").asText()).isEqualTo(transfer.id().toString());
    }

    @Test
    @DisplayName("undoing a reversal announces that the transfer it undid is back in force")
    void restoringATransferIsAnnounced() throws Exception {
        TransferResponse transfer = service.transfer(
                new TransferRequest(alice.id(), bob.id(), 800, "INR", "to undo"), "payload-3");
        TransferResponse reversal = service.reverse(transfer.id());
        TransferResponse undo = service.reverse(reversal.id());

        JsonNode payload = payloadOf("transfer.restored");

        assertThat(payload.get("transferId").asText()).isEqualTo(transfer.id().toString());
        assertThat(payload.get("restoredBy").asText()).isEqualTo(undo.id().toString());
        assertThat(transfers.findById(transfer.id()).orElseThrow().getStatus()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(transfers.findById(transfer.id()).orElseThrow().getReversedBy()).isNull();
    }
}
