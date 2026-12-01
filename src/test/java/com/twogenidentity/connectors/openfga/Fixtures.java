package com.twogenidentity.connectors.openfga;

import com.twogenidentity.connectors.openfga.mapping.OpenFgaMapping;
import dev.openfga.sdk.api.client.JsonSerializer;
import dev.openfga.sdk.api.model.AuthorizationModel;
import dev.openfga.sdk.api.model.WriteAuthorizationModelRequest;
import org.identityconnectors.framework.common.objects.ConnectorObjectIdentification;
import org.identityconnectors.framework.common.objects.ConnectorObjectReference;
import org.identityconnectors.framework.common.objects.Name;
import org.identityconnectors.framework.common.objects.ObjectClass;
import org.identityconnectors.framework.common.objects.Uid;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Shared test data: the repository's reference model (config/openfga/model.json) and helpers to build configurations and references. */
public final class Fixtures {

    public static final ObjectClass USER = new ObjectClass(OpenFgaMapping.USER);
    public static final ObjectClass ROLE = new ObjectClass(OpenFgaMapping.ROLE);
    public static final ObjectClass GROUP = new ObjectClass(OpenFgaMapping.GROUP);
    public static final ObjectClass ORGANIZATION = new ObjectClass(OpenFgaMapping.ORGANIZATION);

    private Fixtures() {
    }

    public static String modelJson() throws Exception {
        return Files.readString(Path.of("config/openfga/model.json"));
    }

    /** The reference model, as OpenFGA returns it. */
    public static AuthorizationModel model() throws Exception {
        return JsonSerializer.createDefault().readValue(modelJson(), AuthorizationModel.class);
    }

    /** The reference model, as a request to write it to a store. */
    public static WriteAuthorizationModelRequest modelRequest() throws Exception {
        return JsonSerializer.createDefault().readValue(modelJson(), WriteAuthorizationModelRequest.class);
    }

    /** A valid configuration with every default. */
    public static OpenFgaConfiguration config() {
        OpenFgaConfiguration config = new OpenFgaConfiguration();
        config.setApiUrl("http://localhost:8080");
        config.setStoreName("midpoint");
        return config;
    }

    public static ConnectorObjectReference ref(ObjectClass objectClass, String id) {
        return new ConnectorObjectReference(new ConnectorObjectIdentification(objectClass, Set.of(new Uid(id), new Name(id))));
    }

    /** A reference identified by __NAME__ only, as midPoint may send it for a new object. */
    public static ConnectorObjectReference refByName(ObjectClass objectClass, String id) {
        return new ConnectorObjectReference(new ConnectorObjectIdentification(objectClass, Set.of(new Name(id))));
    }
}
