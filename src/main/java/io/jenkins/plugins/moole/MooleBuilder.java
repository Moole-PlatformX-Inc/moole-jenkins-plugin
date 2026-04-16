package io.jenkins.plugins.moole;

import com.cloudbees.plugins.credentials.CredentialsMatchers;
import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.common.StandardListBoxModel;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import hudson.*;
import hudson.console.HyperlinkNote;
import hudson.model.*;
import hudson.plugins.git.Branch;
import hudson.plugins.git.GitSCM;
import hudson.plugins.git.Revision;
import hudson.plugins.git.UserRemoteConfig;
import hudson.plugins.git.util.BuildData;
import hudson.scm.SCM;
import hudson.tasks.BuildStepDescriptor;
import hudson.tasks.Builder;
import hudson.util.FormValidation;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.moole.credentials.MooleToken;
import io.jenkins.plugins.moole.model.EnvOption;
import io.jenkins.plugins.moole.model.ProjectOption;
import io.jenkins.plugins.moole.model.RepoDetails;
import io.jenkins.plugins.moole.model.ScanResult;
import jenkins.model.Jenkins;
import jenkins.tasks.SimpleBuildStep;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;
import org.apache.commons.lang3.tuple.Pair;
import org.jenkinsci.Symbol;
import org.kohsuke.stapler.*;
import hudson.security.ACL;
import com.cloudbees.plugins.credentials.domains.DomainRequirement;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

