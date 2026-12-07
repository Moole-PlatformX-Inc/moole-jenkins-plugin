package io.jenkins.plugins.moole;

import com.cloudbees.plugins.credentials.CredentialsProvider;
import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import hudson.ProxyConfiguration;
import hudson.console.ConsoleNote;
import hudson.model.Fingerprint;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import hudson.model.Result;
import hudson.util.ListBoxModel;
import io.jenkins.plugins.moole.credentials.MooleApiToken;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@WithJenkins
class MooleBuilderJenkinsTest {

    private JenkinsRule j;
    private FakeMooleBackend backend;

    @BeforeEach
    void setUp(JenkinsRule rule) throws Exception {
        j = rule;
        backend = new FakeMooleBackend();
        System.setProperty("moole.baseUrl", backend.baseUrl());
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("moole.baseUrl");
        backend.close();
    }

    private MooleApiToken addToken(String id, String token) throws Exception {
        MooleApiToken cred = new MooleApiToken(CredentialsScope.GLOBAL, id, "test", token);
        SystemCredentialsProvider.getInstance().getCredentials().add(cred);
        SystemCredentialsProvider.getInstance().save();
        return cred;
    }

    private MooleBuilder builder(String credentialsId, MooleBuilder.IssuesAction onIssues) {
        MooleBuilder b = new MooleBuilder();
        b.setCredentialsId(credentialsId);
        b.setProjectId("proj-1");
        b.setOnIssuesFound(onIssues);
        return b;
    }

    /** SSE stream: SCA finds one high-severity issue, then the scan completes. */
    private void scanWithOneHighScaFinding() {
        backend.withScanEvents(
                "connected", "{\"scanId\":\"scan-1\"}",
                "repoScaScanResult", "{\"repoId\":\"r1\",\"scanResult\":{\"buildFile\":\"pom.xml\","
                        + "\"scanSummary\":{\"totalFindings\":1,\"findingsBySeverity\":{\"high\":1}}}}",
                "scaScanComplete", "{\"repoId\":\"r1\"}",
                "scanComplete", "{\"scanId\":\"scan-1\",\"scaStatus\":\"COMPLETED\","
                        + "\"sastStatus\":\"SKIPPED\",\"reportUrl\":\"https://app.example/report/1\"}");
    }

    @Test
    void configRoundTripKeepsAllSettings() throws Exception {
        FreeStyleProject p = j.createFreeStyleProject();
        MooleBuilder before = builder("no-such-credential", MooleBuilder.IssuesAction.FAIL);
        before.setEnvironment("env-9");
        before.setScaSeverityThreshold("critical");
        before.setSastSeverityThreshold("medium");
        before.setIacSeverityThreshold("low");
        before.setFailBuildOnErrors(false);
        before.setColorOutput(true);
        p.getBuildersList().add(before);

        p = j.configRoundtrip(p);

        MooleBuilder after = p.getBuildersList().get(MooleBuilder.class);
        assertEquals("no-such-credential", after.getCredentialsId());
        assertEquals("proj-1", after.getProjectId());
        assertEquals("env-9", after.getEnvironment());
        assertEquals("critical", after.getScaSeverityThreshold());
        assertEquals("medium", after.getSastSeverityThreshold());
        assertEquals("low", after.getIacSeverityThreshold());
        assertFalse(after.isFailBuildOnErrors());
        assertTrue(after.isColorOutput());
        assertEquals(MooleBuilder.IssuesAction.FAIL, after.getOnIssuesFound());
    }

    @Test
    void buildFailsWhenThresholdIsMetAndConfiguredToFail() throws Exception {
        addToken("moole", "token-1");
        scanWithOneHighScaFinding();
        FreeStyleProject p = j.createFreeStyleProject();
        p.getBuildersList().add(builder("moole", MooleBuilder.IssuesAction.FAIL));

        FreeStyleBuild b = j.assertBuildStatus(Result.FAILURE, p.scheduleBuild2(0));

        j.assertLogContains("Threshold met: SCA 'high'", b);
    }

    @Test
    void buildContinuesWhenThresholdIsMetAndConfiguredToContinue() throws Exception {
        addToken("moole", "token-1");
        scanWithOneHighScaFinding();
        FreeStyleProject p = j.createFreeStyleProject();
        p.getBuildersList().add(builder("moole", MooleBuilder.IssuesAction.CONTINUE));

        FreeStyleBuild b = j.buildAndAssertSuccess(p);

        j.assertLogContains("SCA threshold 'high' met (continuing as configured)", b);
        assertTrue(backend.requests.contains("POST " + FakeMooleBackend.SCAN_PATH), backend.requests.toString());
    }

    @Test
    void projectDropdownListsProjectsForSelectedToken() throws Exception {
        addToken("moole", "token-1");
        backend.withProject("token-1", "proj-1", "Payments API");
        FreeStyleProject p = j.createFreeStyleProject();

        ListBoxModel items = descriptor().doFillProjectIdItems(p, "moole", "");

        assertEquals(List.of("— select —", "Payments API"), names(items));
    }

