<template>
  <n-config-provider :theme-overrides="themeOverrides">
    <div class="page">
      <header class="site-header">
        <div class="header-inner">
          <div class="logo">
            <span class="logo-mark">D</span>
            <span class="logo-text">DiKa <span class="logo-sub">日志调试</span></span>
          </div>
          <span class="badge">debug.cosvast.com</span>
        </div>
      </header>

      <main class="container">
        <section class="hero">
          <div class="eyebrow">DiKa Diagnostics</div>
          <h1>真实日志<span class="grad">调试台</span></h1>
          <p class="lead">
            按车辆代码聚类，每辆车一条记录。页面只读查看，上传仅限车机端 App 上报的真实车机日志；重复报告自动去重，日志保留 7 天后清理。
          </p>
        </section>

        <section class="stats">
          <div class="stat-card">
            <div class="stat-k">车辆</div>
            <div class="stat-v">{{ vehiclesTotal }}</div>
            <div class="stat-d">按车辆代码聚类</div>
          </div>
          <div class="stat-card">
            <div class="stat-k">日志总数</div>
            <div class="stat-v">{{ stats.logTotal }}</div>
            <div class="stat-d">7 天保留期内</div>
          </div>
          <div class="stat-card">
            <div class="stat-k">录制日志</div>
            <div class="stat-v">{{ stats.typeCounts.dika || 0 }}</div>
            <div class="stat-d">dika_logs</div>
          </div>
          <div class="stat-card">
            <div class="stat-k">诊断报告</div>
            <div class="stat-v">{{ reportTotal }}</div>
            <div class="stat-d">开机 / 唤醒 / 车窗 / 其他</div>
          </div>
        </section>

        <section class="section">
          <div class="section-head">
            <div class="eyebrow">Vehicles</div>
            <h2>车辆列表</h2>
            <p>首页按车辆代码聚类为一条；点击任意车辆，在弹窗中查看它的具体日志。</p>
          </div>
          <div class="panel">
            <n-alert v-if="vehiclesError" type="error" :bordered="false" class="table-alert">{{ vehiclesError }}</n-alert>
            <n-data-table
              remote
              :columns="vehicleColumns"
              :data="vehicles"
              :loading="vehiclesLoading"
              :pagination="vehiclePagination"
              :row-key="vehicleKey"
              :row-props="vehicleRowProps"
              :bordered="false"
              :single-line="true"
              :scroll-x="960"
            />
          </div>
        </section>
      </main>

      <footer class="site-footer">
        <div class="container">
          日志仅用于排查问题，保存 7 天后自动清理。内容可能包含设备型号、应用版本、六位车辆代码、车型配置头、诊断转储和语音识别文本。
        </div>
      </footer>
    </div>

    <n-modal
      v-model:show="vehicleModalOpen"
      preset="card"
      :title="`车辆 ${selectedCode || '未标记'} 的日志`"
      :bordered="false"
      style="width:min(1120px,94vw)"
      class="modal-card"
    >
      <template #header-extra>
        <n-button size="small" quaternary @click="vehicleModalOpen = false">关闭</n-button>
      </template>
      <div class="modal-toolbar">
        <n-space :size="6" wrap>
          <n-button
            v-for="t in typeDefs"
            :key="t.key"
            size="small"
            round
            :type="state.type === t.key ? 'primary' : 'default'"
            :secondary="state.type !== t.key"
            @click="selectType(t.key)"
          >
            {{ t.label }} ({{ t.count }})
          </n-button>
        </n-space>
        <n-button size="small" :loading="loading" @click="loadLogs">刷新</n-button>
      </div>
      <n-alert v-if="error" type="error" :bordered="false" class="table-alert">{{ error }}</n-alert>
      <n-data-table
        remote
        :columns="logColumns"
        :data="logs"
        :loading="loading"
        :pagination="logPagination"
        :row-key="logKey"
        :row-props="logRowProps"
        :bordered="false"
        :single-line="true"
        :scroll-x="760"
      />
    </n-modal>

    <n-modal
      v-model:show="logModalOpen"
      preset="card"
      :title="viewer.id ? `日志内容 · ${viewer.id}` : '日志内容'"
      :bordered="false"
      style="width:min(1120px,94vw)"
      class="modal-card"
    >
      <template #header-extra>
        <n-space :size="8">
          <n-button
            v-if="viewer.id"
            size="small"
            secondary
            tag="a"
            :href="logApi(viewer.id)"
            target="_blank"
          >下载原始日志</n-button>
          <n-button size="small" quaternary @click="logModalOpen = false">关闭</n-button>
        </n-space>
      </template>
      <div class="viewer-body">
        <n-spin :show="viewer.loading">
          <n-alert v-if="viewer.error" type="error" :bordered="false">{{ viewer.error }}</n-alert>
          <template v-else-if="viewer.id">
            <n-space :size="8" wrap class="viewer-meta">
              <n-tag size="small" :bordered="false">行数 {{ viewer.lines }}</n-tag>
              <n-tag size="small" :bordered="false">大小 {{ fmtBytes(viewer.size) }}</n-tag>
              <n-tag v-for="bit in viewerBits" :key="bit.label" size="small" type="info" :bordered="false">
                {{ bit.label }} {{ bit.value }}
              </n-tag>
            </n-space>
            <div v-if="viewer.sections.length" class="viewer-note">
              分段：
              <n-tag v-for="s in viewer.sections" :key="s" size="small" :bordered="false" class="section-tag">{{ s }}</n-tag>
            </div>
            <div v-if="viewer.head" class="viewer-note">文件头：<code>{{ viewer.head }}</code></div>
            <pre class="rawlog">{{ viewer.preview }}</pre>
          </template>
          <div v-else class="viewer-empty">正在加载日志…</div>
        </n-spin>
      </div>
    </n-modal>
  </n-config-provider>
