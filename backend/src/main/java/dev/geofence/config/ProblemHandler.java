package dev.geofence.config;

import dev.geofence.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.net.URI;

/**
 * application/problem+json (RFC 9457) with a code from the catalogue. Never a stack trace, SQL
 * or internal name in a response: unexpected errors are logged with their stack trace and the
 * client only gets INTERNAL_ERROR and the request id.
 */
@RestControllerAdvice
public class ProblemHandler {

    private static final Logger log = LoggerFactory.getLogger(ProblemHandler.class);
    private static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;

    public static ProblemDetail problem(HttpStatus status, String code, String detail, String instance) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(status, detail);
        p.setType(URI.create("about:blank"));
        p.setTitle(status.getReasonPhrase());
        p.setProperty("code", code);
        if (instance != null) p.setInstance(URI.create(instance.replace(" ", "%20")));
        String requestId = RequestIdFilter.currentRequestId();
        if (requestId != null) p.setProperty("requestId", requestId);
        return p;
    }

    private static ResponseEntity<ProblemDetail> respond(HttpStatus status, String code, String detail, HttpServletRequest req) {
        return ResponseEntity.status(status).contentType(PROBLEM).body(problem(status, code, detail, req.getRequestURI()));
    }

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> api(ApiException e, HttpServletRequest req) {
        return respond(e.status(), e.code(), e.getMessage(), req);
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    ResponseEntity<ProblemDetail> badRequest(Exception e, HttpServletRequest req) {
        String detail = e instanceof MissingServletRequestParameterException m
                ? m.getParameterName() + " is required"
                : e instanceof MethodArgumentTypeMismatchException t
                ? t.getName() + " has an invalid value"
                : "the request body is not valid";
        return respond(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", detail, req);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemDetail> mediaType(HttpMediaTypeNotSupportedException e, HttpServletRequest req) {
        return respond(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE", "unsupported Content-Type", req);
    }

    @ExceptionHandler({NoResourceFoundException.class, HttpRequestMethodNotSupportedException.class})
    ResponseEntity<ProblemDetail> notFound(Exception e, HttpServletRequest req) {
        return respond(HttpStatus.NOT_FOUND, "NOT_FOUND", "no such resource", req);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> unexpected(Exception e, HttpServletRequest req) {
        log.error("Unexpected error", e);
        return respond(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "unexpected error; quote the request id when reporting it", req);
    }
}
