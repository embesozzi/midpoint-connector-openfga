package com.twogenidentity.connectors.openfga.client;

import com.twogenidentity.connectors.openfga.Fixtures;
import dev.openfga.sdk.errors.FgaApiAuthenticationError;
import dev.openfga.sdk.errors.FgaApiInternalError;
import dev.openfga.sdk.errors.FgaApiNotFoundError;
import dev.openfga.sdk.errors.FgaApiRateLimitExceededError;
import dev.openfga.sdk.errors.FgaApiValidationError;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;
import org.identityconnectors.framework.common.exceptions.ConnectionFailedException;
import org.identityconnectors.framework.common.exceptions.ConnectorException;
import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.exceptions.OperationTimeoutException;
import org.identityconnectors.framework.common.exceptions.PermissionDeniedException;
import org.identityconnectors.framework.common.exceptions.RetryableException;
import org.junit.jupiter.api.Test;

import java.net.ConnectException;
import java.net.http.HttpHeaders;
import java.net.http.HttpTimeoutException;
import java.util.Map;
import java.util.concurrent.ExecutionException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenFgaErrorsTest {

    private static final HttpHeaders HEADERS = HttpHeaders.of(Map.of(), (a, b) -> true);

    private static RuntimeException map(Throwable cause) {
        // SDK futures fail with an ExecutionException around the SDK error
        return OpenFgaErrors.map("write tuples", new ExecutionException(cause));
    }

    @Test
    void validationErrorIsAnInvalidValue() {
        RuntimeException e = map(new FgaApiValidationError("write", null, 400, HEADERS,
                "{\"code\":\"validation_error\",\"message\":\"type 'rol' not found\"}"));
        assertInstanceOf(InvalidAttributeValueException.class, e);
        assertTrue(e.getMessage().startsWith("OpenFGA write tuples failed: HTTP 400"), e.getMessage());
        assertTrue(e.getMessage().contains("type 'rol' not found"), e.getMessage());
    }

    @Test
    void authenticationErrorIsPermissionDenied() {
        assertInstanceOf(PermissionDeniedException.class, map(new FgaApiAuthenticationError("write", null, 401, HEADERS, "")));
    }

    @Test
    void notFoundIsAConfigurationError() {
        assertInstanceOf(ConfigurationException.class, map(new FgaApiNotFoundError("write", null, 404, HEADERS, "")));
    }

    @Test
    void rateLimitAndServerErrorsAreRetryable() {
        assertInstanceOf(RetryableException.class, map(new FgaApiRateLimitExceededError("write", null, 429, HEADERS, "")));
        assertInstanceOf(RetryableException.class, map(new FgaApiInternalError("write", null, 503, HEADERS, "")));
    }

    @Test
    void networkErrors() {
        assertInstanceOf(ConnectionFailedException.class, map(new ConnectException("Connection refused")));
        assertInstanceOf(OperationTimeoutException.class, map(new HttpTimeoutException("request timed out")));
    }

    @Test
    void connectorExceptionsPassThrough() {
        ConfigurationException original = new ConfigurationException("no store");
        assertSame(original, map(original));
    }

    @Test
    void anythingElseIsAConnectorException() {
        RuntimeException e = map(new IllegalStateException("boom"));
        assertEquals(ConnectorException.class, e.getClass());
        assertTrue(e.getMessage().contains("IllegalStateException: boom"));
    }
}