</template>

<script setup>
import { computed, h, onMounted, reactive, ref, watch } from "vue";
import {
  NAlert, NButton, NConfigProvider, NDataTable, NModal, NSpace, NSpin, NTag,
} from "naive-ui";

const TYPE_LABELS = { dika: "录制日志", boot: "开机报告", wake: "唤醒报告", window: "车窗报告", other: "其他" };
const TYPE_ORDER = ["dika", "boot", "wake", "window", "other"];
const LOG_ID_RE = /^[A-Za-z0-9_-]{8,40}$/;

const themeOverrides = {
  common: {
    primaryColor: "#4f46e5",
    primaryColorHover: "#6366f1",
    primaryColorPressed: "#4338ca",
    primaryColorSuppl: "#6366f1",
    borderRadius: "10px",
    cardColor: "#ffffff",
    modalColor: "#ffffff",
    bodyColor: "#f4f6f4",
    textColorBase: "#1f2933",
    textColor1: "#1f2933",
    textColor2: "#334155",
    textColor3: "#5c6773",
    borderColor: "rgba(31,41,51,.12)",
    dividerColor: "rgba(31,41,51,.08)",
  },
  DataTable: {
    thColor: "rgba(31,41,51,.035)",
    thTextColor: "#5c6773",
    tdColor: "#ffffff",
    tdColorHover: "rgba(31,41,51,.03)",
    borderColor: "rgba(31,41,51,.08)",
    borderRadius: "10px",
  },
  Button: {
    borderRadiusMedium: "999px",
    borderRadiusSmall: "999px",
    borderRadiusTiny: "999px",
  },
};

function fmtBytes(n) {
  if (n == null) return "—";
  if (n >= 1048576) return `${(n / 1048576).toFixed(1)} MB`;
  if (n >= 1024) return `${(n / 1024).toFixed(1)} KB`;
  return `${n} B`;
}

function fmtTime(iso) {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString("zh-CN", {
    year: "numeric", month: "2-digit", day: "2-digit",
    hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false,
  });
}

function logApi(id) {
  return `/api/logs/${encodeURIComponent(id)}`;
}

function typeLabel(type) {
  return TYPE_LABELS[type] || TYPE_LABELS.other;
}

function tagType(type) {
  return { dika: "success", boot: "error", wake: "warning", window: "info", other: "default" }[type] || "default";
}

function metaLine(item) {
  return [item.deviceModel, item.carProfile, item.carPowertrain].filter(Boolean).join(" · ") || "—";
}

/* ---------------- vehicles ---------------- */

const vehicles = ref([]);
const vehiclesTotal = ref(0);
const vehiclesLoading = ref(false);
const vehiclesError = ref("");
const vehiclePage = ref(1);
const vehiclePageSize = ref(10);
const stats = reactive({ logTotal: 0, typeCounts: {} });

