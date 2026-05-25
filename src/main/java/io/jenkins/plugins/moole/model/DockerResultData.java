package io.jenkins.plugins.moole.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Dockerfile scan result payload, mirroring the SCA/SAST shape.
 *
 * <p>{@code dockerfilePath} reports which Dockerfile was scanned (relative
 * to repo root). Empty/null when the repo had no Dockerfile and scanning
 * was requested.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DockerResultData(
        @JsonProperty("repoId") String repoId,
        @JsonProperty("scanResultId") String scanResultId,
        @JsonProperty("envId") String envId,
        @JsonProperty("envName") String envName,
        @JsonProperty("dockerfilePath") String dockerfilePath,
        @JsonProperty("scanSummary") ScanSummary scanSummary
) { }