    @Test
    void configPageLinksHelpForEachSetting() throws Exception {
        FreeStyleProject p = j.createFreeStyleProject();
        p.getBuildersList().add(new MooleBuilder());

        String html;
        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            html = wc.getPage(p, "configure").getWebResponse().getContentAsString();
        }

        for (String field : List.of("onIssuesFound", "scaSeverityThreshold", "sastSeverityThreshold",
                "iacSeverityThreshold", "failBuildOnErrors", "colorOutput", "credentialsId", "projectId",
                "environment")) {
            assertTrue(html.contains("/help/" + field + "\""), "no help link for " + field);
        }
    }

    @Test
    void rotatedTokenIsNotServedTheOldTokensProjects() throws Exception {
        MooleApiToken old = addToken("rotating", "token-old");
        backend.withProject("token-old", "p-old", "Old Project")
               .withProject("token-new", "p-new", "New Project");
        FreeStyleProject p = j.createFreeStyleProject();
        assertEquals(List.of("— select —", "Old Project"),
                names(descriptor().doFillProjectIdItems(p, "rotating", "")));

        SystemCredentialsProvider.getInstance().getCredentials().remove(old);
        addToken("rotating", "token-new");

        assertEquals(List.of("— select —", "New Project"),
                names(descriptor().doFillProjectIdItems(p, "rotating", "")));
    }

    @Test
    void projectDropdownGoesThroughJenkinsProxy() throws Exception {
        routeUnreachableBackendThroughProxy();
        addToken("via-proxy", "token-proxy");
        backend.withProject("token-proxy", "p1", "Proxied Project");
        FreeStyleProject p = j.createFreeStyleProject();

        assertEquals(List.of("— select —", "Proxied Project"),
                names(descriptor().doFillProjectIdItems(p, "via-proxy", "")));
    }

    @Test
    void scanGoesThroughJenkinsProxy() throws Exception {
        routeUnreachableBackendThroughProxy();
        addToken("moole", "token-1");
        scanWithOneHighScaFinding();
        FreeStyleProject p = j.createFreeStyleProject();
        p.getBuildersList().add(builder("moole", MooleBuilder.IssuesAction.CONTINUE));

        j.buildAndAssertSuccess(p);

        assertTrue(backend.requests.contains("POST http://moole.invalid" + FakeMooleBackend.SCAN_PATH),
                backend.requests.toString());
    }

    @Test
    void scanRecordsCredentialUsage() throws Exception {
        MooleApiToken cred = addToken("moole", "token-1");
        scanWithOneHighScaFinding();
        FreeStyleProject p = j.createFreeStyleProject("tracked-job");
        p.getBuildersList().add(builder("moole", MooleBuilder.IssuesAction.CONTINUE));

        j.buildAndAssertSuccess(p);

        Fingerprint fp = CredentialsProvider.getFingerprintOf(cred);
        assertNotNull(fp, "credential usage was not tracked");
        assertTrue(fp.getJobs().contains("tracked-job"), String.valueOf(fp.getJobs()));
    }

    @Test
    void consoleOutputHasNoColorCodesByDefault() throws Exception {
        addToken("moole", "token-1");
        scanWithOneHighScaFinding();
        FreeStyleProject p = j.createFreeStyleProject();
        p.getBuildersList().add(builder("moole", MooleBuilder.IssuesAction.CONTINUE));

        String log = ConsoleNote.removeNotes(JenkinsRule.getLog(j.buildAndAssertSuccess(p)));

        assertFalse(log.contains("\u001B["), log);
    }

    @Test
    void consoleOutputIsColoredWhenEnabled() throws Exception {
        addToken("moole", "token-1");
        scanWithOneHighScaFinding();
        FreeStyleProject p = j.createFreeStyleProject();
        MooleBuilder b = builder("moole", MooleBuilder.IssuesAction.CONTINUE);
        b.setColorOutput(true);
        p.getBuildersList().add(b);

        String log = ConsoleNote.removeNotes(JenkinsRule.getLog(j.buildAndAssertSuccess(p)));

        assertTrue(log.contains("\u001B[36m"), log);
    }

    /** Backend host that cannot resolve, so requests only succeed if they use the Jenkins proxy. */
    private void routeUnreachableBackendThroughProxy() {
        System.setProperty("moole.baseUrl", "http://moole.invalid");
        j.jenkins.setProxy(new ProxyConfiguration(backend.host(), backend.port()));
    }

    private MooleBuilder.DescriptorImpl descriptor() {
        return j.jenkins.getDescriptorByType(MooleBuilder.DescriptorImpl.class);
    }

    static List<String> names(ListBoxModel m) {
        return m.stream().map(o -> o.name).toList();
    }
}
