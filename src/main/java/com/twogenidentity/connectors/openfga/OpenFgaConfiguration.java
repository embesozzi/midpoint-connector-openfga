package com.twogenidentity.connectors.openfga;

import com.twogenidentity.connectors.openfga.config.CredentialsMethod;
import org.identityconnectors.common.StringUtil;
import org.identityconnectors.common.security.GuardedString;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;
import org.identityconnectors.framework.spi.AbstractConfiguration;
import org.identityconnectors.framework.spi.ConfigurationProperty;

import java.net.URI;

/**
 * Connection, authentication and model mapping settings of the OpenFGA connector.
 * <p>
 * The type and relation names default to the reference authorization model (model.dsl). Change them when your
 * model names things differently; {@code test()} checks every one of them against the store's model.
 * Secrets are {@link GuardedString}s, so midPoint stores them encrypted. Validation messages name the setting,
 * never its value.
 */
public class OpenFgaConfiguration extends AbstractConfiguration {

    public static final int OPENFGA_MAX_TUPLES_PER_WRITE = 100;

    // Connection
    private String apiUrl;
    private String storeId;
    private String storeName;
    private String authorizationModelId;
    private int connectTimeoutSeconds = 10;
    private int readTimeoutSeconds = 30;
    private int maxTuplesPerWrite = OPENFGA_MAX_TUPLES_PER_WRITE;
    private boolean allowFullSearch = false;

    // Authentication
    private String credentialsMethod = CredentialsMethod.NONE.value();
    private GuardedString apiToken;
    private String clientId;
    private GuardedString clientSecret;
    private String apiTokenIssuer;
    private String apiAudience;
    private String scopes;

    // OpenFGA type names
    private String userType = "user";
    private String roleType = "role";
    private String groupType = "group";
    private String organizationType = "organization";

    // OpenFGA relation names
    private String userRolesRelation = "assignee";
    private String userGroupsRelation = "assignee";
    private String userOrganizationsRelation = "member";
    private String roleParentRolesRelation = "parent";
    private String roleGroupsRelation = "parent_group";
    // Optional: empty means accounts have no managedOrganizations reference
    private String userManagedOrganizationsRelation;

    @Override
    public void validate() {
        required(apiUrl, "apiUrl");
        try {
            URI uri = URI.create(apiUrl.trim());
            if (uri.getScheme() == null || uri.getHost() == null
                    || !(uri.getScheme().equalsIgnoreCase("http") || uri.getScheme().equalsIgnoreCase("https"))) {
                throw new ConfigurationException("apiUrl must be an http or https URL");
            }
        } catch (IllegalArgumentException e) {
            throw new ConfigurationException("apiUrl is not a valid URL");
        }

        if (StringUtil.isBlank(storeId) && StringUtil.isBlank(storeName)) {
            throw new ConfigurationException("Set storeId or storeName");
        }
        if (StringUtil.isNotBlank(storeId) && StringUtil.isNotBlank(storeName)) {
            throw new ConfigurationException("Set storeId or storeName, not both");
        }

        if (connectTimeoutSeconds < 1) {
            throw new ConfigurationException("connectTimeoutSeconds must be at least 1");
        }
        if (readTimeoutSeconds < 1) {
            throw new ConfigurationException("readTimeoutSeconds must be at least 1");
        }
        if (maxTuplesPerWrite < 1 || maxTuplesPerWrite > OPENFGA_MAX_TUPLES_PER_WRITE) {
            throw new ConfigurationException("maxTuplesPerWrite must be between 1 and " + OPENFGA_MAX_TUPLES_PER_WRITE);
        }

        CredentialsMethod method = CredentialsMethod.parse(credentialsMethod);
        if (method == CredentialsMethod.API_TOKEN) {
            required(apiToken, "apiToken", method);
        } else if (method == CredentialsMethod.CLIENT_CREDENTIALS) {
            required(clientId, "clientId", method);
            required(clientSecret, "clientSecret", method);
            required(apiTokenIssuer, "apiTokenIssuer", method);
        }

        for (String[] name : new String[][]{
                {userType, "userType"}, {roleType, "roleType"}, {groupType, "groupType"},
                {organizationType, "organizationType"}, {userRolesRelation, "userRolesRelation"},
                {userGroupsRelation, "userGroupsRelation"}, {userOrganizationsRelation, "userOrganizationsRelation"},
                {roleParentRolesRelation, "roleParentRolesRelation"}, {roleGroupsRelation, "roleGroupsRelation"}}) {
            required(name[0], name[1]);
            checkName(name[0], name[1]);
        }

        if (StringUtil.isNotBlank(userManagedOrganizationsRelation)) {
            checkName(userManagedOrganizationsRelation, "userManagedOrganizationsRelation");
            // Two references with the same tuple shape could not be told apart when reading tuples
            if (userManagedOrganizationsRelation.trim().equals(userOrganizationsRelation.trim())) {
                throw new ConfigurationException(
                        "userManagedOrganizationsRelation must differ from userOrganizationsRelation");
            }
        }
    }

