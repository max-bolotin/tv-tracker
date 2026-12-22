package com.tvtracker.exception;

import com.tvtracker.match.CandidateUnavailableException;
import com.tvtracker.match.MatchRateLimitException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(FeatureNotAvailableException.class)
    public ResponseEntity<Map<String, Object>> handleFeatureNotAvailable(FeatureNotAvailableException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(Map.of("code", "FEATURE_NOT_AVAILABLE", "error", ex.getMessage(), "timestamp", Instant.now().toString()));
    }

    @ExceptionHandler(ShowNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(ShowNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(errorBody(ex.getMessage()));
    }

    @ExceptionHandler(MovieNotFoundException.class)
    public ResponseEntity<Map<String, Object>> handleMovieNotFound(MovieNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(errorBody(ex.getMessage()));
    }

    @ExceptionHandler(InvalidMovieRequestException.class)
    public ResponseEntity<Map<String, Object>> handleInvalidMovieRequest(InvalidMovieRequestException ex) {
        return ResponseEntity.badRequest()
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(errorBody(ex.getMessage()));
    }

    @ExceptionHandler(InvalidMatchRequestException.class)
    public ResponseEntity<Map<String, Object>> handleInvalidMatchRequest(InvalidMatchRequestException ex) {
        return ResponseEntity.badRequest()
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(errorBody(ex.getMessage()));
    }

    @ExceptionHandler(InvalidRatingAspectsException.class)
    public ResponseEntity<Map<String, Object>> handleInvalidRatingAspects(InvalidRatingAspectsException ex) {
        return ResponseEntity.badRequest()
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(errorBody(ex.getMessage()));
    }

    @ExceptionHandler(InvalidImportException.class)
    public ResponseEntity<Map<String, Object>> handleInvalidImport(InvalidImportException ex) {
        return ResponseEntity.badRequest()
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(errorBody(ex.getMessage()));
    }

    @ExceptionHandler(UpstreamServiceException.class)
    public ResponseEntity<Map<String, Object>> handleUpstreamFailure(UpstreamServiceException ex) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(errorBody(ex.getMessage()));
    }

    @ExceptionHandler(CandidateUnavailableException.class)
    public ResponseEntity<Map<String, String>> handleCandidateUnavailable(CandidateUnavailableException ex) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(Map.of("code", "CANDIDATE_UNAVAILABLE"));
    }

    @ExceptionHandler(MatchRateLimitException.class)
    public ResponseEntity<Map<String, String>> handleMatchCooldown(MatchRateLimitException ex) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, Long.toString(ex.retryAfterSeconds()))
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .body(Map.of("code", "MATCH_COOLDOWN"));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleMaxUpload(org.springframework.web.multipart.MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(errorBody("File too large. Increase spring.servlet.multipart.max-file-size if needed."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGeneric(Exception ex) {
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(errorBody(ex.getMessage()));
    }

    private Map<String, Object> errorBody(String message) {
        return Map.of("error", message, "timestamp", Instant.now().toString());
    }
}
