package io.eventreplay.sample;

import org.springframework.http.HttpStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public final class ApiErrors {
    public record Error(String code, String message) { }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Error> business(BusinessException exception) {
        HttpStatus status = switch (exception.kind()) {
            case INVALID_EVENT -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case UNSUPPORTED_EVENT -> HttpStatus.UNPROCESSABLE_CONTENT;
        };
        return ResponseEntity.status(status).body(new Error(exception.kind().name(), exception.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Error> malformed() {
        return ResponseEntity.badRequest().body(new Error("INVALID_EVENT",
                "Expected one JSON event with UUID eventId, non-blank type, ISO-8601 timestamp and object payload;"
                        + " check syntax, required fields, duplicate keys and unknown envelope fields"));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Error> databaseConflict() {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new Error("CONFLICT", "event conflicts with stored data; no changes were committed"));
    }
}
