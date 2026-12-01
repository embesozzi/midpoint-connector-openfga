package com.twogenidentity.connectors.openfga.client;

import com.twogenidentity.connectors.openfga.Fixtures;
import com.twogenidentity.connectors.openfga.OpenFgaConfiguration;
import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.client.model.ClientWriteRequest;
import dev.openfga.sdk.api.client.model.ClientWriteResponse;
import dev.openfga.sdk.api.configuration.ClientWriteOptions;
import dev.openfga.sdk.api.configuration.CredentialsMethod;
import dev.openfga.sdk.api.model.TupleKey;
import dev.openfga.sdk.api.model.WriteRequestDeletes;
import dev.openfga.sdk.api.model.WriteRequestWrites;
import dev.openfga.sdk.errors.FgaApiValidationError;
import org.identityconnectors.common.security.GuardedString;
import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.http.HttpHeaders;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OpenFgaServiceTest {

    private static List<TupleKey> tuples(String prefix, int count) {
        return IntStream.range(0, count)
                .mapToObj(i -> new TupleKey().user("user:" + prefix + i).relation("assignee")._object("role:r"))
                .toList();
    }

    @Test
    void writesAreIdempotentAndAtomicUpToTheLimit() throws Exception {
        OpenFgaClient client = mock(OpenFgaClient.class);
        when(client.write(any(), any())).thenReturn(CompletableFuture.completedFuture(mock(ClientWriteResponse.class)));
        OpenFgaService service = new OpenFgaService(Fixtures.config(), client);

        service.write(tuples("w", 60), tuples("d", 40));

        ArgumentCaptor<ClientWriteRequest> request = ArgumentCaptor.forClass(ClientWriteRequest.class);
        ArgumentCaptor<ClientWriteOptions> options = ArgumentCaptor.forClass(ClientWriteOptions.class);
        verify(client, times(1)).write(request.capture(), options.capture());
        assertEquals(60, request.getValue().getWrites().size());
        assertEquals(40, request.getValue().getDeletes().size());
        assertEquals(WriteRequestWrites.OnDuplicateEnum.IGNORE, options.getValue().getOnDuplicate());
        assertEquals(WriteRequestDeletes.OnMissingEnum.IGNORE, options.getValue().getOnMissing());
        assertEquals(true, options.getValue().isTransactionsEnabled());
    }

    @Test
    void largerChangesAreSentInChunks() throws Exception {
        OpenFgaClient client = mock(OpenFgaClient.class);
        when(client.write(any(), any())).thenReturn(CompletableFuture.completedFuture(mock(ClientWriteResponse.class)));
        OpenFgaConfiguration config = Fixtures.config();
        config.setMaxTuplesPerWrite(50);
        OpenFgaService service = new OpenFgaService(config, client);

        service.write(tuples("w", 120), tuples("d", 10));

        ArgumentCaptor<ClientWriteRequest> request = ArgumentCaptor.forClass(ClientWriteRequest.class);
        verify(client, times(3)).write(request.capture(), any());
        List<ClientWriteRequest> chunks = request.getAllValues();
        assertEquals(50, chunks.get(0).getWrites().size());
        assertNull(chunks.get(0).getDeletes());
        assertEquals(50, chunks.get(1).getWrites().size());
        assertEquals(20, chunks.get(2).getWrites().size());
        assertEquals(10, chunks.get(2).getDeletes().size());
    }

    @Test
    void nothingToWriteCallsNothing() throws Exception {
        OpenFgaClient client = mock(OpenFgaClient.class);
        new OpenFgaService(Fixtures.config(), client).write(List.of(), List.of());
        verify(client, never()).write(any(), any());
    }

    @Test
    void aFailedChunkStopsAndThrows() throws Exception {
        OpenFgaClient client = mock(OpenFgaClient.class);
        HttpHeaders headers = HttpHeaders.of(Map.of(), (a, b) -> true);
        when(client.write(any(), any())).thenReturn(CompletableFuture.failedFuture(
                new FgaApiValidationError("write", null, 400, headers, "{\"code\":\"validation_error\",\"message\":\"bad\"}")));
        OpenFgaConfiguration config = Fixtures.config();
        config.setMaxTuplesPerWrite(10);

        assertThrows(InvalidAttributeValueException.class, () -> new OpenFgaService(config, client).write(tuples("w", 30), List.of()));
        verify(client, times(1)).write(any(), any());
    }

    @Test
    void credentialsFollowTheMethod() {
        OpenFgaConfiguration config = Fixtures.config();
        assertEquals(CredentialsMethod.NONE, OpenFgaService.credentials(config).getCredentialsMethod());

        config.setCredentialsMethod("api_token");
        config.setApiToken(new GuardedString("key1".toCharArray()));
        assertEquals("key1", OpenFgaService.credentials(config).getApiToken().getToken());

        config.setCredentialsMethod("client_credentials");
        config.setClientId("midpoint");
        config.setClientSecret(new GuardedString("secret".toCharArray()));
        config.setApiTokenIssuer("issuer.example.org");
        config.setScopes(" ");
        var credentials = OpenFgaService.credentials(config).getClientCredentials();
        assertEquals("midpoint", credentials.getClientId());
        assertEquals("secret", credentials.getClientSecret());
        assertNull(credentials.getScopes());
    }
}
