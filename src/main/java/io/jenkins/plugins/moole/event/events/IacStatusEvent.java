package io.jenkins.plugins.moole.event.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The IaC scan's progress events, all with a {@code {message, repoId?, repoUrl?}} body:
 * <ul>
 *   <li>{@code iacScanComplete} — IaC has finished, whatever the outcome; the message says which
 *       ("IaC scan completed.", "IaC scan failed.", ...). The outcome itself arrives as
 *       {@code iacStatus} in {@code scanComplete}.</li>
 *   <li>{@code iacScanError} — IaC could not be started, or failed.</li>
 *   <li>{@code noIacFound} — the workspace has no IaC files; IaC is skipped.</li>
 * </ul>
 * Kept apart from the SCA/SAST event types so IaC handling never depends on theirs.
 * The {@code eventName} field is set by the deserializer.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record IacStatusEvent(
        String eventName,
        String repoId,
        String message,
        String repoUrl
) implements ScanEvent {

    public static final String COMPLETE = "iacScanComplete";
    public static final String ERROR = "iacScanError";
    public static final String NO_IAC_FOUND = "noIacFound";
}
