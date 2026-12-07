package io.jenkins.plugins.moole.event;

/**
 * ANSI styling for build-console output. Disabled by default: Jenkins shows raw ANSI codes as
 * stray characters unless a plugin such as AnsiColor renders them, so every method returns its
 * input unchanged when styling is off.
 */
public final class ConsoleStyle {

    private static final String RESET = "\u001B[0m";

    private final boolean enabled;

    public ConsoleStyle(boolean enabled) {
        this.enabled = enabled;
    }

    private String ansi(String code, String s) {
        return enabled ? "\u001B[" + code + "m" + s + RESET : s;
    }

    public String bold(String s)   { return ansi("1", s); }
    public String red(String s)    { return ansi("31", s); }
    public String yellow(String s) { return ansi("33", s); }
    public String green(String s)  { return ansi("32", s); }
    public String cyan(String s)   { return ansi("36", s); }
    public String redBg(String s)  { return ansi("41;1", s); }
}
