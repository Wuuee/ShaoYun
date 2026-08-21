/* ============================================================
   烧云 · 双端评分一致性测试（JS 端）
   从 app.js 提取纯函数源码在 Node 中执行，
   与 tests/ScoreCheck.java（Java 端）共用同一组场景与期望值。
   运行：node tests/score-check.mjs
   改动 app.js 或 GlowFetcher.java 的评分逻辑时必须两端同步更新期望值。
   ============================================================ */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const source = readFileSync(join(root, 'app.js'), 'utf8');

// 截取第一部分中的纯工具函数（clampRaw 起、pause 止；showToast 引用 DOM 但不被调用）
const utilsStart = source.indexOf('// clampRaw：仅夹取范围');
const utilsEnd = source.indexOf('function pause');
const part4Start = source.indexOf('/* ---------- 四、评分算法 ---------- */');
const part4End = source.indexOf('/* ---------- 五、渲染 ---------- */');
if (utilsStart < 0 || utilsEnd < 0 || part4Start < 0 || part4End < 0) {
  throw new Error('未能从 app.js 定位到评分算法代码段');
}
const snippet = `${source.slice(utilsStart, utilsEnd)}\n${source.slice(part4Start, part4End)}`;
const { clamp, clampRaw, assessPoint, assessWindow, combineModels } =
  new Function(`${snippet}; return { clamp, clampRaw, assessPoint, assessWindow, combineModels };`)();

let failed = 0;
function check(name, actual, expected) {
  if (!Object.is(actual, expected)) {
    failed++;
    console.error(`✗ ${name}：期望 ${expected}，实际 ${actual}`);
  } else {
    console.log(`✓ ${name} = ${actual}`);
  }
}
function approx(name, actual, expected, epsilon = 1e-9) {
  if (!(Math.abs(actual - expected) <= epsilon)) {
    failed++;
    console.error(`✗ ${name}：期望 ${expected}，实际 ${actual}`);
  } else {
    console.log(`✓ ${name} ≈ ${actual}`);
  }
}

// ---------- 场景数据 ----------
// 理想霞光小时：有效云量 47%、能见度拉满、微降水概率、湿度 60%、无 AOD（走 PM2.5）
// 注意：air 数组必须与 weather 数组等长（assessPoint 按 index 同时取两者，与线上 API 行为一致）
const baseHourly = (cloud, low, mid, high, humidity, visibility, precipProb, rain, code) =>
  ({ cloud_cover: [cloud], cloud_cover_low: [low], cloud_cover_mid: [mid], cloud_cover_high: [high],
     relative_humidity_2m: [humidity], visibility: [visibility],
     precipitation_probability: [precipProb], precipitation: [rain], weathercode: [code] });
const [idealW] = [baseHourly(50, 10, 50, 40, 60, 24000, 5, 0, 0)];
const idealAir = { pm2_5: [10, 10, 10], aerosol_optical_depth: [null, null, null] };

// ---------- clamp / clampRaw ----------
check('clampRaw 不取整', clampRaw(96.82), 96.82);
check('clampRaw 上界', clampRaw(150), 100);
check('clampRaw 下界', clampRaw(-5), 0);
check('clamp 取整', clamp(96.82), 97);

// ---------- assessPoint ----------
// 手算：effectiveCloud=47 → cloudScore=98.85；clarity=100；precip=94.5；humidity=100；
// air=88.5 → score=.4*98.85+.18*100+.16*94.5+.10*100+.16*88.5 = 96.82
{
  const point = assessPoint(idealW, idealAir, 0);
  approx('assessPoint 理想条件', point.score, 96.82);
}
{
  // 实际降水 3mm：先算得 82.42，再被硬性封顶 42（防虚报护栏）
  const rainy = { ...idealW, precipitation: [3] };
  const point = assessPoint(rainy, idealAir, 0);
  // 手算：precipScore=100-5.5-90=4.5 → score=.4*98.85+18+.16*4.5+10+14.16=82.42 → 封顶
  approx('assessPoint 降雨封顶 42', point.score, 42);
}
{
  // 浓雾 weathercode=45 同样封顶
  const foggy = { ...idealW, weathercode: [45] };
  const point = assessPoint(foggy, idealAir, 0);
  check('assessPoint 浓雾封顶 42', clamp(point.score), 42);
}

