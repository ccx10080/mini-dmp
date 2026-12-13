<template>
  <div>
    <!-- 模式 1：数据看板 -->
    <template v-if="currentMode === 'dashboard'">
      <div class="dmp-card apps-toolbar">
        <div style="font-size: 13px; color: var(--dmp-text-secondary)">
          已沉淀 <b>{{ apps.length }}</b> 个分析看板卡片，支持实时刷新、下钻多维分析与一键跳转数据服务发布 REST API
        </div>
          <a-space>
            <a-button size="small" :loading="refreshingAll" @click="refreshAllApps">刷新全部数据</a-button>
            <a-button type="primary" size="small" @click="emit('navigate', 'adhoc')">
              + 去自助分析新建分析
            </a-button>
          </a-space>
        </div>

        <a-row :gutter="16">
          <a-col v-for="app in apps" :key="app.id" :span="12" style="margin-bottom: 16px">
            <div class="dmp-card app-card">
              <div class="app-card-head">
                <div>
                  <div class="app-card-title">{{ app.name }}</div>
                  <div class="app-card-desc">{{ app.description }}</div>
                </div>
                <a-space size="mini">
                  <a-tag v-if="app.publishMode === 'PUBLISHED'" size="small" color="green" bordered>已发布报表</a-tag>
                  <a-tag v-else size="small" bordered>草稿</a-tag>
                  <a-tag size="small" color="arcoblue" bordered>{{ chartTypeLabel(app.chartType) }}</a-tag>
                  <a-tag v-if="cardState[app.id]?.meta" size="small" color="cyan" bordered>
                    {{ cardState[app.id].meta.durationMs }}ms
                  </a-tag>
                </a-space>
              </div>

              <div class="app-card-body">
                <a-spin :loading="cardState[app.id]?.loading" style="width: 100%; min-height: 150px">
                  <div v-if="cardState[app.id]?.error" class="app-error">
                    {{ cardState[app.id].error }}
                  </div>

                  <!-- 预览形态 1：微型透视表 -->
                  <div v-else-if="app.chartType === 'pivot' && getMiniPivot(app)">
                    <table class="mini-pivot">
                      <thead>
                        <tr>
                          <th>{{ app.rowDims.join('/') }}</th>
                          <th v-for="ck in getMiniPivot(app)!.cols" :key="ck">{{ ck }}</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr v-for="rk in getMiniPivot(app)!.rows" :key="rk">
                          <td class="rk">{{ rk }}</td>
                          <td v-for="ck in getMiniPivot(app)!.cols" :key="ck">
                            {{ formatNum(getMiniPivot(app)!.matrix[rk]?.[ck]) }}
                          </td>
                        </tr>
                      </tbody>
                    </table>
                  </div>

                  <!-- 预览形态 2：微型折线趋势图 -->
                  <div v-else-if="app.chartType === 'line' && getMiniBars(app).length">
                    <svg viewBox="0 0 440 140" class="mini-line-svg" preserveAspectRatio="none">
                      <path :d="getMiniLinePath(app)" fill="none" stroke="#165dff" stroke-width="2.2" />
                      <circle
                        v-for="(pt, i) in getMiniLinePts(app)"
                        :key="i"
                        :cx="pt.x"
                        :cy="pt.y"
                        r="3"
                        fill="#165dff"
                      >
                        <title>{{ pt.label }}: {{ formatNum(pt.raw) }}</title>
                      </circle>
                    </svg>
                    <div class="mini-line-foot">
                      <span>{{ getMiniBars(app)[0]?.label }}</span>
                      <span>指标：{{ app.metrics[0] }}</span>
                      <span>{{ getMiniBars(app)[getMiniBars(app).length - 1]?.label }}</span>
                    </div>
                  </div>

                  <!-- 预览形态 3：微型条形对比图 -->
                  <div v-else-if="getMiniBars(app).length" class="mini-bars">
                    <div v-for="(b, idx) in getMiniBars(app).slice(0, 6)" :key="idx" class="mini-bar-item">
                      <span class="lbl" :title="b.label">{{ b.label }}</span>
                      <div class="trk"><div class="fl" :style="{ width: `${b.pct}%` }" /></div>
                      <span class="val">{{ formatNum(b.raw) }}</span>
                    </div>
                  </div>

                  <a-empty v-else description="暂无数据" />
                </a-spin>
              </div>

              <div class="app-card-foot">
                <a-space size="mini">
                  <a-tag size="small" bordered>{{ app.modelCode }}</a-tag>
                  <a-tag v-if="cardState[app.id]?.meta?.hitPreAgg" size="small" color="purple" bordered>
                    DWS 加速
                  </a-tag>
                </a-space>
                <a-space size="mini">
                  <a-button v-if="app.publishMode === 'PUBLISHED' && app.shortCode" size="mini" type="text" @click="copyPublishedReportUrl(app)">复制报表链接</a-button>
                  <a-button size="mini" type="text" @click="openApiForApp(app)">API 调用</a-button>
                  <a-button size="mini" type="text" @click="emit('open-adhoc', app)">{{ app.publishMode === 'PUBLISHED' ? '打开报表' : '下钻分析' }}</a-button>
                  <a-button v-if="!app.builtin" size="mini" type="text" status="danger" @click="removeApp(app.id)">删除</a-button>
                </a-space>
              </div>
            </div>
          </a-col>
        </a-row>
    </template>

    <!-- 模式 2：数据服务 API 网关 -->
    <template v-else>
      <div class="dmp-card">
          <div style="display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px">
            <a-space>
              <span style="font-size: 12.5px; color: var(--dmp-text-secondary)">选择已发布应用生成 API：</span>
              <a-select v-model="selectedApiAppId" size="small" style="width: 260px">
                <a-option v-for="app in apps" :key="app.id" :value="app.id">{{ app.name }}</a-option>
              </a-select>
              <a-radio-group v-model="apiSnippetLang" type="button" size="mini">
                <a-radio value="curl">cURL</a-radio>
                <a-radio value="json">JSON Body</a-radio>
                <a-radio value="python">Python</a-radio>
              </a-radio-group>
            </a-space>
            <a-space>
              <a-button size="small" @click="copySnippet">复制代码</a-button>
              <a-button type="primary" size="small" :loading="apiTesting" @click="testDataApi">
                在线调试 API
              </a-button>
            </a-space>
          </div>

          <a-alert type="info" style="margin-bottom: 12px">
            语义数据服务支持标准 JSON 查询（<code>POST /api/v1/metrics/query</code>）与零堆积流式 CSV/NDJSON 导出（<code>POST /api/v1/metrics/query/stream?format=csv</code>），可直接对接第三方 BI、报表或业务微服务。
          </a-alert>

          <div class="dmp-code-block" style="margin-bottom: 14px">{{ apiSnippet }}</div>

          <div v-if="apiTestResult">
            <div style="font-size: 12.5px; font-weight: 600; margin-bottom: 8px">
              在线调试响应（耗时 {{ apiTestResult.meta?.durationMs }} ms · {{ apiTestResult.meta?.rowCount }} 行）
            </div>
            <div class="dmp-code-block" style="max-height: 260px; overflow: auto">
              {{ JSON.stringify(apiTestResult, null, 2) }}
            </div>
          </div>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import {
  buildMetricQueryPayload,
  deleteDataAppRemote,
  loadDataApps,
  loadDataAppsRemote,
  type SavedDataApp,
} from '../utils/dataAppsStore';

