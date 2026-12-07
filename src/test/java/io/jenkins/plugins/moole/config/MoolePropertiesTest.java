package io.jenkins.plugins.moole.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MoolePropertiesTest {

    @AfterEach
    void clearOverrides() {
        System.clearProperty("moole.readTimeoutSeconds");
    }

    @Test
    void bundledDefaultIsUsedWhenNotOverridden() {
        assertEquals("/api/cli/cicd/scan", MooleProperties.get("scanPath"));
    }

    @Test
    void jvmPropertyOverridesBundledDefault() {
        System.setProperty("moole.readTimeoutSeconds", "7");
        assertEquals(7, MooleProperties.getInt("readTimeoutSeconds", 60));
    }

    @Test
    void invalidIntegerFallsBackToDefault() {
        System.setProperty("moole.readTimeoutSeconds", "not-a-number");
        assertEquals(60, MooleProperties.getInt("readTimeoutSeconds", 60));
    }

    @Test
    void requiredPropertyThatIsMissingFailsWithHowToConfigure() {
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> MooleProperties.getRequired("noSuchKey"));
        assertTrue(e.getMessage().contains("MOOLE_NO_SUCH_KEY"), e.getMessage());
    }
}
