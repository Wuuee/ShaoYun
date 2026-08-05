package cn.shaoyun.app.widget;

import android.app.job.JobParameters;
import android.app.job.JobService;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 小组件后台取数任务：由 JobScheduler 调度，不受广播约 10 秒超时窗口限制。
 * 取数成功后写缓存并刷新所有小组件；失败时回退到缓存或错误态。
 */
public class WidgetUpdateJobService extends JobService {

    private static final String TAG = "ShaoyunWidget";
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    @Override
    public boolean onStartJob(JobParameters params) {
        executor.execute(() -> {
            try {
                updateAllWidgets();
            } catch (Throwable e) {
                Log.e(TAG, "小组件后台刷新失败", e);
                try {
                    renderFallback();
                } catch (Throwable t) {
                    Log.e(TAG, "小组件回退渲染失败", t);
                }
            } finally {
                try {
                    jobFinished(params, false);
                } catch (Throwable t) {
                    Log.e(TAG, "jobFinished 调用失败", t);
                }
            }
        });
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }

    private void updateAllWidgets() throws Exception {
        Context context = getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences(GlowWidgetProvider.PREFS, Context.MODE_PRIVATE);
        String city = prefs.getString("city", "上海");
        boolean sunrise = prefs.getBoolean("sunrise", false);
        GlowFetcher.Report report = GlowFetcher.fetch(city, sunrise);
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, GlowWidgetProvider.class));
        for (int id : ids) {
            GlowWidgetProvider.renderReport(context, manager, id, report, sunrise);
        }
    }

    private void renderFallback() {
        Context context = getApplicationContext();
        SharedPreferences prefs = context.getSharedPreferences(GlowWidgetProvider.PREFS, Context.MODE_PRIVATE);
        String city = prefs.getString("city", "上海");
        boolean sunrise = prefs.getBoolean("sunrise", false);
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, GlowWidgetProvider.class));
        for (int id : ids) {
            GlowWidgetProvider.renderFallback(context, manager, id, city, sunrise);
        }
    }
}
