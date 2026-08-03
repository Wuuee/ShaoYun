/* ============================================================
   烧云 · 天空历 —— 应用逻辑
   一、DOM 与工具     二、滚动动效与导航     三、常用地点
   四、评分算法（勿随意改动，见 AGENTS.md）  五、渲染
   六、取数           七、事件绑定与启动
   ============================================================ */

/* ---------- 一、DOM 与工具 ---------- */
const cityInput = document.querySelector('#cityInput');
const grid = document.querySelector('#forecastGrid');
const metrics = document.querySelector('#metrics');
const toast = document.querySelector('#toast');
const savedPlaces = document.querySelector('#savedPlaces');
const savePlaceButton = document.querySelector('#savePlace');
const nightToggle = document.querySelector('#dayNight');
const cityNames = ['上海', '杭州', '南京', '成都', '厦门', '武汉', '青岛', '北京', '昆明'];
const forecastFields = 'cloud_cover,cloud_cover_low,cloud_cover_mid,cloud_cover_high,relative_humidity_2m,visibility,precipitation_probability,precipitation,weathercode';
const airFields = 'pm2_5,aerosol_optical_depth';
let mode = 'sunset';
let currentCity = '上海';
let lastOsmRequestAt = 0;
function getLastCity() { try { return localStorage.getItem('shaoyun-last-city') || '上海'; } catch (_) { return '上海'; } }

function clamp(number, minimum = 0, maximum = 100) { return Math.max(minimum, Math.min(maximum, Math.round(number))); }
function average(values, fallback = 0) { const valid = values.filter(value => Number.isFinite(value)); return valid.length ? valid.reduce((sum, value) => sum + value, 0) / valid.length : fallback; }
function dayLabel(index) { return ['今天', '明天', '后天'][index] || ''; }
function weekdayText(dateText) { const date = new Date(`${dateText.slice(0, 10)}T00:00:00`); return ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][date.getDay()]; }
function shortDate(dateText) { return `${Number(dateText.slice(5, 7))}.${dateText.slice(8, 10)}`; }
function escapeHtml(value) { return String(value).replace(/[&<>'"]/g, char => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', "'": '&#39;', '"': '&quot;' })[char]); }
function showToast(message) { toast.textContent = message; toast.classList.add('show'); clearTimeout(window.toastTimer); window.toastTimer = setTimeout(() => toast.classList.remove('show'), 2600); }
function valueAt(series, index, fallback = 0) { const value = series?.[index]; return Number.isFinite(value) ? value : fallback; }
function pause(milliseconds) { return new Promise(resolve => setTimeout(resolve, milliseconds)); }

/* ---------- 二、滚动动效与导航 ---------- */
// 滚动入场：进入视口后添加 visible 触发上升动画，逐张卡片带错峰延迟
const revealObserver = new IntersectionObserver(entries => entries.forEach(entry => {
  if (!entry.isIntersecting) return;
  entry.target.classList.add('visible');
  revealObserver.unobserve(entry.target);
}), { threshold: 0.12 });
function observeReveals(scope = document) { scope.querySelectorAll('.reveal:not(.visible)').forEach(element => revealObserver.observe(element)); }

// 导航滚动定位：当前视口所在版块高亮对应导航链接
const navLinks = document.querySelectorAll('.mastnav a');
const navObserver = new IntersectionObserver(entries => entries.forEach(entry => {
  if (!entry.isIntersecting) return;
  navLinks.forEach(link => {
    const isActive = link.dataset.nav === entry.target.id;
    link.classList.toggle('active', isActive);
    if (isActive) link.setAttribute('aria-current', 'true'); else link.removeAttribute('aria-current');
  });
}), { rootMargin: '-35% 0px -55% 0px' });
['forecast', 'detail', 'guide'].forEach(id => { const section = document.getElementById(id); if (section) navObserver.observe(section); });

