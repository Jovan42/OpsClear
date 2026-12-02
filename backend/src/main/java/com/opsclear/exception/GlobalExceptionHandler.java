package com.opsclear.exception;

import io.sentry.Sentry;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.util.DisconnectedClientHelper;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(ForbiddenException.class)
    public ResponseEntity<ErrorResponse> handleForbidden(ForbiddenException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ErrorResponse.of("Forbidden", ex.getMessage()));
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<ErrorResponse> handleConflict(ConflictException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ErrorResponse.of("Conflict", ex.getMessage()));
    }

    @ExceptionHandler(NotFoundException.class)
    public ResponseEntity<ErrorResponse> handleNotFound(NotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ErrorResponse.of("Not Found", ex.getMessage()));
    }

    @ExceptionHandler(BadRequestException.class)
    public ResponseEntity<ErrorResponse> handleBadRequest(BadRequestException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("Bad Request", ex.getMessage()));
    }

    @ExceptionHandler(TooManyRequestsException.class)
    public ResponseEntity<ErrorResponse> handleTooManyRequests(TooManyRequestsException ex) {
        // Same shape as the ADR-0058 rate-limit responses: 429, Retry-After in seconds, standard JSON body
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
                .body(ErrorResponse.of("Too Many Requests", ex.getMessage()));
    }

    @ExceptionHandler(OrgLockedException.class)
    public ResponseEntity<ErrorResponse> handleOrgLocked(OrgLockedException ex) {
        // ADR-0067: the frontend shows the paywall on this error name
        return ResponseEntity.status(HttpStatus.PAYMENT_REQUIRED)
                .body(ErrorResponse.of("OrgLocked", ex.getMessage()));
    }

    @ExceptionHandler(PlanLimitReachedException.class)
    public ResponseEntity<ErrorResponse> handlePlanLimitReached(PlanLimitReachedException ex) {
        // ADR-0067: the frontend shows the upgrade message on this error name
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(ErrorResponse.of("PlanLimitReached", ex.getMessage()));
    }

    @ExceptionHandler(PaddleSyncException.class)
    public ResponseEntity<ErrorResponse> handlePaddleSync(PaddleSyncException ex) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(ErrorResponse.of("Bad Gateway", ex.getMessage()));
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<ErrorResponse> handleConstraintViolation(ConstraintViolationException ex) {
        String message = ex.getConstraintViolations().stream()
                .map(v -> v.getPropertyPath() + ": " + v.getMessage())
                .reduce((a, b) -> a + "; " + b)
                .orElse("Validation failed");

        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("Validation Error", message));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage())
                .reduce((a, b) -> a + "; " + b)
                .orElse("Validation failed");

        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("Validation Error", message));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResourceFound(NoResourceFoundException ex) {
        // Thrown for any request path that matches no @RequestMapping and isn't a
        // static resource either — i.e. a genuinely unmapped route (typo, deprecated
        // endpoint, deliberately-nonexistent path). Without this handler it fell
        // through to the generic 500 catch-all below, turning an entirely ordinary
        // "bad URL" into a scary Internal Server Error.
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ErrorResponse.of("Not Found", "No such endpoint"));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        // A known path called with a method it doesn't support, e.g. POST on the removed org direct add (JOB-402).
        // Without this handler it fell through to the generic 500 catch-all below.
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .headers(headers -> headers.setAllow(ex.getSupportedHttpMethods()))
                .body(ErrorResponse.of("Method Not Allowed", "Method not supported for this endpoint"));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ErrorResponse> handleMalformedRequest(HttpMessageNotReadableException ex) {
        // Covers malformed JSON and, notably, an enum field (e.g. job type color)
        // given a value outside its fixed set — Jackson fails during deserialization,
        // before @Valid ever runs, so this would otherwise fall through to the
        // generic 500 handler below despite being a client error.
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("Bad Request", "Malformed request body"));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        // A query or path parameter that can't be converted to its declared type (e.g. ?weeks=abc
        // or ?memberId=not-a-uuid) is a client error, not a 500.
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ErrorResponse.of("Bad Request", "Invalid value for parameter '" + ex.getName() + "'"));
    }

    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public void handleAsyncRequestTimeout(AsyncRequestTimeoutException ex) {
        // The notification SSE stream (the only async endpoint) reached its 30-minute timeout. That's its normal end:
        // the response is already committed as text/event-stream, so write nothing and let the stream close. Without
        // this handler the catch-all below logged an error and tried to write a JSON 500 into the stream.
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGeneric(Exception ex, HttpServletResponse response) {
        // A client that went away (broken pipe, typically on the notification SSE stream) is not a server error.
        boolean clientGone = DisconnectedClientHelper.isClientDisconnectedException(ex);
        if (clientGone) {
            log.debug("Client went away: {}", ex.getMessage());
        } else {
            log.error("Unexpected error: {}", ex.getMessage(), ex);
            // The only handler that reports to Sentry (ADR-0065): the mapped 4xx above are not errors.
            Sentry.captureException(ex);
        }
        // Nothing can be written to a gone client, and a JSON body can't go into a committed response or an SSE
        // stream (no converter for text/event-stream), so write nothing and let the request end.
        boolean eventStream =
                StringUtils.startsWithIgnoreCase(response.getContentType(), MediaType.TEXT_EVENT_STREAM_VALUE);
        if (clientGone || response.isCommitted() || eventStream) {
            return null;
        }
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(ErrorResponse.of("Internal Server Error", "An unexpected error occurred"));
    }
}