    private static void checkName(String value, String property) {
        if (!value.trim().matches("[^:#@\\s]+")) {
            throw new ConfigurationException(property + " must not contain ':', '#', '@' or spaces");
        }
    }

    private static void required(String value, String property) {
        if (StringUtil.isBlank(value)) {
            throw new ConfigurationException("Missing setting " + property);
        }
    }

    private static void required(Object value, String property, CredentialsMethod method) {
        if (value == null || (value instanceof String s && StringUtil.isBlank(s))) {
            throw new ConfigurationException("Missing setting " + property + ", required by credentialsMethod " + method.value());
        }
    }

    // Connection

    @ConfigurationProperty(order = 1, required = true,
            displayMessageKey = "apiUrl.display", helpMessageKey = "apiUrl.help")
    public String getApiUrl() {
        return apiUrl;
    }

    public void setApiUrl(String apiUrl) {
        this.apiUrl = apiUrl;
    }

    @ConfigurationProperty(order = 2, displayMessageKey = "storeId.display", helpMessageKey = "storeId.help")
    public String getStoreId() {
        return storeId;
    }

    public void setStoreId(String storeId) {
        this.storeId = storeId;
    }

    @ConfigurationProperty(order = 3, displayMessageKey = "storeName.display", helpMessageKey = "storeName.help")
    public String getStoreName() {
        return storeName;
    }

    public void setStoreName(String storeName) {
        this.storeName = storeName;
    }

    @ConfigurationProperty(order = 4,
            displayMessageKey = "authorizationModelId.display", helpMessageKey = "authorizationModelId.help")
    public String getAuthorizationModelId() {
        return authorizationModelId;
    }

    public void setAuthorizationModelId(String authorizationModelId) {
        this.authorizationModelId = authorizationModelId;
    }

    @ConfigurationProperty(order = 5,
            displayMessageKey = "connectTimeoutSeconds.display", helpMessageKey = "connectTimeoutSeconds.help")
    public int getConnectTimeoutSeconds() {
        return connectTimeoutSeconds;
    }

    public void setConnectTimeoutSeconds(int connectTimeoutSeconds) {
        this.connectTimeoutSeconds = connectTimeoutSeconds;
    }

    @ConfigurationProperty(order = 6,
            displayMessageKey = "readTimeoutSeconds.display", helpMessageKey = "readTimeoutSeconds.help")
    public int getReadTimeoutSeconds() {
        return readTimeoutSeconds;
    }

    public void setReadTimeoutSeconds(int readTimeoutSeconds) {
        this.readTimeoutSeconds = readTimeoutSeconds;
    }

    @ConfigurationProperty(order = 7,
            displayMessageKey = "maxTuplesPerWrite.display", helpMessageKey = "maxTuplesPerWrite.help")
    public int getMaxTuplesPerWrite() {
        return maxTuplesPerWrite;
    }

    public void setMaxTuplesPerWrite(int maxTuplesPerWrite) {
        this.maxTuplesPerWrite = maxTuplesPerWrite;
    }

    /**
     * Whether a search without a filter (list all objects of a class) is allowed. OpenFGA cannot list the objects of
     * a type, so such a search reads every tuple of the store; it is refused unless this is true.
     */
    @ConfigurationProperty(order = 8,
            displayMessageKey = "allowFullSearch.display", helpMessageKey = "allowFullSearch.help")
    public boolean isAllowFullSearch() {
        return allowFullSearch;
    }

    public void setAllowFullSearch(boolean allowFullSearch) {
        this.allowFullSearch = allowFullSearch;
    }

    // Authentication

    @ConfigurationProperty(order = 10,
            displayMessageKey = "credentialsMethod.display", helpMessageKey = "credentialsMethod.help")
    public String getCredentialsMethod() {
        return credentialsMethod;
    }

    public void setCredentialsMethod(String credentialsMethod) {
        this.credentialsMethod = credentialsMethod;
    }

    @ConfigurationProperty(order = 11, confidential = true,
            displayMessageKey = "apiToken.display", helpMessageKey = "apiToken.help")
    public GuardedString getApiToken() {
        return apiToken;
    }

    public void setApiToken(GuardedString apiToken) {
        this.apiToken = apiToken;
    }

