package io.jenkins.plugins.moole.event.events;

/**
 * Marker interface for typed SSE events emitted by the Moole CI/CD backend.
 *
 * <p>Step 6 will introduce concrete record types implementing this interface,
 * one per event name in the agreed catalog ({@code repoOnboarding},
 * {@code repoScaScanResult}, {@code scanComplete}, etc.). Likely converted to
 * a {@code sealed interface} once the records are defined.
 */
public sealed interface ScanEvent
        permits ConnectedEvent,
        RepoOnboardingEvent,
        ErrorMessageEvent,
        ScaScanResultEvent,
        SastScanResultEvent,
        DockerScanResultEvent,                  // ← NEW
        ScanTypeCompleteEvent,
        ScanCompleteEvent,
        UnknownEvent {

    /** The SSE event name. */
    String eventName();
}