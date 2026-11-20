package io.jenkins.plugins.moole.event;

import edu.umd.cs.findbugs.annotations.Nullable;
import io.jenkins.plugins.moole.model.IacResultData;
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
    private ScaResultData scaResult;
    private SastResultData sastResult;
    private Status iacStatus = Status.PENDING;
    private IacResultData iacResult;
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

    /**
     * Reconciles tracked statuses against the authoritative {@code scanComplete}
     * payload. The terminal event wins over any locally-tracked value — useful
     * when an SSE event was missed during a reconnect.
     */
    public void reconcileFromScanComplete(@Nullable Status scaFromComplete,
                                          @Nullable Status sastFromComplete) {
        if (scaFromComplete != null && scaFromComplete != Status.UNKNOWN) {
            this.scaStatus = scaFromComplete;
        }
        if (sastFromComplete != null && sastFromComplete != Status.UNKNOWN) {
            this.sastStatus = sastFromComplete;
        }
        this.terminated = true;
    }

    // ---- IaC (kept apart from SCA/SAST) ----

    public void setIacStatus(Status status) {
        if (iacStatus == Status.PENDING && status != null) {
            this.iacStatus = status;
        }
    }

    public void setIacResult(IacResultData r) {
        if (this.iacResult == null) this.iacResult = r;
    }

    /** The terminal {@code scanComplete}'s iacStatus wins, as for SCA/SAST; absent from older backends. */
    public void reconcileIacFromScanComplete(@Nullable Status iacFromComplete) {
        if (iacFromComplete != null && iacFromComplete != Status.UNKNOWN) {
            this.iacStatus = iacFromComplete;
        }
    }

    public Status iacStatus() { return iacStatus; }
    public Optional<IacResultData> iacResult() { return Optional.ofNullable(iacResult); }

    // ---- Result mutators (first-write-wins) ----

    public void setScaResult(ScaResultData r) {
        if (this.scaResult == null) this.scaResult = r;
    }

    public void setSastResult(SastResultData r) {
        if (this.sastResult == null) this.sastResult = r;
    }

    // ---- Other mutators ----

    public void setRepoId(String v)    { if (this.repoId == null)    this.repoId = v; }
    public void setRepoName(String v)  { if (this.repoName == null)  this.repoName = v; }
    public void setReportUrl(String v) { this.reportUrl = v; } // overwrite OK — only set in scanComplete

    // ---- Accessors ----

    public Status scaStatus()  { return scaStatus; }
    public Status sastStatus() { return sastStatus; }
    public Optional<ScaResultData>  scaResult()  { return Optional.ofNullable(scaResult); }
    public Optional<SastResultData> sastResult() { return Optional.ofNullable(sastResult); }
    public Optional<String> repoId()    { return Optional.ofNullable(repoId); }
    public Optional<String> repoName()  { return Optional.ofNullable(repoName); }
    public Optional<String> reportUrl() {
        return Optional.ofNullable(reportUrl).filter(s -> !s.isBlank());
    }
    public boolean isTerminated() { return terminated; }
}