const reportTotal = computed(() =>
  TYPE_ORDER.filter((k) => k !== "dika").reduce((sum, k) => sum + (stats.typeCounts[k] || 0), 0),
);

const vehiclePagination = computed(() => ({
  page: vehiclePage.value,
  pageSize: vehiclePageSize.value,
  itemCount: vehiclesTotal.value,
  showSizePicker: true,
  pageSizes: [10, 20, 50],
  prefix: () => `共 ${vehiclesTotal.value} 辆车`,
  onChange: (page) => {
    vehiclePage.value = page;
    loadVehicles();
  },
  onUpdatePageSize: (size) => {
    vehiclePageSize.value = size;
    vehiclePage.value = 1;
    loadVehicles();
  },
}));

async function loadVehicles() {
  const params = new URLSearchParams();
  params.set("limit", String(vehiclePageSize.value));
  params.set("offset", String((vehiclePage.value - 1) * vehiclePageSize.value));
  vehiclesLoading.value = true;
  vehiclesError.value = "";
  try {
    const res = await fetch(`/api/vehicles?${params.toString()}`);
    const data = await res.json().catch(() => ({}));
    if (!res.ok || !data.ok) throw new Error(data.error || `HTTP ${res.status}`);
    vehicles.value = data.vehicles || [];
    vehiclesTotal.value = data.total || 0;
    stats.logTotal = data.logTotal || 0;
    stats.typeCounts = data.typeCounts || {};
  } catch (e) {
    vehicles.value = [];
    vehiclesTotal.value = 0;
    vehiclesError.value = e.message || String(e);
  } finally {
    vehiclesLoading.value = false;
  }
}

function vehicleKey(row) {
  return row.deviceCode || "__unknown__";
}

function vehicleRowProps(row) {
  return { style: "cursor:pointer", onClick: () => openVehicle(row.deviceCode) };
}

const vehicleColumns = computed(() => [
  {
    title: "车辆代码",
    key: "deviceCode",
    width: 120,
    render: (row) => h("span", { class: "mono code" }, row.deviceCode || "未标记"),
  },
  {
    title: "最近上报",
    key: "lastSeen",
    width: 175,
    render: (row) => h("span", { class: "mono" }, fmtTime(row.lastSeen)),
  },
  { title: "日志数", key: "total", width: 86, align: "right" },
  {
    title: "类型分布",
    key: "types",
    minWidth: 240,
    render: (row) =>
      h(NSpace, { size: 4, wrap: true }, () =>
        TYPE_ORDER.filter((k) => row.typeCounts[k]).map((k) =>
          h(NTag, { size: "small", bordered: false, type: tagType(k) }, () => `${typeLabel(k)} ${row.typeCounts[k]}`),
        ),
      ),
  },
  { title: "机型 / 配置", key: "meta", minWidth: 180, render: (row) => metaLine(row) },
  {
    title: "版本",
    key: "appVersion",
    width: 110,
    render: (row) => h("span", { class: "mono" }, row.appVersion || "—"),
  },
  {
    title: "",
    key: "action",
    width: 96,
    render: () => h(NButton, { size: "tiny", secondary: true, type: "primary" }, () => "查看日志"),
  },
]);

/* ---------------- vehicle logs modal ---------------- */

const vehicleModalOpen = ref(false);
const selectedCode = ref(null);
const logs = ref([]);
const total = ref(0);
const loading = ref(false);
const error = ref("");
const typeCounts = ref({});
const state = reactive({ type: "" });
const logPage = ref(1);
const logPageSize = ref(20);

const typeDefs = computed(() => {
  const totalAll = TYPE_ORDER.reduce((sum, k) => sum + (typeCounts.value[k] || 0), 0);
  return [
    { key: "", label: "全部", count: totalAll },
    ...TYPE_ORDER.map((k) => ({ key: k, label: TYPE_LABELS[k], count: typeCounts.value[k] || 0 })),
  ];
});

const logPagination = computed(() => ({
  page: logPage.value,
  pageSize: logPageSize.value,
  itemCount: total.value,
  showSizePicker: true,
  pageSizes: [10, 20, 50],
  prefix: () => `共 ${total.value} 条`,
  onChange: (page) => {
    logPage.value = page;
    loadLogs();
  },
  onUpdatePageSize: (size) => {
    logPageSize.value = size;
    logPage.value = 1;
    loadLogs();
  },
}));

