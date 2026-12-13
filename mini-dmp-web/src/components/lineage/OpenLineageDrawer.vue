<template>
  <a-drawer
    :visible="visible"
    :width="820"
    title="OpenLineage 2-0-2 标准协议接入与导出中心"
    :footer="false"
    @cancel="emit('update:visible', false)"
  >
    <a-tabs v-model:active-key="activeTab" size="small" @change="onTabChange">
      <!-- Tab 1: OpenLineage 接入（Spark / Flink / dbt / Airflow） -->
      <a-tab-pane key="INGEST" title="外部事件接入 (Ingest)">
        <div class="ol-tip-box">
          <div style="font-weight: 600; margin-bottom: 4px">标准 Webhook 接入端点</div>
          <code class="ol-mono">POST /api/v1/governance/lineage/openlineage/events</code>
          <div class="ol-sub">
            兼容 Spark / Flink / dbt / Airflow / Trino 上报的单条或批量 OpenLineage RunEvent JSON，自动提取表级输入输出血缘与 columnLineage Facet 字段级血缘。
          </div>
        </div>

        <div class="ol-action-row">
          <a-space size="small">
            <a-button size="mini" type="outline" @click="loadSparkSample">载入 Spark/dbt 示例 RunEvent</a-button>
            <a-button type="primary" size="small" :loading="ingesting" @click="submitIngest">
              推送并解析入库
            </a-button>
          </a-space>
        </div>

        <a-textarea
          v-model="ingestJson"
          :auto-size="{ minRows: 12, maxRows: 18 }"
          class="ol-code-area"
          placeholder="粘贴标准 OpenLineage RunEvent JSON..."
        />

        <div v-if="lastIngestResult" class="ol-result-box">
          <a-space size="small" wrap>
            <a-tag color="green" size="small">接入成功</a-tag>
            <span>处理事件 {{ lastIngestResult.eventsProcessed }} 条</span>
            <span>· 写入表级/资产血缘 {{ lastIngestResult.tableEdgesIngested }} 条</span>
            <span>· 写入字段级血缘 {{ lastIngestResult.columnEdgesIngested }} 条</span>
          </a-space>
        </div>
      </a-tab-pane>

      <!-- Tab 2: OpenLineage 标准导出 -->
      <a-tab-pane key="EXPORT" title="标准协议导出 (Export)">
        <div class="ol-action-row">
          <a-space wrap size="small">
            <a-radio-group v-model="exportScope" type="button" size="small" @change="runExport">
              <a-radio value="CURRENT">当前焦点子图 ({{ focusNodeId || '未选' }})</a-radio>
              <a-radio value="FULL">全量血缘图谱</a-radio>
            </a-radio-group>
            <a-button type="primary" size="small" :loading="exporting" @click="runExport">
              生成 OpenLineage JSON
            </a-button>
            <a-button size="small" :disabled="!exportedJson" @click="copyExportedJson">
              复制 JSON
            </a-button>
            <a-button size="small" type="outline" :disabled="!exportedJson" @click="downloadExportedJson">
              下载 .json
            </a-button>
          </a-space>
        </div>

        <div v-if="exportMeta" class="ol-sub" style="margin-bottom: 8px">
          规范版本：OpenLineage {{ exportMeta.specVersion }} · 范围：{{ exportMeta.scope }} · 导出事件数：{{ exportMeta.eventCount }} 条 · 导出时间：{{ exportMeta.exportedAt }}
        </div>

        <a-textarea
          :model-value="exportedJson"
          readonly
          :auto-size="{ minRows: 14, maxRows: 22 }"
          class="ol-code-area"
          placeholder="点击「生成 OpenLineage JSON」导出标准协议载荷"
        />
      </a-tab-pane>

      <!-- Tab 3: 接收日志 -->
      <a-tab-pane key="LOGS" title="事件接收审计日志">
        <a-table
          :data="eventLogs"
          :loading="loadingLogs"
          :pagination="{ pageSize: 8 }"
          size="small"
          :bordered="{ wrapper: true }"
        >
          <template #columns>
            <a-table-column title="事件" data-index="event_type" :width="92">
              <template #cell="{ record }">
                <a-tag size="small" :color="record.event_type === 'COMPLETE' ? 'green' : 'arcoblue'">
                  {{ record.event_type }}
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="外部作业名" data-index="job_name" ellipsis tooltip />
            <a-table-column title="命名空间" data-index="job_namespace" :width="115" ellipsis tooltip />
            <a-table-column title="表边 / 字段边" :width="104">
              <template #cell="{ record }">
                {{ record.table_edges_ingested }} / {{ record.column_edges_ingested }}
              </template>
            </a-table-column>
            <a-table-column title="Run ID" data-index="run_id" :width="135" ellipsis tooltip />
            <a-table-column title="接收时间" data-index="received_at" :width="148" />
          </template>
        </a-table>
      </a-tab-pane>
    </a-tabs>
  </a-drawer>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';

