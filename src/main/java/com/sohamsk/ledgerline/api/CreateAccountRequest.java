package com.sohamsk.ledgerline.api;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record CreateAccountRequest(
        @NotBlank @Size(max = 120) String ownerName,
        @NotBlank @Size(min = 3, max = 3) String currency,
        @PositiveOrZero long openingBalanceMinor) {
}
