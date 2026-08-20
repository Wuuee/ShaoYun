package cn.shaoyun.app.widget;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.widget.TextView;
import android.widget.Toast;

import cn.shaoyun.app.DeviceLocator;
import cn.shaoyun.app.R;

/**
 * 「📍」定位页：请求定位权限 → 获取当前位置 → 反向地理编码为城市名 → 应用结果后自动关闭。
 * 定位与超时兜底逻辑统一在 DeviceLocator（与主界面 WebView 桥接共用）。
 *
 * 两种进入方式：
 * - 小组件本体的 📍：定位结果写入 glow_widget（city / city_lat / city_lon）并刷新所有实例；
 * - 配置页的「使用当前位置添加」（EXTRA_FROM_CONFIG）：定位结果回传给配置页，
 *   由配置页统一保存并完成放置，不在本页直接落配置。
 */
public class LocateActivity extends Activity {

    public static final String EXTRA_FROM_CONFIG = "cn.shaoyun.app.extra.FROM_CONFIG";

    /** 回传给配置页的城市数据键：城市名与经纬度。 */
    public static final String RESULT_CITY = "city";
    public static final String RESULT_LAT = "lat";
    public static final String RESULT_LON = "lon";

    private static final int REQ_PERMISSION = 101;

    private DeviceLocator locator;
    private boolean fromConfig = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_locate);
        fromConfig = getIntent().getBooleanExtra(EXTRA_FROM_CONFIG, false);

        if (DeviceLocator.hasPermission(this)) {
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
        if (locator != null) locator.stop();
        locator = DeviceLocator.start(this, new DeviceLocator.Callback() {
            @Override
            public void onLocated(double latitude, double longitude) {
                applyLocation(latitude, longitude);
            }

            @Override
            public void onFailed(String message) {
                Toast.makeText(LocateActivity.this, message, Toast.LENGTH_SHORT).show();
                finish();
            }
        });
    }

    /** 拿到定位：后台反地理编码 → 应用结果（写入偏好或回传配置页）→ 关闭。 */
    private void applyLocation(final double lat, final double lon) {
        setStatus("已获取坐标，正在解析城市…");
        new Thread(() -> {
            final String name = safeReverseGeocode(lat, lon);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (fromConfig) {
                    Intent data = new Intent();
                    data.putExtra(RESULT_CITY, name);
                    data.putExtra(RESULT_LAT, lat);
                    data.putExtra(RESULT_LON, lon);
                    setResult(RESULT_OK, data);
                    finish();
                    return;
                }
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

    /** 反地理编码并兜底：任何异常都退回「当前位置」（沿用远端 07f8aa3 的修复语义）。 */
    private static String safeReverseGeocode(double lat, double lon) {
        try {
            return GlowFetcher.reverseGeocode(lat, lon);
        } catch (Exception e) {
            return "当前位置";
        }
    }

    private void setStatus(String text) {
        TextView status = findViewById(R.id.locate_status);
        if (status != null) status.setText(text);
    }

    @Override
    protected void onDestroy() {
        if (locator != null) {
            locator.stop();
            locator = null;
        }
        super.onDestroy();
    }
}
