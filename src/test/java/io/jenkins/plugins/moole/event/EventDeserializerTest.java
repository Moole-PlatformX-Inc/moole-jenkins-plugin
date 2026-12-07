package io.jenkins.plugins.moole.event;

import io.jenkins.plugins.moole.event.events.ConnectedEvent;
import io.jenkins.plugins.moole.event.events.ErrorMessageEvent;
import io.jenkins.plugins.moole.event.events.IacStatusEvent;
import io.jenkins.plugins.moole.event.events.ScaScanResultEvent;
import io.jenkins.plugins.moole.event.events.ScanCompleteEvent;
import io.jenkins.plugins.moole.event.events.ScanEvent;
import io.jenkins.plugins.moole.event.events.ScanTypeCompleteEvent;
import io.jenkins.plugins.moole.event.events.UnknownEvent;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventDeserializerTest {

    private final EventDeserializer deserializer = new EventDeserializer();

    @Test
    void parsesConnectedEvent() {
        ScanEvent e = deserializer.deserialize("connected", "{\"scanId\":\"s1\"}");
        assertEquals("s1", assertInstanceOf(ConnectedEvent.class, e).scanId());
    }

    @Test
    void parsesScaResultSummaryAndIgnoresUnknownFields() {
        ScanEvent e = deserializer.deserialize("repoScaScanResult",
                "{\"repoId\":\"r1\",\"extra\":true,\"scanResult\":{\"buildFile\":\"pom.xml\","
                        + "\"scanSummary\":{\"totalFindings\":3,"
                        + "\"findingsBySeverity\":{\"high\":1,\"low\":2}}}}");
        ScaScanResultEvent sca = assertInstanceOf(ScaScanResultEvent.class, e);
        assertEquals("pom.xml", sca.scanResult().buildFile());
        assertEquals(1, sca.scanResult().scanSummary().high());
        assertEquals(2, sca.scanResult().scanSummary().low());
    }

    @Test
    void sharedPayloadEventsKeepTheirEventName() {
        ScanEvent complete = deserializer.deserialize("sastScanComplete", "{\"repoId\":\"r1\"}");
        assertTrue(assertInstanceOf(ScanTypeCompleteEvent.class, complete).isSast());

        ScanEvent error = deserializer.deserialize("scaQuotaExceeded", "{\"message\":\"limit\"}");
        assertEquals("scaQuotaExceeded", assertInstanceOf(ErrorMessageEvent.class, error).eventName());

        ScanEvent iac = deserializer.deserialize("noIacFound", "{\"repoId\":\"r1\"}");
        assertEquals("noIacFound", assertInstanceOf(IacStatusEvent.class, iac).eventName());
    }

    @Test
    void parsesScanCompleteStatuses() {
        ScanEvent e = deserializer.deserialize("scanComplete",
                "{\"scaStatus\":\"COMPLETED\",\"sastStatus\":\"FAILED\",\"reportUrl\":\"https://x\"}");
        ScanCompleteEvent sc = assertInstanceOf(ScanCompleteEvent.class, e);
        assertEquals("COMPLETED", sc.scaStatus());
        assertEquals("FAILED", sc.sastStatus());
    }

    @Test
    void unknownEventNameBecomesUnknownEvent() {
        ScanEvent e = deserializer.deserialize("dockerfileScanResult", "{\"a\":1}");
        UnknownEvent u = assertInstanceOf(UnknownEvent.class, e);
        assertEquals("dockerfileScanResult", u.eventName());
        assertEquals("{\"a\":1}", u.rawData());
    }

    @Test
    void malformedJsonForKnownEventBecomesUnknownEvent() {
        ScanEvent e = deserializer.deserialize("scanComplete", "{not json");
        assertEquals("scanComplete", assertInstanceOf(UnknownEvent.class, e).eventName());
    }
}
