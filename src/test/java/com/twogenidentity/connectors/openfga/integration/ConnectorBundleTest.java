package com.twogenidentity.connectors.openfga.integration;

import com.twogenidentity.connectors.openfga.OpenFgaConnector;
import org.identityconnectors.framework.api.APIConfiguration;
import org.identityconnectors.framework.api.ConfigurationProperties;
import org.identityconnectors.framework.api.ConnectorFacade;
import org.identityconnectors.framework.api.ConnectorFacadeFactory;
import org.identityconnectors.framework.api.ConnectorInfo;
import org.identityconnectors.framework.api.ConnectorInfoManager;
import org.identityconnectors.framework.api.ConnectorInfoManagerFactory;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.net.URL;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loads the packaged connector bundle (target/connector-openfga-*.jar) with ConnId's bundle class loader, as midPoint
 * does: checks the manifest, the configuration properties and that the connector can be instantiated from it.
 */
class ConnectorBundleTest {

    private static File bundle() {
        File[] jars = new File("target").listFiles((dir, name) -> name.matches("connector-openfga-.*\\.jar"));
        assertNotNull(jars);
        assertEquals(1, jars.length, "expected one connector bundle in target/");
        return jars[0];
    }

    @Test
    void bundleLoadsLikeInMidPoint() throws Exception {
        URL url = bundle().toURI().toURL();
        ConnectorInfoManager manager = ConnectorInfoManagerFactory.getInstance().getLocalManager(url);
        List<ConnectorInfo> infos = manager.getConnectorInfos();
        assertEquals(1, infos.size());

        ConnectorInfo info = infos.get(0);
        assertEquals("com.twogenidentity.connector-openfga", info.getConnectorKey().getBundleName());
        assertEquals(OpenFgaConnector.class.getName(), info.getConnectorKey().getConnectorName());
        assertEquals("OpenFGA Connector", info.getConnectorDisplayName());

        APIConfiguration api = info.createDefaultAPIConfiguration();
        ConfigurationProperties properties = api.getConfigurationProperties();
        assertTrue(properties.getPropertyNames().containsAll(List.of("apiUrl", "storeId", "storeName",
                "authorizationModelId", "credentialsMethod", "apiToken", "clientSecret", "userRolesRelation")));
        assertTrue(properties.getProperty("apiToken").isConfidential());
        assertTrue(properties.getProperty("clientSecret").isConfidential());
        assertEquals("API URL", properties.getProperty("apiUrl").getDisplayName(null));

        // Instantiates the connector from the bundle, which builds the OpenFGA client (the SDK is packaged in lib/)
        properties.setPropertyValue("apiUrl", "http://localhost:1");
        properties.setPropertyValue("storeName", "midpoint");
        ConnectorFacade facade = ConnectorFacadeFactory.getInstance().newInstance(api);
        assertNotNull(facade.schema().findObjectClassInfo("user"));

        properties.setPropertyValue("storeName", null);
        assertThrows(ConfigurationException.class, () -> ConnectorFacadeFactory.getInstance().newInstance(api).validate());
    }
}
