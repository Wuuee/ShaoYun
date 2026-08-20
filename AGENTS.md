# AGENTS.md

Vanilla static site (no build system): `index.html` + `app.js` + `styles.css`（仅此三个文件）。No package.json, no tests, no linter. To preview, serve the directory statically (e.g. `python -m http.server`); the page fetches external APIs at runtime.

## Language

All UI text and code comments are Simplified Chinese. Keep new strings/comments in Chinese.

## CSS

`styles.css` is the only stylesheet — an editorial "天空历 / sky almanac" design system: warm paper background (`--paper`), ink text (`--ink`), vermillion accent (`--red`), hairline rules (`--line`/`--line-strong`), and three type families (`--serif` Noto Serif SC for display, `--sans` for UI, `--mono` IBM Plex Mono for data). **All colors must use the CSS variables**, because `html.night` overrides every token for the dark "夜" mode (`:root` is the day "昼" palette). Day/night is persisted in localStorage key `shaoyun-theme` (`'day'`/`'night'`) and applied by `applyTheme` in `app.js`. Forecast cells use band classes `score-high`/`score-mid`/`score-low` (set by `scoreBand` in app.js) to color the big serif score. Old files `sunrise.css`/`themes.css` and the glassmorphism theme system were removed in the 2026-08-03 redesign — do not reintroduce them.

## app.js domain logic (the non-obvious part)

- `assessPoint` scores one hour from cloud cover (mid clouds weighted 0.7 vs high 0.3, optimum ~46% effective; low cloud penalized above 40%, clear sky and pure-cirrus penalized), visibility, precipitation probability + actual precipitation, humidity, and air (AOD or PM2.5). It **hard-caps the score at 42** when the hour actually has rain/fog/thunder (`blockingWeathercode` or rain > 0.2 mm) to prevent false positives.
- `assessWindow` combines the target event hour ± 1h with weights `[.25, .5, .25]` (event hour dominant; falls back to equal weights near array edges).
- `combineModels` blends ECMWF + GFS; it **deliberately decays the score as the two models disagree** (`agreement`). The commented rationale in `combineModels` is intentional — don't remove the penalty.
- `mode` (`'sunset'` default / `'sunrise'`) selects which daily event (`daily.sunrise`/`daily.sunset`) drives the cards.
- `index` 0–2 = 今天/明天/后天; only first 3 days are rendered.

## Android 打包（android/ 目录）

- 原生 WebView 壳（`MainActivity`）加载 `app/src/main/assets/www/` 下的 Web 三件套；改 Web 文件后需重新拷贝到 assets/www。
- 4×2 桌面小组件：`widget/GlowFetcher.java`（取数 + 评分，**算法与 app.js 第四部分一一对应，改动必须两端同步**）、`GlowWidgetProvider`（先用缓存/加载态渲染，再后台线程取数回写；右上角「日落/日出」按钮即时切换模式并刷新，📍 按钮进入定位）、`WidgetConfigActivity`（添加时选城市/日出日落，存 SharedPreferences `glow_widget`）、`LocateActivity`（📍 定位页）。
- 小组件定位：点 📍 → `LocateActivity` 请求 `ACCESS_FINE_LOCATION`/`ACCESS_COARSE_LOCATION`（拒绝则提示并退出）→ `LocationManager.requestLocationUpdates`（minSdk 26 不能用 requestSingleUpdate；任一 Provider 首次回调即收工，12s 超时兜底 `getLastKnownLocation`）→ `GlowFetcher.reverseGeocode` 反编码为城市名 → 存 `glow_widget` 的 `city`/`city_lat`/`city_lon`（float）→ `GlowWidgetProvider.refreshAllInstances` 刷新所有实例。取数时存在 `city_lat`/`city_lon` 就走 `GlowFetcher.fetch(lat, lon, city, sunrise)` 精确坐标直连、跳过正向地理编码；配置页手动保存城市会 `.remove("city_lat")`/`.remove("city_lon")` 回到正向链。
- 小组件刷新：AlarmManager 每 30 分钟周期刷新 + ⟳ 手动刷新 + `updatePeriodMillis` 系统广播兜底；取数在后台线程执行，广播侧用 goAsync，任何异常只写日志，不得导致小组件被启动器移除（ColorOS 等系统可能不执行 JobScheduler，勿改回仅靠 JobScheduler）。
- 小组件缓存：最近一次成功结果写入 SharedPreferences `glow_widget` 的 `cache_*` 键；取数失败或开机初期先展示缓存，避免空白。
- 无第三方依赖（org.json + HttpURLConnection + WebView 纯框架），minSdk 26，compileSdk 34，AGP 8.5.2 + Gradle 8.7 + JDK 17。
- 小组件地理编码：中文输入走镜像地球（`lookupMirrorGeo`）→ 官方 Nominatim（`lookupMainlandCity`）→ Photon（`lookupPhoton`）→ open-meteo，与 Web 端 chain 一致，共享 ~1050ms 限速；英文输入直接走 open-meteo。地理编码本身不做缓存。
- 构建：`.github/workflows/android.yml`（GitHub Actions 产 debug APK artifact）；本地需 Android Studio/SDK。

## Runtime data & APIs

- Live data only — there is no demo/fallback data; a network failure renders an error message.
- Data sources: open-meteo `ecmwf`, `gfs`, `air-quality`, plus geocoding for Chinese mainland cities.
- 中文地理编码链（Web 与 Android 两端一一对应，保持同步）：镜像地球（`api.mirror-earth.com/nominatim/search`，OSM/Nominatim 数据、国内可达、免 key，首选）→ 官方 Nominatim → Photon（`photon.komoot.io`）→ open-meteo geocoding。英文输入直接走 open-meteo。反向链（Android 小组件定位用）：镜像地球 `/reverse` → 官方 Nominatim `/reverse` → Photon `/reverse`，失败兜底「当前位置」。
- Nominatim 系端点共享 **rate-limit** 至 ~1 request per 1050 ms（`lastOsmRequestAt`）；`lookupNominatim`/`lookupMirrorGeo`/`lookupMainlandCity`/`reverseNominatim` 共用 `throttleOsm()` 节流，改动时务必保留。
- 镜像地球为第三方免费服务（无 SLA），因此保留完整回退链，前序失败依次降级。
- localStorage keys: `shaoyun-saved-cities` (saved places, max 6), `shaoyun-city-v1:<query>` (geocode cache), and `shaoyun-last-city` (last queried city; used as the reload default via `getLastCity()`).
- `forecastFields`/`airFields` consts list the hourly fields fetched; the scoring functions read them by name — keep in sync if changed.
