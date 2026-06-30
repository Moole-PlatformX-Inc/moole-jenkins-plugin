package io.jenkins.plugins.moole;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import hudson.*;
import hudson.model.*;
import hudson.plugins.git.Branch;
import hudson.plugins.git.GitSCM;
import hudson.plugins.git.Revision;
import hudson.plugins.git.UserRemoteConfig;
import hudson.plugins.git.util.BuildData;
import hudson.scm.SCM;
import hudson.security.ACL;
import hudson.tasks.BuildStepDescriptor;
import hudson.tasks.Builder;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.moole.api.MooleApiClient;
import io.jenkins.plugins.moole.api.MooleApiException;
import io.jenkins.plugins.moole.api.WorkspaceArchiver;
import io.jenkins.plugins.moole.api.dto.ScanSubmitRequest;
import io.jenkins.plugins.moole.api.dto.ScanSubmitResponse;
import io.jenkins.plugins.moole.config.MooleProperties;
import io.jenkins.plugins.moole.credentials.MooleApiToken;
import io.jenkins.plugins.moole.event.ConsoleEventHandler;
import io.jenkins.plugins.moole.event.ScanState;
import io.jenkins.plugins.moole.model.*;
import jenkins.model.Jenkins;
import jenkins.tasks.SimpleBuildStep;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.*;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MooleBuilder extends Builder implements SimpleBuildStep {

    private static final Logger LOG = Logger.getLogger(MooleBuilder.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Set<String> ALLOWED_SEVERITIES =
            Set.of("low", "medium", "high", "critical");

    public enum IssuesAction {CONTINUE, FAIL}

    private String credentialsId;
    private String projectId;
    private String environment = "DEV";
    private String scaSeverityThreshold = "high";
    private String sastSeverityThreshold = "high";
    private boolean failBuildOnErrors = true;

    private boolean scanDockerfile = false;
    private String dockerSeverityThreshold = "high";

    private IssuesAction onIssuesFound = IssuesAction.CONTINUE;

    @DataBoundConstructor
    public MooleBuilder() {
    }

    // ---- Getters ----
    public String getCredentialsId() {
        return credentialsId;
    }

    public String getProjectId() {
        return projectId;
    }

    public String getEnvironment() {
        String v = Util.fixEmptyAndTrim(environment);
        return v != null ? v : "DEV";
    }

    public String getScaSeverityThreshold() {
        return scaSeverityThreshold;
    }

    public String getSastSeverityThreshold() {
        return sastSeverityThreshold;
    }

    public boolean isFailBuildOnErrors() {
        return failBuildOnErrors;
    }

    public IssuesAction getOnIssuesFound() {
        return onIssuesFound;
    }

    // ---- Setters ----
    @DataBoundSetter
    public void setCredentialsId(String credentialsId) {
        this.credentialsId = Util.fixEmptyAndTrim(credentialsId);
    }

    @DataBoundSetter
    public void setProjectId(String projectId) {
        this.projectId = Util.fixEmptyAndTrim(projectId);
    }

    @DataBoundSetter
    public void setEnvironment(String environment) {
        String v = Util.fixEmptyAndTrim(environment);
        this.environment = (v != null) ? v : "DEV";
    }

    @DataBoundSetter
    public void setScaSeverityThreshold(String v) {
        this.scaSeverityThreshold = sanitizeSeverity(v);
    }

    @DataBoundSetter
    public void setSastSeverityThreshold(String v) {
        this.sastSeverityThreshold = sanitizeSeverity(v);
    }

    @DataBoundSetter
    public void setFailBuildOnErrors(boolean failBuildOnErrors) {
        this.failBuildOnErrors = failBuildOnErrors;
    }

    @DataBoundSetter
    public void setOnIssuesFound(IssuesAction onIssuesFound) {
        this.onIssuesFound = (onIssuesFound != null) ? onIssuesFound : IssuesAction.CONTINUE;
    }

    @DataBoundSetter
    public void setScanDockerfile(boolean scanDockerfile) {
        this.scanDockerfile = scanDockerfile;
    }

    @DataBoundSetter
    public void setDockerSeverityThreshold(String dockerSeverityThreshold) {
        this.dockerSeverityThreshold = sanitizeSeverity(dockerSeverityThreshold);
    }

    public boolean isScanDockerfile() {
        return scanDockerfile;
    }

    public String getDockerSeverityThreshold() {
        return dockerSeverityThreshold;
    }

    private static String sanitizeSeverity(String v) {
        if (v == null) return "high";
        String t = v.trim().toLowerCase(Locale.ROOT);
        return ALLOWED_SEVERITIES.contains(t) ? t : "high";
    }

    // ---- URI / timeout helpers ----
    private static URI uri(String pathPropertyKey) {
        String base = MooleProperties.getRequired("baseUrl");
        String path = MooleProperties.getRequired(pathPropertyKey);
        return URI.create(base + path);
    }

    private static Duration connectTimeout() {
        return Duration.ofSeconds(MooleProperties.getInt("connectTimeoutSeconds", 20));
    }

    private static Duration readTimeout() {
        return Duration.ofSeconds(MooleProperties.getInt("readTimeoutSeconds", 60));
    }

    private static Duration streamTimeout() {
        int minutes = MooleProperties.getInt("scanTimeoutMinutes", 10);
        return Duration.ofMinutes(minutes);
    }

    // ============================================================
    // perform — the orchestrator
    // ============================================================

    @Override
    public void perform(Run<?, ?> run, FilePath workspace, Launcher launcher, TaskListener listener)
            throws InterruptedException, IOException {

        listener.getLogger().println(cyan("› ") + bold("Starting Moole Security Scanner…"));

        // --- 1. Validate config + resolve credentials ---
        if (credentialsId == null || credentialsId.isEmpty()) {
            throw new AbortException("[Moole] No credentials selected.");
        }
        if (projectId == null || projectId.isEmpty()) {
            throw new AbortException("[Moole] No project selected.");
        }

        MooleApiToken cred = CredentialsProvider.findCredentialById(
                credentialsId, MooleApiToken.class, run, Collections.emptyList());
        if (cred == null) {
            throw new AbortException("[Moole] Could not find Moole API token with id: "
                    + credentialsId);
        }
        String apiToken = cred.getSecret().getPlainText();

        // --- 2. Resolve repo metadata ---
        RepoDetails repo = resolveRepoDetails(run, listener);
        listener.getLogger().println("[Moole] Repo   : " + nullSafe(repo.repoUrl()));
        listener.getLogger().println("[Moole] Branch : " + nullSafe(repo.branch()));
        listener.getLogger().println("[Moole] Commit : " + nullSafe(repo.commit()));

        if (workspace == null) {
            throw new AbortException("[Moole] No workspace available for scanning.");
        }

        // --- 3. Archive workspace + run scan with try/finally cleanup ---
        FilePath tarball = null;
        ScanState state = new ScanState();

        try {
            listener.getLogger().println(cyan("› ") + "Archiving workspace…");
            tarball = WorkspaceArchiver.archive(workspace);
            listener.getLogger().println(cyan("› ") + "Archive ready (" + tarball.length()
                    + " bytes compressed)");

            ScanSubmitRequest request = ScanSubmitRequest.forJenkins(
                    projectId,
                    getEnvironment(),
                    repo.repoUrl(),
                    repo.branch(),
                    repo.commit(),
                    scanDockerfile                    // ← NEW
                    );

            MooleApiClient client = new MooleApiClient(
                    connectTimeout(), readTimeout(), streamTimeout());

            // --- 4. Submit ---


            listener.getLogger().println(cyan("› ") + "Submitting scan…");
            ScanSubmitResponse submitResp = client.submitScan(uri("scanPath"), request, apiToken, tarball);
            long scanStartNanos = System.nanoTime();
            listener.getLogger().println(cyan("› ") + "Scan accepted: scanId=" + submitResp.scanId());
            // --- 5. Stream SSE events ---
            URI eventsUri = MooleApiClient.defaultEventsUri(submitResp.scanId());

            ConsoleEventHandler handler = new ConsoleEventHandler(listener, state, scanStartNanos, scanDockerfile);
            client.streamEvents(eventsUri, apiToken, handler, state);

        } catch (MooleApiException e) {
            // Network/HTTP errors during submit or stream.
            listener.error("[Moole] Scan failed: " + e.getMessage());
            if (failBuildOnErrors) {
                throw new AbortException("Moole scan aborted: " + e.getMessage());
            }
            return;  // don't evaluate thresholds when the scan didn't complete
        } catch (IOException e) {
            // Workspace archiver, etc.
            listener.error("[Moole] " + e.getMessage());
            if (failBuildOnErrors) {
                throw new AbortException("Moole scan aborted: " + e.getMessage());
            }
            return;
        } finally {
            // --- 6. Cleanup the agent-side tarball ---
            cleanupTarball(tarball, listener);
        }

        // --- 7. Evaluate thresholds ---
        evaluateAndReportThresholds(state, listener);
    }

    /**
     * Examines collected scan-type results against configured thresholds.
     * When {@code onIssuesFound == FAIL} and either threshold is met, throws
     * {@link AbortException}.
     */
    private void evaluateAndReportThresholds(ScanState state, TaskListener listener)
            throws AbortException {
        boolean shouldFail = (onIssuesFound == IssuesAction.FAIL);

        boolean scaTriggered = state.scaResult().isPresent()
                && meetsThreshold(state.scaResult().get().scanSummary(), scaSeverityThreshold);
        boolean sastTriggered = state.sastResult().isPresent()
                && meetsThreshold(state.sastResult().get().scanSummary(), sastSeverityThreshold);

        boolean dockerTriggered = false;
        if (scanDockerfile && state.dockerStatus() == ScanState.Status.COMPLETED && state.dockerResult().isPresent()) {
            dockerTriggered = meetsThreshold(state.dockerResult().get().scanSummary(), dockerSeverityThreshold);
        }

        if (!shouldFail) {
            if (scaTriggered) listener.getLogger().println(yellow("[!] ")
                    + "SCA threshold '" + scaSeverityThreshold + "' met (continuing as configured)");
            if (dockerTriggered) listener.getLogger().println(
                    "[!] Dockerfile threshold '" + dockerSeverityThreshold + "' met (continuing as configured)");

            if (sastTriggered) listener.getLogger().println(yellow("[!] ")
                    + "SAST threshold '" + sastSeverityThreshold + "' met (continuing as configured)");
            return;
        }

        List<String> reasons = new ArrayList<>();
        if (scaTriggered) reasons.add("SCA '" + scaSeverityThreshold + "'");
        if (sastTriggered) reasons.add("SAST '" + sastSeverityThreshold + "'");
        if (dockerTriggered) reasons.add("Dockerfile '" + dockerSeverityThreshold + "'");

        if (!reasons.isEmpty()) {
            String msg = "Threshold met: " + String.join(", ", reasons);
            listener.getLogger().println(redBg("  FAIL  ") + " " + msg);
            throw new AbortException("[Moole] " + msg + ". Failing build.");
        }

        listener.getLogger().println(green("✓ ") + "All thresholds passed.");
    }

    private static void cleanupTarball(FilePath tarball, TaskListener listener) {
        if (tarball == null) return;
        try {
            if (tarball.exists()) tarball.delete();
        } catch (IOException | InterruptedException e) {
            // Tarball cleanup failure isn't worth failing the build over.
            LOG.log(Level.FINE, "Failed to delete workspace tarball: " + e.getMessage(), e);
            listener.getLogger().println(yellow("[!] ")
                    + "Could not delete tarball " + tarball.getRemote() + ": " + e.getMessage());
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        }
    }

    // ---- Repo metadata resolution ----
    private static String normalizeBranch(String name, Set<String> remoteNames) {
        if (name == null) return null;
        String n = name.trim();
        if (n.isEmpty()) return n;

        // Local ref: refs/heads/<branch> -> <branch>
        if (n.startsWith("refs/heads/")) {
            return n.substring("refs/heads/".length());
        }
        // Remote-tracking ref: refs/remotes/<remote>/<branch> -> <branch>
        // The segment after the prefix is ALWAYS the remote name.
        if (n.startsWith("refs/remotes/")) {
            return dropFirstSegment(n.substring("refs/remotes/".length()));
        }
        // Short remote-tracking ref: remotes/<remote>/<branch> -> <branch>
        if (n.startsWith("remotes/")) {
            return dropFirstSegment(n.substring("remotes/".length()));
        }
        // Any other fully-qualified ref (tags, refs/pull/...) -> leave untouched.
        if (n.startsWith("refs/")) {
            return n;
        }
        // Bare shorthand "<remote>/<branch>" (e.g. GIT_BRANCH=origin/main):
        // only strip when the first segment is a CONFIGURED remote, so that
        // real branch names with slashes (feature/x) are preserved.
        int slash = n.indexOf('/');
        if (slash > 0 && remoteNames != null
                && remoteNames.contains(n.substring(0, slash))) {
            return n.substring(slash + 1);
        }
        return n;
    }
    private static String dropFirstSegment(String n) {
        int slash = n.indexOf('/');
        return slash >= 0 ? n.substring(slash + 1) : n;
    }

    private static Set<String> resolveRemoteNames(GitSCM git) {
        Set<String> names = new HashSet<>();
        names.add("origin");
        if (git != null) {
            for (UserRemoteConfig rc : git.getUserRemoteConfigs()) {
                String nm = rc.getName();
                if (nm != null && !nm.trim().isEmpty()) names.add(nm.trim());
            }
        }
        return names;
    }

        private static String firstNonBlank(String... s) {
        if (s == null) return null;
        for (String v : s) if (v != null && !v.trim().isEmpty()) return v.trim();
        return null;
    }

    private RepoDetails resolveRepoDetails(Run<?, ?> run, TaskListener listener)
            throws IOException, InterruptedException {
        String repoUrl = null, branch = null, commit = null;

        // Resolve configured remotes once (used to disambiguate "<remote>/<branch>").
        GitSCM gitScm = null;
        Job<?, ?> job = run.getParent();
        if (job instanceof AbstractProject) {
            SCM scm = ((AbstractProject<?, ?>) job).getScm();
            if (scm instanceof GitSCM) gitScm = (GitSCM) scm;
        }
        Set<String> remoteNames = resolveRemoteNames(gitScm);

        BuildData buildData = run.getAction(BuildData.class);
        if (buildData != null) {
            Set<String> urls = buildData.getRemoteUrls();
            if (urls != null && !urls.isEmpty()) repoUrl = urls.iterator().next();
            Revision rev = buildData.getLastBuiltRevision();
            if (rev != null) {
                commit = rev.getSha1String();
                if (rev.getBranches() != null && !rev.getBranches().isEmpty()) {
                    Branch br = rev.getBranches().iterator().next();
                    branch = normalizeBranch(br.getName(), remoteNames);
                }
            }
        }
        if (repoUrl == null || branch == null || commit == null) {
            EnvVars env = run.getEnvironment(listener);
            if (repoUrl == null) repoUrl = firstNonBlank(env.get("GIT_URL"),
                    env.get("GIT_URL_1"), env.get("GIT_URL_2"));
            if (branch == null) branch = normalizeBranch(firstNonBlank(
                    env.get("GIT_LOCAL_BRANCH"), env.get("GIT_BRANCH"),
                    env.get("BRANCH_NAME")), remoteNames);
            if (commit == null) commit = firstNonBlank(env.get("GIT_COMMIT"),
                    env.get("GIT_REVISION"), env.get("GIT_SHA"), env.get("SHA1"));
        }
        if (repoUrl == null || branch == null) {
            if (gitScm != null) {
                if (repoUrl == null) {
                    List<UserRemoteConfig> remotes = gitScm.getUserRemoteConfigs();
                    if (!remotes.isEmpty()) repoUrl = remotes.get(0).getUrl();
                }
                if (branch == null && !gitScm.getBranches().isEmpty()) {
                    branch = normalizeBranch(gitScm.getBranches().get(0).getName(), remoteNames);
                }
            }
        }
        if (branch == null) branch = "unknown";
        if (commit == null) commit = "unknown";
        return new RepoDetails(repoUrl, branch, commit);
    }
    /**
     * Evaluates whether a {@link ScanSummary} meets or exceeds a configured severity threshold.
     */
    static boolean meetsThreshold(ScanSummary s, String threshold) {
        if (s == null) return false;
        String t = (threshold == null ? "high" : threshold).trim().toLowerCase(Locale.ROOT);
        return switch (t) {
            case "critical" -> s.critical() > 0;
            case "high" -> s.critical() + s.high() > 0;
            case "medium" -> s.critical() + s.high() + s.medium() > 0;
            case "low" -> s.totalFindings() > 0;
            default -> s.critical() + s.high() > 0;
        };
    }

    // ---- ANSI helpers (kept private — used only for non-handler output) ----
    private static final String RESET = "\u001B[0m";

    private static String ansi(String code, String s) {
        return "\u001B[" + code + "m" + s + RESET;
    }

    private static String bold(String s) {
        return ansi("1", s);
    }

    private static String yellow(String s) {
        return ansi("33", s);
    }

    private static String green(String s) {
        return ansi("32", s);
    }

    private static String cyan(String s) {
        return ansi("36", s);
    }

    private static String redBg(String s) {
        return ansi("41;1", s);
    }

    private static String nullSafe(String s) {
        return s == null ? "(none)" : s;
    }

    // ============================================================
    // Descriptor (unchanged from Step 5)
    // ============================================================

    @Symbol("mooleScan")
    @Extension
    public static final class DescriptorImpl extends BuildStepDescriptor<Builder> {

        private static final ListBoxModel.Option FAILED_TO_LOAD =
                new ListBoxModel.Option("(failed to load — check Jenkins log)", "");
        private static final long PROJECTS_CACHE_TTL_MILLIS = 30_000L;
        private static final Map<String, CachedProjects> PROJECTS_CACHE = new ConcurrentHashMap<>();
        private record CachedProjects(List<ProjectWithEnvs> data, long expiresAtMillis) {}

        @Override
        public boolean isApplicable(Class<? extends AbstractProject> jobType) {
            return true;
        }

        @Override
        public String getDisplayName() {
            return "Invoke Moole Security task";
        }

        public ListBoxModel doFillCredentialsIdItems(@AncestorInPath Item item,
                                                     @QueryParameter String credentialsId) {
            checkPermission(item);
            StandardListBoxModel m = new StandardListBoxModel();
            m.includeEmptyValue();
            if (item == null) return m.includeCurrentValue(credentialsId);
            m.includeMatchingAs(
                    ACL.SYSTEM2,
                    item,
                    MooleApiToken.class,
                    Collections.<DomainRequirement>emptyList(),
                    CredentialsMatchers.always()
            );
            m.includeCurrentValue(credentialsId);
            return m;
        }

        public ListBoxModel doFillScaSeverityThresholdItems(@AncestorInPath Item item) {
            checkPermission(item);
            return severityItems();
        }

        public ListBoxModel doFillSastSeverityThresholdItems(@AncestorInPath Item item) {
            checkPermission(item);
            return severityItems();
        }
        public ListBoxModel doFillDockerSeverityThresholdItems() {
            return severityItems();   // reuse the existing helper that builds critical/high/medium/low
        }

        private static ListBoxModel severityItems() {
            ListBoxModel m = new ListBoxModel();
            m.add("Low", "low");
            m.add("Medium", "medium");
            m.add("High", "high");
            m.add("Critical", "critical");
            return m;
        }

        public ListBoxModel doFillProjectIdItems(@AncestorInPath Item item,
                                                 @QueryParameter String credentialsId,
                                                 @QueryParameter String projectId) {
            checkPermission(item);

            ListBoxModel m = new ListBoxModel();
            String current = Util.fixEmptyAndTrim(projectId);
            m.add("— select —", "");

            String credId = Util.fixEmptyAndTrim(credentialsId);
            if (credId == null) {
                selectCurrent(m, current);
                return m;
            }

            MooleApiToken cred = lookupToken(item, credId);
            if (cred == null) {
                selectCurrent(m, current);
                return m;
            }

            try {
                List<ProjectWithEnvs> projects = fetchProjectsAndEnvs(cred);
                for (ProjectWithEnvs p : projects) {
                    m.add(p.projectName(), p.projectId());
                }
            } catch (LookupFailedException e) {
                LOG.log(Level.WARNING, "Project list lookup failed: " + e.getMessage(), e);
                m.add(FAILED_TO_LOAD);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                LOG.log(Level.WARNING, "Project list lookup interrupted", e);
                m.add(FAILED_TO_LOAD);
            }

            selectCurrent(m, current);
            return m;
        }

        public ListBoxModel doFillEnvironmentItems(@AncestorInPath Item item,
                                                   @QueryParameter String credentialsId,
                                                   @QueryParameter String projectId,
                                                   @QueryParameter String environment) {
            checkPermission(item);

            ListBoxModel m = new ListBoxModel();
            String current = Util.fixEmptyAndTrim(environment);
            m.add("— select —", "");

            String credId = Util.fixEmptyAndTrim(credentialsId);
            if (credId == null) {
                selectCurrent(m, current);
                return m;
            }

            MooleApiToken cred = lookupToken(item, credId);
            if (cred == null) {
                selectCurrent(m, current);
                return m;
            }

            String pid = Util.fixEmptyAndTrim(projectId);
            if (pid == null) {
                selectCurrent(m, current);
                return m;
            }

            try {
                List<ProjectWithEnvs> projects = fetchProjectsAndEnvs(cred);
                ProjectWithEnvs match = projects.stream()
                        .filter(p -> pid.equals(p.projectId()))
                        .findFirst()
                        .orElse(null);
                if (match != null) {
                    for (EnvOption env : match.envs()) {
                        m.add(env.name(), env.id());
                    }
                }
            } catch (LookupFailedException e) {
                LOG.log(Level.WARNING, "Environment list lookup failed: " + e.getMessage(), e);
                m.add(FAILED_TO_LOAD);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                LOG.log(Level.WARNING, "Environment list lookup interrupted", e);
                m.add(FAILED_TO_LOAD);
            }

            selectCurrent(m, current);
            return m;
        }

        // ---- Permission helper ----
        private static void checkPermission(Item item) {
            if (item == null) {
                Jenkins.get().checkPermission(Jenkins.ADMINISTER);
            } else {
                item.checkPermission(Item.CONFIGURE);
            }
        }

        // ---- Other helpers ----

        private MooleApiToken lookupToken(Item item, String credId) {
            List<DomainRequirement> dr = Collections.emptyList();
            MooleApiToken cred = null;
            if (item != null) {
                cred = CredentialsMatchers.firstOrNull(
                        CredentialsProvider.lookupCredentialsInItem(
                                MooleApiToken.class, item, Jenkins.getAuthentication2(), dr),
                        CredentialsMatchers.withId(credId));
            }
            if (cred == null) {
                cred = CredentialsMatchers.firstOrNull(
                        CredentialsProvider.lookupCredentials(
                                MooleApiToken.class, Jenkins.get(),
                                ACL.SYSTEM, new DomainRequirement[0]),
                        CredentialsMatchers.withId(credId));
            }
            return cred;
        }

        private void selectCurrent(ListBoxModel m, String current) {
            if (current == null) return;
            boolean matched = false;
            for (ListBoxModel.Option o : m) {
                if (current.equals(o.value)) {
                    o.selected = true;
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                for (ListBoxModel.Option o : m) {
                    if (current.equalsIgnoreCase(o.name)) {
                        o.selected = true;
                        matched = true;
                        break;
                    }
                }
            }
            if (!matched) {
                m.add(1, new ListBoxModel.Option(current + " (saved)", current, true));
            }
        }

        /**
         * Calls {@code GET listProjectsAndEnvsPath} with {@code X-Api-Token}
         * and parses the combined response.
         */
        private List<ProjectWithEnvs> fetchProjectsAndEnvs(MooleApiToken cred)
                throws LookupFailedException, InterruptedException {

            String cacheKey = cred.getId();
            long now = System.currentTimeMillis();

            CachedProjects cached = PROJECTS_CACHE.get(cacheKey);
            if (cached != null && cached.expiresAtMillis() > now) {
                return cached.data();
            }

            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(connectTimeout())
                    .build();

            HttpRequest request = HttpRequest.newBuilder(uri("listProjectsAndEnvsPath"))
                    .timeout(readTimeout())
                    .header("Accept", "application/json")
                    .header("X-Api-Token", cred.getSecret().getPlainText())
                    .header("User-Agent", "moole-jenkins-plugin")
                    .GET()
                    .build();

            HttpResponse<String> resp;
            try {
                resp = http.send(request, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                throw new LookupFailedException("I/O error: " + e.getMessage(), e);
            }

            int status = resp.statusCode();
            if (status < 200 || status >= 300) {
                throw new LookupFailedException("HTTP " + status
                        + " body=" + truncate(resp.body(), 256));
            }

            List<ProjectWithEnvs> data = parseProjectsAndEnvs(resp.body());
            PROJECTS_CACHE.put(cacheKey,
                    new CachedProjects(data, now + PROJECTS_CACHE_TTL_MILLIS));
            return data;
        }

        /**
         * Parses the combined {@code listProjectsAndEnvs} response.
         *
         * <p>Expected shape:
         * <pre>
         * {
         *   "Projects": [
         *     { "projectId": "...", "projectName": "...",
         *       "envs": [ { "envId": "...", "envName": "..." }, ... ] }
         *   ]
         * }
         * </pre>
         *
         * <p>Tolerates {@code projects} (lowercase) for forward compatibility.
         * Ignores {@code projectOwner} fields.
         */
        private List<ProjectWithEnvs> parseProjectsAndEnvs(String body) {
            List<ProjectWithEnvs> out = new ArrayList<>();
            if (body == null || body.isBlank()) return out;

            try {
                JsonNode root = MAPPER.readTree(body);
                JsonNode arr = root.get("Projects");
                if (arr == null || arr.isNull()) arr = root.get("projects");
                if (arr == null || !arr.isArray()) return out;

                for (JsonNode p : arr) {
                    String pid = textOrNull(p, "projectId");
                    String name = textOrNull(p, "projectName");
                    if (pid == null || name == null) continue;

                    List<EnvOption> envs = new ArrayList<>();
                    JsonNode envsNode = p.get("envs");
                    if (envsNode != null && envsNode.isArray()) {
                        for (JsonNode e : envsNode) {
                            String eid = textOrNull(e, "envId");
                            String ename = textOrNull(e, "envName");
                            if (eid != null && ename != null) {
                                envs.add(new EnvOption(eid, ename));
                            }
                        }
                    }
                    out.add(new ProjectWithEnvs(pid, name, envs));
                }
            } catch (IOException e) {
                LOG.log(Level.WARNING, "Failed to parse listProjectsAndEnvs response", e);
            }
            return out;
        }

        /**
         * Internal exception so descriptor methods can give useful failure messages.
         */
        private static final class LookupFailedException extends Exception {
            LookupFailedException(String msg) {
                super(msg);
            }

            LookupFailedException(String msg, Throwable cause) {
                super(msg, cause);
            }
        }

        private static String textOrNull(JsonNode node, String field) {
            if (node == null) return null;
            JsonNode n = node.get(field);
            if (n == null || n.isNull()) return null;
            String s = n.asText(null);
            return (s == null || s.isBlank()) ? null : s.trim();
        }

        private static String truncate(String s, int max) {
            if (s == null) return "";
            return s.length() <= max ? s : s.substring(0, max) + "…[truncated]";
        }
    }
}