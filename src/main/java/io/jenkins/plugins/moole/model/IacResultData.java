package io.jenkins.plugins.moole.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * The IaC result in {@code repoIacScanResult}: the frameworks the results are for (display names, e.g.
 * "Terraform", "Kubernetes") and the finding counts.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record IacResultData(
        String scanId,
        List<String> frameworks,
        ScanSummary scanSummary
) {}
