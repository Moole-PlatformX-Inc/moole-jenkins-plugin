package io.jenkins.plugins.moole.event.events;

/**
 * Wraps an SSE event whose name is not recognized by this plugin version.
 * Allows the backend to introduce new events without breaking older clients.
 */
public record UnknownEvent(String eventName, String rawData) implements ScanEvent {}