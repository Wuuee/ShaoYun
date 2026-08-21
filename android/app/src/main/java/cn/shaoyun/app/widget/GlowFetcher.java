package cn.shaoyun.app.widget;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 小组件数据层：正向/反向地理编码 + 双模型取数 + 评分。
 * 评分算法与 Web 端 app.js 中的 assessPoint / assessWindow / combineModels 一一对应，
 * 任何权重或阈值调整都必须两端同步（见项目根目录 AGENTS.md）。
 */
public final class GlowFetcher {

    private static final String TAG = "ShaoyunWidget";

    private static final String HOURLY_FIELDS = "cloud_cover,cloud_cover_low,cloud_cover_mid,cloud_cover_high,"
            + "relative_humidity_2m,visibility,precipitation_probability,precipitation,weathercode";

    /** Nominatim 请求节流，与 Web 端 app.js 的 lastOsmRequestAt 一致：每 ~1050ms 最多一次。 */
    private static volatile long lastOsmRequestAt = 0L;

    public static final class DayResult {
        public int score;
        public int agreement;
        /** 未取整的一致度：阈值判断（55/65/75）与衰减公式都用精确值，与 Web 端浮点行为一致。 */
        public double agreementExact;
        public String time = "--:--";
        public String verdict = "";
    }

    public static final class Report {
        public String city;
        public final DayResult today = new DayResult();
        public final DayResult tomorrow = new DayResult();
    }

    private GlowFetcher() { }

    /** 拉取某城市今明两天的共识评分。sunrise=true 看日出，否则看日落。 */
    public static Report fetch(String city, boolean sunrise) throws Exception {
        return fetchImpl(city, geocode(city), sunrise);
    }

    /** 定位模式：直接用精确经纬度取数，跳过正向地理编码；city 仅用于展示。 */
    public static Report fetch(double lat, double lon, String city, boolean sunrise) throws Exception {
        return fetchImpl(city, new double[] {lat, lon}, sunrise);
    }

    private static Report fetchImpl(String city, double[] latLon, boolean sunrise) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<JSONObject> ecFuture = pool.submit(() -> getJson(modelUrl("ecmwf", latLon)));
            Future<JSONObject> gfsFuture = pool.submit(() -> getJson(modelUrl("gfs", latLon)));
            Future<JSONObject> airFuture = pool.submit(() -> {
                try {
                    return getJson("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=" + latLon[0]
                            + "&longitude=" + latLon[1] + "&hourly=pm2_5,aerosol_optical_depth&forecast_days=3&timezone=auto");
                } catch (Exception ignored) { /* 空气质量为可选数据源 */ }
                return null;
            });
            JSONObject ec = ecFuture.get();
            JSONObject gfs = gfsFuture.get();
            JSONObject air = airFuture.get();

            JSONArray events = ec.getJSONObject("daily").getJSONArray(sunrise ? "sunrise" : "sunset");
            JSONObject ecHourly = ec.getJSONObject("hourly");
            JSONObject gfsHourly = gfs.getJSONObject("hourly");
            JSONObject airHourly = air != null ? air.optJSONObject("hourly") : null;

