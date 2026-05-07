package io.jenkins.plugins.moole.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;

/**
 * Severity-bucketed finding counts for a single scan type.
 *
 * <p>Mirrors the backend {@code ScanSummary} DTO shape:
 * {@code {totalFindings: int, findingsBySeverity: Map<String, Integer>}}.
 *
 * <p>The map keys are lowercase severity names ({@code "critical"}, {@code "high"},
 * {@code "medium"}, {@code "low"}). Convenience accessors are provided for the
 * standard four; future severity buckets the backend adds will be readable via
 * {@link #count(String)}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ScanSummary(
        int totalFindings,
        Map<String, Integer> findingsBySeverity
) {

    /** Empty summary — used when the scan didn't produce a result. */
    public static ScanSummary empty() {
        return new ScanSummary(0, Map.of());
    }

    public int critical() { return count("critical"); }
    public int high()     { return count("high"); }
    public int medium()   { return count("medium"); }
    public int low()      { return count("low"); }

    /** Lookup any severity bucket by name (case-insensitive). Missing → 0. */
    public int count(String severity) {
        if (findingsBySeverity == null || severity == null) return 0;
        Integer v = findingsBySeverity.get(severity.toLowerCase());
        return v == null ? 0 : v;
    }
}