/* ---------- 三、常用地点 ---------- */
function getSavedCities() {
  try { const cities = JSON.parse(localStorage.getItem('shaoyun-saved-cities')); return Array.isArray(cities) && cities.length ? cities : ['上海']; } catch (_) { return ['上海']; }
}
function renderSavedCities() {
  savedPlaces.innerHTML = getSavedCities().map(city => `<button class="saved-city" type="button" data-city="${escapeHtml(city)}">${escapeHtml(city)}</button>`).join('');
}
function saveCurrentCity() {
  const city = currentCity || cityInput.value.trim();
  if (!city) return showToast('请先输入并查询一个城市');
  const cities = getSavedCities().filter(item => item !== city);
  cities.unshift(city);
  try { localStorage.setItem('shaoyun-saved-cities', JSON.stringify(cities.slice(0, 6))); } catch (_) { return showToast('浏览器不允许保存常用地点'); }
  renderSavedCities();
  showToast(`已保存 ${city}`);
}

/* ---------- 四、评分算法 ---------- */
function eventHourIndex(times, eventTime) {
  const hourKey = `${eventTime.slice(0, 13)}:00`;
  const directIndex = times.indexOf(hourKey);
  return directIndex >= 0 ? directIndex : times.findIndex(time => time.startsWith(eventTime.slice(0, 10)) && time.slice(11, 13) === eventTime.slice(11, 13));
}
function windowIndices(times, eventTime) {
  const center = eventHourIndex(times, eventTime);
  return [-1, 0, 1].map(offset => center + offset).filter(index => index >= 0 && index < times.length);
}

function blockingWeathercode(code) {
  // 45/48 雾，51-67 毛毛雨/雨，71-77 雪，80-82 阵雨，85-86 阵雪，95-99 雷暴
  return code === 45 || code === 48 || (code >= 51 && code <= 67) || (code >= 71 && code <= 77) || (code >= 80 && code <= 82) || (code >= 85 && code <= 86) || (code >= 95 && code <= 99);
}
function assessPoint(weather, air, index) {
  const cloud = valueAt(weather.cloud_cover, index);
  const low = valueAt(weather.cloud_cover_low, index);
  const mid = valueAt(weather.cloud_cover_mid, index);
  const high = valueAt(weather.cloud_cover_high, index);
  const humidity = valueAt(weather.relative_humidity_2m, index);
  const visibility = valueAt(weather.visibility, index);
  const precipitation = valueAt(weather.precipitation_probability, index);
  const rain = valueAt(weather.precipitation, index);
  const weathercode = weather.weathercode?.[index];
  const pm25 = valueAt(air?.pm2_5, index);
  const aodValue = air?.aerosol_optical_depth?.[index];
  const aod = Number.isFinite(aodValue) ? aodValue : null;
  // 中云（2-6km）最擅长承接霞光，权重高于高云；纯高云（薄卷云）单独出现时霞光偏淡。
  const effectiveCloud = mid * .7 + high * .3;
  const cloudScore = clamp(100 - Math.abs(effectiveCloud - 46) * 1.15 - Math.max(0, low - 40) * 1.35 - (cloud < 20 ? 25 : 0) - (high >= 95 && mid < 35 ? 14 : 0));
  const clarityScore = clamp((visibility / 14000) * 100);
  const precipitationScore = clamp(100 - precipitation * 1.1 - rain * 30);
  const humidityScore = clamp(100 - Math.abs(humidity - 60) * .85);
  const airScore = aod === null ? clamp(100 - pm25 * 1.15) : clamp(100 - aod * 115 - Math.max(0, pm25 - 12) * .45);
  let score = clamp(cloudScore * .40 + clarityScore * .18 + precipitationScore * .16 + humidityScore * .10 + airScore * .16);
  // 实际在降水/雾/雷暴的时段，云形再好也不成立：硬性封顶，避免误报。
  if (rain > 0.2 || blockingWeathercode(weathercode)) score = Math.min(score, 42);
  return { score, cloud, low, mid, high, humidity, visibility, precipitation, pm25, aod, airScore, weathercode };
}
function assessWindow(weather, air, eventTime) {
  const indices = windowIndices(weather.time, eventTime);
  const weights = indices.length === 3 ? [.25, .5, .25] : Array.from({ length: indices.length }, () => 1 / indices.length);
  const samples = indices.map((index, i) => ({ weight: weights[i], point: assessPoint(weather, air, index) }));
  const totalWeight = samples.reduce((sum, sample) => sum + sample.weight, 0);
  const fields = ['score', 'cloud', 'low', 'mid', 'high', 'humidity', 'visibility', 'precipitation', 'pm25', 'airScore'];
  const summary = Object.fromEntries(fields.map(field => [field, samples.reduce((sum, sample) => sum + sample.point[field] * sample.weight, 0) / totalWeight]));
  const aod = average(samples.map(sample => sample.point.aod), null);
  return { ...summary, aod };
}
function combineModels(ec, gfs) {
  const disagreement = Math.abs(ec.score - gfs.score);
  const agreement = clamp(100 - disagreement * 1.65);
  const rawScore = average([ec.score, gfs.score]);
  // A strong signal from only one model is not a strong recommendation. The consensus score
  // deliberately decays as model disagreement grows.
  const score = clamp(rawScore * (.55 + agreement / 222));
  const fields = ['cloud', 'low', 'mid', 'high', 'humidity', 'visibility', 'precipitation', 'pm25', 'airScore'];
  const mean = Object.fromEntries(fields.map(field => [field, average([ec[field], gfs[field]])]));
  const aod = average([ec.aod, gfs.aod], null);
  return { ...mean, aod, score, rawScore, agreement, disagreement, ecScore: clamp(ec.score), gfsScore: clamp(gfs.score) };
}

