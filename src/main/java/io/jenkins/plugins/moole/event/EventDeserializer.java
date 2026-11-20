package io.jenkins.plugins.moole.event;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.umd.cs.findbugs.annotations.NonNull;
import io.jenkins.plugins.moole.event.events.*;

import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Deserializes raw SSE event payloads (event name + JSON data string)
 * into typed {@link ScanEvent} records.
 *
 * <p>Unknown event names are returned as {@link UnknownEvent} for forward
 * compatibility — the backend can introduce new events without breaking
 * older Jenkins plugin versions. Malformed JSON for known event names is
 * also returned as {@link UnknownEvent} (logged) so a single bad event
 * doesn't kill the stream.
 */
public final class EventDeserializer {

    private static final Logger LOG = Logger.getLogger(EventDeserializer.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @NonNull
    public ScanEvent deserialize(@NonNull String eventName, @NonNull String dataJson) {
        try {
            return switch (eventName) {
                case ConnectedEvent.NAME ->
                        MAPPER.readValue(dataJson, ConnectedEvent.class);

                case RepoOnboardingEvent.NAME ->
                        MAPPER.readValue(dataJson, RepoOnboardingEvent.class);

                case ScaScanResultEvent.NAME ->
                        MAPPER.readValue(dataJson, ScaScanResultEvent.class);

                case SastScanResultEvent.NAME ->
                        MAPPER.readValue(dataJson, SastScanResultEvent.class);

                case ScanCompleteEvent.NAME ->
                        MAPPER.readValue(dataJson, ScanCompleteEvent.class);

                // Shared payloads — set the event name explicitly after parsing.
                case ScanTypeCompleteEvent.SCA,
                     ScanTypeCompleteEvent.SAST -> {
                    ScanTypeCompleteEvent partial = MAPPER.readValue(dataJson, ScanTypeCompleteEvent.class);
                    yield new ScanTypeCompleteEvent(eventName, partial.repoId(), partial.message());
                }

                case ErrorMessageEvent.REPO_ONBOARD_ERROR,
                     ErrorMessageEvent.ONBOARDING_QUOTA_EXCEEDED,
                     ErrorMessageEvent.NO_BUILD_FILE_ERROR,
                     ErrorMessageEvent.SCA_QUOTA_EXCEEDED,
                     ErrorMessageEvent.REPO_SCA_SCAN_ERROR,
                     ErrorMessageEvent.SAST_QUOTA_EXCEEDED,
                     ErrorMessageEvent.REPO_SAST_SCAN_ERROR -> {
                    ErrorMessageEvent partial = MAPPER.readValue(dataJson, ErrorMessageEvent.class);
                    yield new ErrorMessageEvent(eventName, partial.message(), partial.repoUrl());
                }

                case IacScanResultEvent.NAME ->
                        MAPPER.readValue(dataJson, IacScanResultEvent.class);

                case IacStatusEvent.COMPLETE,
                     IacStatusEvent.ERROR,
                     IacStatusEvent.NO_IAC_FOUND -> {
                    IacStatusEvent partial = MAPPER.readValue(dataJson, IacStatusEvent.class);
                    yield new IacStatusEvent(eventName, partial.repoId(), partial.message(), partial.repoUrl());
                }

                default -> {
                    LOG.fine("Unrecognized SSE event: " + eventName);
                    yield new UnknownEvent(eventName, dataJson);
                }
            };
        } catch (IOException e) {
            LOG.log(Level.WARNING,
                    "Failed to parse payload for event '" + eventName + "': " + e.getMessage(), e);
            return new UnknownEvent(eventName, dataJson);
        }
    }
}