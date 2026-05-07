package io.jenkins.plugins.moole.model;

/**
 * SCA scan result data, deserialized from the {@code scanResult} field
 * of the {@code repoScaScanResult} SSE event payload.
 *
 * <p>Fields mirror the backend's {@code ScanResultDTO}.
 */
public record ScaResultData(
        String scanResultId,
        String repoId,
        String envId,
        String envName,
        String buildFile,
        String hash,
        String branch,
        String commitId,
        String createdDateTime,
        boolean repoOnboarded,
        ScanSummary scanSummary
) {}