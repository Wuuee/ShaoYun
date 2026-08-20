package cn.shaoyun.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import cn.shaoyun.app.widget.GlowFetcher;

/**
 * 主界面：全屏 WebView，加载 assets/www 下的「烧云 · 天空历」Web 应用。
 * Web 端依赖 localStorage 与跨域 fetch（open-meteo / Nominatim 均返回 CORS *），
 * 因此需要开启 DOM Storage 并允许 file:// 页面发起网络请求。
 *
 * 注入 window.ShaoyunNative 桥接：file:// 下 navigator.geolocation 不可靠，
 * Web 端「📍 用当前位置」按钮经此走原生定位 + 反向地理编码，结果回传
 * window.__shaoyunLocate 回调（见 app.js 的 getDevicePosition）。
 */
public class MainActivity extends Activity {

    private static final int REQ_PERMISSION = 102;
    private static final long LOCATE_TIMEOUT_MS = 20000L;

    private WebView webView;
    private DeviceLocator locator;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 状态栏与「昼」主题宣纸色保持一致
        getWindow().setStatusBarColor(0xFFF6F1E7);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        webView.setWebViewClient(new WebViewClient());
        webView.addJavascriptInterface(new NativeBridge(), "ShaoyunNative");
        setContentView(webView);

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            webView.loadUrl("file:///android_asset/www/index.html");
        }
    }

    /** JS 桥接：Web 端调用 ShaoyunNative.locate()，结果异步回传 window.__shaoyunLocate(json)。 */
    private final class NativeBridge {

        @JavascriptInterface
        public void locate() {
            runOnUiThread(() -> {
                if (locator != null) return; // 上一次定位仍在进行
                if (!DeviceLocator.hasPermission(MainActivity.this)) {
                    requestPermissions(new String[] {
                            android.Manifest.permission.ACCESS_FINE_LOCATION,
                            android.Manifest.permission.ACCESS_COARSE_LOCATION
                    }, REQ_PERMISSION);
                    return;
                }
                startLocating();
            });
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
            startLocating();
        } else {
            replyLocateResult(false, 0, 0, "未授予定位权限，无法使用当前位置");
        }
    }

    private void startLocating() {
        locator = DeviceLocator.start(this, new DeviceLocator.Callback() {
            @Override
            public void onLocated(double latitude, double longitude) {
                // 反向地理编码放在后台线程，避免阻塞主线程
                new Thread(() -> {
                    final String name;
                    try {
                        name = GlowFetcher.reverseGeocode(latitude, longitude);
                    } catch (Exception e) {
                        // reverseGeocode 自带兜底，这里只是防御
                        return;
                    }
                    runOnUiThread(() -> {
                        locator = null;
                        replyLocateResult(true, latitude, longitude, name);
                    });
                }).start();
            }

            @Override
            public void onFailed(String message) {
                runOnUiThread(() -> {
                    locator = null;
                    replyLocateResult(false, 0, 0, message);
                });
            }
        });
        // 兜底：20 秒仍未回调（理论不会发生），清掉引用避免卡住后续定位
        getWindow().getDecorView().postDelayed(() -> { locator = null; }, LOCATE_TIMEOUT_MS);
    }

    /** 把定位结果回传给页面里的 window.__shaoyunLocate。 */
    private void replyLocateResult(boolean ok, double latitude, double longitude, String message) {
        if (webView == null || isDestroyed()) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("ok", ok);
            payload.put("latitude", latitude);
            payload.put("longitude", longitude);
            payload.put("message", message);
            final String json = payload.toString();
            webView.post(() -> webView.evaluateJavascript(
                    "window.__shaoyunLocate && window.__shaoyunLocate(" + JSONObject.quote(json) + ")", null));
        } catch (Exception ignored) {
            // 桥接回调失败静默：Web 端自带超时兜底
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (webView != null) webView.saveState(outState);
    }

    @Override
    protected void onDestroy() {
        if (locator != null) {
            locator.stop();
            locator = null;
        }
        if (webView != null) webView.destroy();
        super.onDestroy();
    }
}
