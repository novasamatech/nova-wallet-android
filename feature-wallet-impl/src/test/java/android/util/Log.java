package android.util;

/** JVM diagnostic sink for the production ComputationalCache in cross-chain regression tests. */
public final class Log {

    private Log() {}

    public static int w(String tag, String message) {
        return 0;
    }

    public static int d(String tag, String message) {
        return 0;
    }
}