const props = defineProps<{
  visible: boolean;
  focusNodeId?: string;
}>();

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void;
  (e: 'ingested'): void;
}>();

const activeTab = ref<'INGEST' | 'EXPORT' | 'LOGS'>('INGEST');
const ingesting = ref(false);
const exporting = ref(false);
const loadingLogs = ref(false);

const ingestJson = ref('');
const lastIngestResult = ref<any>(null);
const exportScope = ref<'CURRENT' | 'FULL'>('CURRENT');
const exportedJson = ref('');
const exportMeta = ref<any>(null);
const eventLogs = ref<any[]>([]);

function loadSparkSample() {
  const sample = {
    eventType: 'COMPLETE',
    eventTime: new Date().toISOString(),
    producer: 'spark-openlineage-listener/1.20.0',
    run: { runId: `spark-run-${Date.now()}` },
    job: {
      namespace: 'spark-prod',
      name: 'etl_dws_region_gmv_spark',
      facets: {
        sql: {
          query: 'SELECT store_id, SUM(pay_amt) AS region_gmv FROM dwd.dwd_trade_order_detail GROUP BY store_id',
        },
      },
    },
    inputs: [
      { namespace: 'hive://prod', name: 'dwd.dwd_trade_order_detail' },
    ],
    outputs: [
      {
        namespace: 'hive://prod',
        name: 'dws.dws_region_gmv_spark',
        facets: {
          columnLineage: {
            fields: {
              region_gmv: {
                inputFields: [
                  {
                    namespace: 'hive://prod',
                    name: 'dwd.dwd_trade_order_detail',
                    field: 'pay_amt',
                    transformationType: 'DIRECT',
                    transformationSubtype: 'AGGREGATION',
                    transformationDescription: 'SUM(pay_amt)',
                  },
                ],
              },
            },
          },
        },
      },
    ],
  };
  ingestJson.value = JSON.stringify(sample, null, 2);
}

watch(
  () => props.visible,
  async (v) => {
    if (!v) return;
    if (!ingestJson.value) loadSparkSample();
    if (activeTab.value === 'EXPORT') await runExport();
    else if (activeTab.value === 'LOGS') await loadLogs();
  }
);

async function submitIngest() {
  if (!ingestJson.value.trim()) {
    Message.warning('请先输入 OpenLineage RunEvent JSON');
    return;
  }
  let parsed: any;
  try {
    parsed = JSON.parse(ingestJson.value);
  } catch (e: any) {
    Message.error(`JSON 格式错误：${e.message}`);
    return;
  }
  ingesting.value = true;
  try {
    const res = await dmpApi.ingestOpenLineageEvents(parsed);
    lastIngestResult.value = res;
    Message.success(`OpenLineage 接入成功：写入 ${res.tableEdgesIngested} 条表血缘、${res.columnEdgesIngested} 条字段血缘`);
    emit('ingested');
    await loadLogs();
  } catch (e: any) {
    Message.error(e.message || 'OpenLineage 事件接入失败');
  } finally {
    ingesting.value = false;
  }
}

async function runExport() {
  exporting.value = true;
  try {
    const targetNode = exportScope.value === 'CURRENT' ? props.focusNodeId : undefined;
    const res = await dmpApi.exportOpenLineageEvents(targetNode, 'BOTH', 5);
    exportMeta.value = res;
    exportedJson.value = JSON.stringify(res, null, 2);
  } catch (e: any) {
    Message.error(e.message || '导出 OpenLineage 失败');
  } finally {
    exporting.value = false;
  }
}

async function copyExportedJson() {
  try {
    await navigator.clipboard.writeText(exportedJson.value);
    Message.success('已复制 OpenLineage JSON 到剪贴板');
  } catch {
    Message.warning('复制失败，请手动全选复制');
  }
}

function downloadExportedJson() {
  const blob = new Blob([exportedJson.value], { type: 'application/json;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `openlineage-export-${Date.now()}.json`;
  a.click();
  URL.revokeObjectURL(url);
}

async function loadLogs() {
  loadingLogs.value = true;
  try {
    const res = await dmpApi.listOpenLineageLogs(30);
    eventLogs.value = res.items || [];
  } catch {
    // ignore
  } finally {
    loadingLogs.value = false;
  }
}

async function onTabChange(key: string | number) {
  if (key === 'EXPORT' && !exportedJson.value) await runExport();
  else if (key === 'LOGS') await loadLogs();
}
</script>

<style scoped>
.ol-tip-box {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 10px;
}
.ol-action-row {
  margin-bottom: 10px;
}
.ol-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
  color: #165dff;
}
.ol-sub {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  margin-top: 4px;
}
.ol-code-area :deep(textarea) {
  font-family: ui-monospace, monospace;
  font-size: 11.5px;
  line-height: 1.5;
}
.ol-result-box {
  margin-top: 10px;
  padding: 8px 12px;
  border-radius: 8px;
  border: 1px solid rgba(0, 180, 42, 0.35);
  background: rgba(0, 180, 42, 0.06);
  font-size: 12px;
}
</style>
