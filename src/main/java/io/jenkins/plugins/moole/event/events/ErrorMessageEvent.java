package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Shared payload for events with a {@code {message, repoUrl}} body.
 *
 * <p>Covers:
 * <ul>
 *   <li>{@code repoOnboardError} — onboarding failed for a non-quota reason</li>
 *   <li>{@code onboardingQuotaExceeded} — onboarding quota exhausted</li>
 *   <li>{@code noBuildFileError} — SCA-specific: no recognized build file</li>
 *   <li>{@code scaQuotaExceeded} — SCA quota exhausted</li>
 *   <li>{@code repoScaScanError} — SCA scanner unavailable / failed</li>
 *   <li>{@code sastQuotaExceeded} — SAST quota exhausted</li>
 *   <li>{@code repoSastScanError} — SAST scanner unavailable / failed</li>
 * </ul>
 *
 * <p>The {@code eventName} field is set by the deserializer so handlers can
 * dispatch on it.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ErrorMessageEvent(
        String eventNameValue,
        @JsonProperty("message") String message,
        @JsonProperty("repoUrl") String repoUrl
) implements ScanEvent {

    public static final String REPO_ONBOARD_ERROR        = "repoOnboardError";
    public static final String ONBOARDING_QUOTA_EXCEEDED = "onboardingQuotaExceeded";
    public static final String NO_BUILD_FILE_ERROR       = "noBuildFileError";
    public static final String SCA_QUOTA_EXCEEDED        = "scaQuotaExceeded";
    public static final String REPO_SCA_SCAN_ERROR       = "repoScaScanError";
    public static final String SAST_QUOTA_EXCEEDED       = "sastQuotaExceeded";
    public static final String REPO_SAST_SCAN_ERROR      = "repoSastScanError";

    // ----- Docker -----
    public static final String NO_DOCKERFILE_FOUND       = "noDockerfileFound";   // ← NEW
    public static final String DOCKER_QUOTA_EXCEEDED     = "dockerQuotaExceeded"; // ← NEW
    public static final String REPO_DOCKER_SCAN_ERROR    = "dockerScanError";     // ← NEW
    public static final String REPO_DOCKER_SCAN_SKIP    = "dockerScanErrorSkip";     // ← NEW

    @Override
    public String eventName() {
        return eventNameValue;
    }
}