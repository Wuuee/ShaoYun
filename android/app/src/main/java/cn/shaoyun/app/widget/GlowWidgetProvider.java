package cn.shaoyun.app.widget;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.util.Log;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import cn.shaoyun.app.MainActivity;
import cn.shaoyun.app.R;

/**
 * 4×2 桌面小组件：展示今明两天的霞光共识评分。
 * 渲染先走缓存/加载态，再起后台线程取数回写；
 * 周期刷新由 AlarmManager（30 分钟）与 glow_widget_info 的 updatePeriodMillis 双保险驱动，
 * 不依赖厂商对 JobScheduler 的后台限制。点击主体打开主 App；点击 ⟳ 立即刷新；
 * 点击 📍 进入 LocateActivity 定位，把预测地区切换为当前位置。
 */
public class GlowWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_REFRESH = "cn.shaoyun.app.REFRESH_WIDGET";
    public static final String ACTION_TOGGLE_MODE = "cn.shaoyun.app.TOGGLE_MODE_WIDGET";
    public static final String PREFS = "glow_widget";
    private static final String TAG = "ShaoyunWidget";
    private static final int COLOR_HIGH = 0xFFC23A2A;
    private static final int COLOR_MID = 0xFFA8792C;
    private static final int COLOR_LOW = 0xFF6B5F4E;
    private static final long PERIODIC_MS = 30L * 60L * 1000L;
    private static final int ALARM_REQUEST_CODE = 2;

    @Override
    public void onDisabled(Context context) {
        try {
            cancelPeriodicAlarm(context);
        } catch (Exception e) {
            Log.e(TAG, "onDisabled 取消周期闹钟失败", e);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        try {
            if (appWidgetIds.length == 0) return;
            for (int id : appWidgetIds) {
                renderCachedOrLoading(context, manager, id);
            }
            final PendingResult pending = goAsync();
            refreshAll(context, manager, appWidgetIds, pending::finish);
            schedulePeriodic(context);
        } catch (Exception e) {
            Log.e(TAG, "onUpdate 渲染/调度失败", e);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent == null) return;
        if (ACTION_TOGGLE_MODE.equals(intent.getAction())) {
            try {
                SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                boolean sunrise = !prefs.getBoolean("sunrise", false);
                prefs.edit().putBoolean("sunrise", sunrise).apply();
                AppWidgetManager manager = AppWidgetManager.getInstance(context);
                int[] ids = manager.getAppWidgetIds(new ComponentName(context, GlowWidgetProvider.class));
                for (int id : ids) {
                    renderCachedOrLoading(context, manager, id);
                }
                final PendingResult pending = goAsync();
                refreshAll(context, manager, ids, pending::finish);
            } catch (Exception e) {
                Log.e(TAG, "切换日出日落失败", e);
            }
        } else if (ACTION_REFRESH.equals(intent.getAction())) {
            try {
                AppWidgetManager manager = AppWidgetManager.getInstance(context);
                int[] ids = manager.getAppWidgetIds(new ComponentName(context, GlowWidgetProvider.class));
                for (int id : ids) {
                    renderCachedOrLoading(context, manager, id);
                }
                final PendingResult pending = goAsync();
                refreshAll(context, manager, ids, pending::finish);
            } catch (Exception e) {
                Log.e(TAG, "手动刷新失败", e);
            }
        }
    }

    /** 配置页保存后调用：先用缓存/加载态占位，再后台取数。 */
    public static void refreshWidget(Context context, AppWidgetManager manager, int widgetId, Runnable onDone) {
        try {
            renderCachedOrLoading(context, manager, widgetId);
            refreshAll(context, manager, new int[] {widgetId}, onDone);
            schedulePeriodic(context);
        } catch (Exception e) {
            Log.e(TAG, "配置页刷新失败", e);
            if (onDone != null) onDone.run();
        }
    }

    /** 定位/配置变更后刷新所有小组件实例（由 Activity 调用，无需 goAsync）。 */
    public static void refreshAllInstances(Context context) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, GlowWidgetProvider.class));
            if (ids.length == 0) return;
            for (int id : ids) {
                renderCachedOrLoading(context, manager, id);
            }
            refreshAll(context, manager, ids, null);
            schedulePeriodic(context);
        } catch (Exception e) {
            Log.e(TAG, "刷新全部小组件失败", e);
        }
    }

    /* ---------- 取数与渲染 ---------- */

    /** 为每个小组件起一个后台线程取数并回写；全部完成后调用 onDone（配合 goAsync）。 */
    private static void refreshAll(Context context, AppWidgetManager manager, int[] ids, Runnable onDone) {
        final AtomicInteger remaining = new AtomicInteger(ids.length);
        for (int id : ids) {
            new Thread(() -> {
                try {
                    fetchAndRender(context, manager, id);
                } finally {
                    if (remaining.decrementAndGet() == 0 && onDone != null) onDone.run();
                }
            }).start();
        }
    }

    private static void fetchAndRender(Context context, AppWidgetManager manager, int widgetId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String city = prefs.getString("city", "上海");
        boolean sunrise = prefs.getBoolean("sunrise", false);
        try {
            // 定位模式下直接用精确坐标取数，城市名仅用于展示
            float lat = prefs.getFloat("city_lat", Float.NaN);
            float lon = prefs.getFloat("city_lon", Float.NaN);
            GlowFetcher.Report report = (Float.isNaN(lat) || Float.isNaN(lon))
                    ? GlowFetcher.fetch(city, sunrise)
                    : GlowFetcher.fetch(lat, lon, city, sunrise);
            renderReport(context, manager, widgetId, report, sunrise);
        } catch (Exception e) {
            Log.e(TAG, "取数失败：" + city, e);
            renderFallback(context, manager, widgetId, city, sunrise);
        }
    }

    private static RemoteViews buildViews(Context context) {
        return new RemoteViews(context.getPackageName(), R.layout.widget_glow);
    }

    private static void attachClickHandlers(Context context, RemoteViews views) {
        Intent open = new Intent(context, MainActivity.class);
        views.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        Intent refresh = new Intent(context, GlowWidgetProvider.class).setAction(ACTION_REFRESH);
        views.setOnClickPendingIntent(R.id.w_refresh, PendingIntent.getBroadcast(context, 1, refresh,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        Intent toggle = new Intent(context, GlowWidgetProvider.class).setAction(ACTION_TOGGLE_MODE);
        views.setOnClickPendingIntent(R.id.w_mode, PendingIntent.getBroadcast(context, 3, toggle,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        Intent locate = new Intent(context, LocateActivity.class);
        views.setOnClickPendingIntent(R.id.w_locate, PendingIntent.getActivity(context, 4, locate,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
    }

    private static void setModeLabel(RemoteViews views, boolean sunrise) {
        views.setTextViewText(R.id.w_mode, sunrise ? "日出" : "日落");
    }

    /** 取数成功后调用：保存缓存并渲染到小组件。 */
    public static void renderReport(Context context, AppWidgetManager manager, int widgetId,
                                    GlowFetcher.Report report, boolean sunrise) {
        saveReport(context, report, sunrise);
        RemoteViews views = buildViews(context);
        views.setTextViewText(R.id.w_city, report.city);
        String eventLabel = sunrise ? "日出" : "日落";
        setModeLabel(views, sunrise);
        fillDay(views, R.id.w_day0, R.id.w_score0, R.id.w_verdict0, "今天", eventLabel, report.today);
        fillDay(views, R.id.w_day1, R.id.w_score1, R.id.w_verdict1, "明天", eventLabel, report.tomorrow);
        String now = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        views.setTextViewText(R.id.w_updated, "更新于 " + now);
        attachClickHandlers(context, views);
        manager.updateAppWidget(widgetId, views);
    }

    /** 取数失败时：优先展示上次成功结果，否则展示错误提示。 */
    public static void renderFallback(Context context, AppWidgetManager manager, int widgetId,
                                      String city, boolean sunrise) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (hasUsableCache(prefs, city, sunrise)) {
            renderCached(context, manager, widgetId, prefs);
            return;
        }
        RemoteViews views = buildViews(context);
        String eventLabel = sunrise ? "日出" : "日落";
        setModeLabel(views, sunrise);
        views.setTextViewText(R.id.w_city, city);
        views.setTextViewText(R.id.w_day0, eventLabel);
        views.setTextViewText(R.id.w_score0, "—");
        views.setTextViewText(R.id.w_verdict0, "读取失败，点 ⟳ 重试");
        views.setTextViewText(R.id.w_day1, "");
        views.setTextViewText(R.id.w_score1, "");
        views.setTextViewText(R.id.w_verdict1, "");
        views.setTextViewText(R.id.w_updated, "请检查网络连接");
        attachClickHandlers(context, views);
        manager.updateAppWidget(widgetId, views);
    }

    private static void renderCachedOrLoading(Context context, AppWidgetManager manager, int widgetId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String city = prefs.getString("city", "上海");
        boolean sunrise = prefs.getBoolean("sunrise", false);
        if (hasUsableCache(prefs, city, sunrise)) {
            renderCached(context, manager, widgetId, prefs);
            return;
        }
        RemoteViews views = buildViews(context);
        views.setTextViewText(R.id.w_city, city);
        setModeLabel(views, sunrise);
        views.setTextViewText(R.id.w_updated, "读取中…");
        attachClickHandlers(context, views);
        manager.updateAppWidget(widgetId, views);
    }

    private static boolean hasUsableCache(SharedPreferences prefs, String city, boolean sunrise) {
        return prefs.contains("cache_city")
                && city.equals(prefs.getString("cache_city", city))
                && sunrise == prefs.getBoolean("cache_sunrise", sunrise);
    }

    private static void renderCached(Context context, AppWidgetManager manager, int widgetId,
                                     SharedPreferences prefs) {
        GlowFetcher.Report report = new GlowFetcher.Report();
        report.city = prefs.getString("cache_city", "上海");
        report.today.time = prefs.getString("cache_today_time", "--:--");
        report.today.score = prefs.getInt("cache_today_score", 0);
        report.today.agreement = prefs.getInt("cache_today_agreement", 0);
        report.today.verdict = prefs.getString("cache_today_verdict", "");
        report.tomorrow.time = prefs.getString("cache_tomorrow_time", "--:--");
        report.tomorrow.score = prefs.getInt("cache_tomorrow_score", 0);
        report.tomorrow.agreement = prefs.getInt("cache_tomorrow_agreement", 0);
        report.tomorrow.verdict = prefs.getString("cache_tomorrow_verdict", "");

        RemoteViews views = buildViews(context);
        views.setTextViewText(R.id.w_city, report.city);
        boolean sunrise = prefs.getBoolean("cache_sunrise", false);
        String eventLabel = sunrise ? "日出" : "日落";
        setModeLabel(views, sunrise);
        fillDay(views, R.id.w_day0, R.id.w_score0, R.id.w_verdict0, "今天", eventLabel, report.today);
        fillDay(views, R.id.w_day1, R.id.w_score1, R.id.w_verdict1, "明天", eventLabel, report.tomorrow);
        long updatedAt = prefs.getLong("cache_updated_at", 0L);
        String stamp = updatedAt > 0
                ? new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(updatedAt))
                : "--:--";
        views.setTextViewText(R.id.w_updated, "缓存于 " + stamp + " · 点 ⟳ 刷新");
        attachClickHandlers(context, views);
        manager.updateAppWidget(widgetId, views);
    }

    private static void saveReport(Context context, GlowFetcher.Report report, boolean sunrise) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString("cache_city", report.city)
                .putBoolean("cache_sunrise", sunrise)
                .putLong("cache_updated_at", System.currentTimeMillis())
                .putString("cache_today_time", report.today.time)
                .putInt("cache_today_score", report.today.score)
                .putInt("cache_today_agreement", report.today.agreement)
                .putString("cache_today_verdict", report.today.verdict)
                .putString("cache_tomorrow_time", report.tomorrow.time)
                .putInt("cache_tomorrow_score", report.tomorrow.score)
                .putInt("cache_tomorrow_agreement", report.tomorrow.agreement)
                .putString("cache_tomorrow_verdict", report.tomorrow.verdict)
                .apply();
    }

    private static void fillDay(RemoteViews views, int dayId, int scoreId, int verdictId,
                                String dayLabel, String eventLabel, GlowFetcher.DayResult day) {
        views.setTextViewText(dayId, dayLabel + " · " + eventLabel + " " + day.time);
        // score=-1 表示事件小时数据缺失（与 Web 端「数据缺失」卡片语义一致）：显示 —，不参与分档配色
        boolean missing = day.score < 0;
        views.setTextViewText(scoreId, missing ? "—" : String.valueOf(day.score));
        views.setTextColor(scoreId, missing ? COLOR_LOW : scoreColor(day.score, day.agreement));
        views.setTextViewText(verdictId, day.verdict);
    }

    private static int scoreColor(int score, double agreementExact) {
        if (agreementExact < 55) return COLOR_LOW;
        if (score >= 70 && agreementExact >= 75) return COLOR_HIGH;
        if (score >= 55 && agreementExact >= 65) return COLOR_MID;
        return COLOR_LOW;
    }

    /* ---------- 周期刷新调度 ---------- */

    /** 每 30 分钟一次的周期刷新：AlarmManager 触发 ACTION_REFRESH 广播，无需特殊权限。 */
    public static void schedulePeriodic(Context context) {
        try {
            AlarmManager alarm = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            Intent intent = new Intent(context, GlowWidgetProvider.class).setAction(ACTION_REFRESH);
            PendingIntent pi = PendingIntent.getBroadcast(context, ALARM_REQUEST_CODE, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            alarm.setInexactRepeating(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    SystemClock.elapsedRealtime() + PERIODIC_MS, PERIODIC_MS, pi);
        } catch (Exception e) {
            Log.e(TAG, "周期闹钟调度失败", e);
        }
    }

    private static void cancelPeriodicAlarm(Context context) {
        AlarmManager alarm = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        Intent intent = new Intent(context, GlowWidgetProvider.class).setAction(ACTION_REFRESH);
        PendingIntent pi = PendingIntent.getBroadcast(context, ALARM_REQUEST_CODE, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            alarm.cancel(pi);
            pi.cancel();
        }
    }
}
