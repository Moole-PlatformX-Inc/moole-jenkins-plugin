package io.jenkins.plugins.moole.event;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConsoleEventHandlerTest {

    @Test
    void httpAndHttpsReportUrlsAreLinked() {
        assertTrue(ConsoleEventHandler.isLinkable("https://app.moole.ai/report/1"));
        assertTrue(ConsoleEventHandler.isLinkable("HTTP://localhost:8080/report"));
    }

    @Test
    void otherSchemesAndJunkAreNotLinked() {
        assertFalse(ConsoleEventHandler.isLinkable("javascript:alert(1)"));
        assertFalse(ConsoleEventHandler.isLinkable("  javascript:alert(1)"));
        assertFalse(ConsoleEventHandler.isLinkable("data:text/html,<script>x</script>"));
        assertFalse(ConsoleEventHandler.isLinkable("/relative/report"));
        assertFalse(ConsoleEventHandler.isLinkable("not a url"));
        assertFalse(ConsoleEventHandler.isLinkable(""));
        assertFalse(ConsoleEventHandler.isLinkable(null));
    }
}
