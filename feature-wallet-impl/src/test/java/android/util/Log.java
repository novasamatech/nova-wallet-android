package android.util;

/** JVM diagnostic sink for wallet regression tests. */
public final class Log {

    private Log() {}

    public static int w(String tag, String message, Throwable throwable) {
        return 0;
    }

    public static int w(String tag, String message) {
        return 0;
    }

    public static int d(String tag, String message) {
        return 0;
    }
}
