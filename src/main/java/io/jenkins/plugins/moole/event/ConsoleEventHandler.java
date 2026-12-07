package io.jenkins.plugins.moole.event;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.console.HyperlinkNote;
import hudson.model.TaskListener;
import io.jenkins.plugins.moole.event.events.*;
import io.jenkins.plugins.moole.model.IacResultData;
import io.jenkins.plugins.moole.model.ScaResultData;
import io.jenkins.plugins.moole.model.SastResultData;
import io.jenkins.plugins.moole.model.ScanSummary;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Receives {@link ScanEvent}s as they arrive from the SSE stream and renders
 * progress + result output to the Jenkins build console.
 *
 * <p>Per-scan-type results render as boxed summaries; failures and quotas as
 * inline warning lines; per-type complete and final {@code scanComplete} include
 * elapsed wall-clock time since the scan was submitted.
 */
public final class ConsoleEventHandler {

    private static final Logger LOG = Logger.getLogger(ConsoleEventHandler.class.getName());

    private final TaskListener listener;
    private final ScanState state;
    private final long scanStartNanos;
    private final ConsoleStyle style;

    public ConsoleEventHandler(@NonNull TaskListener listener,
                               @NonNull ScanState state,
                               long scanStartNanos,
                               @NonNull ConsoleStyle style) {
        this.listener = listener;
        this.state = state;
        this.scanStartNanos = scanStartNanos;
        this.style = style;
    }

    /**
     * Dispatches an event. Returns {@code true} when the terminal {@code scanComplete}
     * event has been processed — caller should close the stream.
     */
    public boolean handle(@NonNull ScanEvent event) {
        switch (event) {
            case ConnectedEvent ce        -> onConnected(ce);
            case RepoOnboardingEvent re   -> onRepoOnboarded(re);
            case ErrorMessageEvent ee     -> onErrorMessage(ee);
            case ScaScanResultEvent ssr   -> onScaResult(ssr);
            case SastScanResultEvent ssr  -> onSastResult(ssr);
            case ScanTypeCompleteEvent tc -> onScanTypeComplete(tc);
            case IacScanResultEvent ir    -> onIacResult(ir);
            case IacStatusEvent is        -> onIacStatus(is);
            case ScanCompleteEvent sc     -> { onScanComplete(sc); return true; }
            case UnknownEvent ue          -> onUnknown(ue);
        }
        return false;
    }

    // ---- Event handlers ----

    private void onConnected(ConnectedEvent e) {
        info("Connected to Moole event stream (scan " + e.scanId() + ")");
    }

    private void onRepoOnboarded(RepoOnboardingEvent e) {
        state.setRepoId(e.repoId());
        state.setRepoName(e.repoName());
        info("Repository onboarded: " + nullSafe(e.repoName())
                + " (" + nullSafe(e.repoId()) + ")"
                + (e.isFirstTime() ? " [first scan]" : ""));
    }

    private void onErrorMessage(ErrorMessageEvent e) {
        switch (e.eventName()) {
            case ErrorMessageEvent.REPO_ONBOARD_ERROR -> {
                state.setScaStatus(ScanState.Status.SKIPPED);
                state.setSastStatus(ScanState.Status.SKIPPED);
                error("Repository onboarding failed: " + nullSafe(e.message()));
            }
            case ErrorMessageEvent.ONBOARDING_QUOTA_EXCEEDED -> {
                state.setScaStatus(ScanState.Status.QUOTA_EXCEEDED);
                state.setSastStatus(ScanState.Status.QUOTA_EXCEEDED);
                warn("Onboarding quota exceeded: " + nullSafe(e.message()));
            }
            case ErrorMessageEvent.NO_BUILD_FILE_ERROR -> {
                state.setScaStatus(ScanState.Status.NO_BUILD_FILE);
                warn("SCA skipped — no recognized build file in workspace.");
            }
            case ErrorMessageEvent.SCA_QUOTA_EXCEEDED -> {
                state.setScaStatus(ScanState.Status.QUOTA_EXCEEDED);
                warn("SCA quota exceeded: " + nullSafe(e.message()));
            }
            case ErrorMessageEvent.REPO_SCA_SCAN_ERROR -> {
                state.setScaStatus(ScanState.Status.FAILED);
                error("SCA scan failed: " + nullSafe(e.message()));
            }
            case ErrorMessageEvent.SAST_QUOTA_EXCEEDED -> {
                state.setSastStatus(ScanState.Status.QUOTA_EXCEEDED);
                warn("SAST quota exceeded: " + nullSafe(e.message()));
            }
            case ErrorMessageEvent.REPO_SAST_SCAN_ERROR -> {
                state.setSastStatus(ScanState.Status.FAILED);
                error("SAST scan failed: " + nullSafe(e.message()));
            }
            default -> warn("Backend event: " + e.eventName() + " — " + nullSafe(e.message()));
        }
    }