function scoreText(result) {
  if (result.agreement < 55) return ['模型分歧', '请看实况'];
  if (result.score >= 70 && result.agreement >= 75) return ['共识偏好', '值得留意'];
  if (result.score >= 55 && result.agreement >= 65) return ['有些机会', '可留意'];
  return ['信号一般', '不作推荐'];
}
function scoreBand(result) {
  if (result.agreement < 55) return 'score-low';
  if (result.score >= 70 && result.agreement >= 75) return 'score-high';
  if (result.score >= 55 && result.agreement >= 65) return 'score-mid';
  return 'score-low';
}
function description(result, isSunrise) {
  if (result.agreement < 55) return `EC ${result.ecScore} 与 GFS ${result.gfsScore} 分歧明显，请以临近时的卫星云图为准`;
  if (result.precipitation >= 55) return '降水概率偏高，云层可能遮住关键时段的光线';
  if (result.low >= 65) return '低云较厚，地平线附近的光线可能受到遮挡';
  if (result.airScore < 45) return '空气通透度偏低，颜色可能不够清澈';
  return isSunrise ? '两套模式对中高云条件较一致，晨光时分可留意东边天空' : '两套模式对中高云条件较一致，日落前后可留意西边天空';
}

/* ---------- 五、渲染 ---------- */
function renderCards(daily, ecWeather, gfsWeather, air) {
  const isSunrise = mode === 'sunrise';
  const times = isSunrise ? daily.sunrise : daily.sunset;
  const results = times.slice(0, 3).map((time, index) => {
    const ec = assessWindow(ecWeather, air, time);
    const gfs = assessWindow(gfsWeather, air, time);
    return { time, index, result: combineModels(ec, gfs) };
  });
  grid.innerHTML = results.map(({ time, index, result }) => {
    const [title, label] = scoreText(result);
    return `<article class="f-cell reveal ${scoreBand(result)}" style="animation-delay:${index * 90}ms">
      <p class="f-day">${dayLabel(index)}<span>${shortDate(time)} · ${weekdayText(time)}</span></p>
      <p class="f-score">${result.score}<small>/100</small></p>
      <h3 class="f-verdict">${title}<b>${label}</b></h3>
      <p class="f-desc">${description(result, isSunrise)}</p>
      <p class="f-meta">EC ${result.ecScore} · GFS ${result.gfsScore} · 一致度 ${result.agreement}%</p>
      <span class="f-time">${isSunrise ? '日出' : '日落'} ${time.slice(11, 16)}</span>
    </article>`;
  }).join('');
  observeReveals(grid);
  renderDetail(results[0], isSunrise);
}