async function loadLogs() {
  if (selectedCode.value === null) return;
  const params = new URLSearchParams();
  params.set("limit", String(logPageSize.value));
  params.set("offset", String((logPage.value - 1) * logPageSize.value));
  if (selectedCode.value) params.set("device", selectedCode.value);
  else params.set("noDevice", "1");
  if (state.type) params.set("type", state.type);
  loading.value = true;
  error.value = "";
  try {
    const res = await fetch(`/api/logs?${params.toString()}`);
    const data = await res.json().catch(() => ({}));
    if (!res.ok || !data.ok) throw new Error(data.error || `HTTP ${res.status}`);
    logs.value = data.logs || [];
    total.value = data.total || 0;
    typeCounts.value = data.typeCounts || {};
  } catch (e) {
    logs.value = [];
    total.value = 0;
    error.value = e.message || String(e);
  } finally {
    loading.value = false;
  }
}

function selectType(type) {
  state.type = type;
  logPage.value = 1;
  loadLogs();
}

function openVehicle(code) {
  selectedCode.value = code;
  state.type = "";
  logPage.value = 1;
  vehicleModalOpen.value = true;
  syncUrl(null);
  loadLogs();
}

const logColumns = computed(() => [
  {
    title: "时间",
    key: "receivedAt",
    width: 175,
    render: (row) => h("span", { class: "mono" }, fmtTime(row.receivedAt)),
  },
  {
    title: "类型 / 文件",
    key: "name",
    minWidth: 320,
    render: (row) =>
      h("div", null, [
        h(NTag, { size: "small", bordered: false, type: tagType(row.logType) }, () => typeLabel(row.logType)),
        h("div", { class: "filename mono" }, row.originalName || "—"),
      ]),
  },
  {
    title: "版本",
    key: "appVersion",
    width: 110,
    render: (row) => h("span", { class: "mono" }, row.appVersion || "—"),
  },
  { title: "大小", key: "size", width: 90, align: "right", render: (row) => fmtBytes(row.size) },
  {
    title: "",
    key: "action",
    width: 76,
    render: () => h(NButton, { size: "tiny", secondary: true, type: "primary" }, () => "查看"),
  },
]);

function logKey(row) {
  return row.id;
}

function logRowProps(row) {
  return { style: "cursor:pointer", onClick: () => openLog(row.id) };
}

/* ---------------- log viewer modal ---------------- */

const logModalOpen = ref(false);
const viewer = reactive({
  id: "", loading: false, error: "", preview: "", size: 0, lines: 0,
  sections: [], head: "", meta: {},
});

const viewerBits = computed(() => {
  const m = viewer.meta || {};
  const bits = [];
  if (m.deviceCode) bits.push({ label: "设备码", value: m.deviceCode });
  if (m.deviceModel) bits.push({ label: "机型", value: m.deviceModel });
  if (m.carProfile) bits.push({ label: "车型配置", value: m.carProfile });
  if (m.carAutoType) bits.push({ label: "AutoType", value: m.carAutoType });
  if (m.carPowertrain) bits.push({ label: "动力", value: m.carPowertrain });
  if (m.carStrategies) bits.push({ label: "策略", value: m.carStrategies });
  return bits;
});

async function loadLogById(id) {
  viewer.id = id;
  viewer.loading = true;
  viewer.error = "";
  viewer.preview = "";
  viewer.sections = [];
  viewer.head = "";
  viewer.meta = {};
  try {
    if (!LOG_ID_RE.test(id)) throw new Error("日志 ID 不合法");
    const [res, metaRes] = await Promise.all([
      fetch(logApi(id)),
      fetch(`${logApi(id)}/meta`).catch(() => null),
    ]);
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const text = await res.text();
    const meta = metaRes && metaRes.ok ? await metaRes.json().catch(() => ({})) : {};
    const lines = text.split("\n");
    viewer.meta = meta;
    viewer.lines = lines.length;
    viewer.size = new Blob([text]).size;
    viewer.sections = lines.filter((l) => /^--- .* ---$/.test(l.trim())).slice(0, 24).map((l) => l.trim());
    viewer.head = lines.slice(0, 6).join("\n").trim().split("\n").slice(0, 2).join(" | ");
    viewer.preview = text.length > 200000 ? `${text.slice(0, 200000)}\n…（已截断，完整内容请下载原始日志）` : text;
  } catch (e) {
    viewer.error = e.message || String(e);
  } finally {
    viewer.loading = false;
  }
}

