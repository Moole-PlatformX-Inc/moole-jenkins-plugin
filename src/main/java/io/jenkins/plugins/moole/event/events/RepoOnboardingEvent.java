package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * SSE name: {@code repoOnboarding}.
 * Fired once after the repo is registered with the backend for this scan.
 *
 * <p>Payload mirrors the backend {@code RepoDTO}.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RepoOnboardingEvent(
        String repoId,
        String repoName,
        String repoUrl,
        String branch,
        String commitId,
        String technology,
        boolean isFirstTime,
        String createdTime
) implements ScanEvent {

    public static final String NAME = "repoOnboarding";

    @Override
    public String eventName() { return NAME; }
}