function renderDetail(item, isSunrise) {
  const { time, result } = item;
  document.querySelector('#sceneTime').textContent = time.slice(11, 16);
  document.querySelector('#sceneLabel').textContent = isSunrise ? '日出' : '日落';
  document.querySelector('#adviceLabel').textContent = isSunrise ? '清晨建议' : '傍晚建议';
  document.querySelector('#periodHeading').textContent = isSunrise ? '清晨' : '黄昏';
  const hour = Number(time.slice(11, 13));
  document.querySelector('#windowStart').textContent = `${String((hour + 23) % 24).padStart(2, '0')}:${time.slice(14, 16)}`;
  document.querySelector('#windowEnd').textContent = `${String((hour + 1) % 24).padStart(2, '0')}:${time.slice(14, 16)}`;
  document.querySelector('#phaseOne').textContent = isSunrise ? '天光初现' : '开始上色';
  document.querySelector('#phaseThree').textContent = isSunrise ? '晨光' : '余晖';
  if (result.agreement < 55) {
    document.querySelector('#recommendationTitle').textContent = '两套模型看法不一致。';
    document.querySelector('#recommendationText').textContent = `EC ${result.ecScore}、GFS ${result.gfsScore}；不建议仅据此安排出行，临近时请看卫星云图或实况。`;
  } else if (result.score >= 70 && result.agreement >= 75) {
    document.querySelector('#recommendationTitle').textContent = isSunrise ? '模型一致偏好，晨起可留意。' : '模型一致偏好，傍晚可留意。';
    document.querySelector('#recommendationText').textContent = description(result, isSunrise);
  } else {
    document.querySelector('#recommendationTitle').textContent = '天空信号一般，顺路抬头看一眼。';
    document.querySelector('#recommendationText').textContent = description(result, isSunrise);
  }
  const metricData = [
    ['模型一致度', result.agreement],
    ['中高云量', clamp((result.mid + result.high) / 2)],
    ['低云遮挡', result.low],
    ['空气通透度', clamp((result.visibility / 12000) * 100)],
    ['降水概率', result.precipitation],
  ];
  metrics.innerHTML = metricData.map(([name, value]) => `<div class="metric-row"><span>${name}</span><div class="bar"><i style="width:${value}%"></i></div><strong>${value}%</strong></div>`).join('');
  const airText = result.aod === null ? `PM2.5 ${result.pm25.toFixed(0)} μg/m³` : `AOD ${result.aod.toFixed(2)} · PM2.5 ${result.pm25.toFixed(0)} μg/m³`;
  document.querySelector('#metricFoot').textContent = `窗口均值：EC ${result.ecScore} · GFS ${result.gfsScore} · 一致度 ${result.agreement}% · 能见度 ${(result.visibility / 1000).toFixed(1)} km · ${airText}`;
}

function renderLoading() {
  grid.innerHTML = Array.from({ length: 3 }, () => '<article class="f-cell loading"><span class="skel short"></span><span class="skel big"></span><span class="skel"></span><span class="skel"></span></article>').join('');
  metrics.innerHTML = '';
}

/* ---------- 六、取数 ---------- */
/** 从 Nominatim 兼容端点解析国内城市（镜像地球优先，官方作后备）。 */
async function lookupNominatim(query, baseUrl, cacheKey, geoSource) {
  try { const cached = JSON.parse(localStorage.getItem(cacheKey)); if (cached?.name && Number.isFinite(cached.latitude) && Number.isFinite(cached.longitude)) return cached; } catch (_) { /* Storage may be unavailable. */ }
  const delay = Math.max(0, 1050 - (Date.now() - lastOsmRequestAt));
  if (delay) await pause(delay);
  const mainlandQuery = query.endsWith('市') ? `${query}, 中国` : `${query}市, 中国`;
  const mainlandUrl = new URL(baseUrl);
  mainlandUrl.search = new URLSearchParams({ q: mainlandQuery, format: 'jsonv2', limit: '8', addressdetails: '1', accept_language: 'zh', countrycodes: 'cn' });
  lastOsmRequestAt = Date.now();
  const response = await fetch(mainlandUrl);
  const results = response.ok ? await response.json() : [];
  const city = results.find(result => ['city', 'town', 'municipality'].includes(result.type) || result.category === 'place') || results.find(result => result.category === 'boundary' && result.type === 'administrative');
  if (!city) return null;
  // 镜像地球不返回顶层 name 字段，需从 address/display_name 推导城市名
  const address = city.address || {};
  const cityName = city.name
    || address.city || address.county || address.town || address.state_district  || address.state
    || String(city.display_name || '').split(',')[0] || query;
  const place = { name: cityName, latitude: Number(city.lat), longitude: Number(city.lon), timezone: 'auto', geoSource };
  try { localStorage.setItem(cacheKey, JSON.stringify(place)); } catch (_) { /* Caching is optional. */ }
  return place;
}