// ---------- assessWindow ----------
// 三小时窗口权重 [.25, .5, .25]：事件时刻 18:43 → hourKey 18:00
const dayTimes = ['2026-08-21T17:00', '2026-08-21T18:00', '2026-08-21T19:00'];
{
  const weather = {
    ...idealW,
    time: dayTimes,
    cloud_cover: [50, 50, 50], cloud_cover_low: [10, 10, 10],
    cloud_cover_mid: [50, 50, 50], cloud_cover_high: [40, 40, 40],
    relative_humidity_2m: [60, 60, 60], visibility: [24000, 24000, 24000],
    precipitation_probability: [5, 5, 5], precipitation: [0, 0, 0],
    weathercode: [0, 0, 0],
  };
  const win = assessWindow(weather, idealAir, '2026-08-21T18:43');
  approx('assessWindow 等值窗口等于单点', win.score, 96.82);
}
{
  // 加权验证：前一小时降雨（封顶 42）、后一小时无云（cloudScore=22.1 → 66.12）
  // window = .25*42 + .5*96.82 + .25*66.12 = 75.44
  const weather = {
    ...idealW,
    time: dayTimes,
    cloud_cover: [50, 50, 5], cloud_cover_low: [10, 10, 0],
    cloud_cover_mid: [50, 50, 0], cloud_cover_high: [40, 40, 0],
    relative_humidity_2m: [60, 60, 60], visibility: [24000, 24000, 24000],
    precipitation_probability: [5, 5, 5], precipitation: [2, 0, 0],
    weathercode: [0, 0, 0],
  };
  const win = assessWindow(weather, idealAir, '2026-08-21T18:43');
  approx('assessWindow 加权组合', win.score, 75.44);
}
{
  // 事件小时缺失：明确返回 null，不再拿错误时段静默评分
  const weather = { ...idealW, time: ['2026-08-21T06:00'] };
  const win = assessWindow(weather, idealAir, '2026-08-21T18:43');
  check('assessWindow 缺失小时返回 null', win, null);
}

// ---------- combineModels ----------
{
  const ec = { score: 80 };
  const combined = combineModels(ec, { score: 80 });
  approx('combineModels 完全一致不衰减', combined.score, 80 * (0.55 + 100 / 222));
  check('combineModels agreement=100', combined.agreement, 100);
}
{
  const combined = combineModels({ score: 80 }, { score: 40 });
  // disagreement=40 → agreement=34 → score=60*(.55+34/222)
  approx('combineModels 大分歧衰减', combined.score, 60 * (0.55 + 34 / 222));
  check('combineModels agreement=34', combined.agreement, 34);
  check('combineModels 展示分取整', combined.ecScore, 80);
}
// ---------- 双端同分锁定（与 tests/ScoreCheck.java 的 fill 场景逐一对应） ----------
// 场景 A：EC/GFS 均为理想窗口 96.82 → 展示分 round(96.82*(.55+100/222)) = 97
{
  const combined = combineModels({ score: 96.82 }, { score: 96.82 });
  check('双端同分 · 完全一致展示分', Math.round(combined.score), 97);
  check('双端同分 · 完全一致一致度', Math.round(combined.agreement), 100);
}
// 场景 B：EC 理想 96.82 vs GFS 全降雨封顶 42 → agreementExact=9.547 → 展示分 41
{
  const combined = combineModels({ score: 96.82 }, { score: 42 });
  const agreementExact = 100 - (96.82 - 42) * 1.65;
  approx('双端同分 · 大分歧精确一致度', combined.agreement, agreementExact);
  check('双端同分 · 大分歧展示分', Math.round(combined.score), 41);
}

if (failed > 0) {
  console.error(`\n${failed} 个断言失败`);
  process.exit(1);
}
console.log('\nJS 端评分一致性测试全部通过');