    @ConfigurationProperty(order = 12, displayMessageKey = "clientId.display", helpMessageKey = "clientId.help")
    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    @ConfigurationProperty(order = 13, confidential = true,
            displayMessageKey = "clientSecret.display", helpMessageKey = "clientSecret.help")
    public GuardedString getClientSecret() {
        return clientSecret;
    }

    public void setClientSecret(GuardedString clientSecret) {
        this.clientSecret = clientSecret;
    }

    @ConfigurationProperty(order = 14,
            displayMessageKey = "apiTokenIssuer.display", helpMessageKey = "apiTokenIssuer.help")
    public String getApiTokenIssuer() {
        return apiTokenIssuer;
    }

    public void setApiTokenIssuer(String apiTokenIssuer) {
        this.apiTokenIssuer = apiTokenIssuer;
    }

    @ConfigurationProperty(order = 15, displayMessageKey = "apiAudience.display", helpMessageKey = "apiAudience.help")
    public String getApiAudience() {
        return apiAudience;
    }

    public void setApiAudience(String apiAudience) {
        this.apiAudience = apiAudience;
    }

    @ConfigurationProperty(order = 16, displayMessageKey = "scopes.display", helpMessageKey = "scopes.help")
    public String getScopes() {
        return scopes;
    }

    public void setScopes(String scopes) {
        this.scopes = scopes;
    }

    // OpenFGA type names

    @ConfigurationProperty(order = 20, displayMessageKey = "userType.display", helpMessageKey = "userType.help")
    public String getUserType() {
        return userType;
    }

    public void setUserType(String userType) {
        this.userType = userType;
    }

    @ConfigurationProperty(order = 21, displayMessageKey = "roleType.display", helpMessageKey = "roleType.help")
    public String getRoleType() {
        return roleType;
    }

    public void setRoleType(String roleType) {
        this.roleType = roleType;
    }

    @ConfigurationProperty(order = 22, displayMessageKey = "groupType.display", helpMessageKey = "groupType.help")
    public String getGroupType() {
        return groupType;
    }

    public void setGroupType(String groupType) {
        this.groupType = groupType;
    }

    @ConfigurationProperty(order = 23,
            displayMessageKey = "organizationType.display", helpMessageKey = "organizationType.help")
    public String getOrganizationType() {
        return organizationType;
    }

    public void setOrganizationType(String organizationType) {
        this.organizationType = organizationType;
    }

    // OpenFGA relation names

    @ConfigurationProperty(order = 30,
            displayMessageKey = "userRolesRelation.display", helpMessageKey = "userRolesRelation.help")
    public String getUserRolesRelation() {
        return userRolesRelation;
    }

    public void setUserRolesRelation(String userRolesRelation) {
        this.userRolesRelation = userRolesRelation;
    }

    @ConfigurationProperty(order = 31,
            displayMessageKey = "userGroupsRelation.display", helpMessageKey = "userGroupsRelation.help")
    public String getUserGroupsRelation() {
        return userGroupsRelation;
    }

    public void setUserGroupsRelation(String userGroupsRelation) {
        this.userGroupsRelation = userGroupsRelation;
    }

    @ConfigurationProperty(order = 32,
            displayMessageKey = "userOrganizationsRelation.display", helpMessageKey = "userOrganizationsRelation.help")
    public String getUserOrganizationsRelation() {
        return userOrganizationsRelation;
    }

    public void setUserOrganizationsRelation(String userOrganizationsRelation) {
        this.userOrganizationsRelation = userOrganizationsRelation;
    }

    @ConfigurationProperty(order = 33,
            displayMessageKey = "roleParentRolesRelation.display", helpMessageKey = "roleParentRolesRelation.help")
    public String getRoleParentRolesRelation() {
        return roleParentRolesRelation;
    }

    public void setRoleParentRolesRelation(String roleParentRolesRelation) {
        this.roleParentRolesRelation = roleParentRolesRelation;
    }

    @ConfigurationProperty(order = 34,
            displayMessageKey = "roleGroupsRelation.display", helpMessageKey = "roleGroupsRelation.help")
    public String getRoleGroupsRelation() {
        return roleGroupsRelation;
    }

    public void setRoleGroupsRelation(String roleGroupsRelation) {
        this.roleGroupsRelation = roleGroupsRelation;
    }

    @ConfigurationProperty(order = 35,
            displayMessageKey = "userManagedOrganizationsRelation.display",
            helpMessageKey = "userManagedOrganizationsRelation.help")
    public String getUserManagedOrganizationsRelation() {
        return userManagedOrganizationsRelation;
    }

    public void setUserManagedOrganizationsRelation(String userManagedOrganizationsRelation) {
        this.userManagedOrganizationsRelation = userManagedOrganizationsRelation;
    }
}
