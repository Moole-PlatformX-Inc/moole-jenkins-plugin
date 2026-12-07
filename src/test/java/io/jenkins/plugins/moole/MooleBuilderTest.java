package io.jenkins.plugins.moole;

import io.jenkins.plugins.moole.model.ScanSummary;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MooleBuilderTest {

    private static ScanSummary summary(int critical, int high, int medium, int low) {
        return new ScanSummary(critical + high + medium + low,
                Map.of("critical", critical, "high", high, "medium", medium, "low", low));
    }

    @Test
    void criticalThresholdCountsOnlyCriticalFindings() {
        assertFalse(MooleBuilder.meetsThreshold(summary(0, 5, 5, 5), "critical"));
        assertTrue(MooleBuilder.meetsThreshold(summary(1, 0, 0, 0), "critical"));
    }

    @Test
    void highThresholdCountsCriticalAndHigh() {
        assertFalse(MooleBuilder.meetsThreshold(summary(0, 0, 3, 3), "high"));
        assertTrue(MooleBuilder.meetsThreshold(summary(0, 1, 0, 0), "high"));
        assertTrue(MooleBuilder.meetsThreshold(summary(1, 0, 0, 0), "high"));
    }

    @Test
    void mediumThresholdIgnoresLowFindings() {
        assertFalse(MooleBuilder.meetsThreshold(summary(0, 0, 0, 4), "medium"));
        assertTrue(MooleBuilder.meetsThreshold(summary(0, 0, 1, 0), "medium"));
    }

    @Test
    void lowThresholdCountsAnyFinding() {
        assertFalse(MooleBuilder.meetsThreshold(summary(0, 0, 0, 0), "low"));
        assertTrue(MooleBuilder.meetsThreshold(summary(0, 0, 0, 1), "low"));
    }

    @Test
    void missingSummaryNeverMeetsThreshold() {
        assertFalse(MooleBuilder.meetsThreshold(null, "low"));
    }

    @Test
    void unknownThresholdBehavesLikeHigh() {
        assertFalse(MooleBuilder.meetsThreshold(summary(0, 0, 2, 0), "bogus"));
        assertTrue(MooleBuilder.meetsThreshold(summary(0, 1, 0, 0), "bogus"));
    }

    @Test
    void invalidScaAndSastThresholdsFallBackToHigh() {
        MooleBuilder b = new MooleBuilder();
        b.setScaSeverityThreshold("nonsense");
        b.setSastSeverityThreshold(null);
        assertEquals("high", b.getScaSeverityThreshold());
        assertEquals("high", b.getSastSeverityThreshold());
    }

    @Test
    void iacThresholdDefaultsToOffAndRejectsUnknownValues() {
        MooleBuilder b = new MooleBuilder();
        assertEquals("off", b.getIacSeverityThreshold());
        b.setIacSeverityThreshold("HIGH");
        assertEquals("high", b.getIacSeverityThreshold());
        b.setIacSeverityThreshold("nonsense");
        assertEquals("off", b.getIacSeverityThreshold());
    }

    @Test
    void blankEnvironmentDefaultsToDev() {
        MooleBuilder b = new MooleBuilder();
        b.setEnvironment("  ");
        assertEquals("DEV", b.getEnvironment());
    }
}
