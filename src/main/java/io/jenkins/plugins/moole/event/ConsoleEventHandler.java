package io.jenkins.plugins.moole.event;

import edu.umd.cs.findbugs.annotations.NonNull;
import hudson.console.HyperlinkNote;
import hudson.model.TaskListener;
import io.jenkins.plugins.moole.event.events.*;
import io.jenkins.plugins.moole.model.DockerResultData;
import io.jenkins.plugins.moole.model.ScaResultData;
import io.jenkins.plugins.moole.model.SastResultData;
import io.jenkins.plugins.moole.model.ScanSummary;

import java.util.ArrayList;
import java.util.List;

/**
 * Receives {@link ScanEvent}s as they arrive from the SSE stream and renders
 * progress + result output to the Jenkins build console.
 *
 * <p>Per-scan-type results render as boxed summaries; failures and quotas as
 * inline warning lines; per-type complete and final {@code scanComplete} include
 * elapsed wall-clock time since the scan was submitted.
 */
public final class ConsoleEventHandler {

    private final TaskListener listener;
    private final ScanState state;
    private final long scanStartNanos;
    private final boolean scanDockerfile;

    public ConsoleEventHandler(@NonNull TaskListener listener,
                               @NonNull ScanState state,
                               long scanStartNanos,
                               boolean scanDockerfile) {
        this.listener = listener;
        this.state = state;
        this.scanStartNanos = scanStartNanos;
        this.scanDockerfile = scanDockerfile;
    }

