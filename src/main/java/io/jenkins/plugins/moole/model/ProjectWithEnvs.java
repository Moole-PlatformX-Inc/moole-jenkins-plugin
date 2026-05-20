package io.jenkins.plugins.moole.model;

import java.util.List;

/**
 * Project + its environments, as returned by the
 * {@code /cli/cicd/listProjectsAndEnvs} endpoint.
 *
 * <p>Used internally by the descriptor to populate both the project and
 * environment dropdowns from a single API call.
 */
public record ProjectWithEnvs(
        String projectId,
        String projectName,
        List<EnvOption> envs
) {
    public ProjectWithEnvs {
        envs = envs == null ? List.of() : List.copyOf(envs);
    }
}