/** 镜像地球（OSM/Nominatim 数据，国内可达、免 key）：国内用户首选。 */
async function lookupMirrorGeo(query) {
  return lookupNominatim(query, 'https://api.mirror-earth.com/nominatim/search', `shaoyun-city-v1:${query}`, 'MirrorGeo');
}

/** 官方 Nominatim 后备。 */
async function lookupMainlandCity(query) {
  return lookupNominatim(query, 'https://nominatim.openstreetmap.org/search', `shaoyun-city-v1:${query}`, 'OpenStreetMap');
}

/** Photon 兜底（OSM 同源数据，国内可达）：Nominatim 连不上时用来解析县级城市。 */
async function lookupPhoton(query) {
  const photonUrl = new URL('https://photon.komoot.io/api/');
  photonUrl.search = new URLSearchParams({ q: query.endsWith('市') || query.endsWith('县') ? query : `${query}县`, limit: '10' });
  const response = await fetch(photonUrl);
  const json = response.ok ? await response.json() : null;
  if (!json?.features?.length) return null;
  // 优先行政区（city/county/town），其次任意 place；避开车站等噪声结果
  const prefer = json.features.find(f => ['city', 'county', 'town', 'municipality'].includes(f.properties.osm_value));
  const fallback = json.features.find(f => f.properties.osm_value === 'place');
  const chosen = prefer || fallback;
  if (!chosen) return null;
  const [lon, lat] = chosen.geometry.coordinates;
  const name = chosen.properties.name || query;
  return { name, latitude: Number(lat), longitude: Number(lon), timezone: 'auto', geoSource: 'Photon' };
}

async function lookupCity(query) {
  const chineseInput = /[一-鿿]/.test(query);
  if (chineseInput) {
    try { const mirrorCity = await lookupMirrorGeo(query); if (mirrorCity) return mirrorCity; } catch (_) { /* Use backup provider below. */ }
    try { const mainlandCity = await lookupMainlandCity(query); if (mainlandCity) return mainlandCity; } catch (_) { /* Use backup provider below. */ }
    try { const photonCity = await lookupPhoton(query); if (photonCity) return photonCity; } catch (_) { /* Use backup provider below. */ }
  }
  const primaryUrl = new URL('https://geocoding-api.open-meteo.com/v1/search');
  primaryUrl.search = new URLSearchParams({ name: query, count: '1', language: 'zh', format: 'json', ...(chineseInput ? { countryCode: 'CN' } : {}) });
  const response = await fetch(primaryUrl);
  const json = response.ok ? await response.json() : null;
  if (json?.results?.length) return { ...json.results[0], geoSource: 'GeoNames' };
  throw new Error('没有找到这座城市，请尝试使用完整名称');
}

