package io.jenkins.plugins.moole;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.umd.cs.findbugs.annotations.NonNull;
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
import hudson.util.Secret;
import io.jenkins.plugins.moole.api.MooleApiClient;
import io.jenkins.plugins.moole.api.MooleApiException;
import io.jenkins.plugins.moole.api.WorkspaceArchiver;
import io.jenkins.plugins.moole.api.dto.ScanSubmitRequest;
import io.jenkins.plugins.moole.api.dto.ScanSubmitResponse;
import io.jenkins.plugins.moole.config.MooleProperties;
import io.jenkins.plugins.moole.credentials.MooleApiToken;
import io.jenkins.plugins.moole.event.ConsoleEventHandler;
import io.jenkins.plugins.moole.event.ConsoleStyle;
import io.jenkins.plugins.moole.event.ScanState;
import io.jenkins.plugins.moole.model.*;
import jenkins.model.Jenkins;
import jenkins.tasks.SimpleBuildStep;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.*;
import org.kohsuke.stapler.verb.POST;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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

    /** IaC threshold value meaning "IaC findings never fail the build". */
    private static final String IAC_OFF = "off";

    public enum IssuesAction { CONTINUE, FAIL }

    private String credentialsId;
    private String projectId;
    private String environment = "DEV";
    private String scaSeverityThreshold = "high";
    private String sastSeverityThreshold = "high";
    /** Null (jobs saved before IaC existed) and "off": IaC findings never fail the build. */
    private String iacSeverityThreshold;
    private boolean failBuildOnErrors = true;
    private IssuesAction onIssuesFound = IssuesAction.CONTINUE;
    /** ANSI colors in the console; only readable with a plugin such as AnsiColor. */
    private boolean colorOutput;

    @DataBoundConstructor
    public MooleBuilder() {}

    // ---- Getters ----
    public String getCredentialsId() { return credentialsId; }
    public String getProjectId() { return projectId; }
    public String getEnvironment() {
        String v = Util.fixEmptyAndTrim(environment);
        return v != null ? v : "DEV";
    }
    public String getScaSeverityThreshold()  { return scaSeverityThreshold; }
    public String getSastSeverityThreshold() { return sastSeverityThreshold; }
    public String getIacSeverityThreshold()  { return iacSeverityThreshold != null ? iacSeverityThreshold : IAC_OFF; }
    public boolean isFailBuildOnErrors() { return failBuildOnErrors; }
    public IssuesAction getOnIssuesFound() { return onIssuesFound; }
    public boolean isColorOutput() { return colorOutput; }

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
    public void setIacSeverityThreshold(String v) {
        String t = v == null ? IAC_OFF : v.trim().toLowerCase(Locale.ROOT);
        this.iacSeverityThreshold = ALLOWED_SEVERITIES.contains(t) ? t : IAC_OFF;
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
    public void setColorOutput(boolean colorOutput) {
        this.colorOutput = colorOutput;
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
    public void perform(@NonNull Run<?, ?> run, @NonNull FilePath workspace, @NonNull EnvVars env,
                        @NonNull Launcher launcher, @NonNull TaskListener listener)
            throws InterruptedException, IOException {

        ConsoleStyle style = new ConsoleStyle(colorOutput);
        listener.getLogger().println(style.cyan("› ") + style.bold("Starting Moole Security Scanner…"));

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
        CredentialsProvider.track(run, cred);
        String apiToken = cred.getSecret().getPlainText();

        // --- 2. Resolve repo metadata ---
        RepoDetails repo = resolveRepoDetails(run, env);
        listener.getLogger().println("[Moole] Repo   : " + nullSafe(repo.repoUrl()));
        listener.getLogger().println("[Moole] Branch : " + nullSafe(repo.branch()));
        listener.getLogger().println("[Moole] Commit : " + nullSafe(repo.commit()));

        // --- 3. Archive workspace + run scan with try/finally cleanup ---
        FilePath tarball = null;
        ScanState state = new ScanState();

        try {
            listener.getLogger().println(style.cyan("› ") + "Archiving workspace…");
            tarball = WorkspaceArchiver.archive(workspace);
            listener.getLogger().println(style.cyan("› ") + "Archive ready (" + tarball.length()
                    + " bytes compressed)");

            ScanSubmitRequest request = ScanSubmitRequest.forJenkins(
                    projectId,
                    getEnvironment(),
                    repo.repoUrl(),
                    repo.branch(),
                    repo.commit());

            MooleApiClient client = new MooleApiClient(
                    connectTimeout(), readTimeout(), streamTimeout());

            // --- 4. Submit ---
            listener.getLogger().println(style.cyan("› ") + "Submitting scan…");
            ScanSubmitResponse submitResp = client.submitScan(uri("scanPath"), request, apiToken, tarball);
            long scanStartNanos = System.nanoTime();
            listener.getLogger().println(style.cyan("› ") + "Scan accepted: scanId=" + submitResp.scanId());
            // --- 5. Stream SSE events ---
            URI eventsUri = MooleApiClient.defaultEventsUri(submitResp.scanId());

            ConsoleEventHandler handler = new ConsoleEventHandler(listener, state, scanStartNanos, style);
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
            cleanupTarball(tarball, listener, style);
        }

        // --- 7. Evaluate thresholds ---
        evaluateAndReportThresholds(state, listener, style);
    }

    /**
     * Examines collected scan-type results against configured thresholds.
     * When {@code onIssuesFound == FAIL} and either threshold is met, throws
     * {@link AbortException}.
     */
    private void evaluateAndReportThresholds(ScanState state, TaskListener listener, ConsoleStyle style)
            throws AbortException {
        boolean shouldFail = (onIssuesFound == IssuesAction.FAIL);

        boolean scaTriggered = state.scaResult().isPresent()
                && meetsThreshold(state.scaResult().get().scanSummary(), scaSeverityThreshold);
        boolean sastTriggered = state.sastResult().isPresent()
                && meetsThreshold(state.sastResult().get().scanSummary(), sastSeverityThreshold);
        String iacThreshold = getIacSeverityThreshold();
        boolean iacTriggered = !IAC_OFF.equals(iacThreshold) && state.iacResult().isPresent()
                && meetsThreshold(state.iacResult().get().scanSummary(), iacThreshold);

        if (!shouldFail) {
            if (scaTriggered)  listener.getLogger().println(style.yellow("[!] ")
                    + "SCA threshold '" + scaSeverityThreshold + "' met (continuing as configured)");
            if (sastTriggered) listener.getLogger().println(style.yellow("[!] ")
                    + "SAST threshold '" + sastSeverityThreshold + "' met (continuing as configured)");
            if (iacTriggered)  listener.getLogger().println(style.yellow("[!] ")
                    + "IaC threshold '" + iacThreshold + "' met (continuing as configured)");
            return;
        }

        List<String> reasons = new ArrayList<>();
        if (scaTriggered)  reasons.add("SCA '"  + scaSeverityThreshold  + "'");
        if (sastTriggered) reasons.add("SAST '" + sastSeverityThreshold + "'");
        if (iacTriggered)  reasons.add("IaC '"  + iacThreshold          + "'");

        if (!reasons.isEmpty()) {
            String msg = "Threshold met: " + String.join(", ", reasons);
            listener.getLogger().println(style.redBg("  FAIL  ") + " " + msg);
            throw new AbortException("[Moole] " + msg + ". Failing build.");
        }

        listener.getLogger().println(style.green("✓ ") + "All thresholds passed.");
    }

    private static void cleanupTarball(FilePath tarball, TaskListener listener, ConsoleStyle style) {
        if (tarball == null) return;
        try {
            if (tarball.exists()) tarball.delete();
        } catch (IOException | InterruptedException e) {
            // Tarball cleanup failure isn't worth failing the build over.
            LOG.log(Level.FINE, "Failed to delete workspace tarball: " + e.getMessage(), e);
            listener.getLogger().println(style.yellow("[!] ")
                    + "Could not delete tarball " + tarball.getRemote() + ": " + e.getMessage());
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        }
    }

    // ---- Repo metadata resolution ----
    private static String normalizeBranch(String name) {
        if (name == null) return null;
        String n = name.trim();
        if (n.startsWith("refs/heads/")) n = n.substring("refs/heads/".length());
        if (n.startsWith("origin/"))     n = n.substring("origin/".length());
        return n;
    }

    private static String firstNonBlank(String... s) {
        if (s == null) return null;
        for (String v : s) if (v != null && !v.trim().isEmpty()) return v.trim();
        return null;
    }

    private RepoDetails resolveRepoDetails(Run<?, ?> run, EnvVars env) {
        String repoUrl = null, branch = null, commit = null;

        BuildData buildData = run.getAction(BuildData.class);
        if (buildData != null) {
            Set<String> urls = buildData.getRemoteUrls();
            if (urls != null && !urls.isEmpty()) repoUrl = urls.iterator().next();
            Revision rev = buildData.getLastBuiltRevision();
            if (rev != null) {
                commit = rev.getSha1String();
                if (rev.getBranches() != null && !rev.getBranches().isEmpty()) {
                    Branch br = rev.getBranches().iterator().next();
                    branch = normalizeBranch(br.getName());
                }
            }
        }
        if (repoUrl == null || branch == null || commit == null) {
            if (repoUrl == null) repoUrl = firstNonBlank(env.get("GIT_URL"),
                    env.get("GIT_URL_1"), env.get("GIT_URL_2"));
            if (branch == null)  branch = normalizeBranch(firstNonBlank(env.get("GIT_BRANCH"),
                    env.get("BRANCH_NAME")));
            if (commit == null)  commit = firstNonBlank(env.get("GIT_COMMIT"),
                    env.get("GIT_REVISION"), env.get("GIT_SHA"), env.get("SHA1"));
        }
        if (repoUrl == null || branch == null) {
            Job<?, ?> job = run.getParent();
            if (job instanceof AbstractProject) {
                SCM scm = ((AbstractProject<?, ?>) job).getScm();
                if (scm instanceof GitSCM) {
                    GitSCM git = (GitSCM) scm;
                    if (repoUrl == null) {
                        List<UserRemoteConfig> remotes = git.getUserRemoteConfigs();
                        if (!remotes.isEmpty()) repoUrl = remotes.get(0).getUrl();
                    }
                    if (branch == null && !git.getBranches().isEmpty()) {
                        branch = normalizeBranch(git.getBranches().get(0).getName());
                    }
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
            case "high"     -> s.critical() + s.high() > 0;
            case "medium"   -> s.critical() + s.high() + s.medium() > 0;
            case "low"      -> s.totalFindings() > 0;
            default         -> s.critical() + s.high() > 0;
        };
    }

    private static String nullSafe(String s) { return s == null ? "(none)" : s; }

    // ============================================================
    // Descriptor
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

        @POST
        public ListBoxModel doFillCredentialsIdItems(@AncestorInPath Item item,
                                                     @QueryParameter String credentialsId) {
            StandardListBoxModel m = new StandardListBoxModel();
            if (!canConfigure(item)) {
                // Read-only viewers see the saved selection, not the other tokens.
                String current = Util.fixEmpty(credentialsId);
                return current == null ? m : m.includeCurrentValue(current);
            }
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

        // The severity lists are fixed and hold nothing private, so they need no permission check.
        // The suppressions tell the Jenkins Security Scan so.
        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]")
        public ListBoxModel doFillScaSeverityThresholdItems() {
            return severityItems();
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]")
        public ListBoxModel doFillSastSeverityThresholdItems() {
            return severityItems();
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]")
        public ListBoxModel doFillIacSeverityThresholdItems() {
            ListBoxModel m = severityItems();
            m.add(0, new ListBoxModel.Option("Off (never fail the build)", IAC_OFF));
            return m;
        }

        private static ListBoxModel severityItems() {
            ListBoxModel m = new ListBoxModel();
            m.add("Low",      "low");
            m.add("Medium",   "medium");
            m.add("High",     "high");
            m.add("Critical", "critical");
            return m;
        }

        @POST
        public ListBoxModel doFillProjectIdItems(@AncestorInPath Item item,
                                                 @QueryParameter String credentialsId,
                                                 @QueryParameter String projectId) {
            String current = Util.fixEmptyAndTrim(projectId);
            if (!canConfigure(item)) return savedValueOnly(current);

            ListBoxModel m = new ListBoxModel();
            m.add("— select —", "");

            String credId = Util.fixEmptyAndTrim(credentialsId);
            if (credId == null) { selectCurrent(m, current); return m; }

            MooleApiToken cred = lookupToken(item, credId);
            if (cred == null) { selectCurrent(m, current); return m; }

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

        @POST
        public ListBoxModel doFillEnvironmentItems(@AncestorInPath Item item,
                                                   @QueryParameter String credentialsId,
                                                   @QueryParameter String projectId,
                                                   @QueryParameter String environment) {
            String current = Util.fixEmptyAndTrim(environment);
            if (!canConfigure(item)) return savedValueOnly(current);

            ListBoxModel m = new ListBoxModel();
            m.add("— select —", "");

            String credId = Util.fixEmptyAndTrim(credentialsId);
            if (credId == null) { selectCurrent(m, current); return m; }

            MooleApiToken cred = lookupToken(item, credId);
            if (cred == null) { selectCurrent(m, current); return m; }

            String pid = Util.fixEmptyAndTrim(projectId);
            if (pid == null) { selectCurrent(m, current); return m; }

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

        // ---- Permission helpers ----

        /**
         * Whether the user may change this step: Item CONFIGURE, or ADMINISTER when there is no
         * item. Users who can only view the form get the saved values and nothing else, so they
         * can't list tokens or use a stored token to query Moole.
         */
        private static boolean canConfigure(Item item) {
            return item == null
                    ? Jenkins.get().hasPermission(Jenkins.ADMINISTER)
                    : item.hasPermission(Item.CONFIGURE);
        }

        private static ListBoxModel savedValueOnly(String current) {
            ListBoxModel m = new ListBoxModel();
            if (current != null) m.add(new ListBoxModel.Option(current, current, true));
            return m;
        }

        // ---- Other helpers ----

        /**
         * Resolves the selected token with the same visibility as the credentials dropdown:
         * credentials available to {@code item}, or global ones when there is no item (the
         * caller has already checked CONFIGURE / ADMINISTER).
         */
        private MooleApiToken lookupToken(Item item, String credId) {
            List<DomainRequirement> dr = Collections.emptyList();
            List<MooleApiToken> available = item != null
                    ? CredentialsProvider.lookupCredentialsInItem(MooleApiToken.class, item, ACL.SYSTEM2, dr)
                    : CredentialsProvider.lookupCredentialsInItemGroup(
                            MooleApiToken.class, Jenkins.get(), ACL.SYSTEM2, dr);
            return CredentialsMatchers.firstOrNull(available, CredentialsMatchers.withId(credId));
        }

        /**
         * Cache key for the project list: a hash of the token itself, not the credential ID.
         * Folders can hold different credentials under the same ID, and a rotated token must
         * not be answered from the old token's cached projects.
         */
        static String projectsCacheKey(Secret token) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest(token.getPlainText().getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(digest);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException("SHA-256 not available", e);
            }
        }

        private void selectCurrent(ListBoxModel m, String current) {
            if (current == null) return;
            boolean matched = false;
            for (ListBoxModel.Option o : m) {
                if (current.equals(o.value)) { o.selected = true; matched = true; break; }
            }
            if (!matched) {
                for (ListBoxModel.Option o : m) {
                    if (current.equalsIgnoreCase(o.name)) { o.selected = true; matched = true; break; }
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

            String cacheKey = projectsCacheKey(cred.getSecret());
            long now = System.currentTimeMillis();

            CachedProjects cached = PROJECTS_CACHE.get(cacheKey);
            if (cached != null && cached.expiresAtMillis() > now) {
                return cached.data();
            }

            HttpClient http = ProxyConfiguration.newHttpClientBuilder()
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
                    String pid  = textOrNull(p, "projectId");
                    String name = textOrNull(p, "projectName");
                    if (pid == null || name == null) continue;

                    List<EnvOption> envs = new ArrayList<>();
                    JsonNode envsNode = p.get("envs");
                    if (envsNode != null && envsNode.isArray()) {
                        for (JsonNode e : envsNode) {
                            String eid   = textOrNull(e, "envId");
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

        /** Internal exception so descriptor methods can give useful failure messages. */
        private static final class LookupFailedException extends Exception {
            LookupFailedException(String msg) { super(msg); }
            LookupFailedException(String msg, Throwable cause) { super(msg, cause); }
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