const props = defineProps<{
  mode?: 'dashboard' | 'api';
  initialApiAppId?: string;
}>();

const emit = defineEmits<{
  (e: 'navigate', menu: string): void;
  (e: 'open-adhoc', app: SavedDataApp): void;
  (e: 'open-api', appId: string): void;
}>();

const currentMode = computed(() => props.mode || 'dashboard');
const apps = ref<SavedDataApp[]>(loadDataApps());
const refreshingAll = ref(false);
const cardState = reactive<Record<string, { loading: boolean; rows: any[]; meta: any; error?: string }>>({});

const selectedApiAppId = ref(props.initialApiAppId || apps.value[0]?.id || '');
const apiSnippetLang = ref<'curl' | 'json' | 'python'>('curl');
const apiTesting = ref(false);
const apiTestResult = ref<any>(null);

function chartTypeLabel(t: string) {
  return ({ pivot: '交叉透视', bar: '柱状对比', line: '趋势折线', table: '明细报表' } as Record<string, string>)[t] || t;
}

function formatNum(v: any): string {
  if (v === undefined || v === null || Number.isNaN(Number(v))) return '-';
  const num = Number(v);
  return Number.isInteger(num) ? num.toLocaleString() : num.toLocaleString(undefined, { maximumFractionDigits: 2 });
}

