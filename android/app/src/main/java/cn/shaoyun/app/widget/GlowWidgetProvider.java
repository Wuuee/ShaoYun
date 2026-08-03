package cn.shaoyun.app.widget;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

import cn.shaoyun.app.MainActivity;
import cn.shaoyun.app.R;

/**
 * 4×2 桌面小组件：展示今明两天的霞光共识评分。
 * 系统每 30 分钟触发一次 onUpdate（见 glow_widget_info.xml），
 * 也可点击小组件右上角的 ⟳ 手动刷新；点击主体打开主 App。
 */
public class GlowWidgetProvider extends AppWidgetProvider {

    public static final String ACTION_REFRESH = "cn.shaoyun.app.REFRESH_WIDGET";
    public static final String PREFS = "glow_widget";
    private static final int COLOR_HIGH = 0xFFC23A2A;
    private static final int COLOR_MID = 0xFFA8792C;
    private static final int COLOR_LOW = 0xFF6B5F4E;

    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        if (appWidgetIds.length == 0) return;
        final PendingResult pending = goAsync();
        final AtomicInteger remaining = new AtomicInteger(appWidgetIds.length);
        for (int id : appWidgetIds) {
            refreshWidget(context, manager, id, () -> {
                if (remaining.decrementAndGet() == 0) pending.finish();
            });
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, GlowWidgetProvider.class));
            for (int id : ids) refreshWidget(context, manager, id, null);
        }
    }

    /** 后台线程取数并刷新单个小组件；onDone 用于配合 goAsync 结束广播。 */
    public static void refreshWidget(Context context, AppWidgetManager manager, int widgetId, Runnable onDone) {
        final Context appContext = context.getApplicationContext();
        new Thread(() -> {
            SharedPreferences prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String city = prefs.getString("city", "上海");
            boolean sunrise = prefs.getBoolean("sunrise", false);
            String eventLabel = sunrise ? "日出" : "日落";

            RemoteViews views = new RemoteViews(appContext.getPackageName(), R.layout.widget_glow);
            try {
                GlowFetcher.Report report = GlowFetcher.fetch(city, sunrise);
                views.setTextViewText(R.id.w_city, report.city);
                fillDay(views, R.id.w_day0, R.id.w_score0, R.id.w_verdict0, "今天", eventLabel, report.today);
                fillDay(views, R.id.w_day1, R.id.w_score1, R.id.w_verdict1, "明天", eventLabel, report.tomorrow);
                String now = new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
                views.setTextViewText(R.id.w_updated, "更新于 " + now + " · ECMWF + GFS 共识");
            } catch (Exception e) {
                views.setTextViewText(R.id.w_city, city);
                views.setTextViewText(R.id.w_day0, eventLabel);
                views.setTextViewText(R.id.w_score0, "—");
                views.setTextViewText(R.id.w_verdict0, "读取失败，点 ⟳ 重试");
                views.setTextViewText(R.id.w_day1, "");
                views.setTextViewText(R.id.w_score1, "");
                views.setTextViewText(R.id.w_verdict1, "");
                views.setTextViewText(R.id.w_updated, "请检查网络连接");
            }

            // 点击主体打开主 App；点击 ⟳ 手动刷新
            Intent open = new Intent(appContext, MainActivity.class);
            views.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(appContext, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            Intent refresh = new Intent(appContext, GlowWidgetProvider.class).setAction(ACTION_REFRESH);
            views.setOnClickPendingIntent(R.id.w_refresh, PendingIntent.getBroadcast(appContext, 1, refresh,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));

            manager.updateAppWidget(widgetId, views);
            if (onDone != null) onDone.run();
        }).start();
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
}
