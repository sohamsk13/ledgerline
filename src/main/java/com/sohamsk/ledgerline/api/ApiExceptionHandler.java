package com.sohamsk.ledgerline.api;

import com.sohamsk.ledgerline.service.LedgerException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler({LedgerException.InsufficientFunds.class, LedgerException.IdempotencyConflict.class,
            LedgerException.AlreadyReversed.class, LedgerException.OutboxNotReplayable.class})
    public ResponseEntity<Map<String, Object>> conflict(LedgerException exception) {
        return body(HttpStatus.CONFLICT, exception);
    }

    @ExceptionHandler({LedgerException.AccountNotFound.class, LedgerException.TransferNotFound.class,
            LedgerException.OutboxEventNotFound.class})
    public ResponseEntity<Map<String, Object>> notFound(LedgerException exception) {
        return body(HttpStatus.NOT_FOUND, exception);
    }

    @ExceptionHandler(LedgerException.NotAccountOwner.class)
    public ResponseEntity<Map<String, Object>> forbidden(LedgerException exception) {
        return body(HttpStatus.FORBIDDEN, exception);
    }

    @ExceptionHandler({LedgerException.InvalidTransfer.class, LedgerException.CurrencyMismatch.class,
            LedgerException.InvalidRequest.class})
    public ResponseEntity<Map<String, Object>> badRequest(LedgerException exception) {
        return body(HttpStatus.BAD_REQUEST, exception);
    }

    /** A query parameter Spring could not convert, such as {@code limit=abc} or a bad instant. */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Map<String, Object>> unconvertibleParameter(MethodArgumentTypeMismatchException exception) {
        return body(HttpStatus.BAD_REQUEST, "invalid_request",
                exception.getName() + " is not a valid value for this parameter");
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<Map<String, Object>> missingHeader(MissingRequestHeaderException exception) {
        return body(HttpStatus.BAD_REQUEST, "missing_header", exception.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> invalidBody(MethodArgumentNotValidException exception) {
        String detail = exception.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getField() + " " + error.getDefaultMessage())
                .findFirst()
                .orElse("request body is invalid");
        return body(HttpStatus.BAD_REQUEST, "invalid_request", detail);
    }

    private ResponseEntity<Map<String, Object>> body(HttpStatus status, LedgerException exception) {
        return body(status, exception.getCode(), exception.getMessage());
    }

    private ResponseEntity<Map<String, Object>> body(HttpStatus status, String code, String message) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", status.value());
        body.put("code", code);
        body.put("message", message);
        return ResponseEntity.status(status).body(body);
    }
}