    private void onScaResult(ScaScanResultEvent e) {
        ScaResultData data = e.scanResult();
        state.setScaResult(data);
        if (data == null) {
            warn("SCA result event arrived with empty payload.");
            return;
        }
        printResultBox("SCA Results", data.buildFile(), data.scanSummary());
    }

    private void onSastResult(SastScanResultEvent e) {
        SastResultData data = e.sastResult();
        state.setSastResult(data);
        if (data == null) {
            warn("SAST result event arrived with empty payload.");
            return;
        }
        printResultBox("SAST Results", null, data.scanSummary());
    }

    /**
     * scaScanComplete / sastScanComplete arrive for every outcome, so they only report the time
     * and mark the scan done when nothing else set its status first: an earlier error, skip or
     * quota event keeps its status (scanComplete settles it in the end).
     */
    private void onScanTypeComplete(ScanTypeCompleteEvent e) {
        String elapsed = formatElapsed();
        if (e.isSca()) {
            if (state.scaStatus() == ScanState.Status.PENDING) {
                state.setScaStatus(ScanState.Status.COMPLETED);
            }
            info("SCA scan finished (took " + elapsed + ")");
        } else if (e.isSast()) {
            if (state.sastStatus() == ScanState.Status.PENDING) {
                state.setSastStatus(ScanState.Status.COMPLETED);
            }
            info("SAST scan finished (took " + elapsed + ")");
        }
    }

    // ---- IaC (kept apart from SCA/SAST) ----

    private void onIacResult(IacScanResultEvent e) {
        IacResultData data = e.iacResult();
        state.setIacResult(data);
        if (data == null) {
            warn("IaC result event arrived with empty payload.");
            return;
        }
        ScanSummary summary = data.scanSummary() == null ? ScanSummary.empty() : data.scanSummary();
        List<String> lines = new ArrayList<>();
        lines.add(style.bold("IaC Results") + " — " + summary.totalFindings() + " findings");
        if (data.frameworks() != null && !data.frameworks().isEmpty()) {
            lines.add("Frameworks : " + String.join(", ", data.frameworks()));
        }
        lines.add(severityLine(summary));
        printBox(lines);
    }

    /**
     * iacScanComplete arrives for every outcome, so it only reports the time; the outcome comes
     * from iacScanError / noIacFound and, finally, scanComplete's iacStatus.
     */
    private void onIacStatus(IacStatusEvent e) {
        switch (e.eventName()) {
            case IacStatusEvent.NO_IAC_FOUND -> {
                state.setIacStatus(ScanState.Status.SKIPPED);
                info("IaC scan skipped — no IaC files found.");
            }
            case IacStatusEvent.ERROR -> {
                state.setIacStatus(ScanState.Status.FAILED);
                error(e.message() == null || e.message().isBlank() ? "IaC scan failed." : e.message());
            }
            case IacStatusEvent.COMPLETE -> info("IaC scan finished (took " + formatElapsed() + ")");
            default -> { }
        }
    }

    private void onScanComplete(ScanCompleteEvent e) {
        state.reconcileFromScanComplete(
                ScanState.Status.fromString(e.scaStatus()),
                ScanState.Status.fromString(e.sastStatus()));
        state.reconcileIacFromScanComplete(ScanState.Status.fromString(e.iacStatus()));
        state.setReportUrl(e.reportUrl());
        if (e.repoId()   != null) state.setRepoId(e.repoId());
        if (e.repoName() != null) state.setRepoName(e.repoName());

        info("Scan complete (total: " + formatElapsed() + ")");
        String reportUrl = e.reportUrl();
        if (reportUrl != null && !reportUrl.isBlank()) {
            listener.getLogger().print("[Moole] Report: ");
            if (isLinkable(reportUrl)) {
                listener.getLogger().println(
                        HyperlinkNote.encodeTo(reportUrl, style.bold("Open full report")));
            } else {
                listener.getLogger().println(reportUrl);
            }
        }
    }

