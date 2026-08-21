package tests;

import org.json.JSONObject;

import cn.shaoyun.app.widget.GlowFetcher;

import java.lang.reflect.Method;

/**
 * 烧云 · 双端评分一致性测试（Java 端）。
 * 与 tests/score-check.mjs（Web 端）共用同一组场景与期望值；
 * 通过反射调用 GlowFetcher 的私有评分方法，避免为测试放宽可见性。
 * 编译运行（仓库根目录，见 .github/workflows/android.yml 的 consistency-tests job）：
 *   javac -encoding UTF-8 tests/AndroidStubs/android/util/Log.java tests/ScoreCheck.java android/app/src/main/java/cn/shaoyun/app/widget/GlowFetcher.java -d build-tests
 *   java -cp build-tests tests.ScoreCheck
 */
public final class ScoreCheck {

    private static int failed = 0;

    /** 理想霞光小时的空气 JSON（无 AOD，走 PM2.5=10），数组长度 3 以覆盖 ±1h 窗口。 */
    private static final String IDEAL_AIR =
            "{\"pm2_5\":[10,10,10],\"aerosol_optical_depth\":[null,null,null]}";

    public static void main(String[] args) throws Exception {
        Method assessPoint = GlowFetcher.class.getDeclaredMethod("assessPoint", JSONObject.class, JSONObject.class, int.class);
        assessPoint.setAccessible(true);
        Method windowScore = GlowFetcher.class.getDeclaredMethod("windowScore", JSONObject.class, JSONObject.class, String.class);
        windowScore.setAccessible(true);
        Method fill = GlowFetcher.class.getDeclaredMethod("fill", GlowFetcher.DayResult.class, JSONObject.class, JSONObject.class, JSONObject.class, String.class);
        fill.setAccessible(true);

        // ---------- 场景数据（与 score-check.mjs 完全一致） ----------
        // 理想霞光小时：有效云量 47%、能见度拉满、微降水概率、湿度 60%
        String idealWeather = weatherJson3h(50, 10, 50, 40, 60, 24000, 5, 0, 0);
        // 全小时降雨（3mm > 0.2 封顶线）
        String rainyWeather = weatherJson3h(50, 10, 50, 40, 60, 24000, 5, 3, 0);
        // 无云小时（触发 cloud<20 扣 25 分）
        String clearWeather = weatherJson3h(5, 0, 0, 0, 60, 24000, 5, 0, 0);

        // ---------- assessPoint ----------
        // 手算：effectiveCloud=47 → cloudScore=98.85；clarity=100；precip=94.5；humidity=100；
        // air=88.5 → score = .4*98.85 + .18*100 + .16*94.5 + .10*100 + .16*88.5 = 96.82
        check("assessPoint 理想条件", num(assessPoint, idealWeather, IDEAL_AIR, 0), 96.82);
        // 实际降水 3mm：precipScore=4.5 → score=82.42 → 被硬性封顶 42
        check("assessPoint 降雨封顶 42", num(assessPoint, rainyWeather, IDEAL_AIR, 0), 42.0);

        // ---------- windowScore / assessWindow ----------
        // 三小时窗口权重 [.25,.5,.25]；等值窗口等于单点分
        approx("windowScore 等值窗口等于单点",
                num(windowScore, idealWeather, IDEAL_AIR, "2026-08-21T18:43"), 96.82);
        // 加权组合：前一小时降雨（封顶 42）、事件小时理想、后一小时无云（66.12）
        // window = .25*42 + .5*96.82 + .25*66.12 = 75.44
        String mixedWeather = "{\"time\":[\"2026-08-21T17:00\",\"2026-08-21T18:00\",\"2026-08-21T19:00\"],"
                + "\"cloud_cover\":[50,50,5],\"cloud_cover_low\":[10,10,0],"
                + "\"cloud_cover_mid\":[50,50,0],\"cloud_cover_high\":[40,40,0],"
                + "\"relative_humidity_2m\":[60,60,60],\"visibility\":[24000,24000,24000],"
                + "\"precipitation_probability\":[5,5,5],\"precipitation\":[2,0,0],"
                + "\"weathercode\":[0,0,0]}";
        approx("windowScore 加权组合",
                num(windowScore, mixedWeather, IDEAL_AIR, "2026-08-21T18:43"), 75.44);

        // 事件小时缺失 → NaN（数据缺失），与 Web 端 assessWindow 返回 null 语义一致
        String missingHour = "{\"time\":[\"2026-08-21T06:00\"],"
                + "\"cloud_cover\":[50],\"cloud_cover_low\":[10],\"cloud_cover_mid\":[50],"
                + "\"cloud_cover_high\":[40],\"relative_humidity_2m\":[60],\"visibility\":[24000],"
                + "\"precipitation_probability\":[5],\"precipitation\":[0],\"weathercode\":[0]}";
        check("windowScore 缺失小时返回 NaN",
                num(windowScore, missingHour, IDEAL_AIR, "2026-08-21T18:43"), Double.NaN);

        // ---------- fill（combineModels 对应逻辑） ----------
        // 注意：Java 端 fill() 输出的 out.score 已四舍五入为 int（对应 Web 端渲染层的
        // Math.round(result.score)），因此断言期望值也按取整后的最终展示分比较。
        // 完全一致不衰减：ec=gfs=96.82 → agreementExact=100 → score=round(96.82*(.55+100/222))
        {
            GlowFetcher.DayResult out = new GlowFetcher.DayResult();
            fill.invoke(null, out, new JSONObject(idealWeather), new JSONObject(idealWeather), new JSONObject(IDEAL_AIR), "2026-08-21T18:43");
            check("fill 完全一致不衰减", out.score, (int) Math.round(96.82 * (0.55 + 100 / 222.0)));
            check("fill agreement=100", out.agreement, 100);
        }
        // 大分歧衰减：EC 全理想（96.82）vs GFS 全降雨封顶（42）
        // disagreement=54.82 → agreementExact=100-54.82*1.65 → score=round(69.41*(.55+agreementExact/222))
        {
            GlowFetcher.DayResult out = new GlowFetcher.DayResult();
            fill.invoke(null, out, new JSONObject(idealWeather), new JSONObject(rainyWeather), new JSONObject(IDEAL_AIR), "2026-08-21T18:43");
            double disagreement = 96.82 - 42;
            double agreementExact = 100 - disagreement * 1.65;
            int expectedScore = (int) Math.round((96.82 + 42) / 2 * (0.55 + agreementExact / 222.0));
            check("fill 大分歧衰减", out.score, expectedScore);
            check("fill agreement=10", out.agreement, (int) Math.round(agreementExact));
        }

        if (failed > 0) {
            System.err.println(failed + " 个断言失败");
            System.exit(1);
        }
        System.out.println("Java 端评分一致性测试全部通过");
    }

