package io.jenkins.plugins.moole.api;

import java.io.IOException;

public class MooleApiException extends IOException {

    private final int statusCode;

    public MooleApiException(String message) {
        super(message);
        this.statusCode = -1;
    }

    public MooleApiException(int statusCode, String message) {
        super("HTTP " + statusCode + ": " + message);
        this.statusCode = statusCode;
    }

    public MooleApiException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = -1;
    }

    public int getStatusCode() {
        return statusCode;
    }
}