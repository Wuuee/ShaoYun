package cn.shaoyun.app.widget;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.Toast;

import cn.shaoyun.app.R;

/**
 * 添加小组件时的配置页：选择城市与预测时段（日出/日落）。
 * 按返回键视为取消，系统不会放置该小组件。
 *
 * 添加逻辑优化：
 * - 桌面上已有其他小组件实例时跳过配置页，直接沿用当前城市与时段完成放置
 *   （所有实例共享 glow_widget 配置，重复配置是冗余步骤）；
 * - 新增「📍 使用当前位置添加」：定位 → 反向地理编码 → 自动保存放置；
 * - 首次添加仍可手动输入城市。
 */
public class WidgetConfigActivity extends Activity {

    private static final int REQ_LOCATE = 201;

    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;
    private RadioGroup modeGroup;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setResult(RESULT_CANCELED);

        widgetId = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish();
            return;
        }

        // 已有其他实例：跳过配置，直接沿用当前城市与时段放置
        AppWidgetManager manager = AppWidgetManager.getInstance(this);
        if (hasOtherInstances(manager)) {
            Toast.makeText(this, "已按当前城市与时段添加", Toast.LENGTH_SHORT).show();
            GlowWidgetProvider.refreshWidget(this, manager, widgetId, null);
            setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId));
            finish();
            return;
        }

        setContentView(R.layout.activity_widget_config);

        SharedPreferences prefs = getSharedPreferences(GlowWidgetProvider.PREFS, MODE_PRIVATE);
        EditText cityInput = findViewById(R.id.cfg_city);
        modeGroup = findViewById(R.id.cfg_mode);
        cityInput.setText(prefs.getString("city", "上海"));
        modeGroup.check(prefs.getBoolean("sunrise", false) ? R.id.cfg_sunrise : R.id.cfg_sunset);

        Button save = findViewById(R.id.cfg_save);
        save.setOnClickListener(v -> {
            String city = cityInput.getText().toString().trim();
            if (city.isEmpty()) city = "上海";
            saveAndFinish(city, Double.NaN, Double.NaN);
        });

        Button locate = findViewById(R.id.cfg_locate);
        locate.setOnClickListener(v -> {
            Intent intent = new Intent(this, LocateActivity.class)
                    .putExtra(LocateActivity.EXTRA_FROM_CONFIG, true);
            startActivityForResult(intent, REQ_LOCATE);
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_LOCATE) return;
        if (resultCode != RESULT_OK || data == null) return; // 定位取消/失败：留在配置页
        String city = data.getStringExtra(LocateActivity.RESULT_CITY);
        double lat = data.getDoubleExtra(LocateActivity.RESULT_LAT, Double.NaN);
        double lon = data.getDoubleExtra(LocateActivity.RESULT_LON, Double.NaN);
        if (city == null || city.trim().isEmpty() || Double.isNaN(lat) || Double.isNaN(lon)) return;
        Toast.makeText(this, "已定位到 " + city, Toast.LENGTH_SHORT).show();
        saveAndFinish(city, lat, lon);
    }

    /** 保存配置并放置：定位模式带精确坐标，手动输入则清除坐标回到正向地理编码。 */
    private void saveAndFinish(String city, double lat, double lon) {
        SharedPreferences.Editor editor = getSharedPreferences(GlowWidgetProvider.PREFS, MODE_PRIVATE).edit()
                .putString("city", city)
                .putBoolean("sunrise", modeGroup.getCheckedRadioButtonId() == R.id.cfg_sunrise);
        if (Double.isNaN(lat) || Double.isNaN(lon)) {
            editor.remove("city_lat").remove("city_lon");
        } else {
            editor.putFloat("city_lat", (float) lat).putFloat("city_lon", (float) lon);
        }
        editor.apply();
        Toast.makeText(this, "已保存，正在读取预报…", Toast.LENGTH_SHORT).show();
        GlowWidgetProvider.refreshWidget(this, AppWidgetManager.getInstance(this), widgetId, null);
        setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId));
        finish();
    }

    /** 除当前正在配置的 id 外，桌面上是否已有小组件实例。 */
    private boolean hasOtherInstances(AppWidgetManager manager) {
        int[] placed = manager.getAppWidgetIds(new ComponentName(this, GlowWidgetProvider.class));
        for (int id : placed) {
            if (id != widgetId) return true;
        }
        return false;
    }
}
