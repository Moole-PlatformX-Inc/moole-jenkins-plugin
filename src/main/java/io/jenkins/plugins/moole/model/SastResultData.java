package io.jenkins.plugins.moole.model;

public record SastResultData(
        String scanId,
        String orgId,
        String projectId,
        String repoId,
        String repoUrl,
        String branch,
        String commitId,
        ScanSummary scanSummary
) {}