async function runCard(app: SavedDataApp) {
  cardState[app.id] = { loading: true, rows: [], meta: null };
  try {
    const res = await dmpApi.queryMetrics(buildMetricQueryPayload(app));
    cardState[app.id] = { loading: false, rows: res.rows || [], meta: res.meta };
  } catch (e: any) {
    cardState[app.id] = { loading: false, rows: [], meta: null, error: e.message || '加载失败' };
  }
}

async function refreshAllApps() {
  refreshingAll.value = true;
  apps.value = await loadDataAppsRemote(dmpApi);
  await Promise.all(apps.value.map((a) => runCard(a)));
  refreshingAll.value = false;
}

function getMiniPivot(app: SavedDataApp) {
  const rows = cardState[app.id]?.rows || [];
  if (!rows.length || !app.rowDims.length || !app.colDims.length) return null;
  const metricKey = app.metrics[0];
  const rSet = new Set<string>();
  const cSet = new Set<string>();
  const matrix: Record<string, Record<string, number>> = {};
  for (const r of rows) {
    const rk = app.rowDims.map((d) => String(r[d] ?? '')).join('/');
    const ck = app.colDims.map((d) => String(r[d] ?? '')).join('/');
    rSet.add(rk);
    cSet.add(ck);
    if (!matrix[rk]) matrix[rk] = {};
    matrix[rk][ck] = (matrix[rk][ck] || 0) + Number(r[metricKey] || 0);
  }
  return { rows: Array.from(rSet).slice(0, 5), cols: Array.from(cSet).slice(0, 4), matrix };
}

function getMiniBars(app: SavedDataApp) {
  const rows = cardState[app.id]?.rows || [];
  if (!rows.length) return [];
  const metricKey = app.metrics[0];
  const dims = [...app.rowDims, ...app.colDims];
  const sliced = rows.slice(0, 12);
  const maxVal = Math.max(...sliced.map((r) => Math.abs(Number(r[metricKey] || 0))), 1);
  return sliced.map((r, i) => {
    const raw = Number(r[metricKey] || 0);
    return {
      label: dims.length ? dims.map((d) => String(r[d] ?? '')).join(' · ') : `#${i + 1}`,
      raw,
      pct: Math.max(4, Math.round((Math.abs(raw) / maxVal) * 100)),
    };
  });
}

function getMiniLinePts(app: SavedDataApp) {
  const bars = getMiniBars(app);
  if (!bars.length) return [];
  const maxV = Math.max(...bars.map((b) => b.raw), 1);
  const minV = Math.min(...bars.map((b) => b.raw), 0);
  const span = Math.max(maxV - minV, 1);
  const step = bars.length > 1 ? 400 / (bars.length - 1) : 0;
  return bars.map((b, i) => ({
    ...b,
    x: 20 + i * step,
    y: 120 - ((b.raw - minV) / span) * 96,
  }));
}