            Report report = new Report();
            report.city = city;
            fill(report.today, ecHourly, gfsHourly, airHourly, events.getString(0));
            fill(report.tomorrow, ecHourly, gfsHourly, airHourly, events.getString(Math.min(1, events.length() - 1)));
            return report;
        } finally {
            pool.shutdownNow();
        }
    }

    /* ---------- 评分（对应 app.js 第四部分） ---------- */

    private static void fill(DayResult out, JSONObject ecH, JSONObject gfsH, JSONObject airH, String eventTime) {
        // 事件小时在逐小时数组中缺失时返回 NaN：与 Web 端 assessWindow 返回 null 的语义一致，
        // 由上层展示「数据缺失」，而不是拿错误时段的数据静默评分。
        double ecScore = windowScore(ecH, airH, eventTime);
        double gfsScore = windowScore(gfsH, airH, eventTime);
        if (Double.isNaN(ecScore) || Double.isNaN(gfsScore)) {
            out.score = -1;
            out.agreement = -1;
            out.agreementExact = Double.NaN;
            out.verdict = "数据缺失 · 无法研判";
            return;
        }
        int agreement = clampInt(100 - Math.abs(ecScore - gfsScore) * 1.65);
        // 与 combineModels 一致：衰减公式与阈值判断使用未取整的精确一致度，与 Web 端浮点行为一致
        double agreementExact = clamp(100 - Math.abs(ecScore - gfsScore) * 1.65);
        double raw = (ecScore + gfsScore) / 2;
        out.score = clampInt(raw * (0.55 + agreementExact / 222.0));
        out.agreement = agreement;
        out.agreementExact = agreementExact;
        out.time = eventTime.substring(11, 16);
        out.verdict = verdict(out.score, agreementExact);
    }

    private static double windowScore(JSONObject weather, JSONObject air, String eventTime) {
        JSONArray times = weather.optJSONArray("time");
        if (times == null) return Double.NaN;
        String hourKey = eventTime.substring(0, 13) + ":00";
        int center = -1;
        for (int i = 0; i < times.length(); i++) {
            if (hourKey.equals(times.optString(i))) { center = i; break; }
        }
        if (center < 0) {
            String day = eventTime.substring(0, 10);
            String hh = eventTime.substring(11, 13);
            for (int i = 0; i < times.length(); i++) {
                String t = times.optString(i);
                if (t.startsWith(day) && t.length() >= 13 && t.substring(11, 13).equals(hh)) { center = i; break; }
            }
        }
        // 与 Web 端 assessWindow 语义一致：事件小时找不到时返回 NaN（数据缺失），不再返回 0 分
        if (center < 0) return Double.NaN;

        int from = Math.max(0, center - 1);
        int to = Math.min(times.length() - 1, center + 1);
        int n = to - from + 1;
        double[] weights = n == 3 ? new double[] {0.25, 0.5, 0.25} : null;
        double total = 0;
        double weightSum = 0;
        for (int k = 0; k < n; k++) {
            double w = weights != null ? weights[k] : 1.0 / n;
            total += assessPoint(weather, air, from + k) * w;
            weightSum += w;
        }
        return weightSum == 0 ? 0 : total / weightSum;
    }

    private static double assessPoint(JSONObject weather, JSONObject air, int index) {
        double cloud = valueAt(weather, "cloud_cover", index);
        double low = valueAt(weather, "cloud_cover_low", index);
        double mid = valueAt(weather, "cloud_cover_mid", index);
        double high = valueAt(weather, "cloud_cover_high", index);
        double humidity = valueAt(weather, "relative_humidity_2m", index);
        double visibility = valueAt(weather, "visibility", index);
        double precipitation = valueAt(weather, "precipitation_probability", index);
        double rain = valueAt(weather, "precipitation", index);
        int weathercode = (int) valueAt(weather, "weathercode", index);
        double pm25 = air == null ? 0 : valueAt(air, "pm2_5", index);
        Double aod = aodAt(air, index);

        // 中云（2-6km）最擅长承接霞光，权重高于高云；纯高云（薄卷云）单独出现时霞光偏淡。
        double effectiveCloud = mid * 0.7 + high * 0.3;
        double cloudScore = clamp(100 - Math.abs(effectiveCloud - 46) * 1.15 - Math.max(0, low - 40) * 1.35
                - (cloud < 20 ? 25 : 0) - (high >= 95 && mid < 35 ? 14 : 0));
        double clarityScore = clamp((visibility / 14000) * 100);
        double precipitationScore = clamp(100 - precipitation * 1.1 - rain * 30);
        double humidityScore = clamp(100 - Math.abs(humidity - 60) * 0.85);
        double airScore = aod == null
                ? clamp(100 - pm25 * 1.15)
                : clamp(100 - aod * 115 - Math.max(0, pm25 - 12) * 0.45);
        double score = clamp(cloudScore * 0.40 + clarityScore * 0.18 + precipitationScore * 0.16
                + humidityScore * 0.10 + airScore * 0.16);
        // 实际在降水/雾/雷暴的时段，云形再好也不成立：硬性封顶，避免误报。
        if (rain > 0.2 || blockingWeathercode(weathercode)) score = Math.min(score, 42);
        return score;
    }

    private static boolean blockingWeathercode(int code) {
        // 45/48 雾，51-67 毛毛雨/雨，71-77 雪，80-82 阵雨，85-86 阵雪，95-99 雷暴
        return code == 45 || code == 48 || (code >= 51 && code <= 67) || (code >= 71 && code <= 77)
                || (code >= 80 && code <= 82) || (code >= 85 && code <= 86) || (code >= 95 && code <= 99);
    }

    /** 与 Web 端 scoreText 一致：阈值判断使用未取整的精确一致度。 */
    private static String verdict(int score, double agreementExact) {
        if (agreementExact < 55) return "模型分歧 · 请看实况";
        if (score >= 70 && agreementExact >= 75) return "共识偏好 · 值得留意";
        if (score >= 55 && agreementExact >= 65) return "有些机会 · 可留意";
        return "信号一般 · 不作推荐";
    }

    /* ---------- 取数工具 ---------- */

    private static double[] geocode(String city) throws Exception {
        boolean chinese = city.matches(".*[一-鿿].*");
        if (chinese) {
            try {
                return lookupMirrorGeo(city);
            } catch (Exception e) {
                Log.w(TAG, "镜像地球地理编码失败，回退官方 Nominatim", e);
            }
            try {
                return lookupMainlandCity(city);
            } catch (Exception e) {
                Log.w(TAG, "官方 Nominatim 地理编码失败，回退 Photon", e);
            }
            try {
                return lookupPhoton(city);
            } catch (Exception e) {
                Log.w(TAG, "Photon 地理编码失败，回退 open-meteo", e);
            }
        }
        String url = "https://geocoding-api.open-meteo.com/v1/search?name="
                + URLEncoder.encode(city, "UTF-8") + "&count=1&language=zh&format=json"
                + (chinese ? "&countryCode=CN" : "");
        JSONArray results = getJson(url).optJSONArray("results");
        if (results == null || results.length() == 0) throw new Exception("没有找到这座城市");
        JSONObject place = results.getJSONObject(0);
        return new double[] {place.getDouble("latitude"), place.getDouble("longitude")};
    }

    /** 镜像地球（OSM/Nominatim 数据，国内可达、免 key）：国内用户首选。对应 Web 端 lookupMirrorGeo。 */
    private static double[] lookupMirrorGeo(String city) throws Exception {
        return lookupNominatim(city, "https://api.mirror-earth.com/nominatim/search");
    }

    /** 官方 Nominatim 后备。对应 Web 端 lookupMainlandCity。 */
    private static double[] lookupMainlandCity(String city) throws Exception {
        return lookupNominatim(city, "https://nominatim.openstreetmap.org/search");
    }

    /** Nominatim 兼容端点地理编码（与 app.js 对应）：以「市」结尾的原样加「, 中国」，否则补「市」再查。 */
    private static double[] lookupNominatim(String city, String baseUrl) throws Exception {
        String mainlandQuery = city.endsWith("市") ? city + ", 中国" : city + "市, 中国";
        String url = baseUrl + "?q=" + URLEncoder.encode(mainlandQuery, "UTF-8")
                + "&format=jsonv2&limit=8&addressdetails=1&accept_language=zh&countrycodes=cn";
        // 限速 ~1050ms，避免触发 Nominatim 使用政策。
        throttleOsm();
        JSONArray results = getJsonArray(url);
        if (results == null || results.length() == 0) throw new Exception("没有找到这座城市");
        JSONObject cityPlace = null;
        JSONObject boundary = null;
        for (int i = 0; i < results.length(); i++) {
            JSONObject r = results.getJSONObject(i);
            String type = r.optString("type", "");
            String category = r.optString("category", "");
            if (type.equals("city") || type.equals("town") || type.equals("municipality") || category.equals("place")) {
                cityPlace = r;
                break;
            }
            if (boundary == null && category.equals("boundary") && type.equals("administrative")) boundary = r;
        }
        JSONObject chosen = cityPlace != null ? cityPlace : boundary;
        if (chosen == null) throw new Exception("没有找到这座城市");
        // Nominatim 的 lat/lon 是字符串字段
        return new double[] {Double.parseDouble(chosen.getString("lat")), Double.parseDouble(chosen.getString("lon"))};
    }

    /** 反向地理编码：经纬度 → 可展示的城市名。镜像地球 → 官方 Nominatim → Photon，全部失败兜底「当前位置」。 */
    public static String reverseGeocode(double lat, double lon) {
        Exception last = null;
        try {
            return reverseNominatim(lat, lon, "https://api.mirror-earth.com/nominatim/reverse");
        } catch (Exception e) {
            last = e;
        }
        try {
            return reverseNominatim(lat, lon, "https://nominatim.openstreetmap.org/reverse");
        } catch (Exception e) {
            last = e;
        }
        try {
            return reversePhoton(lat, lon);
        } catch (Exception e) {
            last = e;
        }
        Log.w(TAG, "反向地理编码全部失败", last);
        return "当前位置";
    }

    /** Nominatim 兼容端点反向地理编码：优先取行政区名，其次 display_name 首段。 */
    private static String reverseNominatim(double lat, double lon, String baseUrl) throws Exception {
        String url = baseUrl + "?lat=" + lat + "&lon=" + lon
                + "&format=jsonv2&addressdetails=1&accept_language=zh&zoom=10";
        throttleOsm();
        JSONObject root = getJson(url);
        JSONObject address = root.optJSONObject("address");
        if (address != null) {
            // 城市 > 镇 > 县 > 村 > 州/省：优先能被正向地理编码链接住的行政区级别
            String name = firstNonEmpty(address, "city", "town", "county", "village", "state_district", "state");
            if (name != null) return name;
        }
        String display = root.optString("display_name", "").trim();
        if (!display.isEmpty()) {
            String first = display.split(",")[0].trim();
            if (!first.isEmpty()) return first;
        }
        throw new Exception("反向地理编码无结果");
    }

    /** Photon 反向兜底（OSM 同源数据）。 */
    private static String reversePhoton(double lat, double lon) throws Exception {
        String url = "https://photon.komoot.io/reverse?lon=" + lon + "&lat=" + lat + "&limit=1";
        JSONObject root = getJson(url);
        JSONArray features = root.optJSONArray("features");
        if (features == null || features.length() == 0) throw new Exception("Photon 反向地理编码无结果");
        JSONObject props = features.getJSONObject(0).optJSONObject("properties");
        if (props != null) {
            String name = firstNonEmpty(props, "city", "town", "county", "village", "state");
            if (name != null) return name;
            String direct = props.optString("name", "").trim();
            if (!direct.isEmpty()) return direct;
        }
        throw new Exception("Photon 反向地理编码无结果");
    }

    private static String firstNonEmpty(JSONObject object, String... keys) {
        for (String key : keys) {
            String value = object.optString(key, "").trim();
            if (!value.isEmpty()) return value;
        }
        return null;
    }

    /** Nominatim 系端点共享限速（正向与反向共用）：每 ~1050ms 最多一次请求。 */
    private static void throttleOsm() {
        synchronized (GlowFetcher.class) {
            long delay = Math.max(0L, 1050L - (System.currentTimeMillis() - lastOsmRequestAt));
            if (delay > 0) {
                try {
                    Thread.sleep(delay);
                } catch (InterruptedException ignored) { }
            }
            lastOsmRequestAt = System.currentTimeMillis();
        }
    }

    /** Photon 兜底（OSM 同源数据，国内可达）：Nominatim 连不上时用来解析县级城市。 */
    private static double[] lookupPhoton(String city) throws Exception {
        // 与 app.js 对应：以「市/县」结尾的原样查，否则补「县」再查。
        String q = (city.endsWith("市") || city.endsWith("县")) ? city : city + "县";
        String url = "https://photon.komoot.io/api/?q=" + URLEncoder.encode(q, "UTF-8") + "&limit=10";
        JSONObject root = getJson(url);
        JSONArray features = root.optJSONArray("features");
        if (features == null || features.length() == 0) throw new Exception("没有找到这座城市");
        // 优先行政区（city/county/town），其次任意 place；避开车站等噪声结果
        JSONObject chosen = null;
        for (int i = 0; i < features.length(); i++) {
            JSONObject props = features.getJSONObject(i).optJSONObject("properties");
            if (props == null) continue;
            String osmValue = props.optString("osm_value", "");
            if (osmValue.equals("city") || osmValue.equals("county") || osmValue.equals("town") || osmValue.equals("municipality")) {
                chosen = features.getJSONObject(i);
                break;
            }
            if (chosen == null && osmValue.equals("place")) chosen = features.getJSONObject(i);
        }
        if (chosen == null) throw new Exception("没有找到这座城市");
        JSONArray coordinates = chosen.getJSONObject("geometry").getJSONArray("coordinates");
        return new double[] {coordinates.getDouble(1), coordinates.getDouble(0)};
    }

    private static String modelUrl(String model, double[] latLon) {
        return "https://api.open-meteo.com/v1/" + model + "?latitude=" + latLon[0] + "&longitude=" + latLon[1]
                + "&hourly=" + HOURLY_FIELDS + "&daily=sunrise,sunset&forecast_days=3&timezone=auto";
    }

    private static JSONObject getJson(String url) throws Exception {
        return new JSONObject(fetchBody(url));
    }

    private static JSONArray getJsonArray(String url) throws Exception {
        return new JSONArray(fetchBody(url));
    }

    private static String fetchBody(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("User-Agent", "ShaoyunWidget/1.0");
        StringBuilder body = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) body.append(line);
        } finally {
            connection.disconnect();
        }
        return body.toString();
    }

    private static double valueAt(JSONObject hourly, String key, int index) {
        JSONArray series = hourly.optJSONArray(key);
        return series == null ? 0 : series.optDouble(index, 0);
    }

    private static Double aodAt(JSONObject air, int index) {
        if (air == null) return null;
        JSONArray series = air.optJSONArray("aerosol_optical_depth");
        if (series == null || series.isNull(index)) return null;
        double value = series.optDouble(index, Double.NaN);
        return Double.isNaN(value) || Double.isInfinite(value) ? null : value;
    }

    private static double clamp(double value) { return Math.max(0, Math.min(100, value)); }
    private static int clampInt(double value) { return (int) Math.round(clamp(value)); }
}
