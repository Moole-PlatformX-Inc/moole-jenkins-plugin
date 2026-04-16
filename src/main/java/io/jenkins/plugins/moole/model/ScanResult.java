package io.jenkins.plugins.moole.model;

public class ScanResult {
    private int critical;
    private int high;
    private int medium;
    private int low;
    private int totalUniqueVulns;
    private int totalPackages;

    public ScanResult(int critical, int high, int medium, int low,
                      int totalUniqueVulns, int totalPackages) {
        this.critical = critical;
        this.high = high;
        this.medium = medium;
        this.low = low;
        this.totalUniqueVulns = totalUniqueVulns;
        this.totalPackages = totalPackages;
    }

    public int getCritical() { return critical; }
    public int getHigh()     { return high; }
    public int getMedium()   { return medium; }
    public int getLow()      { return low; }
    public int getTotalUniqueVulns() { return totalUniqueVulns; }
    public int getTotalPackages()    { return totalPackages; }

    @Override public String toString() {
        return "ScanResult{critical="+critical+", high="+high+", medium="+medium+", low="+low+
                ", totalUniqueVulns="+totalUniqueVulns+", totalPackages="+totalPackages+"}";
    }
}