function getMiniLinePath(app: SavedDataApp) {
  const pts = getMiniLinePts(app);
  return pts.map((p, i) => `${i === 0 ? 'M' : 'L'} ${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ');
}

async function copyPublishedReportUrl(app: SavedDataApp) {
  if (!app.shortCode) return;
  const url = `${window.location.origin}${window.location.pathname}#/adhoc?r=${app.shortCode}`;
  await navigator.clipboard.writeText(url);
  Message.success(`已复制只读查询报表链接（#${app.shortCode}）`);
}

async function removeApp(id: string) {
  apps.value = await deleteDataAppRemote(dmpApi, id);
  Message.success('已删除该数据应用');
}

function openApiForApp(app: SavedDataApp) {
  selectedApiAppId.value = app.id;
  apiTestResult.value = null;
  emit('open-api', app.id);
}

watch(
  () => props.initialApiAppId,
  (id) => {
    if (id) {
      selectedApiAppId.value = id;
      apiTestResult.value = null;
    }
  }
);

const selectedApiApp = computed(() => apps.value.find((a) => a.id === selectedApiAppId.value) || apps.value[0]);

const apiSnippet = computed(() => {
  if (!selectedApiApp.value) return '';
  const payload = buildMetricQueryPayload(selectedApiApp.value);
  const jsonStr = JSON.stringify(payload, null, 2);
  const origin = window.location.origin;
  if (apiSnippetLang.value === 'json') return jsonStr;
  if (apiSnippetLang.value === 'python') {
    return `import requests\n\nresp = requests.post(\n    "${origin}/api/v1/metrics/query",\n    headers={"X-Client-Id": "data-app-${selectedApiApp.value.id}"},\n    json=${jsonStr}\n)\nprint(resp.json()["data"]["rows"])`;
  }
  return `curl -X POST "${origin}/api/v1/metrics/query" \\\n  -H "Content-Type: application/json" \\\n  -H "X-Client-Id: data-app-${selectedApiApp.value.id}" \\\n  -d '${JSON.stringify(payload)}'`;
});

async function copySnippet() {
  await navigator.clipboard.writeText(apiSnippet.value);
  Message.success('已复制到剪贴板');
}

async function testDataApi() {
  if (!selectedApiApp.value) return;
  apiTesting.value = true;
  try {
    apiTestResult.value = await dmpApi.queryMetrics(buildMetricQueryPayload(selectedApiApp.value));
    Message.success('API 调试调用成功');
  } catch (e: any) {
    Message.error(e.message || 'API 调试失败');
  } finally {
    apiTesting.value = false;
  }
}

onMounted(() => {
  refreshAllApps();
});
</script>

<style scoped>
.apps-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 18px;
  margin-bottom: 16px;
}
.app-card {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding: 16px 18px;
}
.app-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}
.app-card-title {
  font-size: 14.5px;
  font-weight: 600;
  color: var(--dmp-text);
}
.app-card-desc {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  margin-top: 3px;
}
.app-card-body {
  flex: 1;
  min-height: 155px;
  display: flex;
  flex-direction: column;
  justify-content: center;
}
.app-card-foot {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.app-error {
  color: #f53f3f;
  font-size: 12px;
}
.mini-pivot {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
  font-variant-numeric: tabular-nums;
}
.mini-pivot th,
.mini-pivot td {
  padding: 5px 8px;
  border-bottom: 1px solid var(--dmp-border);
  text-align: right;
}
.mini-pivot th {
  background: var(--dmp-surface-subtle);
  font-weight: 600;
}
.mini-pivot th:first-child,
.mini-pivot td.rk {
  text-align: left;
  font-weight: 600;
}
.mini-bars {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.mini-bar-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}
.mini-bar-item .lbl {
  width: 92px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--dmp-text-secondary);
}
.mini-bar-item .trk {
  flex: 1;
  height: 12px;
  border-radius: 5px;
  background: var(--dmp-surface-subtle);
  overflow: hidden;
}
.mini-bar-item .fl {
  height: 100%;
  border-radius: 5px;
  background: linear-gradient(90deg, #165dff, #0fc6c2);
}
.mini-bar-item .val {
  width: 72px;
  text-align: right;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.mini-line-svg {
  width: 100%;
  height: 135px;
  display: block;
}
.mini-line-foot {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}
</style>