import java.io.IOException;
import java.util.Collections;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MooleBuilder extends Builder implements SimpleBuildStep {


    private static final Logger LOG = Logger.getLogger(MooleBuilder.class.getName());
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private String credentialsId;
    private String projectName;
    private static final List<String> PRIORITY = Arrays.asList(
            "pom.xml", "build.gradle", "package.json", "go.mod", "composer.json"
    );
    private static final URI MYTOOL_API_URI = URI.create("http://34.36.241.194:80/api/scanner/ci-cd/scan");
    private static final URI MOOLE_ENV_API = URI.create("http://34.36.241.194:80/api/resource/management/project/listProjectEnvs");
    private static final java.net.URI MOOLE_PROJECTS_API = URI.create("http://34.36.241.194:80/api/resource/management/api-user/listProjects");
    private boolean failBuildOnErrors = true;
    private boolean monitorOnBuild = true;
    public enum IssuesAction { CONTINUE, FAIL }
    private String severityThreshold = "high";
    private String environment = "DEV";
    private String projectId;



    public String getProjectId() { return projectId; }
    public String getEnvironment() {
        // always hand back a non-empty value
        String v = Util.fixEmptyAndTrim(environment);
        return v != null ? v : "DEV";
    }

    private IssuesAction onIssuesFound = IssuesAction.CONTINUE;

    public IssuesAction getOnIssuesFound() { return onIssuesFound; }

    @DataBoundSetter
    public void setOnIssuesFound(IssuesAction onIssuesFound) {
        LOG.log(Level.INFO, "setOnIssuesFound called with {0}", onIssuesFound);
        this.onIssuesFound = (onIssuesFound != null) ? onIssuesFound : IssuesAction.CONTINUE;
    }
    List<DomainRequirement> dr = Collections.<DomainRequirement>emptyList();

    @DataBoundConstructor
    public MooleBuilder() {}

    public String getCredentialsId() { return credentialsId; }
    public String getProjectName() { return projectName; }
    public boolean isFailBuildOnErrors() { return failBuildOnErrors; }
    public boolean isMonitorOnBuild() { return monitorOnBuild; }
    public String getSeverityThreshold() { return severityThreshold; }

    @DataBoundSetter
    public void setCredentialsId(String credentialsId) { this.credentialsId = credentialsId; }

    @DataBoundSetter
    public void setEnvironment(String environment) {
        String v = Util.fixEmptyAndTrim(environment);
        this.environment = (v != null) ? v : "DEV";
    }

    @DataBoundSetter
    public void setProjectId(String projectId) { this.projectId = hudson.Util.fixEmptyAndTrim(projectId); }

    @DataBoundSetter
    public void setProjectName(String projectName) { this.projectName = projectName; }

    @DataBoundSetter
    public void setFailBuildOnErrors(boolean failBuildOnErrors) { this.failBuildOnErrors = failBuildOnErrors; }

    @DataBoundSetter
    public void setMonitorOnBuild(boolean monitorOnBuild) { this.monitorOnBuild = monitorOnBuild; }

    @DataBoundSetter
    public void setSeverityThreshold(String severityThreshold) { this.severityThreshold = severityThreshold; }

    @Deprecated
    @DataBoundSetter
    public void setLetBuildContinue(boolean b) {
        LOG.log(Level.INFO, "setLetBuildContinue called with {0}", b);
        onIssuesFound = b ? IssuesAction.CONTINUE : IssuesAction.FAIL;
    }

    @Deprecated
    public boolean isLetBuildContinue() { return onIssuesFound != IssuesAction.FAIL; }

    private static final String RESET = "\u001B[0m";
    private static String ansi(String code) { return "\u001B[" + code + "m"; }
    private static final String BOLD = ansi("1");
    private static final String DIM  = ansi("2");
    private static final String RED  = ansi("31");
    private static final String YEL  = ansi("33");
    private static final String GRN  = ansi("32");
    private static final String CYN  = ansi("36");
    private static final String BGRED= ansi("41");
    private static final String BGGN = ansi("42");

    private static String c(String color, String s){ return color + s + RESET; }
    private static String b(String s){ return BOLD + s + RESET; }

    private static final java.util.regex.Pattern ANSI_RX =
            java.util.regex.Pattern.compile("\u001B\\[[;\\d]*m");
    private static int visLen(String s){ return ANSI_RX.matcher(s).replaceAll("").length(); }
    private static void headline(hudson.model.TaskListener l, String msg) {
        l.getLogger().println(c(CYN, "› ") + b(msg));
    }
    private static void printBox(hudson.model.TaskListener l, java.util.List<String> lines) {
        // Unicode borders (fallback to ASCII if terminal can’t display)
        String H="─", V="│", TL="┏", TR="┓", BL="┗", BR="┛";
        try { "┏".codePointAt(0); } catch (Throwable t) { H="-"; V="|"; TL="+"; TR="+"; BL="+"; BR="+"; }

        int width = 0;
        for (String s : lines) width = Math.max(width, visLen(s));
        width = Math.max(width, 40); // minimum width
        String top = TL + H.repeat(width + 2) + TR;
        String bot = BL + H.repeat(width + 2) + BR;

        java.io.PrintStream out = l.getLogger();
        out.println(c(CYN, top));
        for (String s : lines) {
            int pad = width - visLen(s);
            out.println(c(CYN, V + " ") + s + " ".repeat(Math.max(0, pad)) + c(CYN, " " + V));
        }
        out.println(c(CYN, bot));
    }

    // Clickable link
    private static void printLink(TaskListener listener, String url, String label) {
        listener.getLogger().println(HyperlinkNote.encodeTo(url, label));
    }

    @Override
    public void perform(Run<?, ?> run, FilePath workspace, Launcher launcher, TaskListener listener) throws InterruptedException, IOException {

        headline(listener, "Starting Moole Security Scanner tool…");

        if (credentialsId == null || credentialsId.isEmpty()) {
            listener.error("No credentials selected.");
            throw new IOException("Missing credentialsId");
        }

        LOG.log(Level.INFO, "perform(): effective onIssuesFound = {0}", onIssuesFound);

        MooleToken cred = CredentialsProvider.findCredentialById(
                credentialsId,
                MooleToken.class,
                run,   // <-- context is the Run, so Jenkins figures out permissions/ACL
                dr
        );
        if (cred == null) {
            listener.error("Could not find Moole credentials with id: " + credentialsId);
            throw new IOException("Credentials not found");
        }
        TokenType type = cred.getTokenType();
        //listener.getLogger().println("Environment: " + getEnvironment());

        String buildFile = detectRootBuildFiles(workspace);
        if (buildFile==null) {
            headline(listener, "No recognized root-level build files found.");
        } else {
            listener.getLogger().println(
                    c(CYN, "› ") + "Detected root build file: " + b(buildFile)
            );
            FilePath target = workspace.child(buildFile);
            String content = null; // cap at 256 KB for safety
            try {
                content = readTextFile(target, 256 * 1024);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            String contentB64 = Base64.getEncoder()
                    .encodeToString(content.getBytes(StandardCharsets.UTF_8));

            // pull the secret safely
            String tokenPlain = cred.getSecret().getPlainText(); // DO NOT log this
            RepoDetails repo = resolveRepoDetails(run, listener);
            listener.getLogger().println("[Moole] Repo   : " + (repo.repoUrl()!=null?repo.repoUrl():"(none)"));
            listener.getLogger().println("[Moole] Branch : " + repo.branch());
            listener.getLogger().println("[Moole] Commit : " + repo.commit());
            String body = buildRequestJson(buildFile, contentB64, getEnvironment(), type, tokenPlain,
                    repo.repoUrl(), repo.branch(),
                    (type == TokenType.PAT ? getProjectName() : null),
                    (type == TokenType.PROJECT_TOKEN ? getProjectId() : null));
            try {
                String response = postJson(MYTOOL_API_URI, body, listener);
                ScanResult resultsFromScanner = computeTotalsFromApiJson(response);

                List<String> box = new java.util.ArrayList<>();
                box.add(b("Moole Security — Summary"));
                //box.add("Environment   : " + b(getEnvironment().));
                box.add("Repository    : " + (repo.repoUrl() != null ? repo.repoUrl() : "(none)"));
                box.add("Branch        : " + (repo.branch()!= null ? repo.branch(): "(unknown)"));
                box.add("Packages      : " + b(String.valueOf(resultsFromScanner.getTotalPackages())));
                box.add("Vulnerabilities: " + b(String.valueOf(resultsFromScanner.getTotalUniqueVulns())));
                box.add("Severity      : " +
                        c(RED, "Critical=" + resultsFromScanner.getCritical()) + "  " +
                        c(RED, "High="     + resultsFromScanner.getHigh())     + "  " +
                        c(YEL, "Medium="   + resultsFromScanner.getMedium())   + "  " +
                        c(GRN, "Low="      + resultsFromScanner.getLow())
                );

                printBox(listener, box);

                String reportUrl = extractReportUrl(response);
                if (reportUrl != null && !reportUrl.isBlank()) {
                    listener.getLogger().print("[Moole] Report: ");
                    printLink(listener, reportUrl, b("Open full report"));
                }

                boolean failMode = (onIssuesFound == IssuesAction.FAIL);
                if (failMode && meetsThreshold(resultsFromScanner, getSeverityThreshold())) {
                    listener.getLogger().println(c(BGRED + BOLD, "  FAIL  ") + " Threshold '" + getSeverityThreshold() + "' met" + RESET);
                    throw new hudson.AbortException("[Moole] Severity threshold '" + getSeverityThreshold() + "' met. Failing build.");
                }

            }catch (AbortException ae) {
                // do NOT swallow – rethrow so Jenkins marks FAILURE
                throw ae;

            }
            catch (Exception ex) {
                listener.error("[Moole] Build failed: " + ex.getMessage());
                if (failBuildOnErrors) {
                    throw new AbortException("Moole Security Build Failed: " + ex.getMessage());
                }
            }

        }
    }

    private String detectRootBuildFiles(FilePath ws) throws IOException, InterruptedException {
        if (ws == null) return null;

        for (String name : PRIORITY) {
            FilePath filePath = ws.child(name);
            if (filePath.exists() && !filePath.isDirectory()) {
                return name;
            }
        }
        return null;
    }

    private String readTextFile(FilePath file, long maxBytes) throws Exception {
        if (!file.exists() || file.isDirectory()) return "";
        long size = 0L;
        try (InputStream in = file.read(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int r;
            while ((r = in.read(buf)) != -1) {
                if (maxBytes > 0 && size + r > maxBytes) {
                    int keep = (int)(maxBytes - size);
                    if (keep > 0) bos.write(buf, 0, keep);
                    size = maxBytes;
                    break;
                }
                bos.write(buf, 0, r);
                size += r;
            }
            String text = bos.toString(StandardCharsets.UTF_8.name());
            if (maxBytes > 0 && file.length() > maxBytes) {
                text += "\n[MyTool] --- content truncated to " + maxBytes + " bytes (file is "
                        + file.length() + " bytes) ---";
            }
            return text;
        }
    }

    private String buildRequestJson(String buildFileName,
                                    String contentB64,
                                    String environment,
                                    TokenType tokenType,
                                    String tokenPlain,
                                    String repoUrl,
                                    String branch,
                                    String projectNameOrNull,
                                    String projectIdOrNull) {
        JSONObject body = new JSONObject();
        body.put("buildFile", buildFileName);
        body.put("buildFileContent", contentB64);
        body.put("envId", environment);
        body.put("tool","JENKINS");
        body.put("repoUrl",repoUrl);
        body.put("branch",branch);

        if (tokenType == TokenType.PROJECT_TOKEN) {
            body.put("projectToken", tokenPlain);
            body.put("projectId", projectIdOrNull);
        } else { // PAT
            body.put("pat", tokenPlain);
            body.put("projectId", projectNameOrNull); // may be null; becomes JSON null
        }
        return body.toString(); // proper JSON
    }

    private String postJson(URI uri, String json, TaskListener listener) throws Exception {
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .build();

        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", "application/json")
                .header("User-Agent", "mytool-jenkins-plugin")
                .header("x-api-key","AbCdEfGh123456")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        //listener.getLogger().println("[MyTool] API response status: " + resp.statusCode());
        String body = resp.body();
        if (body != null && !body.isEmpty()) {
            String out = body.length() > 2000 ? (body.substring(0, 2000) + "…(truncated)") : body;
            //listener.getLogger().println("[MyTool] API response body: " + out);
        }
        return resp.body();
    }
    private String extractReportUrl(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode root = mapper.readTree(json);
            if (root != null && root.isObject()) {
                JsonNode u = root.get("generatedReportUri");
                if (u != null && u.isTextual()) return u.asText();
            }
        } catch (Exception ignored) {}
        return null;
    }


    private ScanResult computeTotalsFromApiJson(String json) {
        if (json == null || json.isBlank()) return new ScanResult(0,0,0,0,0,0);

        try {
            JsonNode root = MAPPER.readTree(json);
            if (root == null || !root.isObject()) return new ScanResult(0,0,0,0,0,0);

            // 1) cves[]: direct counts
            JsonNode cves = root.path("cves");
            int totalVulns = cves.isArray() ? cves.size() : 0;

            int critical = 0, high = 0, medium = 0, low = 0;
            if (cves.isArray()) {
                for (JsonNode cve : cves) {
                    String sev = textUpper(cve, "baseSeverity");
                    if (sev == null) continue;
                    switch (sev) {
                        case "CRITICAL": critical++; break;
                        case "HIGH":     high++;     break;
                        case "MEDIUM":   medium++;   break;
                        case "LOW":      low++;      break;
                        default: /* ignore others */ break;
                    }
                }
            }

            // 2) dependencies -> unique GAV count (array OR stringified JSON array)
            int totalPackages = countUniqueGavs(root.get("dependencies"));

            return new ScanResult(critical, high, medium, low, totalVulns, totalPackages);
        } catch (Exception e) {
            return new ScanResult(0,0,0,0,0,0);
        }
    }

    // ------- helpers -------
    private static String textUpper(JsonNode node, String field) {
        if (node == null) return null;
        JsonNode n = node.get(field);
        if (n == null || n.isNull()) return null;
        String s = n.asText(null);
        if (s == null) return null;
        s = s.trim();
        return s.isEmpty() ? null : s.toUpperCase(java.util.Locale.ROOT);
    }

    private int countUniqueGavs(JsonNode depsNode) {
        if (depsNode == null || depsNode.isNull()) return 0;
        try {
            JsonNode arr = depsNode;
            if (depsNode.isTextual()) {                       // some backends return a JSON string
                arr = MAPPER.readTree(depsNode.asText());
            }
            if (arr == null || !arr.isArray()) return 0;

            java.util.Set<String> gavs = new java.util.HashSet<>();
            java.util.Deque<JsonNode> stack = new java.util.ArrayDeque<>();
            for (JsonNode n : (ArrayNode) arr) stack.push(n);

            while (!stack.isEmpty()) {
                JsonNode n = stack.pop();
                if (n == null || !n.isObject()) continue;

                JsonNode gav = n.get("gav");
                if (gav != null && gav.isTextual()) gavs.add(gav.asText());

                JsonNode kids = n.get("transitiveDependencies");
                if (kids != null && kids.isArray()) {
                    for (JsonNode child : (ArrayNode) kids) stack.push(child);
                }
            }
            return gavs.size();
        } catch (Exception ignore) {
            return 0;
        }
    }

    private static String normalizeBranch(String name) {
        if (name == null) return null;
        String n = name.trim();
        if (n.startsWith("refs/heads/")) n = n.substring("refs/heads/".length());
        if (n.startsWith("origin/")) n = n.substring("origin/".length());
        return n;
    }

    private static String firstNonBlank(String... s) {
        if (s == null) return null;
        for (String v : s) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return null;
    }

    private RepoDetails resolveRepoDetails(Run<?,?> run, TaskListener listener) {
        // 1) Prefer *what was actually built* (Git BuildData)
        String repoUrl = null;
        String branch  = null;
        String commit = null;
        try {
            BuildData buildData = run.getAction(BuildData.class);
            if (buildData != null) {
                Set<String> urls = buildData.getRemoteUrls();
                if (urls != null && !urls.isEmpty()) {
                    repoUrl = urls.iterator().next();
                }
                Revision rev = buildData.getLastBuiltRevision();
                if (rev != null ) {
                    commit = rev.getSha1String();
                    if(rev.getBranches() != null && !rev.getBranches().isEmpty()){
                        Branch b = rev.getBranches().iterator().next();
                        branch = normalizeBranch(b.getName());
                    }
                }
            }

            // 2) Fallback: Environment (common for Pipelines)
            if (repoUrl == null || branch == null || commit == null) {
                EnvVars env = run.getEnvironment(listener);
                if (repoUrl == null) {
                    repoUrl = firstNonBlank(env.get("GIT_URL"), env.get("GIT_URL_1"), env.get("GIT_URL_2"));
                }
                if (branch == null) {
                    branch = normalizeBranch(firstNonBlank(env.get("GIT_BRANCH"), env.get("BRANCH_NAME")));
                }
                if(commit == null){
                    commit  = firstNonBlank(env.get("GIT_COMMIT"), env.get("GIT_REVISION"), env.get("GIT_SHA"), env.get("SHA1"));
                }
            }

            // 3) Fallback: Job SCM config (Freestyle)
            if (repoUrl == null || branch == null) {
                Job<?, ?> job = run.getParent();
                if (job instanceof AbstractProject) {
                    SCM scm = ((AbstractProject<?, ?>) job).getScm();
                    if (scm instanceof GitSCM) {
                        GitSCM git = (GitSCM) scm;
                        if (repoUrl == null) {
                            java.util.List<UserRemoteConfig> remotes = git.getUserRemoteConfigs();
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
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }


    private boolean meetsThreshold(ScanResult s, String threshold) {
        String t = (threshold == null ? "high" : threshold).trim().toLowerCase(Locale.ROOT);
        switch (t) {
            case "critical": return s.getCritical() > 0;
            case "high":     return s.getCritical() + s.getHigh() > 0;
            case "medium":   return s.getCritical() + s.getHigh() + s.getMedium() > 0;
            case "low":      return s.getTotalUniqueVulns() > 0;
            default:         return s.getCritical() + s.getHigh() > 0;
        }
    }

    @Symbol("mooleScan")
    @Extension
    public static final class DescriptorImpl extends BuildStepDescriptor<Builder> {

        @Override
        public boolean isApplicable(Class<? extends hudson.model.AbstractProject> jobType) {
            return true;
        }

        @Override
        public String getDisplayName() {
            return "Invoke Moole Security task";
        }

        // --- Form helpers ---
        public ListBoxModel doFillCredentialsIdItems(@AncestorInPath Item item,
                                                     @QueryParameter String credentialsId) {
            StandardListBoxModel m = new StandardListBoxModel();
            m.includeEmptyValue();

            if (item == null) {
                return m.includeCurrentValue(credentialsId);
            }

            m.includeMatchingAs(
                    ACL.SYSTEM2, // or Jenkins.getAuthentication2() if you prefer user-based filtering
                    item,
                    MooleToken.class,
                    Collections.<DomainRequirement>emptyList(),
                    CredentialsMatchers.always()
            );
            m.includeCurrentValue(credentialsId);
            return m;
        }

        public FormValidation doCheckProjectName(@AncestorInPath Item item,
                                                 @QueryParameter String credentialsId,
                                                 @QueryParameter String value) {
            // If no credential picked yet, don't block the form.
            String id = Util.fixEmptyAndTrim(credentialsId);
            if (id == null) {
                return FormValidation.ok();
            }

            List<DomainRequirement> dr = Collections.emptyList();

            MooleToken cred = CredentialsMatchers.firstOrNull(
                    CredentialsProvider.lookupCredentialsInItem(
                            MooleToken.class,
                            item,
                            Jenkins.getAuthentication2(),   // or ACL.SYSTEM2
                            dr
                    ),
                    CredentialsMatchers.withId(id)
            );

            if (cred != null && cred.getTokenType() == TokenType.PAT) {
                if (Util.fixEmptyAndTrim(value) == null) {
                    return FormValidation.error("Project Id is required when using a PAT.");
                }
            }
            return FormValidation.ok();
        }

        public org.kohsuke.stapler.HttpResponse doFetchCredType(@AncestorInPath Item item,
                                            @QueryParameter String credentialsId) {
            String id = Util.fixEmptyAndTrim(credentialsId);
            if (id == null) return HttpResponses.plainText("");

            var dr = Collections.<DomainRequirement>emptyList();

            MooleToken cred = null;

            if (item != null) {
                cred = CredentialsMatchers.firstOrNull(
                        CredentialsProvider.lookupCredentialsInItem(
                                MooleToken.class,
                                item,
                                Jenkins.getAuthentication2(),
                                dr
                        ),
                        CredentialsMatchers.withId(id)
                );
            }
            if (cred == null) {
                cred = CredentialsMatchers.firstOrNull(
                        CredentialsProvider.lookupCredentials(
                                MooleToken.class,
                                Jenkins.get(),
                                ACL.SYSTEM,
                                new DomainRequirement[0]
                        ),
                        CredentialsMatchers.withId(id)
                );
            }

            String t = (cred != null && cred.getTokenType() != null) ? cred.getTokenType().name() : "";
            return HttpResponses.plainText(t); // <-- returns HttpResponse
        }

        public ListBoxModel doFillSeverityThresholdItems() {
            var m = new ListBoxModel();
            m.add("Low","low");
            m.add("Medium","medium");
            m.add("High","high");
            m.add("Critical","critical");
            return m;
        }

        public ListBoxModel doFillEnvironmentItems(@AncestorInPath Item item,
                                                   @QueryParameter String credentialsId,
                                                   @QueryParameter String projectName,
                                                   @QueryParameter String projectId,
                                                   @QueryParameter String environment) {
            ListBoxModel m = new ListBoxModel();
            String current = Util.fixEmptyAndTrim(environment);

            // Top blank option
            m.add("— select —", "");

            // If no credential chosen yet, you can optionally preseed common envs here
            String credId = Util.fixEmptyAndTrim(credentialsId);
            if (credId == null) {
                selectCurrent(m, current);
                return m;
            }

            // Resolve the selected MooleToken (works with/without Item)
            var dr = Collections.<DomainRequirement>emptyList();
            io.jenkins.plugins.moole.credentials.MooleToken cred = null;

            if (item != null) {
                cred = CredentialsMatchers.firstOrNull(
                        CredentialsProvider.lookupCredentialsInItem(
                                io.jenkins.plugins.moole.credentials.MooleToken.class,
                                item,
                                Jenkins.getAuthentication2(),
                                dr
                        ),
                        CredentialsMatchers.withId(credId)
                );
            }
            if (cred == null) {
                cred = CredentialsMatchers.firstOrNull(
                        CredentialsProvider.lookupCredentials(
                                io.jenkins.plugins.moole.credentials.MooleToken.class,
                                Jenkins.get(),
                                ACL.SYSTEM,
                                new DomainRequirement[0]
                        ),
                        CredentialsMatchers.withId(credId)
                );
            }
            if (cred == null || cred.getTokenType() == null) {
                selectCurrent(m, current);
                return m;
            }

            // Build request payload based on token type
            Map<String,Object> body = new LinkedHashMap<>();
            String token = cred.getSecret().getPlainText(); // DO NOT log this
            if (cred.getTokenType() == TokenType.PROJECT_TOKEN) {
                String pid = Util.fixEmptyAndTrim(projectId);
                if (pid == null) {
                    // optionally show a hint option:
                    // m.add("(select a project first)", "");
                    selectCurrent(m, current);
                    return m;    // <- NO API CALL
                }
                body.put("projectId", pid);
                body.put("muid","M_123");

            } else { // PAT
                String pn = Util.fixEmptyAndTrim(projectName);
                if (pn == null) { selectCurrent(m, current); return m; }
                body.put("pat", token);
                body.put("projectId", pn);
                body.put("muid","M_123");
            }

            // POST → parse → add envName options
            try {
                String reqJson = JSONObject.fromObject(body).toString();

                HttpClient http = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .build();

                HttpRequest req = HttpRequest.newBuilder(MOOLE_ENV_API)
                        .timeout(Duration.ofSeconds(20))
                        .header("Content-Type", "application/json")
                        .header("User-Agent", "moole-jenkins-plugin")
                        .header("x-api-key","A4f9B2xZ7Q1k")
                        .POST(HttpRequest.BodyPublishers.ofString(reqJson, StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    for (EnvOption envOption : parseEnvOptions(resp.body())) {
                        m.add(envOption.name(), envOption.id());
                    }
                }
            } catch (Exception ignored) {
                // Leave dropdown as-is on errors; form must still render
            }

            // Keep saved value selected (and preserved if not returned)
            selectCurrent(m, current);
            return m;
        }

        private List<EnvOption> parseEnvOptions(String body) {
            List<EnvOption> out = new ArrayList<>();
            if (body == null || body.isBlank()) return out;

            try {
                net.sf.json.JSONObject obj = net.sf.json.JSONObject.fromObject(body);
                net.sf.json.JSONArray envs = obj.optJSONArray("Envs");
                if (envs != null) {
                    for (int i = 0; i < envs.size(); i++) {
                        net.sf.json.JSONObject e = envs.optJSONObject(i);
                        if (e != null) {
                            String id   = e.optString("envId");
                            String name = e.optString("envName");
                            if (id != null && !id.isEmpty() && name != null && !name.isEmpty()) {
                                out.add(new EnvOption(id, name));
                            }
                        }
                    }
                }
            } catch (Exception ignore) {}
            return out;
        }

        private void selectCurrent(ListBoxModel m, String current) {
            if (current != null) {
                boolean matched = false;

                // 1) If we already stored an envId previously, match by value
                for (hudson.util.ListBoxModel.Option o : m) {
                    if (current.equals(o.value)) { o.selected = true; matched = true; break; }
                }

                // 2) Migration: if we used to store envName, map name -> id and select that
                if (!matched) {
                    for (hudson.util.ListBoxModel.Option o : m) {
                        // Option's display text is 'name'; compare ignoring case
                        if (current.equalsIgnoreCase(o.name)) { o.selected = true; matched = true; break; }
                    }
                }

                // 3) If still not matched (API didn't return it), preserve as '(saved)'
                if (!matched) {
                    m.add(1, new hudson.util.ListBoxModel.Option(current + " (saved)", current, true));
                }
            }
        }

        public hudson.util.ListBoxModel doFillProjectIdItems(
                @AncestorInPath Item item,
                @QueryParameter String credentialsId,
                @QueryParameter String projectId) {

            ListBoxModel m = new ListBoxModel();
            String current = Util.fixEmptyAndTrim(projectId);
            m.add("— select —", ""); // top blank

            String credId = Util.fixEmptyAndTrim(credentialsId);
            if (credId == null) return m;

            var dr = Collections.<DomainRequirement>emptyList();
            MooleToken cred = null;

            if (item != null) {
                cred = CredentialsMatchers.firstOrNull(
                        CredentialsProvider.lookupCredentialsInItem(
                                MooleToken.class, item,
                                Jenkins.getAuthentication2(), dr),
                        CredentialsMatchers.withId(credId));
            }
            if (cred == null) {
                cred = CredentialsMatchers.firstOrNull(
                        CredentialsProvider.lookupCredentials(
                                MooleToken.class, Jenkins.get(),
                                ACL.SYSTEM, new DomainRequirement[0]),
                        CredentialsMatchers.withId(credId));
            }
            if (cred == null || cred.getTokenType() != TokenType.PROJECT_TOKEN) {
                // not a project token → leave empty (PAT uses textbox)
                selectCurrent(m, current);
                return m;
            }

            // Call your projects API with the projectToken
            try {
                String token = cred.getSecret().getPlainText(); // DO NOT log
                JSONObject req = new JSONObject();
                req.put("apiToken", token);

                var http = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(10)).build();
                var request = HttpRequest.newBuilder(MOOLE_PROJECTS_API)
                        .timeout(java.time.Duration.ofSeconds(20))
                        .header("Content-Type", "application/json")
                        .header("User-Agent", "moole-jenkins-plugin")
                        .header("x-api-key","A4f9B2xZ7Q1k")
                        .POST(HttpRequest.BodyPublishers.ofString(req.toString()))
                        .build();
                var resp = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    for (ProjectOption opt : parseProjects(resp.body())) {
                        // label = projectName, value = projectId
                        m.add(opt.name(), opt.id());
                    }
                }
            } catch (Exception ignored) {}

            selectCurrent(m, current);
            return m;
        }


        private List<ProjectOption> parseProjects(String body) {
            List<ProjectOption> out = new ArrayList<>();
            if (body == null || body.isBlank()) return out;
            try {
                // Accept either {"projects":[{"projectId","projectName"}...]} or {"Projects":[...] }
                JSONObject obj = JSONObject.fromObject(body);
                JSONArray arr = obj.optJSONArray("projects");
                if (arr == null) arr = obj.optJSONArray("Projects");
                if (arr != null) {
                    for (int i = 0; i < arr.size(); i++) {
                        JSONObject p = arr.optJSONObject(i);
                        if (p == null) continue;
                        String id = Util.fixEmptyAndTrim(p.optString("projectId"));
                        String nm = Util.fixEmptyAndTrim(p.optString("projectName"));
                        if (id != null && nm != null) out.add(new ProjectOption(id, nm));
                    }
                }
            } catch (Exception ignored) {}
            return out;
        }
    }
}
