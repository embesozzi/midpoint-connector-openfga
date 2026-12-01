package com.twogenidentity.connectors.openfga.config;

import org.identityconnectors.common.StringUtil;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;

/** How the connector authenticates to OpenFGA. */
public enum CredentialsMethod {
    /** No credentials. */
    NONE("none"),
    /** A pre-shared key, sent as a bearer token. */
    API_TOKEN("api_token"),
    /** An OAuth 2.0 access token obtained with the client credentials grant. */
    CLIENT_CREDENTIALS("client_credentials");

    private final String value;

    CredentialsMethod(String value) {
        this.value = value;
    }

    public String value() {
        return value;
    }

    /** Blank means {@link #NONE}. */
    public static CredentialsMethod parse(String value) {
        if (StringUtil.isBlank(value)) {
            return NONE;
        }
        for (CredentialsMethod method : values()) {
            if (method.value.equalsIgnoreCase(value.trim())) {
                return method;
            }
        }
        throw new ConfigurationException("Invalid credentialsMethod: use none, api_token or client_credentials");
    }
}
