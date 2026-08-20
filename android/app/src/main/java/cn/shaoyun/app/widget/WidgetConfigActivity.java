package cn.shaoyun.app.widget;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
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
 */
public class WidgetConfigActivity extends Activity {

    private int widgetId = AppWidgetManager.INVALID_APPWIDGET_ID;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setResult(RESULT_CANCELED);

        widgetId = getIntent().getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID);
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish();
            return;
        }
        setContentView(R.layout.activity_widget_config);

        SharedPreferences prefs = getSharedPreferences(GlowWidgetProvider.PREFS, MODE_PRIVATE);
        EditText cityInput = findViewById(R.id.cfg_city);
        RadioGroup modeGroup = findViewById(R.id.cfg_mode);
        cityInput.setText(prefs.getString("city", "上海"));
        modeGroup.check(prefs.getBoolean("sunrise", false) ? R.id.cfg_sunrise : R.id.cfg_sunset);

        Button save = findViewById(R.id.cfg_save);
        save.setOnClickListener(v -> {
            String city = cityInput.getText().toString().trim();
            if (city.isEmpty()) city = "上海";
            prefs.edit()
                    .putString("city", city)
                    .putBoolean("sunrise", modeGroup.getCheckedRadioButtonId() == R.id.cfg_sunrise)
                    .remove("city_lat")   // 手动选城市时清除定位坐标，回到正向地理编码
                    .remove("city_lon")
                    .apply();
            Toast.makeText(this, "已保存，正在读取预报…", Toast.LENGTH_SHORT).show();
            GlowWidgetProvider.refreshWidget(this, AppWidgetManager.getInstance(this), widgetId, null);
            setResult(RESULT_OK, new Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId));
            finish();
        });
    }
}