function modelUrl(path, place) {
  const url = new URL(`https://api.open-meteo.com/v1/${path}`);
  url.search = new URLSearchParams({ latitude: place.latitude, longitude: place.longitude, hourly: forecastFields, daily: 'sunrise,sunset', forecast_days: '3', timezone: 'auto' });
  return url;
}
async function loadForecast(query = currentCity) {
  const normalizedQuery = query.trim() || currentCity;
  renderLoading();
  document.querySelector('#updateStatus').textContent = '正在读取 ECMWF 与 GFS…';
  document.querySelector('#sourceStatus').textContent = '正在连接双模型气象预报与 CAMS 大气成分预报。';
  try {
    const place = await lookupCity(normalizedQuery);
    currentCity = place.name;
    cityInput.value = currentCity;
    try { localStorage.setItem('shaoyun-last-city', currentCity); } catch (_) { /* 持久化可选 */ }
    renderSavedCities();
    document.querySelector('#cityHeading').textContent = currentCity;
    document.querySelector('#cityInline').textContent = currentCity;
    document.querySelector('#locationLabel').textContent = currentCity;
    const airUrl = new URL('https://air-quality-api.open-meteo.com/v1/air-quality');
    airUrl.search = new URLSearchParams({ latitude: place.latitude, longitude: place.longitude, hourly: airFields, forecast_days: '3', timezone: 'auto' });
    const [ecResponse, gfsResponse, airResponse] = await Promise.all([fetch(modelUrl('ecmwf', place)), fetch(modelUrl('gfs', place)), fetch(airUrl)]);
    if (!ecResponse.ok || !gfsResponse.ok) throw new Error('双模型气象预报暂不可用');
    const [ecData, gfsData, airData] = await Promise.all([ecResponse.json(), gfsResponse.json(), airResponse.ok ? airResponse.json() : null]);
    renderCards(ecData.daily, ecData.hourly, gfsData.hourly, airData?.hourly);
    const now = new Date();
    document.querySelector('#updateStatus').textContent = `读取于 ${now.toLocaleTimeString('zh-CN', { hour: '2-digit', minute: '2-digit' })}`;
    const citySource = place.geoSource === 'OpenStreetMap' ? '© OpenStreetMap contributors 中国城市中心点' : 'GeoNames 地名库';
    document.querySelector('#sourceStatus').textContent = `数据源：${citySource} · ECMWF IFS + NOAA GFS 逐小时预报 · CAMS 大气成分预报（PM2.5 / AOD）。模型分歧会降低结论置信度。`;
    showToast(`已更新 ${currentCity} 的双模型${mode === 'sunrise' ? '日出' : '日落'}预报`);
  } catch (error) {
    grid.innerHTML = `<div class="forecast-message">暂时无法读取真实预报数据。<br>${escapeHtml(error.message)}<br>请检查网络后重试。</div>`;
    document.querySelector('#updateStatus').textContent = '真实数据读取失败';
    document.querySelector('#sourceStatus').textContent = '未显示任何演示预测数值；请在网络恢复后重新搜索。';
    document.querySelector('#metricFoot').textContent = '真实预报数据尚未加载。';
    showToast(error.message);
  }
}

/* ---------- 七、事件绑定与启动 ---------- */
document.querySelector('#cityForm').addEventListener('submit', event => { event.preventDefault(); loadForecast(cityInput.value); document.querySelector('#forecast').scrollIntoView({ behavior: 'smooth', block: 'start' }); });
document.querySelector('#randomCity').addEventListener('click', () => { cityInput.value = cityNames[Math.floor(Math.random() * cityNames.length)]; loadForecast(cityInput.value); document.querySelector('#forecast').scrollIntoView({ behavior: 'smooth' }); });
document.querySelectorAll('.mode-tab').forEach(button => button.addEventListener('click', () => {
  mode = button.dataset.mode;
  document.querySelectorAll('.mode-tab').forEach(item => {
    const isActive = item === button;
    item.classList.toggle('active', isActive);
    item.setAttribute('aria-pressed', isActive ? 'true' : 'false');
  });
  loadForecast(currentCity);
}));
savedPlaces.addEventListener('click', event => { const city = event.target.dataset.city; if (!city) return; cityInput.value = city; loadForecast(city); });
savePlaceButton.addEventListener('click', saveCurrentCity);

// 昼夜模式：昼为默认（:root），夜为 html.night，持久化到 localStorage
function getTheme() { try { return localStorage.getItem('shaoyun-theme') || 'day'; } catch (_) { return 'day'; } }
function applyTheme(theme) {
  const isNight = theme === 'night';
  document.documentElement.classList.toggle('night', isNight);
  nightToggle.textContent = isNight ? '日' : '夜';
  nightToggle.setAttribute('aria-pressed', isNight ? 'true' : 'false');
  try { localStorage.setItem('shaoyun-theme', theme); } catch (_) { /* 主题持久化可选 */ }
}
nightToggle.addEventListener('click', () => applyTheme(document.documentElement.classList.contains('night') ? 'day' : 'night'));
applyTheme(getTheme());

const today = new Date();
document.querySelector('#reportDate').textContent = `${today.getMonth() + 1}.${String(today.getDate()).padStart(2, '0')}`;
renderSavedCities();
observeReveals();
loadForecast(getLastCity());
