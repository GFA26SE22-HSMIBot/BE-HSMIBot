package com.hsmibot.alert.engine;

/**
 * HSMIBot fire-safety severity matrix. Missing/invalid sensors are not treated as "normal";
 * callers only set smoke/temperature flags when the sample is valid and above threshold.
 */
public final class FireSeverityMatrix {
    private FireSeverityMatrix() {}

    public static String severity(boolean aiFire, boolean smoke, boolean temperature) {
        if (aiFire && (smoke || temperature)) return "CRITICAL";
        if (!aiFire && smoke && temperature) return "CRITICAL";
        if (aiFire) return "HIGH";
        if (smoke || temperature) return "WARNING";
        return "NORMAL";
    }

    public static int rank(String severity) {
        if (severity == null) return 0;
        return switch (severity.toUpperCase()) {
            case "CRITICAL" -> 3;
            case "HIGH" -> 2;
            case "WARNING", "MEDIUM" -> 1;
            default -> 0;
        };
    }

    public static boolean isEscalation(String previous, String next) {
        return rank(next) > rank(previous);
    }
}
