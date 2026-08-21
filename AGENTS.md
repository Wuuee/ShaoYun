# AGENTS.md

Vanilla static site (no build system): `index.html` + `app.js` + `styles.css`（仅此三个文件）。No package.json, no tests, no linter. To preview, serve the directory statically (e.g. `python -m http.server`); the page fetches external APIs at runtime.

## Language

All UI text and code comments are Simplified Chinese. Keep new strings/comments in Chinese.

## CSS

`styles.css` is the only stylesheet — an editorial "天空历 / sky almanac" design system: warm paper background (`--paper`), ink text (`--ink`), vermillion accent (`--red`), hairline rules (`--line`/`--line-strong`), and three type families (`--serif` Noto Serif SC for display, `--sans` for UI, `--mono` IBM Plex Mono for data). **All colors must use the CSS variables**, because `html.night` overrides every token for the dark "夜" mode (`:root` is the day "昼" palette). Day/night is persisted in localStorage key `shaoyun-theme` (`'day'`/`'night'`) and applied by `applyTheme` in `app.js`. Forecast cells use band classes `score-high`/`score-mid`/`score-low` (set by `scoreBand` in app.js) to color the big serif score. Old files `sunrise.css`/`themes.css` and the glassmorphism theme system were removed in the 2026-08-03 redesign — do not reintroduce them.

## app.js domain logic (the non-obvious part)

- `assessPoint` scores one hour from cloud cover (mid clouds weighted 0.7 vs high 0.3, optimum ~46% effective; low cloud penalized above 40%, clear sky and pure-cirrus penalized), visibility, precipitation probability + actual precipitation, humidity, and air (AOD or PM2.5). It **hard-caps the score at 42** when the hour actually has rain/fog/thunder (`blockingWeathercode` or rain > 0.2 mm) to prevent false positives.
- `assessWindow` combines the target event hour ± 1h with weights `[.25, .5, .25]` (event hour dominant; falls back to equal weights near array edges). If the event hour is missing from the hourly arrays it returns `null` (Web) / `NaN` → `score = -1`（Android，UI 显示「—」）— both ends render a「数据缺失」card instead of silently scoring the wrong hour.
- `combineModels` blends ECMWF + GFS; it **deliberately decays the score as the two models disagree** (`agreement`). The commented rationale in `combineModels` is intentional — don't remove the penalty.
- **双端精度规则**：评分链路中间量一律不取整（JS 用 `clampRaw`、Java 用 `clamp`），只有最终展示与阈值判断才取整；Java 端衰减公式与 verdict 阈值用未取整的 `agreementExact`。两端一致性由 `tests/score-check.mjs`（Node）与 `tests/ScoreCheck.java` 锁定——改任何权重/阈值/取整行为必须两端同步并更新期望值。
- 双端测试运行：`node tests/score-check.mjs`；Java 端编译运行命令见 `.github/workflows/android.yml` 的 `consistency-tests` job（依赖 vendor 进 `tests/libs/json-20240303.jar` 的 org.json + `tests/AndroidStubs` 的 `android.util.Log` stub，零网络下载——Maven Central 对 Actions runner IP 会 403）。
- `mode` (`'sunset'` default / `'sunrise'`) selects which daily event (`daily.sunrise`/`daily.sunset`) drives the cards.
- `index` 0–2 = 今天/明天/后天; only first 3 days are rendered.

## 定位（Web 主页 + App 主页 + 小组件，三端共用反向链）

- Web 主页「📍 用当前位置」：`getDevicePosition` 优先调 `window.ShaoyunNative.locate()`（App 内注入的原生桥接），浏览器回退 `navigator.geolocation`；坐标经 `reverseGeocode` 反向链得城市名后，以精确坐标直连取数（`loadForecastForPlace`，`geoSource: 'Locate'`），与城市查询共用同一条渲染路径。
- Android 主界面 `MainActivity`：`addJavascriptInterface` 注入 `window.ShaoyunNative`；`locate()` → `DeviceLocator`（公共定位工具，主界面桥接与小组件定位页共用：requestLocationUpdates 任一 Provider 首次回调即收工，12s 超时兜底 getLastKnownLocation）→ `GlowFetcher.reverseGeocode` → 回调 `window.__shaoyunLocate(json)`。Web 侧自带 20s 超时兜底。
- 小组件 `LocateActivity`：本体 📍 定位后直存 `glow_widget` 并刷新所有实例；配置页模式（`EXTRA_FROM_CONFIG`）只把城市名与坐标回传给 `WidgetConfigActivity` 统一保存放置。

## Android 打包（android/ 目录）

