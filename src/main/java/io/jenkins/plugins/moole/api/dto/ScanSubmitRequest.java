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
        @JsonProperty("projectToken") String apiToken,
        String projectId,
        String envId,
        String tool,
        String repoUrl,
        String branch,
        String commitId
) {
    public static ScanSubmitRequest forJenkins(
            String apiToken,
            String projectId,
            String envId,
            String repoUrl,
            String branch,
            String commitId) {
        return new ScanSubmitRequest(apiToken, projectId, envId, "JENKINS",
                repoUrl, branch, commitId);
    }
}