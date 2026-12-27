package com.bilet.common.internal;

import com.bilet.common.api.ApiException;
import com.bilet.common.api.ErrorCode;
import com.bilet.common.api.InvalidField;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.ConstraintViolationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSourceResolvable;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.validation.ObjectError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import tools.jackson.core.JacksonException;

@RestControllerAdvice
class ApiExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    @ExceptionHandler(ApiException.class)
    ResponseEntity<ProblemDetail> handleApiException(ApiException ex, HttpServletRequest request) {
        return ProblemResponses.fromApiException(ex, request);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ProblemDetail> handleMethodArgumentNotValid(
            MethodArgumentNotValidException ex,
            HttpServletRequest request
    ) {
        List<InvalidField> errors = new ArrayList<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            errors.add(new InvalidField(fe.getField(), safeMessage(fe.getDefaultMessage())));
        }
        for (ObjectError oe : ex.getBindingResult().getGlobalErrors()) {
            errors.add(new InvalidField(oe.getObjectName(), safeMessage(oe.getDefaultMessage())));
        }
        return validationFailed(errors, request);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    ResponseEntity<ProblemDetail> handleHandlerMethodValidation(
            HandlerMethodValidationException ex,
            HttpServletRequest request
    ) {
        List<InvalidField> errors = new ArrayList<>();
        for (ParameterValidationResult result : ex.getParameterValidationResults()) {
            if (result instanceof ParameterErrors pe) {
                for (FieldError fe : pe.getFieldErrors()) {
                    errors.add(new InvalidField(fe.getField(), safeMessage(fe.getDefaultMessage())));
                }
                for (ObjectError oe : pe.getGlobalErrors()) {
                    errors.add(new InvalidField(oe.getObjectName(), safeMessage(oe.getDefaultMessage())));
                }
            } else {
                String paramName = result.getMethodParameter().getParameterName();
                String field = paramName != null ? paramName : "parameter";
                if (result.getContainerIndex() != null) {
                    field = field + "[" + result.getContainerIndex() + "]";
                }
                for (MessageSourceResolvable resolvable : result.getResolvableErrors()) {
                    errors.add(new InvalidField(field, safeMessage(resolvable.getDefaultMessage())));
                }
            }
        }
        for (MessageSourceResolvable resolvable : ex.getCrossParameterValidationResults()) {
            errors.add(new InvalidField("request", safeMessage(resolvable.getDefaultMessage())));
        }
        return validationFailed(errors, request);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ResponseEntity<ProblemDetail> handleConstraintViolation(
            ConstraintViolationException ex,
            HttpServletRequest request
    ) {
        List<InvalidField> errors = new ArrayList<>();
        for (ConstraintViolation<?> violation : ex.getConstraintViolations()) {
            String path = violation.getPropertyPath() != null ? violation.getPropertyPath().toString() : "request";
            errors.add(new InvalidField(path.isBlank() ? "request" : path, safeMessage(violation.getMessage())));
        }
        return validationFailed(errors, request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ProblemDetail> handleMessageNotReadable(
            HttpMessageNotReadableException ex,
            HttpServletRequest request
    ) {
        InvalidField field = extractMessageNotReadableField(ex);
        return validationFailed(List.of(field), request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ProblemDetail> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex,
            HttpServletRequest request
    ) {
        String name = ex.getName() != null && !ex.getName().isBlank() ? ex.getName() : "parameter";
        return validationFailed(List.of(new InvalidField(name, "invalid value")), request);
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    ResponseEntity<ProblemDetail> handleMissingParam(
            MissingServletRequestParameterException ex,
            HttpServletRequest request
    ) {
        return validationFailed(List.of(new InvalidField(ex.getParameterName(), "required")), request);
    }

    @ExceptionHandler(MissingRequestHeaderException.class)
    ResponseEntity<ProblemDetail> handleMissingHeader(
            MissingRequestHeaderException ex,
            HttpServletRequest request
    ) {
        return validationFailed(List.of(new InvalidField(ex.getHeaderName(), "required")), request);
    }

    @ExceptionHandler(ServletRequestBindingException.class)
    ResponseEntity<ProblemDetail> handleServletBinding(
            ServletRequestBindingException ex,
            HttpServletRequest request
    ) {
        return validationFailed(List.of(new InvalidField("request", "invalid request")), request);
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    ResponseEntity<ProblemDetail> handleNotFound(Exception ex, HttpServletRequest request) {
        return ProblemResponses.build(ErrorCode.NOT_FOUND, Map.of(), null, request);
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleMethodNotAllowed(
            HttpRequestMethodNotSupportedException ex,
            HttpServletRequest request
    ) {
        return ProblemResponses.buildRaw(405, "METHOD_NOT_ALLOWED", request);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ProblemDetail> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException ex,
            HttpServletRequest request
    ) {
        return ProblemResponses.buildRaw(415, "UNSUPPORTED_MEDIA_TYPE", request);
    }

    @ExceptionHandler(HttpMediaTypeNotAcceptableException.class)
    ResponseEntity<ProblemDetail> handleNotAcceptable(
            HttpMediaTypeNotAcceptableException ex,
            HttpServletRequest request
    ) {
        return ProblemResponses.buildRaw(406, "NOT_ACCEPTABLE", request);
    }

    @ExceptionHandler({AsyncRequestTimeoutException.class, AsyncRequestNotUsableException.class})
    ResponseEntity<Void> handleAsyncClosed(Exception ex) {
        log.debug("Async request closed: {}", ex.getClass().getSimpleName());
        return null;
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> handleUnhandled(Exception ex, HttpServletRequest request) {
        if (ProblemResponses.isDatabaseBusy(ex)) {
            log.warn("Database busy: {}", ex.getClass().getSimpleName());
            return ProblemResponses.build(ErrorCode.BUSY, Map.of(), null, request);
        }
        if (ProblemResponses.isUnstorableValue(ex)) {
            return validationFailed(List.of(), request);
        }
        log.error("Unhandled exception", ex);
        return ProblemResponses.buildRaw(500, "INTERNAL_ERROR", request);
    }

    private static ResponseEntity<ProblemDetail> validationFailed(
            List<InvalidField> errors,
            HttpServletRequest request
    ) {
        List<InvalidField> payload = errors.isEmpty()
                ? List.of(new InvalidField("request", "invalid"))
                : List.copyOf(errors);
        return ProblemResponses.build(ErrorCode.VALIDATION_FAILED, Map.of("errors", payload), null, request);
    }

    private static InvalidField extractMessageNotReadableField(HttpMessageNotReadableException ex) {
        Throwable cur = ex;
        int depth = 0;
        while (cur != null && depth++ < 20) {
            if (cur instanceof JacksonException je && je.getPath() != null && !je.getPath().isEmpty()) {
                return new InvalidField(formatJacksonPath(je.getPath()), "invalid value");
            }
            cur = cur.getCause();
        }
        return new InvalidField("body", "malformed request body");
    }

    private static String formatJacksonPath(List<JacksonException.Reference> path) {
        StringBuilder sb = new StringBuilder();
        for (JacksonException.Reference ref : path) {
            if (ref.getPropertyName() != null) {
                if (!sb.isEmpty()) {
                    sb.append('.');
                }
                sb.append(ref.getPropertyName());
            } else if (ref.getIndex() >= 0) {
                sb.append('[').append(ref.getIndex()).append(']');
            }
        }
        return sb.isEmpty() ? "body" : sb.toString();
    }

    private static String safeMessage(String message) {
        return (message == null || message.isBlank()) ? "invalid" : message;
    }
}
