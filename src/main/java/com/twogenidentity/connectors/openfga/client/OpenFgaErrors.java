package com.twogenidentity.connectors.openfga.client;

import dev.openfga.sdk.errors.FgaApiAuthenticationError;
import dev.openfga.sdk.errors.FgaApiInternalError;
import dev.openfga.sdk.errors.FgaApiNotFoundError;
import dev.openfga.sdk.errors.FgaApiRateLimitExceededError;
import dev.openfga.sdk.errors.FgaApiValidationError;
import dev.openfga.sdk.errors.FgaError;
import dev.openfga.sdk.errors.FgaInvalidParameterException;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;
import org.identityconnectors.framework.common.exceptions.ConnectionFailedException;
import org.identityconnectors.framework.common.exceptions.ConnectorException;
import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.exceptions.OperationTimeoutException;
import org.identityconnectors.framework.common.exceptions.PermissionDeniedException;
import org.identityconnectors.framework.common.exceptions.RetryableException;

import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * Maps OpenFGA SDK errors to ConnId exceptions, so midPoint can tell a bad value from a bad configuration from a
 * temporary failure. Nothing is swallowed. Messages carry OpenFGA's error code and message, never credentials.
 */
public final class OpenFgaErrors {

    private OpenFgaErrors() {
    }

    public static RuntimeException map(String operation, Throwable error) {
        Throwable cause = unwrap(error);
        String message = "OpenFGA " + operation + " failed: " + describe(cause);

        if (cause instanceof ConnectorException connectorException) {
            return connectorException;
        }
        if (cause instanceof FgaApiValidationError) {
            return new InvalidAttributeValueException(message, cause);
        }
        if (cause instanceof FgaApiAuthenticationError) {
            return new PermissionDeniedException(message, cause);
        }
        if (cause instanceof FgaApiNotFoundError) {
            return new ConfigurationException(message, cause);
        }
        if (cause instanceof FgaApiRateLimitExceededError || cause instanceof FgaApiInternalError) {
            return RetryableException.wrap(message, cause);
        }
        if (cause instanceof HttpConnectTimeoutException || cause instanceof ConnectException) {
            return new ConnectionFailedException(message, cause);
        }
        if (cause instanceof HttpTimeoutException) {
            return new OperationTimeoutException(message, cause);
        }
        if (cause instanceof FgaInvalidParameterException) {
            return new ConfigurationException(message, cause);
        }
        if (cause instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            return new ConnectorException("OpenFGA " + operation + " was interrupted", cause);
        }
        return new ConnectorException(message, cause);
    }

    private static Throwable unwrap(Throwable error) {
        Throwable cause = error;
        while ((cause instanceof ExecutionException || cause instanceof CompletionException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause;
    }

    private static String describe(Throwable cause) {
        if (cause instanceof FgaError fgaError) {
            StringBuilder sb = new StringBuilder("HTTP ").append(fgaError.getStatusCode());
            if (fgaError.getApiErrorCode() != null) {
                sb.append(' ').append(fgaError.getApiErrorCode());
            }
            if (fgaError.getApiErrorMessage() != null) {
                sb.append(": ").append(fgaError.getApiErrorMessage());
            } else if (fgaError.getResponseData() != null && !fgaError.getResponseData().isBlank()) {
                String body = fgaError.getResponseData().strip();
                sb.append(": ").append(body.length() > 300 ? body.substring(0, 300) + "..." : body);
            }
            return sb.toString();
        }
        return cause.getClass().getSimpleName() + (cause.getMessage() != null ? ": " + cause.getMessage() : "");
    }
}