function openLog(id) {
  logModalOpen.value = true;
  syncUrl(id);
  loadLogById(id);
}

function syncUrl(logId) {
  const params = new URLSearchParams();
  if (selectedCode.value !== null) params.set("vehicle", selectedCode.value);
  if (logId) params.set("log", logId);
  const query = params.toString();
  history.replaceState(null, "", query ? `?${query}` : location.pathname);
}

watch(vehicleModalOpen, (open) => {
  if (!open) {
    logModalOpen.value = false;
    selectedCode.value = null;
    syncUrl(null);
  }
});

watch(logModalOpen, (open) => {
  if (!open) syncUrl(null);
});

onMounted(() => {
  loadVehicles();
  const params = new URLSearchParams(location.search);
  const initialVehicle = params.get("vehicle");
  if (initialVehicle !== null) {
    selectedCode.value = initialVehicle.toUpperCase();
    vehicleModalOpen.value = true;
    loadLogs();
  }
  const initialLogId = params.get("log");
  if (initialLogId) {
    logModalOpen.value = true;
    loadLogById(initialLogId);
  }
});
</script>

<style>
  :root{
    --bg:#f4f6f4; --ink:#1f2933; --ink-2:#5c6773; --ink-3:#8b95a1;
    --brand-300:#818cf8; --brand-400:#6366f1; --brand-500:#4f46e5; --brand-600:#4338ca;
    --line-1:rgba(31,41,51,.07); --line-2:rgba(31,41,51,.12);
    --brand-gradient:linear-gradient(to right,#6366f1,#3b82f6,#8b5cf6);
    --radius:1.75rem; --radius-sm:1rem;
    --font:-apple-system,BlinkMacSystemFont,"SF Pro Display","SF Pro Text","PingFang SC",
      "Hiragino Sans GB","Microsoft YaHei","Noto Sans SC",sans-serif;
    --mono:ui-monospace,SFMono-Regular,Menlo,Monaco,Consolas,"Liberation Mono",monospace;
  }
  *,*::before,*::after{box-sizing:border-box}
  html{scroll-behavior:smooth;-webkit-text-size-adjust:100%}
  body{margin:0;background:var(--bg);color:var(--ink);font-family:var(--font);font-size:16px;line-height:1.5;
    -webkit-font-smoothing:antialiased;-moz-osx-font-smoothing:grayscale;overflow-x:hidden}
  body::before{content:"";position:fixed;inset:0;pointer-events:none;z-index:-1;
    background:
      radial-gradient(ellipse 70% 42% at 50% -12%,rgba(99,102,241,.12),transparent 68%),
      radial-gradient(circle at 85% 15%,rgba(16,185,129,.07),transparent 45%),
      radial-gradient(circle at 10% 30%,rgba(139,92,246,.06),transparent 45%)}
  a{color:inherit;text-decoration:none}
  button{font-family:inherit}
  h1,h2,h3,p{margin:0}
  code{font-family:var(--mono);font-size:.86em;background:rgba(31,41,51,.05);border:1px solid var(--line-1);
    border-radius:6px;padding:1px 6px;color:var(--brand-600)}
  .mono{font-family:var(--mono);font-size:.78em}
  .container{width:100%;max-width:1320px;margin:0 auto;padding:0 2rem}

  /* header */
  .site-header{position:sticky;top:0;z-index:50;background:rgba(244,246,244,.82);
    backdrop-filter:blur(18px);-webkit-backdrop-filter:blur(18px);border-bottom:1px solid var(--line-1)}
  .header-inner{display:flex;align-items:center;justify-content:space-between;height:64px;gap:1rem;
    max-width:1320px;margin:0 auto;padding:0 2rem}
  .logo{display:inline-flex;align-items:center;gap:.65rem;font-size:1.125rem;font-weight:600;letter-spacing:-.01em}
  .logo-mark{display:inline-flex;align-items:center;justify-content:center;width:28px;height:28px;border-radius:8px;
    background:var(--brand-gradient);color:#fff;font-size:.9rem;font-weight:700}
  .logo-sub{color:var(--ink-2);font-weight:400;font-size:.9rem;margin-left:.25rem}
  .badge{display:inline-flex;align-items:center;padding:.35rem .9rem;border:1px solid var(--line-2);
    background:rgba(255,255,255,.72);border-radius:999px;font-size:.8rem;color:var(--ink-2);
    backdrop-filter:blur(10px);-webkit-backdrop-filter:blur(10px)}

  /* hero */
  .hero{padding:5rem 0 1rem;text-align:center}
  .eyebrow{font-size:.72rem;font-weight:600;letter-spacing:.18em;text-transform:uppercase;color:var(--brand-400)}
  .hero h1{margin-top:1rem;font-size:clamp(2.25rem,5.5vw,3.75rem);line-height:1.1;letter-spacing:-.03em;font-weight:600}
  .grad{background:var(--brand-gradient);-webkit-background-clip:text;background-clip:text;color:transparent}
  .hero .lead{max-width:44rem;margin:1.2rem auto 0;font-size:1.02rem;line-height:1.75;color:var(--ink-2)}

  /* stats */
  .stats{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:1rem;margin-top:2rem}
  .stat-card{padding:1.1rem 1.25rem;border-radius:1.25rem;border:1px solid var(--line-2);
    background:rgba(255,255,255,.82);box-shadow:0 10px 30px rgba(31,41,51,.05)}
  .stat-k{font-size:.78rem;color:var(--ink-3);letter-spacing:.04em}
  .stat-v{margin-top:.35rem;font-size:1.9rem;font-weight:600;letter-spacing:-.02em;color:var(--ink)}
  .stat-d{margin-top:.25rem;font-size:.74rem;color:var(--ink-3)}

  /* sections */
  .section{padding:3.25rem 0;scroll-margin-top:5rem}
  .section-head{max-width:48rem;margin:0 auto 1.75rem;text-align:center}
  .section-head h2{margin-top:.65rem;font-size:clamp(1.6rem,3.2vw,2.25rem);line-height:1.18;letter-spacing:-.02em;font-weight:600}
  .section-head p{margin-top:.85rem;font-size:.95rem;line-height:1.7;color:var(--ink-2)}
  .panel{border-radius:var(--radius);border:1px solid var(--line-2);background:rgba(255,255,255,.82);
    box-shadow:0 14px 40px rgba(31,41,51,.06);
    backdrop-filter:blur(8px);-webkit-backdrop-filter:blur(8px);padding:1.5rem}

  .table-alert{margin-bottom:1rem}

  /* modal */
  .modal-card .n-card-header__main{font-weight:600;letter-spacing:-.01em}
  .modal-toolbar{display:flex;align-items:center;justify-content:space-between;gap:.75rem 1rem;flex-wrap:wrap;margin-bottom:1rem}
  .mono.code{font-weight:600;letter-spacing:.06em;color:var(--brand-600)}
  .filename{color:var(--ink-3);margin-top:3px;word-break:break-all;font-size:.72rem}
  .viewer-body{min-height:180px}
  .viewer-meta{margin-bottom:.75rem}
  .viewer-note{color:var(--ink-2);font-size:.82rem;line-height:1.8;margin-bottom:.6rem}
  .section-tag{margin:2px 4px 2px 0}
  .viewer-empty{color:var(--ink-3);font-size:.85rem;padding:1.5rem 0;text-align:center}
  .rawlog{font-family:var(--mono);font-size:.76rem;line-height:1.65;color:#334155;
    background:#f8fafc;border:1px solid var(--line-2);
    border-radius:var(--radius-sm);padding:1rem 1.1rem;margin:0;max-height:58vh;overflow:auto;
    white-space:pre-wrap;word-break:break-word}

  .site-footer{margin-top:2rem;padding:2rem 0 2.5rem;border-top:1px solid var(--line-1);
    color:var(--ink-3);font-size:.8rem;line-height:1.75}
  .site-footer .container{text-align:center}

  @media (max-width:900px){
    .stats{grid-template-columns:repeat(2,minmax(0,1fr))}
  }
  @media (max-width:640px){
    .container,.header-inner{padding-left:1.1rem;padding-right:1.1rem}
    .hero{padding-top:3.25rem}
    .section{padding:2.5rem 0}
    .panel{padding:1.15rem;border-radius:1.35rem}
    .site-header .badge{display:none}
  }
</style>