- 原生 WebView 壳（`MainActivity`）加载 `app/src/main/assets/www/` 下的 Web 三件套；改 Web 文件后需重新拷贝到 assets/www。
- 4×2 桌面小组件：`widget/GlowFetcher.java`（取数 + 评分 + 正/反向地理编码，**算法与 app.js 第四部分一一对应，改动必须两端同步**）、`GlowWidgetProvider`（先用缓存/加载态渲染，再后台线程取数回写；右上角「日落/日出」按钮即时切换模式并刷新，📍 按钮进入定位）、`WidgetConfigActivity`（添加配置页；**桌面已有其他实例时跳过配置直接沿用当前设置放置**，新增「📍 使用当前位置添加」）、`LocateActivity`（📍 定位页，见上文「定位」一节）。
- 小组件定位：点 📍 → `LocateActivity` 请求 `ACCESS_FINE_LOCATION`/`ACCESS_COARSE_LOCATION`（拒绝则提示并退出）→ `DeviceLocator` 定位 → `GlowFetcher.reverseGeocode` 反编码为城市名 → 存 `glow_widget` 的 `city`/`city_lat`/`city_lon`（float）→ `GlowWidgetProvider.refreshAllInstances` 刷新所有实例。取数时存在 `city_lat`/`city_lon` 就走 `GlowFetcher.fetch(lat, lon, city, sunrise)` 精确坐标直连、跳过正向地理编码；配置页手动保存城市会 `.remove("city_lat")`/`.remove("city_lon")` 回到正向链。
- 小组件刷新：AlarmManager 每 30 分钟周期刷新 + ⟳ 手动刷新 + `updatePeriodMillis` 系统广播兜底；取数在后台线程执行，广播侧用 goAsync，任何异常只写日志，不得导致小组件被启动器移除（ColorOS 等系统可能不执行 JobScheduler，勿改回仅靠 JobScheduler）。
- 小组件缓存：最近一次成功结果写入 SharedPreferences `glow_widget` 的 `cache_*` 键；取数失败或开机初期先展示缓存，避免空白。
- 无第三方依赖（org.json + HttpURLConnection + WebView 纯框架），minSdk 26，compileSdk 34，AGP 8.5.2 + Gradle 8.7 + JDK 17。
- 小组件地理编码：中文输入走镜像地球（`lookupMirrorGeo`）→ 官方 Nominatim（`lookupMainlandCity`）→ Photon（`lookupPhoton`）→ open-meteo，与 Web 端 chain 一致，共享 ~1050ms 限速；英文输入直接走 open-meteo。地理编码本身不做缓存。
- 构建：`.github/workflows/android.yml`（推送 main/master 或手动触发，产 debug APK artifact `shaoyun-debug-apk`）；本地需 Android Studio/SDK，命令为在 `android/` 下执行 `gradle assembleDebug`。

## Runtime data & APIs

- Live data only — there is no demo/fallback data; a network failure renders an error message.
- Data sources: open-meteo `ecmwf`, `gfs`, `air-quality`, plus geocoding for Chinese mainland cities.
- 中文地理编码链（Web 与 Android 两端一一对应，保持同步）：镜像地球（`api.mirror-earth.com/nominatim/search`，OSM/Nominatim 数据、国内可达、免 key，首选）→ 官方 Nominatim → Photon（`photon.komoot.io`）→ open-meteo geocoding。英文输入直接走 open-meteo。反向链（Web/主页定位与小组件定位共用，同样两端一一对应）：镜像地球 `/reverse` → 官方 Nominatim `/reverse` → Photon `/reverse`，失败兜底「当前位置」。
- Nominatim 系端点共享 **rate-limit** 至 ~1 request per 1050 ms（`lastOsmRequestAt`）；`lookupNominatim`/`lookupMirrorGeo`/`lookupMainlandCity`/`reverseNominatim` 共用 `throttleOsm()` 节流，改动时务必保留。
- 镜像地球为第三方免费服务（无 SLA），因此保留完整回退链，前序失败依次降级。
- localStorage keys: `shaoyun-saved-cities` (saved places, max 6), `shaoyun-city-v1:<query>` (geocode cache), and `shaoyun-last-city` (last queried city; used as the reload default via `getLastCity()`).
- `forecastFields`/`airFields` consts list the hourly fields fetched; the scoring functions read them by name — keep in sync if changed.

## Notes

- 2026-08-21：loadForecast 加请求序号防并发覆盖；事件小时缺失双端统一为「数据缺失」展示；评分中间量不取整（clampRaw / agreementExact）消除 ±1 漂移；新增 tests/ 双端一致性测试与 CI job（consistency-tests）。
- `.shaoyun_batch1.json`/`.shaoyun_files.json` 是历史仓库快照（非运行时文件）；`.reasonix/`、`reasonix.toml` 为本地工具配置，均未纳入版本控制意图。
