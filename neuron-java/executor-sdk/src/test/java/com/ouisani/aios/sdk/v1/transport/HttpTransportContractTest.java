package com.ouisani.aios.sdk.v1.transport;

import com.ouisani.aios.sdk.v1.SchemaVersion;
import com.ouisani.aios.sdk.v1.StableId;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HttpTransportContractTest {
    @Test
    void responseDecoderKeepsUnknownOptionalFieldsAndFreezesNestedValues() {
        WireResponse response = WireResponse.fromWire(Map.of(
                "schemaVersion", "1.0",
                "messageType", "health.response",
                "payload", Map.of(
                        "requestId", "request-test",
                        "traceId", "trace-test",
                        "executorId", "executor-test",
                        "futureOptionalField", "preserved",
                        "nested", Map.of("key", "value"))),
                "health.response");

        assertEquals(SchemaVersion.V1_0, response.schemaVersion());
        assertEquals("preserved", response.payload().get("futureOptionalField"));
        assertThrows(UnsupportedOperationException.class,
                () -> response.payload().put("newField", "must not mutate"));
        assertEquals(new StableId("request-test"), response.requestId());
    }

    @Test
    void responseDecoderRejectsVersionAndCorrelationShapeChanges() {
        Map<String, Object> response = Map.of(
                "schemaVersion", "2.0",
                "messageType", "health.response",
                "payload", Map.of("requestId", "request-test", "traceId", "trace-test"));
        assertThrows(IllegalArgumentException.class,
                () -> WireResponse.fromWire(response, "health.response"));
        assertThrows(IllegalArgumentException.class,
                () -> WireResponse.fromWire(Map.of(
                        "schemaVersion", "1.0",
                        "messageType", "health.response",
                        "payload", Map.of("requestId", "request-test")), "health.response"));
    }

    @Test
    void transportRejectsCredentialBearingOrMalformedOriginsBeforeOpeningSocket() {
        assertThrows(IllegalArgumentException.class,
                () -> new HttpTransport("http://127.0.0.1:1/?session=credential"));
        assertThrows(IllegalArgumentException.class,
                () -> new HttpTransport("http://127.0.0.1:1/#fragment"));
        assertEquals("http://127.0.0.1:1/",
                new HttpTransport("http://127.0.0.1:1").baseUri().toString());
    }
}