    /**
     * Only absolute http(s) URLs become console hyperlinks, so a bad backend value can't
     * inject a {@code javascript:} or {@code data:} link into the build page.
     */
    static boolean isLinkable(@CheckForNull String url) {
        if (url == null) return false;
        try {
            URI uri = new URI(url);
            String scheme = uri.getScheme();
            return uri.getHost() != null
                    && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /**
     * Events this plugin version doesn't know (e.g. the Dockerfile-scan events) stay out of the
     * build console; they go to the Jenkins log at FINE, visible with a log recorder for this class.
     */
    private void onUnknown(UnknownEvent e) {
        LOG.log(Level.FINE, "Ignoring unknown Moole event: {0}", e.eventName());
    }

    // ---- Console rendering ----

    private void printResultBox(String title, String buildFile, ScanSummary summary) {
        if (summary == null) summary = ScanSummary.empty();
        List<String> lines = new ArrayList<>();
        lines.add(style.bold(title) + " — " + summary.totalFindings() + " findings");
        if (buildFile != null && !buildFile.isBlank()) {
            lines.add("Build file : " + buildFile);
        }
        lines.add(severityLine(summary));
        printBox(lines);
    }

    private String severityLine(ScanSummary summary) {
        return "Critical=" + style.red(String.valueOf(summary.critical()))
                + "  High="   + style.red(String.valueOf(summary.high()))
                + "  Medium=" + style.yellow(String.valueOf(summary.medium()))
                + "  Low="    + style.green(String.valueOf(summary.low()));
    }

    private void printBox(List<String> lines) {
        String H = "─", V = "│", TL = "┏", TR = "┓", BL = "┗", BR = "┛";
        try { "┏".codePointAt(0); } catch (Throwable t) {
            H = "-"; V = "|"; TL = "+"; TR = "+"; BL = "+"; BR = "+";
        }
        int width = 0;
        for (String s : lines) width = Math.max(width, visLen(s));
        width = Math.max(width, 40);
        listener.getLogger().println(style.cyan(TL + H.repeat(width + 2) + TR));
        for (String s : lines) {
            int pad = width - visLen(s);
            listener.getLogger().println(
                    style.cyan(V + " ") + s + " ".repeat(Math.max(0, pad)) + style.cyan(" " + V));
        }
        listener.getLogger().println(style.cyan(BL + H.repeat(width + 2) + BR));
    }

    // ---- Tone helpers ----

    private void info(String msg)  { listener.getLogger().println(style.cyan("› ") + msg); }
    private void warn(String msg)  { listener.getLogger().println(style.yellow("[!] ") + msg); }
    private void error(String msg) { listener.error(msg); }

    // ---- Elapsed-time formatter ----

    /**
     * Wall-clock duration since the scan was submitted, formatted for display.
     * <ul>
     *   <li>{@code <1s}: {@code "847ms"}</li>
     *   <li>{@code 1s–60s}: {@code "12.3s"}</li>
     *   <li>{@code >60s}: {@code "1m 23s"}</li>
     * </ul>
     */
    private String formatElapsed() {
        long elapsedMillis = (System.nanoTime() - scanStartNanos) / 1_000_000;
        if (elapsedMillis < 1000) {
            return elapsedMillis + "ms";
        }
        double seconds = elapsedMillis / 1000.0;
        if (seconds < 60) {
            return String.format("%.1fs", seconds);
        }
        long minutes = (long) (seconds / 60);
        long remainingSeconds = (long) (seconds % 60);
        return minutes + "m " + remainingSeconds + "s";
    }

    private static final java.util.regex.Pattern ANSI_RX =
            java.util.regex.Pattern.compile("\u001B\\[[;\\d]*m");
    private static int visLen(String s) { return ANSI_RX.matcher(s).replaceAll("").length(); }

    private static String nullSafe(String s) { return s == null ? "" : s; }
}