package cn.shaoyun.app.widget;

import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

import cn.shaoyun.app.MainActivity;
import cn.shaoyun.app.R;

/**
 * 4×2 桌面小组件：展示今明两天的霞光共识评分。
 * 取数统一交给 WidgetUpdateJobService（JobScheduler）在后台执行，
 * 广播只负责先渲染缓存并调度任务，避免网络请求占用广播超时窗口。
 * 点击主体打开主 App；点击 ⟳ 立即调度一次刷新。
 */
public class GlowWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_REFRESH = "cn.shaoyun.app.REFRESH_WIDGET";
    public static final String PREFS = "glow_widget";
    private static final String TAG = "ShaoyunWidget";
    private static final int COLOR_HIGH = 0xFFC23A2A;
    private static final int COLOR_MID = 0xFFA8792C;
    private static final int COLOR_LOW = 0xFF6B5F4E;
    private static final int JOB_PERIODIC = 1001;
    private static final int JOB_IMMEDIATE = 1002;
    private static final long PERIODIC_MS = 30L * 60L * 1000L;

    @Override
    public void onDisabled(Context context) {
        try {
            cancelScheduledRefresh(context);
        } catch (Exception e) {
            Log.e(TAG, "onDisabled 取消刷新任务失败", e);
        }
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        try {
            if (appWidgetIds.length == 0) return;
            for (int id : appWidgetIds) {
                renderCachedOrLoading(context, manager, id);
            }
            schedulePeriodic(context);
        } catch (Exception e) {
            Log.e(TAG, "onUpdate 渲染/调度失败", e);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            try {
                AppWidgetManager manager = AppWidgetManager.getInstance(context);
                int[] ids = manager.getAppWidgetIds(new ComponentName(context, GlowWidgetProvider.class));
                for (int id : ids) {
                    renderCachedOrLoading(context, manager, id);
                }
                scheduleImmediate(context);
            } catch (Exception e) {
                Log.e(TAG, "手动刷新调度失败", e);
            }
        }
    }

    /** 配置页保存后调用：先用缓存/加载态占位，再调度后台取数。 */
    public static void refreshWidget(Context context, AppWidgetManager manager, int widgetId, Runnable onDone) {
        try {
            renderCachedOrLoading(context, manager, widgetId);
            // 延迟 2 秒再启动取数，避免和启动器放置小组件的握手流程抢时间
            scheduleImmediate(context, 2000L);
        } catch (Exception e) {
            Log.e(TAG, "配置页刷新调度失败", e);
        } finally {
            if (onDone != null) onDone.run();
        }
    }

    /* ---------- 渲染 ---------- */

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
    }

    /** 后台取数成功后调用：保存缓存并渲染到小组件。 */
    public static void renderReport(Context context, AppWidgetManager manager, int widgetId,
                                    GlowFetcher.Report report, boolean sunrise) {
        saveReport(context, report, sunrise);
        RemoteViews views = buildViews(context);
        views.setTextViewText(R.id.w_city, report.city);
        String eventLabel = sunrise ? "日出" : "日落";
        fillDay(views, R.id.w_day0, R.id.w_score0, R.id.w_verdict0, "今天", eventLabel, report.today);
        fillDay(views, R.id.w_day1, R.id.w_score1, R.id.w_verdict1, "明天", eventLabel, report.tomorrow);
        String now = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
        views.setTextViewText(R.id.w_updated, "更新于 " + now + " · ECMWF + GFS 共识");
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
        views.setTextViewText(scoreId, String.valueOf(day.score));
        views.setTextColor(scoreId, scoreColor(day.score, day.agreement));
        views.setTextViewText(verdictId, day.verdict);
    }

    private static int scoreColor(int score, int agreement) {
        if (agreement < 55) return COLOR_LOW;
        if (score >= 70 && agreement >= 75) return COLOR_HIGH;
        if (score >= 55 && agreement >= 65) return COLOR_MID;
        return COLOR_LOW;
    }

    /* ---------- 刷新调度 ---------- */

    /** 每 30 分钟一次的周期任务：仅在有网络时执行。 */
    public static void schedulePeriodic(Context context) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            JobInfo job = new JobInfo.Builder(JOB_PERIODIC, new ComponentName(context, WidgetUpdateJobService.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(PERIODIC_MS)
                    .build();
            if (scheduler.schedule(job) <= 0) Log.w(TAG, "周期刷新任务调度失败");
        } catch (Exception e) {
            Log.e(TAG, "周期刷新任务调度异常", e);
        }
    }

    /** 手动 ⟳ / 保存城市后：调度一次立即可执行的后台刷新。 */
    public static void scheduleImmediate(Context context) {
        scheduleImmediate(context, 0L);
    }

    private static void scheduleImmediate(Context context, long deadlineMs) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            JobInfo job = new JobInfo.Builder(JOB_IMMEDIATE, new ComponentName(context, WidgetUpdateJobService.class))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setOverrideDeadline(deadlineMs)
                    .build();
            if (scheduler.schedule(job) <= 0) Log.w(TAG, "立即刷新任务调度失败");
        } catch (Exception e) {
            Log.e(TAG, "立即刷新任务调度异常", e);
        }
    }

    public static void cancelScheduledRefresh(Context context) {
        try {
            JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            scheduler.cancel(JOB_PERIODIC);
            scheduler.cancel(JOB_IMMEDIATE);
        } catch (Exception e) {
            Log.e(TAG, "取消刷新任务异常", e);
        }
    }
}