    /**
     * Dispatches an event. Returns {@code true} when the terminal {@code scanComplete}
     * event has been processed — caller should close the stream.
     */
    public boolean handle(@NonNull ScanEvent event) {

        if (event instanceof ConnectedEvent ce) {
            onConnected(ce);

        } else if (event instanceof RepoOnboardingEvent re) {
            onRepoOnboarded(re);

        } else if (event instanceof ErrorMessageEvent ee) {
            onErrorMessage(ee);

        } else if (event instanceof ScaScanResultEvent ssr) {
            onScaResult(ssr);

        } else if (event instanceof SastScanResultEvent ssr) {
            onSastResult(ssr);

        } else if (event instanceof DockerScanResultEvent dsr) {
            onDockerResult(dsr);

        } else if (event instanceof ScanTypeCompleteEvent tc) {
            onScanTypeComplete(tc);

        } else if (event instanceof ScanCompleteEvent sc) {
            onScanComplete(sc);
            return true;

        }
        else if (event instanceof UnknownEvent ue) {
            onUnknown(ue);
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
            case ErrorMessageEvent.NO_DOCKERFILE_FOUND -> {                    // ← NEW
                state.setDockerStatus(ScanState.Status.NO_DOCKERFILE_FOUND);
                warn("Dockerfile scan skipped — no Dockerfile found in workspace.");
            }
            case ErrorMessageEvent.DOCKER_QUOTA_EXCEEDED -> {                  // ← NEW
                state.setDockerStatus(ScanState.Status.QUOTA_EXCEEDED);
                warn("Dockerfile quota exceeded: " + nullSafe(e.message()));
            }
            case ErrorMessageEvent.REPO_DOCKER_SCAN_ERROR -> {                 // ← NEW
                state.setDockerStatus(ScanState.Status.FAILED);
                error("Dockerfile scan failed: " + nullSafe(e.message()));
            }
            case ErrorMessageEvent.REPO_DOCKER_SCAN_SKIP -> {
                state.setDockerStatus(ScanState.Status.SKIPPED);
                info("Dockerfile scan Skipped: " + nullSafe(e.message()));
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
    private void onDockerResult(DockerScanResultEvent e) {                     // ← NEW
        DockerResultData data = e.dockerResult();
        state.setDockerResult(data);
        if (data == null) {
            warn("Dockerfile result event arrived with empty payload.");
            return;
        }
        printResultBox("Dockerfile Results", null, data.scanSummary());
    }
    private void onScanTypeComplete(ScanTypeCompleteEvent e) {
        String elapsed = formatElapsed();
        if (e.isSca()) {
            state.setScaStatus(ScanState.Status.COMPLETED);
            info("SCA scan complete (took " + elapsed + ")");
        } else if (e.isSast()) {
            state.setSastStatus(ScanState.Status.COMPLETED);
            info("SAST scan complete (took " + elapsed + ")");
        } else if (e.isDocker()) {
            // Announce completion ONLY for a genuinely successful scan. Any failure/
            // skip/no-dockerfile event sets dockerStatus away from PENDING before this
            // event arrives, so a non-PENDING status here means "do not announce".
            if (scanDockerfile && state.dockerStatus() == ScanState.Status.PENDING) {
                state.setDockerStatus(ScanState.Status.COMPLETED);
                info("Dockerfile scan complete (took " + elapsed + ")");
            }
        }
    }

    private void onScanComplete(ScanCompleteEvent e) {
        state.reconcileFromScanComplete(
                ScanState.Status.fromString(e.scaStatus()),
                ScanState.Status.fromString(e.sastStatus()),
                ScanState.Status.fromString(e.dockerStatus()));               // ← NEW arg
        state.setReportUrl(e.reportUrl());
        if (e.repoId() != null)   state.setRepoId(e.repoId());
        if (e.repoName() != null) state.setRepoName(e.repoName());

        info("Scan complete.");
        if (e.reportUrl() != null && !e.reportUrl().isBlank()) {
            listener.getLogger().print("[Moole] Report: ");
            listener.getLogger().println(
                    HyperlinkNote.encodeTo(e.reportUrl(), bold("Open full report")));
        }
    }

    private void onUnknown(UnknownEvent e) {
        info("Ignoring unknown event: " + e.eventName());
    }

    // ---- Console rendering ----

    private void printResultBox(String title, String buildFile, ScanSummary summary) {
        if (summary == null) summary = ScanSummary.empty();
        List<String> lines = new ArrayList<>();
        lines.add(bold(title) + " — " + summary.totalFindings() + " findings");
        if (buildFile != null && !buildFile.isBlank()) {
            lines.add("Build file : " + buildFile);
        }
        lines.add("Critical=" + red(String.valueOf(summary.critical()))
                + "  High=" + red(String.valueOf(summary.high()))
                + "  Medium=" + yellow(String.valueOf(summary.medium()))
                + "  Low=" + green(String.valueOf(summary.low())));
        printBox(lines);
    }

    private void printBox(List<String> lines) {
        String H = "─", V = "│", TL = "┏", TR = "┓", BL = "┗", BR = "┛";
        try {
            "┏".codePointAt(0);
        } catch (Throwable t) {
            H = "-";
            V = "|";
            TL = "+";
            TR = "+";
            BL = "+";
            BR = "+";
        }
        int width = 0;
        for (String s : lines) width = Math.max(width, visLen(s));
        width = Math.max(width, 40);
        listener.getLogger().println(cyan(TL + H.repeat(width + 2) + TR));
        for (String s : lines) {
            int pad = width - visLen(s);
            listener.getLogger().println(
                    cyan(V + " ") + s + " ".repeat(Math.max(0, pad)) + cyan(" " + V));
        }
        listener.getLogger().println(cyan(BL + H.repeat(width + 2) + BR));
    }

    // ---- Tone helpers ----

    private void info(String msg) {
        listener.getLogger().println(cyan("› ") + msg);
    }

    private void warn(String msg) {
        listener.getLogger().println(yellow("[!] ") + msg);
    }

    private void error(String msg) {
        listener.getLogger().println(red("ERROR: ") + msg);
    }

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

    // ---- ANSI helpers ----

    private static final String RESET = "\u001B[0m";

    private static String ansi(String code, String s) {
        return "\u001B[" + code + "m" + s + RESET;
    }

    private static String bold(String s) {
        return ansi("1", s);
    }

    private static String red(String s) {
        return ansi("31", s);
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

    private static final java.util.regex.Pattern ANSI_RX =
            java.util.regex.Pattern.compile("\u001B\\[[;\\d]*m");

    private static int visLen(String s) {
        return ANSI_RX.matcher(s).replaceAll("").length();
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }
}