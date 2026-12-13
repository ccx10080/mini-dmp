<template>
  <div class="audit-wm-panel">
    <div style="margin: 8px 0 12px">
      <a-radio-group v-model="subView" type="button" size="small">
        <a-radio value="AUDIT">敏感数据访问审计与风险预警</a-radio>
        <a-radio value="WATERMARK">零宽数字水印嵌入与泄密溯源</a-radio>
      </a-radio-group>
    </div>

    <!-- 子视图 1: 敏感数据访问审计中心 -->
    <div v-if="subView === 'AUDIT'">
      <div class="aw-summary-strip">
        <div class="aw-stats">
          <span class="aw-title">近 7 天敏感访问审计态势</span>
          <a-tag color="arcoblue" bordered size="small">审计事件: {{ dashboard.totalEvents }}</a-tag>
          <a-tag :color="dashboard.highRiskEvents > 0 ? 'red' : 'green'" bordered size="small">
            高危/严重风险: {{ dashboard.highRiskEvents }}
          </a-tag>
          <a-tag :color="dashboard.alertsTriggered > 0 ? 'orangered' : 'gray'" bordered size="small">
            已触发告警: {{ dashboard.alertsTriggered }}
          </a-tag>
          <a-tag color="purple" bordered size="small">访问主体: {{ dashboard.uniqueUsers }} 人</a-tag>
          <span class="aw-sub">累计返回行数：<strong>{{ dashboard.totalRowsAccessed }}</strong></span>
        </div>
        <a-space size="mini">
          <a-button size="mini" status="warning" :loading="simulating" @click="triggerRiskSim">
            模拟高危导出风险演练
          </a-button>
          <a-button size="mini" :loading="loading" @click="loadAudit">刷新</a-button>
        </a-space>
      </div>

      <div class="aw-toolbar">
        <a-space wrap size="small">
          <a-select v-model="auditFilter.riskLevel" size="small" style="width: 120px" @change="loadAudit">
            <a-option value="ALL">全部风险</a-option>
            <a-option value="CRITICAL">CRITICAL 严重</a-option>
            <a-option value="HIGH">HIGH 高危</a-option>
            <a-option value="MEDIUM">MEDIUM 中危</a-option>
            <a-option value="LOW">LOW 常规</a-option>
          </a-select>
          <a-select v-model="auditFilter.channel" size="small" style="width: 135px" @change="loadAudit">
            <a-option value="ALL">全部访问通道</a-option>
            <a-option value="ADHOC_SQL">ADHOC_SQL</a-option>
            <a-option value="SANDBOX_SQL">SANDBOX_SQL</a-option>
            <a-option value="EXPORT">EXPORT</a-option>
            <a-option value="SEMANTIC">SEMANTIC</a-option>
          </a-select>
          <a-input
            v-model="auditFilter.userId"
            size="small"
            allow-clear
            style="width: 165px"
            placeholder="按访问用户过滤"
            @press-enter="loadAudit"
          />
          <a-button size="small" @click="loadAudit">查询</a-button>
        </a-space>
      </div>

      <a-table
        :data="auditLogs"
        :loading="loading"
        :pagination="{ pageSize: 8 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="风险级别" :width="96" align="center">
            <template #cell="{ record }">
              <a-tag :color="riskColor(record.risk_level)" size="small">{{ record.risk_level }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="用户 / 角色" :width="160">
            <template #cell="{ record }">
              <div class="aw-mono" style="font-weight: 600">{{ record.user_id }}</div>
              <div class="aw-sub">{{ record.roles || '-' }}</div>
            </template>
          </a-table-column>
          <a-table-column title="通道 / 资产" :width="190">
            <template #cell="{ record }">
              <a-tag size="small" color="cyan">{{ record.channel }}</a-tag>
              <div class="aw-mono aw-sub" style="margin-top: 2px">
                {{ record.target_resource || record.datasource_code || '-' }}
              </div>
            </template>
          </a-table-column>
          <a-table-column title="行数 / 脱敏列" :width="165">
            <template #cell="{ record }">
              <div>返回 <strong>{{ record.row_count }}</strong> 行</div>
              <div class="aw-sub aw-mono">{{ record.masked_columns || '无脱敏列' }}</div>
            </template>
          </a-table-column>
          <a-table-column title="风险判定依据与 SQL 摘要">
            <template #cell="{ record }">
              <div style="font-size: 12px">{{ record.risk_reasons }}</div>
              <div class="aw-sub aw-mono">{{ record.sql_snippet }}</div>
            </template>
          </a-table-column>
          <a-table-column title="告警" :width="80" align="center">
            <template #cell="{ record }">
              <a-tag v-if="record.alert_sent" color="orangered" size="small">已推送</a-tag>
              <span v-else class="aw-sub">-</span>
            </template>
          </a-table-column>
          <a-table-column title="时间" data-index="created_at" :width="160" />
        </template>
      </a-table>
    </div>

    <!-- 子视图 2: 零宽数字水印嵌入与泄密溯源 -->
    <div v-else>
      <a-row :gutter="14">
        <a-col :span="12">
          <div class="aw-card">
            <div class="aw-card-head">
              <span>隐形零宽水印嵌入（Zero-Width + CRC8）</span>
              <a-tag color="arcoblue" size="small">肉眼不可见 · 复制粘贴留存</a-tag>
            </div>
            <a-form :model="wmEmbedForm" layout="vertical" size="small">
              <a-row :gutter="10">
                <a-col :span="8">
                  <a-form-item label="责任用户 ID">
                    <a-input v-model="wmEmbedForm.userId" placeholder="alice_wang" />
                  </a-form-item>
                </a-col>
                <a-col :span="8">
                  <a-form-item label="业务角色">
                    <a-input v-model="wmEmbedForm.roleCode" placeholder="regional_manager" />
                  </a-form-item>
                </a-col>
                <a-col :span="8">
                  <a-form-item label="数据资产">
                    <a-input v-model="wmEmbedForm.resourceName" placeholder="dws_trade_order_1d" />
                  </a-form-item>
                </a-col>
              </a-row>
              <a-form-item label="待加水印的业务数据 / 导出文本">
                <a-textarea
                  v-model="wmEmbedForm.text"
                  :auto-size="{ minRows: 3, maxRows: 5 }"
                  placeholder="输入任意报表摘要、CSV 片段或经营数据文本"
                />
              </a-form-item>
              <a-space>
                <a-button type="primary" size="small" :loading="wmLoading" @click="doEmbedWatermark">
                  嵌入隐形数字水印
                </a-button>
                <a-button
                  v-if="wmEmbedResult"
                  size="small"
                  type="outline"
                  @click="copyAndSendToTrace"
                >
                  一键填入右侧溯源框测试
                </a-button>
              </a-space>
            </a-form>

            <div v-if="wmEmbedResult" class="aw-result-box">
              <div class="aw-result-meta">
                <span>追踪号：<strong class="aw-mono">{{ wmEmbedResult.traceId }}</strong></span>
                <a-tag color="green" size="small">
                  隐藏零宽字符：{{ wmEmbedResult.invisibleCharCount }} 个
                </a-tag>
              </div>
              <div class="aw-sub aw-mono" style="margin: 4px 0">载荷：{{ wmEmbedResult.payload }}</div>
              <a-textarea
                :model-value="wmEmbedResult.watermarkedText"
                :auto-size="{ minRows: 2, maxRows: 4 }"
                readonly
              />
            </div>
          </div>
        </a-col>

        <a-col :span="12">
          <div class="aw-card">
            <div class="aw-card-head">
              <span>疑似外泄文本水印溯源</span>
              <a-tag color="orangered" size="small">CRC8 完整性校验</a-tag>
            </div>
            <a-form :model="wmTraceForm" layout="vertical" size="small">
              <a-form-item label="粘贴疑似外泄文本片段（即使夹杂前后聊天文字也可识别）">
                <a-textarea
                  v-model="wmTraceForm.leakedText"
                  :auto-size="{ minRows: 4, maxRows: 6 }"
                  placeholder="将微信/飞书/Excel 中发现的外泄文本直接粘贴到此处"
                />
              </a-form-item>
              <a-button type="primary" status="danger" size="small" :loading="wmLoading" @click="doTraceWatermark">
                提取水印并定位泄密源头
              </a-button>
            </a-form>

            <div v-if="wmTraceResult" class="aw-result-box">
              <div v-if="wmTraceResult.detected">
                <a-tag color="red" size="small" style="margin-bottom: 8px">
                  溯源命中 · 追踪凭证 {{ wmTraceResult.traceId }}
                </a-tag>
                <div class="aw-trace-grid">
                  <div><span class="aw-sub">责任用户：</span><strong>{{ wmTraceResult.parsed?.uid }}</strong></div>
                  <div><span class="aw-sub">使用角色：</span><strong>{{ wmTraceResult.parsed?.role }}</strong></div>
                  <div><span class="aw-sub">来源资产：</span><strong class="aw-mono">{{ wmTraceResult.parsed?.res }}</strong></div>
                  <div><span class="aw-sub">签发时间：</span><strong class="aw-mono">{{ wmTraceResult.parsed?.ts }}</strong></div>
                </div>
                <div v-if="wmTraceResult.issuanceRecord" class="aw-sub" style="margin-top: 6px">
                  已关联服务端签发存证记录（ID #{{ wmTraceResult.issuanceRecord.id }}，算法 {{ wmTraceResult.issuanceRecord.codec_name }}）
                </div>
              </div>
              <div v-else class="aw-sub">
                {{ wmTraceResult.message || '未检测到有效数字水印' }}
              </div>
            </div>
          </div>
        </a-col>
      </a-row>

      <!-- 最近水印签发存证 -->
      <div class="aw-card" style="margin-top: 12px">
        <div class="aw-card-head">
          <span>数字水印签发存证记录</span>
          <a-button size="mini" @click="loadWatermarkLogs">刷新</a-button>
        </div>
        <a-table
          :data="wmLogs"
          :pagination="{ pageSize: 5 }"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
        >
          <template #columns>
            <a-table-column title="追踪 ID" data-index="trace_id" :width="130">
              <template #cell="{ record }"><span class="aw-mono">{{ record.trace_id }}</span></template>
            </a-table-column>
            <a-table-column title="责任人" data-index="user_id" :width="115" />
            <a-table-column title="角色" data-index="role_code" :width="135" />
            <a-table-column title="来源资产" data-index="resource_name" :width="180" />
            <a-table-column title="原文摘要" data-index="sample_preview" />
            <a-table-column title="签发时间" data-index="created_at" :width="160" />
          </template>
        </a-table>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const subView = ref<'AUDIT' | 'WATERMARK'>('AUDIT');
const loading = ref(false);
const simulating = ref(false);
const wmLoading = ref(false);

const dashboard = reactive({
  totalEvents: 0,
  highRiskEvents: 0,
  alertsTriggered: 0,
  uniqueUsers: 0,
  totalRowsAccessed: 0,
});
const auditLogs = ref<any[]>([]);
const auditFilter = reactive({
  riskLevel: 'ALL',
  channel: 'ALL',
  userId: '',
});

const wmEmbedForm = reactive({
  userId: 'alice_wang',
  roleCode: 'regional_manager',
  resourceName: 'dws.dws_trade_order_1d',
  text: '2026Q4 华东大区核心客户经营复盘：上海静安旗舰店 GMV 1280 万元（内部机密）',
});
const wmEmbedResult = ref<any>(null);
const wmTraceForm = reactive({ leakedText: '' });
const wmTraceResult = ref<any>(null);
const wmLogs = ref<any[]>([]);

function riskColor(lvl: string) {
  if (lvl === 'CRITICAL') return 'red';
  if (lvl === 'HIGH') return 'orangered';
  if (lvl === 'MEDIUM') return 'gold';
  return 'green';
}

async function loadAudit() {
  loading.value = true;
  try {
    const [dash, logs] = await Promise.all([
      dmpApi.getSecurityAuditDashboard(7),
      dmpApi.listSecurityAuditLogs({
        riskLevel: auditFilter.riskLevel,
        channel: auditFilter.channel,
        userId: auditFilter.userId || undefined,
        limit: 50,
      }),
    ]);
    Object.assign(dashboard, dash);
    auditLogs.value = logs.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载安全审计数据失败');
  } finally {
    loading.value = false;
  }
}

async function triggerRiskSim() {
  simulating.value = true;
  try {
    const res = await dmpApi.simulateSecurityRisk({
      userId: 'mallory_ops',
      roleCode: 'analyst',
      channel: 'EXPORT',
      targetResource: 'ods.customer_info',
      rowCount: 2500,
    });
    Message.warning(`已触发 ${res.risk_level} 级安全审计事件` + (res.alert_sent ? '，并自动推送运维告警通道' : ''));
    await loadAudit();
  } catch (e: any) {
    Message.error(e.message || '风险演练失败');
  } finally {
    simulating.value = false;
  }
}

async function doEmbedWatermark() {
  if (!wmEmbedForm.text.trim()) {
    Message.warning('请输入待加水印的文本内容');
    return;
  }
  wmLoading.value = true;
  try {
    wmEmbedResult.value = await dmpApi.embedSecurityWatermark({ ...wmEmbedForm });
    Message.success(`隐形水印已嵌入（追踪号 ${wmEmbedResult.value.traceId}）`);
    await loadWatermarkLogs();
  } catch (e: any) {
    Message.error(e.message || '嵌入水印失败');
  } finally {
    wmLoading.value = false;
  }
}

function copyAndSendToTrace() {
  if (!wmEmbedResult.value) return;
  wmTraceForm.leakedText = `【疑似外泄群聊转发】${wmEmbedResult.value.watermarkedText} —— 请查收`;
  doTraceWatermark();
}

async function doTraceWatermark() {
  if (!wmTraceForm.leakedText.trim()) {
    Message.warning('请粘贴疑似外泄文本片段');
    return;
  }
  wmLoading.value = true;
  try {
    wmTraceResult.value = await dmpApi.traceSecurityWatermark(wmTraceForm.leakedText);
    if (wmTraceResult.value.detected) {
      Message.success(`溯源命中责任人：${wmTraceResult.value.parsed?.uid || wmTraceResult.value.traceId}`);
    } else {
      Message.info('未在文本中检测到有效零宽水印');
    }
  } catch (e: any) {
    Message.error(e.message || '水印溯源失败');
  } finally {
    wmLoading.value = false;
  }
}

async function loadWatermarkLogs() {
  try {
    const res = await dmpApi.listSecurityWatermarkLogs(20);
    wmLogs.value = res.items || [];
  } catch {
  }
}

onMounted(() => {
  loadAudit();
  loadWatermarkLogs();
});
</script>

<style scoped>
.aw-summary-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  margin-bottom: 12px;
  border-radius: 10px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}
.aw-stats {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.aw-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text);
}
.aw-toolbar {
  margin-bottom: 12px;
}
.aw-card {
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  padding: 12px 14px;
  background: var(--dmp-surface);
}
.aw-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 10px;
}
.aw-result-box {
  margin-top: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px dashed var(--dmp-border);
}
.aw-result-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
}
.aw-trace-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px 12px;
  font-size: 12px;
}
.aw-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.aw-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
</style>
