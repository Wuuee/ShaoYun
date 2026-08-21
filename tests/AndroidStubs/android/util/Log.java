package android.util;

/**
 * 测试桩：仅为 tests/ScoreCheck.java 编译 GlowFetcher 提供 android.util.Log。
 * 真机运行时由 Android 框架提供同名类，二者不可混用。
 */
public final class Log {
    public static int w(String tag, String msg, Throwable tr) { return 0; }
    public static int e(String tag, String msg, Throwable tr) { return 0; }
    private Log() { }
}
