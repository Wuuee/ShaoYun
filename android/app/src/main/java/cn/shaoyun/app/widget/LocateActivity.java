package cn.shaoyun.app.widget;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import cn.shaoyun.app.R;

/**
 * 小组件「📍」按钮的定位页：请求定位权限 → 获取当前位置 →
 * 反向地理编码为城市名 → 保存到 glow_widget（city / city_lat / city_lon）→
 * 刷新所有小组件实例后自动关闭。
 *
 * 定位用 requestLocationUpdates（minSdk 26 下 requestSingleUpdate 不可用），
 * 任一 Provider 首次回调即收工；12 秒超时兜底用最近一次已知位置。
 */
public class LocateActivity extends Activity {

    private static final int REQ_PERMISSION = 101;
    private static final long LOCATE_TIMEOUT_MS = 12000L;

    private LocationManager locationManager;
    private final List<String> activeProviders = new ArrayList<>();
    private boolean handled = false;

    private final LocationListener listener = new LocationListener() {
        @Override
        public void onLocationChanged(Location location) {
            if (!handled) {
                handled = true;
                stopListening();
                applyLocation(location);
            }
        }

        @Override
        public void onStatusChanged(String provider, int status, Bundle extras) { }

        @Override
        public void onProviderEnabled(String provider) { }

        @Override
        public void onProviderDisabled(String provider) { }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_locate);
        locationManager = (LocationManager) getSystemService(LOCATION_SERVICE);

        boolean granted = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (granted) {
            startLocate();
        } else {
            requestPermissions(new String[] {
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, REQ_PERMISSION);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERMISSION) return;
        boolean granted = false;
        for (int r : grantResults) {
            if (r == PackageManager.PERMISSION_GRANTED) { granted = true; break; }
        }
        if (granted) {
            startLocate();
        } else {
            Toast.makeText(this, "未授予定位权限，无法使用当前位置", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    private void startLocate() {
        // 超时兜底：拿不到新定位时退回最近一次已知位置
        new Handler(Looper.getMainLooper()).postDelayed(this::fallbackLastKnown, LOCATE_TIMEOUT_MS);
        List<String> providers = locationManager.getProviders(true);
        for (String provider : providers) {
            if (LocationManager.GPS_PROVIDER.equals(provider)
                    || LocationManager.NETWORK_PROVIDER.equals(provider)
                    || LocationManager.PASSIVE_PROVIDER.equals(provider)) {
                try {
                    locationManager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper());
                    activeProviders.add(provider);
                } catch (SecurityException | IllegalArgumentException ignored) {
                    // 只授权了粗略定位时 GPS 会抛 SecurityException，跳过即可
                }
            }
        }
        if (activeProviders.isEmpty()) fallbackLastKnown();
    }

    /** 超时/无 Provider 时兜底：用各 Provider 最近一次已知位置（无则提示失败）。 */
    private void fallbackLastKnown() {
        if (handled) return;
        handled = true;
        stopListening();
        Location best = getBestLastKnown();
        if (best != null) {
            applyLocation(best);
        } else {
            Toast.makeText(this, "定位失败，请检查定位服务是否开启", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    private Location getBestLastKnown() {
        Location best = null;
        for (String provider : locationManager.getProviders(true)) {
            try {
                Location location = locationManager.getLastKnownLocation(provider);
                if (location != null && (best == null || location.getTime() > best.getTime())) best = location;
            } catch (SecurityException | IllegalArgumentException ignored) { }
        }
        return best;
    }

    private void stopListening() {
        for (String provider : activeProviders) {
            try {
                locationManager.removeUpdates(listener);
            } catch (Exception ignored) { }
        }
        activeProviders.clear();
    }

    /** 拿到定位：后台反地理编码 → 保存偏好 → 刷新所有小组件 → 关闭。 */
    private void applyLocation(Location location) {
        final double lat = location.getLatitude();
        final double lon = location.getLongitude();
        new Thread(() -> {
            final String name = safeReverseGeocode(lat, lon);
            runOnUiThread(() -> {
                getSharedPreferences(GlowWidgetProvider.PREFS, MODE_PRIVATE).edit()
                        .putString("city", name)
                        .putFloat("city_lat", (float) lat)
                        .putFloat("city_lon", (float) lon)
                        .apply();
                Toast.makeText(this, "已定位到 " + name, Toast.LENGTH_SHORT).show();
                GlowWidgetProvider.refreshAllInstances(this);
                finish();
            });
        }).start();
    }

    /** 反地理编码并兜底：任何异常都退回「当前位置」。 */
    private static String safeReverseGeocode(double lat, double lon) {
        try {
            return GlowFetcher.reverseGeocode(lat, lon);
        } catch (Exception e) {
            return "当前位置";
        }
    }

    @Override
    protected void onDestroy() {
        stopListening();
        super.onDestroy();
    }
}
