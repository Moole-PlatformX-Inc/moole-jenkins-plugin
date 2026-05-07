package io.jenkins.plugins.moole.config;

import edu.umd.cs.findbugs.annotations.NonNull;
import edu.umd.cs.findbugs.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Reads plugin configuration in the order: environment variable → JVM system property →
 * bundled {@code /moole.properties}.
 *
 * <p>Operators override values at deploy time the same way they would for a Spring app
 * or a K8s container — no Jenkins UI is involved. Examples:
 * <pre>
 *   # JVM property
 *   -Dmoole.baseUrl=https://api.moole.ai
 *
 *   # Environment variable
 *   MOOLE_BASE_URL=https://api.moole.ai
 * </pre>
 *
 * <p>Property keys use lowerCamelCase ({@code baseUrl}). The corresponding
 * environment variable is the upper-snake-case form prefixed with {@code MOOLE_}
 * ({@code MOOLE_BASE_URL}).
 */
public final class MooleProperties {

    private static final Logger LOG = Logger.getLogger(MooleProperties.class.getName());

    private static final String BUNDLED_RESOURCE = "/moole.properties";
    private static final String SYS_PROP_PREFIX = "moole.";
    private static final String ENV_VAR_PREFIX  = "MOOLE_";

    private static final Properties BUNDLED = loadBundled();

    private MooleProperties() {}

    /**
     * @return the resolved value, or {@code null} if none of the sources defines it.
     */
    @Nullable
    public static String get(@NonNull String key) {
        // 1. Environment variable
        String envKey = ENV_VAR_PREFIX + toEnvCase(key);
        String fromEnv = System.getenv(envKey);
        if (notBlank(fromEnv)) return fromEnv.trim();

        // 2. JVM system property
        String fromSys = System.getProperty(SYS_PROP_PREFIX + key);
        if (notBlank(fromSys)) return fromSys.trim();

        // 3. Bundled defaults
        String fromBundled = BUNDLED.getProperty(key);
        return notBlank(fromBundled) ? fromBundled.trim() : null;
    }

    /**
     * Required value variant. Throws {@link IllegalStateException} if no source
     * defines the key — useful at startup or scan time to fail fast.
     */
    @NonNull
    public static String getRequired(@NonNull String key) {
        String v = get(key);
        if (v == null) {
            throw new IllegalStateException(
                    "Moole property '" + key + "' is not configured. Set " +
                            ENV_VAR_PREFIX + toEnvCase(key) + " env var, " +
                            "-D" + SYS_PROP_PREFIX + key + "=... JVM property, " +
                            "or add to bundled moole.properties.");
        }
        return v;
    }

    /**
     * Integer variant. Returns {@code defaultValue} when the key is unset
     * or the value is not a valid integer.
     */
    public static int getInt(@NonNull String key, int defaultValue) {
        String v = get(key);
        if (v == null) return defaultValue;
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            LOG.warning("Moole property '" + key + "' is not a valid integer ('"
                    + v + "'); using default " + defaultValue);
            return defaultValue;
        }
    }

    /** Converts a lowerCamelCase key to UPPER_SNAKE_CASE for env-var lookup. */
    private static String toEnvCase(String key) {
        StringBuilder sb = new StringBuilder(key.length() + 4);
        for (int i = 0; i < key.length(); i++) {
            char ch = key.charAt(i);
            if (Character.isUpperCase(ch) && i > 0) sb.append('_');
            sb.append(Character.toUpperCase(ch));
        }
        return sb.toString();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.trim().isEmpty();
    }

    private static Properties loadBundled() {
        Properties p = new Properties();
        try (InputStream in = MooleProperties.class.getResourceAsStream(BUNDLED_RESOURCE)) {
            if (in == null) {
                LOG.warning("Bundled '" + BUNDLED_RESOURCE + "' not found on classpath; "
                        + "all Moole properties must come from env vars or JVM properties.");
                return p;
            }
            p.load(in);
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Failed to read bundled " + BUNDLED_RESOURCE, e);
        }
        return p;
    }
}