    /* ---------- 断言工具 ---------- */

    private static void check(String name, double actual, double expected) {
        boolean ok = Double.isNaN(expected) ? Double.isNaN(actual) : actual == expected;
        if (!ok) {
            failed++;
            System.err.println("✗ " + name + "：期望 " + local(expected) + "，实际 " + local(actual));
        } else {
            System.out.println("✓ " + name + " = " + local(actual));
        }
    }

    private static void check(String name, int actual, int expected) {
        if (actual != expected) {
            failed++;
            System.err.println("✗ " + name + "：期望 " + expected + "，实际 " + actual);
        } else {
            System.out.println("✓ " + name + " = " + actual);
        }
    }

    private static void approx(String name, double actual, double expected) {
        if (Math.abs(actual - expected) > 1e-9) {
            failed++;
            System.err.println("✗ " + name + "：期望 " + expected + "，实际 " + local(actual));
        } else {
            System.out.println("✓ " + name + " ≈ " + local(actual));
        }
    }

    private static String local(double value) {
        return Double.isNaN(value) ? "NaN" : String.valueOf(value);
    }

    private static double num(Method method, Object... args) throws Exception {
        // 反射不做隐式类型转换：形参固定为 (JSONObject weather, JSONObject air, int/String)，
        // 前两个 String 实参在此统一包成 JSONObject，第三个保持原样
        if (args.length >= 2) {
            if (args[0] instanceof String) args[0] = new JSONObject((String) args[0]);
            if (args[1] instanceof String) args[1] = new JSONObject((String) args[1]);
        }
        return (Double) method.invoke(null, args);
    }

    /* ---------- JSON 夹具（与 open-meteo hourly 结构一致，长度 3 以覆盖窗口） ---------- */

    private static String weatherJson3h(double cloud, double low, double mid, double high,
                                        double humidity, double visibility, double precipProb,
                                        double rain, int code) {
        return "{\"time\":[\"2026-08-21T17:00\",\"2026-08-21T18:00\",\"2026-08-21T19:00\"],"
                + "\"cloud_cover\":[" + cloud + "," + cloud + "," + cloud + "],"
                + "\"cloud_cover_low\":[" + low + "," + low + "," + low + "],"
                + "\"cloud_cover_mid\":[" + mid + "," + mid + "," + mid + "],"
                + "\"cloud_cover_high\":[" + high + "," + high + "," + high + "],"
                + "\"relative_humidity_2m\":[" + humidity + "," + humidity + "," + humidity + "],"
                + "\"visibility\":[" + visibility + "," + visibility + "," + visibility + "],"
                + "\"precipitation_probability\":[" + precipProb + "," + precipProb + "," + precipProb + "],"
                + "\"precipitation\":[" + rain + "," + rain + "," + rain + "],"
                + "\"weathercode\":[" + code + "," + code + "," + code + "]}";
    }
}
