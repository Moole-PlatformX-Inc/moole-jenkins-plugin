package io.jenkins.plugins.moole.api.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Metadata portion of the multipart {@code POST /cli/cicd} request.
 *
 * <p>Field names match the backend {@code CiCdToolScanRequest} DTO. Notable:
 * the API token field is called {@code projectToken} (legacy naming;
 * functionally it's the user's API token).
 *
 * <p>Serialized as a single JSON string and sent as the {@code metadata} multipart part.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ScanSubmitRequest(
        @JsonProperty("projectId") String projectId,
        @JsonProperty("envId") String envId,
        @JsonProperty("tool") String tool,
        @JsonProperty("repoUrl") String repoUrl,
        @JsonProperty("branch") String branch,
        @JsonProperty("commitId") String commitId,
        @JsonProperty("scanDockerfileBeforeBuild") boolean scanDockerfileBeforeBuild
) {
    public static ScanSubmitRequest forJenkins(
            String projectId,
            String envId,
            String repoUrl,
            String branch,
            String commitId,
            boolean scanDockerfile                  // ← NEW
           ) {
        return new ScanSubmitRequest(projectId, envId, "JENKINS",
                repoUrl, branch, commitId,scanDockerfile);
    }
}
