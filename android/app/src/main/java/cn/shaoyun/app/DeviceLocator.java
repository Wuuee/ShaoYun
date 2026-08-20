package cn.shaoyun.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * 公共定位工具：主界面 WebView 桥接与小组件定位页共用。
 *
 * 定位用 requestLocationUpdates（minSdk 26 下 requestSingleUpdate 不可用），
 * 任一 Provider 首次回调即收工；12 秒超时兜底用最近一次已知位置。
 * 回调均在主线程执行；任何异常只回调错误，绝不让调用方崩溃。
 */
public final class DeviceLocator {

    private static final long LOCATE_TIMEOUT_MS = 12000L;

    /** 定位结果回调（主线程）。成功与失败二者只调用其一。 */
    public interface Callback {
        void onLocated(double latitude, double longitude);
        void onFailed(String message);
    }

    private final LocationManager locationManager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<String> activeProviders = new ArrayList<>();
    private final Callback callback;
    private boolean handled = false;

    private DeviceLocator(Context context, Callback callback) {
        this.locationManager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        this.callback = callback;
    }

    /** 是否已授予精确定位或粗略定位权限。 */
    public static boolean hasPermission(Context context) {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 开始定位（调用方需先持有定位权限）。
     * 结果通过 callback 在主线程回调；超时或无 Provider 时退回最近一次已知位置。
     */
    public static DeviceLocator start(Context context, Callback callback) {
        DeviceLocator locator = new DeviceLocator(context, callback);
        locator.begin();
        return locator;
    }

    /** 停止监听（拿到结果或页面销毁时调用，重复调用安全）。 */
    public synchronized void stop() {
        handled = true;
        mainHandler.removeCallbacksAndMessages(null);
        for (String provider : activeProviders) {
            try {
                locationManager.removeUpdates(locationListener);
            } catch (Exception ignored) { }
        }
        activeProviders.clear();
    }

    private void begin() {
        mainHandler.postDelayed(this::fallbackLastKnown, LOCATE_TIMEOUT_MS);
        List<String> providers = locationManager.getProviders(true);
        for (String provider : providers) {
            if (LocationManager.GPS_PROVIDER.equals(provider)
                    || LocationManager.NETWORK_PROVIDER.equals(provider)
                    || LocationManager.PASSIVE_PROVIDER.equals(provider)) {
                try {
                    locationManager.requestLocationUpdates(provider, 0L, 0f, locationListener, Looper.getMainLooper());
                    activeProviders.add(provider);
                } catch (SecurityException | IllegalArgumentException ignored) {
                    // 只授权了粗略定位时 GPS 会抛 SecurityException，跳过即可
                }
            }
        }
        if (activeProviders.isEmpty()) mainHandler.post(this::fallbackLastKnown);
    }

    /** 超时/无 Provider 时兜底：用各 Provider 最近一次已知位置（无则提示失败）。 */
    private void fallbackLastKnown() {
        if (isHandled()) return;
        Location best = null;
        for (String provider : locationManager.getProviders(true)) {
            try {
                Location location = locationManager.getLastKnownLocation(provider);
                if (location != null && (best == null || location.getTime() > best.getTime())) best = location;
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
        if (best != null) {
            deliver(best.getLatitude(), best.getLongitude());
        } else {
            fail("定位失败，请检查定位服务是否开启");
        }
    }

    private final LocationListener locationListener = new LocationListener() {
        @Override
        public void onLocationChanged(Location location) { deliver(location.getLatitude(), location.getLongitude()); }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) { }

        @Override
        public void onProviderEnabled(String provider) { }

        @Override
        public void onProviderDisabled(String provider) { }
    };

    private synchronized boolean isHandled() {
        return handled;
    }

    private void deliver(final double latitude, final double longitude) {
        synchronized (this) {
            if (handled) return;
            handled = true;
        }
        mainHandler.removeCallbacksAndMessages(null);
        for (String provider : activeProviders) {
            try {
                locationManager.removeUpdates(locationListener);
            } catch (Exception ignored) { }
        }
        activeProviders.clear();
        mainHandler.post(() -> {
            if (callback != null) callback.onLocated(latitude, longitude);
        });
    }

    private void fail(final String message) {
        synchronized (this) {
            if (handled) return;
            handled = true;
        }
        mainHandler.removeCallbacksAndMessages(null);
        activeProviders.clear();
        mainHandler.post(() -> {
            if (callback != null) callback.onFailed(message);
        });
    }
}
