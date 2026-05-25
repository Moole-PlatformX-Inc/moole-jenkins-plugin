package io.jenkins.plugins.moole.event;

import edu.umd.cs.findbugs.annotations.Nullable;
import io.jenkins.plugins.moole.model.DockerResultData;
import io.jenkins.plugins.moole.model.ScaResultData;
import io.jenkins.plugins.moole.model.SastResultData;

import java.util.Optional;

/**
 * Per-scan accumulated state. Updated by the SSE event handler as events arrive;
 * read by {@link io.jenkins.plugins.moole.MooleBuilder} after the terminal
 * {@code scanComplete} event to evaluate thresholds and decide build outcome.
 *
 * <p>Status setters use first-write-wins semantics matching the backend tracker.
 * Once SCA or SAST has a status, subsequent updates are ignored — protecting
 * against duplicate/late events.
 *
 * <p>Single-threaded by design: the SSE consumer runs all event dispatch on
 * the same thread (the build's perform thread), so no synchronization is needed.
 * If that ever changes, lock around the mutators.
 */
public final class ScanState {

    /**
     * Status values for a single scan type. Mirrors the backend {@code ScanStatus}
     * enum — string-valued because that's how it arrives in {@code scanComplete}.
     */
    public enum Status {
        PENDING,
        COMPLETED,
        FAILED,
        QUOTA_EXCEEDED,
        NO_BUILD_FILE,
        NO_DOCKERFILE_FOUND,
        SCANNER_UNAVAILABLE,
        SKIPPED,
        TIMEOUT,
        UNKNOWN;

        public static Status fromString(@Nullable String s) {
            if (s == null) return UNKNOWN;
            try {
                return Status.valueOf(s.trim().toUpperCase());
            } catch (IllegalArgumentException e) {
                return UNKNOWN;
            }
        }
    }

    private Status scaStatus = Status.PENDING;
    private Status sastStatus = Status.PENDING;
    private Status dockerStatus = Status.PENDING;
    private ScaResultData scaResult;
    private SastResultData sastResult;
    private DockerResultData dockerResult;
    private String repoId;
    private String repoName;
    private String reportUrl;
    private boolean terminated;

    // ---- Status mutators (first-write-wins) ----

    public void setScaStatus(Status status) {
        if (scaStatus == Status.PENDING && status != null) {
            this.scaStatus = status;
        }
    }

    public void setSastStatus(Status status) {
        if (sastStatus == Status.PENDING && status != null) {
            this.sastStatus = status;
        }
    }
    public void setDockerStatus(Status status) {         // ← NEW
        if (this.dockerStatus == Status.PENDING && status != null) this.dockerStatus = status;
    }

    /**
     * Reconciles tracked statuses against the authoritative {@code scanComplete}
     * payload. The terminal event wins over any locally-tracked value — useful
     * when an SSE event was missed during a reconnect.
     */
    public void reconcileFromScanComplete(@Nullable Status scaFromComplete,
                                          @Nullable Status sastFromComplete,
                                          Status dockerFromComplete) {
        if (scaFromComplete != null && scaFromComplete != Status.UNKNOWN) {
            this.scaStatus = scaFromComplete;
        }
        if (sastFromComplete != null && sastFromComplete != Status.UNKNOWN) {
            this.sastStatus = sastFromComplete;
        }
        if (dockerFromComplete != null && dockerFromComplete != Status.UNKNOWN) {
            this.dockerStatus = dockerFromComplete;
        }
        this.terminated = true;
    }

    // ---- Result mutators (first-write-wins) ----

    public void setScaResult(ScaResultData r) {
        if (this.scaResult == null) this.scaResult = r;
    }

    public void setSastResult(SastResultData r) {
        if (this.sastResult == null) this.sastResult = r;
    }
    public void setDockerResult(DockerResultData r) { if (dockerResult == null) this.dockerResult = r; }   // ← NEW

    // ---- Other mutators ----

    public void setRepoId(String v)    { if (this.repoId == null)    this.repoId = v; }
    public void setRepoName(String v)  { if (this.repoName == null)  this.repoName = v; }
    public void setReportUrl(String v) { this.reportUrl = v; } // overwrite OK — only set in scanComplete

    // ---- Accessors ----

    public Status scaStatus()  { return scaStatus; }
    public Status sastStatus() { return sastStatus; }
    public Status dockerStatus() { return dockerStatus; }
    public Optional<ScaResultData>  scaResult()  { return Optional.ofNullable(scaResult); }
    public Optional<SastResultData> sastResult() { return Optional.ofNullable(sastResult); }
    public Optional<DockerResultData> dockerResult() { return Optional.ofNullable(dockerResult); }
    public Optional<String> repoId()    { return Optional.ofNullable(repoId); }
    public Optional<String> repoName()  { return Optional.ofNullable(repoName); }
    public Optional<String> reportUrl() {
        return Optional.ofNullable(reportUrl).filter(s -> !s.isBlank());
    }
    public boolean isTerminated() { return terminated; }
}