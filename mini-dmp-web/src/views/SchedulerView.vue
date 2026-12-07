<template>
  <a-tabs v-model:active-key="activeTab" type="rounded" @change="onTabChange">
    <a-tab-pane key="jobs" title="定时任务 & 执行日志">
      <a-space direction="vertical" fill size="large">
        <!-- 定时任务列表 -->
        <div class="dmp-card">
          <div class="dmp-page-header" style="margin-bottom: 10px">
            <div class="dmp-section-title" style="margin: 0">
              <icon-schedule style="color: var(--dmp-accent)" />
              已上线定时调度（运行态总控）
            </div>
            <a-space>
              <a-button size="small" @click="loadAll">刷新</a-button>
              <a-button type="primary" size="small" @click="emit('navigate', 'workbench')">去数据开发编排</a-button>
            </a-space>
          </div>
          <div style="font-size: 12px; color: var(--dmp-text-secondary); margin-bottom: 12px">
            定时任务由「数据开发」与「数据同步」配置 Cron 并发布后自动同步至此，本页专注运行态触发、补数、告警与集群监控。
          </div>

          <a-table :data="jobs" :loading="loading" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="任务名称" data-index="jobName" />
              <a-table-column title="类型" data-index="jobType" :width="130">
                <template #cell="{ record }">
                  <a-tag :color="typeColor(record.jobType)" bordered>{{ record.jobType }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="Cron 表达式" data-index="cronExpression" :width="140" />
              <a-table-column title="状态" data-index="status" :width="100">
                <template #cell="{ record }">
                  <a-tag :color="record.status === 'PAUSED' ? 'orange' : 'green'" bordered>
                    {{ record.status === 'PAUSED' ? '已暂停' : '运行中' }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="目标对象" data-index="targetRef" />
              <a-table-column title="下次执行时间" data-index="nextFireTime" :width="180">
                <template #cell="{ record }">{{ formatTime(record.nextFireTime) }}</template>
              </a-table-column>
              <a-table-column title="操作" :width="240">
                <template #cell="{ record }">
                  <a-space>
                    <a-button size="mini" type="primary" @click="triggerNow(record.jobName)">立即执行</a-button>
                    <a-button v-if="record.status !== 'PAUSED'" size="mini" @click="pause(record.jobName)">暂停</a-button>
                    <a-button v-else size="mini" status="success" @click="resume(record.jobName)">恢复</a-button>
                    <a-popconfirm content="确认删除该调度任务？" @ok="remove(record.jobName)">
                      <a-button size="mini" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>

        <!-- 执行历史日志 -->
        <div class="dmp-card">
          <div class="dmp-section-title">
            <icon-history style="color: var(--dmp-accent-2)" />
            调度执行日志
          </div>
          <a-table :data="logs" :pagination="{ pageSize: 10 }" size="small" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="任务名" data-index="job_name" />
              <a-table-column title="类型" data-index="job_type" :width="125" />
              <a-table-column title="触发方式" data-index="trigger_type" :width="95" />
              <a-table-column title="状态" data-index="status" :width="95">
                <template #cell="{ record }">
                  <a-tag :color="record.status === 'SUCCESS' ? 'green' : 'red'" bordered>{{ record.status }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="耗时(ms)" data-index="duration_ms" :width="95" />
              <a-table-column title="执行结果" data-index="message" />
              <a-table-column title="完成时间" data-index="finished_at" :width="180" />
            </template>
          </a-table>
        </div>
      </a-space>
    </a-tab-pane>

    <a-tab-pane key="cluster" title="集群节点监控 & 负载保护">
      <a-space direction="vertical" fill size="large">
        <!-- 集群概览 KPI -->
        <a-row :gutter="16">
          <a-col :span="6">
            <div class="dmp-kpi-card">
              <div>
                <div class="dmp-kpi-label">健康节点 / 总节点</div>
                <div class="dmp-kpi-value">{{ cluster.healthyNodes }} / {{ cluster.totalNodes }}</div>
              </div>
              <div class="dmp-kpi-icon" style="background: rgba(0, 180, 42, 0.1); color: #00b42a"><icon-desktop /></div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="dmp-kpi-card">
              <div>
                <div class="dmp-kpi-label">已用槽位 / 总并发槽位</div>
                <div class="dmp-kpi-value">{{ cluster.usedSlots }} / {{ cluster.totalSlots }}</div>
              </div>
              <div class="dmp-kpi-icon" style="background: rgba(22, 93, 255, 0.1); color: #165dff"><icon-apps /></div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="dmp-kpi-card">
              <div>
                <div class="dmp-kpi-label">集群实时采集吞吐</div>
                <div class="dmp-kpi-value" style="font-size: 18px">
                  {{ cluster.totalRowsPerSec }} 行/s · {{ cluster.totalMbPerSec }} MB/s
                </div>
              </div>
              <div class="dmp-kpi-icon" style="background: rgba(15, 198, 194, 0.12); color: #0fc6c2"><icon-dashboard /></div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="dmp-kpi-card">
              <div>
                <div class="dmp-kpi-label">过载熔断阈值（CPU / Heap）</div>
                <div class="dmp-kpi-value" style="font-size: 18px">
                  {{ cluster.thresholds?.cpuThresholdPct ?? 85 }}% / {{ cluster.thresholds?.heapThresholdPct ?? 80 }}%
                </div>
              </div>
              <div class="dmp-kpi-icon" style="background: rgba(255, 125, 0, 0.12); color: #ff7d00"><icon-safe /></div>
            </div>
          </a-col>
        </a-row>

        <!-- 节点列表 -->
        <div class="dmp-card">
          <div class="dmp-page-header" style="margin-bottom: 14px">
            <div class="dmp-section-title" style="margin: 0">
              集群 Worker 节点实时水位（{{ cluster.clusterName || 'mini-dmp-cluster' }}）
            </div>
            <a-space>
              <a-switch v-model="autoRefresh" size="small">
                <template #checked>5s 自动刷新</template>
                <template #unchecked>手动刷新</template>
              </a-switch>
              <a-button size="small" @click="openThresholdModal">保护阈值设置</a-button>
              <a-button size="small" type="outline" @click="loadCluster">立即刷新</a-button>
            </a-space>
          </div>

          <a-table :data="cluster.nodes || []" :loading="clusterLoading" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="节点地址" :width="195">
                <template #cell="{ record }">
                  <div style="font-weight: 600">
                    {{ record.host }}:{{ record.port }}
                    <a-tag v-if="record.isLocal" size="small" color="arcoblue" style="margin-left: 4px">本机</a-tag>
                  </div>
                  <div style="font-size: 11px; color: var(--dmp-text-muted)">
                    ID: {{ record.shortId }} · HTTP :{{ record.httpPort }} · {{ record.availableProcessors }}C
                  </div>
                </template>
              </a-table-column>
              <a-table-column title="CPU 水位" :width="165">
                <template #cell="{ record }">
                  <div style="display: flex; align-items: center; gap: 8px">
                    <a-progress
                      style="flex: 1"
                      :show-text="false"
                      :percent="Math.min(1, Number(((record.cpuUsagePct || 0) / 100).toFixed(4)))"
                      :status="record.cpuUsagePct >= (cluster.thresholds?.cpuThresholdPct ?? 85) ? 'danger' : 'normal'"
                      size="small"
                    />
                    <span style="min-width: 42px; text-align: right; font-size: 12px; font-variant-numeric: tabular-nums">
                      {{ Number(record.cpuUsagePct || 0).toFixed(1) }}%
                    </span>
                  </div>
                  <div style="font-size: 11px; color: var(--dmp-text-muted)">Load: {{ Number(record.systemLoadAvg || 0).toFixed(2) }}</div>
                </template>
              </a-table-column>
              <a-table-column title="JVM 堆内存" :width="180">
                <template #cell="{ record }">
                  <div style="display: flex; align-items: center; gap: 8px">
                    <a-progress
                      style="flex: 1"
                      :show-text="false"
                      :percent="Math.min(1, Number(((record.heapUsagePct || 0) / 100).toFixed(4)))"
                      :status="record.heapUsagePct >= (cluster.thresholds?.heapThresholdPct ?? 80) ? 'danger' : 'normal'"
                      size="small"
                    />
                    <span style="min-width: 42px; text-align: right; font-size: 12px; font-variant-numeric: tabular-nums">
                      {{ Number(record.heapUsagePct || 0).toFixed(1) }}%
                    </span>
                  </div>
                  <div style="font-size: 11px; color: var(--dmp-text-muted)">
                    {{ record.heapUsedMb }} / {{ record.heapMaxMb }} MB
                  </div>
                </template>
              </a-table-column>
              <a-table-column title="并发槽位" :width="95">
                <template #cell="{ record }">{{ record.activeSlots }} / {{ record.maxSlots }}</template>
              </a-table-column>
              <a-table-column title="实时吞吐" :width="145">
                <template #cell="{ record }">
                  <div>{{ record.currentRowsPerSec }} 行/s</div>
                  <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.currentMbPerSec }} MB/s</div>
                </template>
              </a-table-column>
              <a-table-column title="负载分 / 累计" :width="115">
                <template #cell="{ record }">
                  <div>{{ record.loadScore }}</div>
                  <div style="font-size: 11px; color: var(--dmp-text-muted)">共 {{ record.totalExecutedTasks }} 次</div>
                </template>
              </a-table-column>
              <a-table-column title="状态" :width="140">
                <template #cell="{ record }">
                  <a-tag :color="nodeStatusColor(record.status)" bordered>{{ nodeStatusLabel(record.status) }}</a-tag>
                  <div v-if="record.overloadReason" style="font-size: 11px; color: #f53f3f; margin-top: 2px">
                    {{ record.overloadReason }}
                  </div>
                </template>
              </a-table-column>
              <a-table-column title="运维操作" :width="120">
                <template #cell="{ record }">
                  <a-button
                    v-if="record.status !== 'DRAINING'"
                    size="mini"
                    status="warning"
                    @click="toggleDrain(record.nodeId, true)"
                  >
                    排空维护
                  </a-button>
                  <a-button
                    v-else
                    size="mini"
                    status="success"
                    @click="toggleDrain(record.nodeId, false)"
                  >
                    恢复调度
                  </a-button>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
      </a-space>
    </a-tab-pane>

    <a-tab-pane key="ops" title="补数中心 & 告警通道">
      <a-space direction="vertical" fill size="large">
        <!-- 工作流按日期区间补数（Backfill） -->
        <div class="dmp-card">
          <div class="dmp-section-title">
            <icon-history style="color: var(--dmp-accent)" />
            工作流日期区间补数（Backfill · 自动注入 ${biz_date}）
          </div>
          <a-form :model="backfillForm" layout="inline" size="small" style="margin-bottom: 12px">
            <a-form-item label="目标工作流">
              <a-select v-model="backfillForm.workflowCode" style="width: 240px" placeholder="选择工作流">
                <a-option v-for="w in workflows" :key="w.workflow_code" :value="w.workflow_code">
                  {{ w.workflow_name }} ({{ w.workflow_code }})
                </a-option>
              </a-select>
            </a-form-item>
            <a-form-item label="开始日期">
              <a-input v-model="backfillForm.startDate" style="width: 130px" placeholder="2026-12-01" />
            </a-form-item>
            <a-form-item label="结束日期">
              <a-input v-model="backfillForm.endDate" style="width: 130px" placeholder="2026-12-03" />
            </a-form-item>
            <a-form-item label="遇错中止">
              <a-switch v-model="backfillForm.stopOnError" size="small" />
            </a-form-item>
            <a-form-item>
              <a-button type="primary" :loading="backfilling" @click="runBackfill">开始区间补数</a-button>
            </a-form-item>
          </a-form>

          <a-alert v-if="backfillResult" :type="backfillResult.failedDays > 0 ? 'warning' : 'success'" style="margin-bottom: 10px">
            补数完成：共 {{ backfillResult.totalDays }} 天，成功 {{ backfillResult.successDays }} 天，失败 {{ backfillResult.failedDays }} 天
          </a-alert>
          <a-table
            v-if="backfillResult?.dailyResults?.length"
            :data="backfillResult.dailyResults"
            :pagination="false"
            size="mini"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="业务日期 (biz_date)" data-index="bizDate" :width="180" />
              <a-table-column title="执行状态" :width="120">
                <template #cell="{ record }">
                  <a-tag :color="record.status === 'SUCCESS' ? 'green' : 'red'" size="small">{{ record.status }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="耗时(ms)" data-index="durationMs" />
            </template>
          </a-table>
        </div>

        <!-- 飞书 / 钉钉 / Webhook 告警通道管理 -->
        <div class="dmp-card">
          <div class="dmp-page-header" style="margin-bottom: 12px">
            <div class="dmp-section-title" style="margin: 0">
              <icon-notification style="color: #ff7d00" />
              失败告警通道（飞书 / 钉钉 / Webhook）
            </div>
            <a-space>
              <a-button size="small" @click="loadOps">刷新</a-button>
              <a-button size="small" type="primary" @click="openAlertModal()">+ 新增告警通道</a-button>
            </a-space>
          </div>
          <a-table :data="alertChannels" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="通道名称" :width="210">
                <template #cell="{ record }">
                  <strong>{{ record.channel_name }}</strong>
                  <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.channel_code }}</div>
                </template>
              </a-table-column>
              <a-table-column title="类型" :width="110">
                <template #cell="{ record }">
                  <a-tag color="arcoblue" bordered size="small">{{ record.channel_type }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="Webhook URL" data-index="webhook_url" :ellipsis="true" :tooltip="true" />
              <a-table-column title="状态" :width="85">
                <template #cell="{ record }">
                  <a-tag :color="record.enabled ? 'green' : 'gray'" size="small">{{ record.enabled ? '启用' : '停用' }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="操作" :width="210">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="outline" @click="testChannel(record.channel_code)">测试推送</a-button>
                    <a-button size="mini" @click="openAlertModal(record)">编辑</a-button>
                    <a-popconfirm content="确认删除该告警通道？" @ok="deleteChannel(record.channel_code)">
                      <a-button size="mini" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>

        <!-- 告警发送历史 -->
        <div class="dmp-card">
          <div class="dmp-section-title">告警发送记录（最近 50 条）</div>
          <a-table :data="alertLogs" :pagination="{ pageSize: 8 }" size="small" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="来源" :width="150">
                <template #cell="{ record }">{{ record.source_type }} · {{ record.source_code }}</template>
              </a-table-column>
              <a-table-column title="通道" :width="110">
                <template #cell="{ record }">
                  <a-tag size="small" bordered>{{ record.channel_type }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="标题" data-index="title" :ellipsis="true" :tooltip="true" />
              <a-table-column title="状态" :width="95">
                <template #cell="{ record }">
                  <a-tag :color="record.status === 'SENT' ? 'green' : record.status === 'DRY_RUN' ? 'arcoblue' : 'red'" size="small">
                    {{ record.status }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="回执" data-index="response_msg" :ellipsis="true" :tooltip="true" />
              <a-table-column title="发送时间" data-index="sent_at" :width="170" />
            </template>
          </a-table>
        </div>
      </a-space>
    </a-tab-pane>
  </a-tabs>

  <!-- 新建任务弹窗 -->
  <a-modal v-model:visible="modalVisible" title="新建 / 更新定时任务" @ok="submitJob">
    <a-form :model="jobForm" layout="vertical">
      <a-form-item label="任务名称" required>
        <a-input v-model="jobForm.jobName" placeholder="如 job_dws_daily_refresh" />
      </a-form-item>
      <a-form-item label="任务类型" required>
        <a-select v-model="jobForm.jobType">
          <a-option value="SQL_ETL">SQL_ETL（分层加工 + DQC 阻断 + 清缓存）</a-option>
          <a-option value="METADATA_SCAN">METADATA_SCAN（元数据自动扫描）</a-option>
          <a-option value="DQC_CHECK">DQC_CHECK（数据质量规则校验）</a-option>
        </a-select>
      </a-form-item>
      <a-form-item label="Cron 表达式（Quartz 6位）" required>
        <a-space direction="vertical" fill>
          <a-input v-model="jobForm.cronExpression" placeholder="0 0 2 * * ?" />
          <a-space wrap>
            <a-tag checkable @click="jobForm.cronExpression = '0 */5 * * * ?'">每 5 分钟</a-tag>
            <a-tag checkable @click="jobForm.cronExpression = '0 0 * * * ?'">每小时</a-tag>
            <a-tag checkable @click="jobForm.cronExpression = '0 0 2 * * ?'">每天 02:00</a-tag>
          </a-space>
        </a-space>
      </a-form-item>
      <a-form-item label="目标对象（数据源编码 / 表ID / 目标表名）">
        <a-input v-model="jobForm.targetRef" placeholder="ds_local_duckdb 或 1" />
      </a-form-item>
      <a-form-item v-if="jobForm.jobType === 'SQL_ETL'" label="自定义加工 SQL（留空则刷新默认 DWS 宽表）">
        <a-textarea v-model="jobForm.customSql" :auto-size="{ minRows: 2, maxRows: 5 }" />
      </a-form-item>
      <a-form-item label="任务描述">
        <a-input v-model="jobForm.description" />
      </a-form-item>
    </a-form>
  </a-modal>

  <!-- 过载保护阈值弹窗 -->
  <a-modal v-model:visible="thresholdModalVisible" title="集群节点过载熔断阈值" @ok="saveThresholds">
    <a-form :model="thresholdForm" layout="vertical">
      <a-form-item label="CPU 过载保护阈值（%，超过后暂停向该节点派发新任务）">
        <a-input-number v-model="thresholdForm.cpuThresholdPct" :min="20" :max="99" :step="5" />
      </a-form-item>
      <a-form-item label="JVM 堆内存过载保护阈值（%）">
        <a-input-number v-model="thresholdForm.heapThresholdPct" :min="20" :max="99" :step="5" />
      </a-form-item>
      <a-form-item label="单节点最大并发槽位（maxSlots）">
        <a-input-number v-model="thresholdForm.maxSlots" :min="1" :max="128" />
      </a-form-item>
    </a-form>
  </a-modal>

  <!-- 新增/编辑告警通道弹窗 -->
  <a-modal v-model:visible="alertModalVisible" title="配置运维告警通道" @ok="saveAlertChannel">
    <a-form :model="alertForm" layout="vertical" size="small">
      <a-form-item label="通道编码" required><a-input v-model="alertForm.channelCode" placeholder="如 alert_feishu_prod" /></a-form-item>
      <a-form-item label="通道名称" required><a-input v-model="alertForm.channelName" placeholder="如 生产数仓值班群" /></a-form-item>
      <a-form-item label="通道类型" required>
        <a-select v-model="alertForm.channelType">
          <a-option value="FEISHU">飞书机器人 (FEISHU)</a-option>
          <a-option value="DINGTALK">钉钉机器人 (DINGTALK)</a-option>
          <a-option value="WEBHOOK">通用 JSON Webhook</a-option>
        </a-select>
      </a-form-item>
      <a-form-item label="Webhook URL（填写 mock:// 开头可做离线演练）" required>
        <a-input v-model="alertForm.webhookUrl" placeholder="https://open.feishu.cn/open-apis/bot/v2/hook/..." />
      </a-form-item>
      <a-form-item label="是否启用"><a-switch v-model="alertForm.enabled" /></a-form-item>
    </a-form>
  </a-modal>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const props = defineProps<{ defaultTab?: 'jobs' | 'cluster' | 'ops' }>();
const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();
const activeTab = ref(props.defaultTab || 'jobs');
const jobs = ref<any[]>([]);
const logs = ref<any[]>([]);
const loading = ref(false);
const modalVisible = ref(false);
const workflows = ref<any[]>([]);
const alertChannels = ref<any[]>([]);
const alertLogs = ref<any[]>([]);
const backfilling = ref(false);
const backfillResult = ref<any | null>(null);
const backfillForm = reactive({
  workflowCode: 'wf_trade_daily',
  startDate: '2026-12-01',
  endDate: '2026-12-03',
  stopOnError: true,
});
const alertModalVisible = ref(false);
const alertForm = reactive({
  channelCode: '',
  channelName: '',
  channelType: 'FEISHU',
  webhookUrl: '',
  enabled: true,
});

watch(
  () => props.defaultTab,
  (val) => {
    if (val) {
      activeTab.value = val;
      if (val === 'cluster') loadCluster();
    }
  }
);

const cluster = ref<any>({
  clusterName: 'mini-dmp-cluster',
  totalNodes: 0,
  healthyNodes: 0,
  overloadedNodes: 0,
  drainingNodes: 0,
  totalSlots: 0,
  usedSlots: 0,
  totalRowsPerSec: 0,
  totalMbPerSec: 0,
  thresholds: { cpuThresholdPct: 85, heapThresholdPct: 80, maxSlots: 8 },
  nodes: [],
});
const clusterLoading = ref(false);
const autoRefresh = ref(true);
const thresholdModalVisible = ref(false);
let timer: ReturnType<typeof setInterval> | null = null;

const thresholdForm = reactive({
  cpuThresholdPct: 85,
  heapThresholdPct: 80,
  maxSlots: 8,
});

const jobForm = reactive({
  jobName: '',
  jobType: 'SQL_ETL',
  cronExpression: '0 0 2 * * ?',
  targetRef: 'ds_local_duckdb',
  customSql: '',
  description: '',
});

function typeColor(type: string) {
  if (type === 'SQL_ETL') return 'arcoblue';
  if (type === 'METADATA_SCAN') return 'cyan';
  if (type === 'WORKFLOW') return 'purple';
  return 'orange';
}

function nodeStatusColor(status: string) {
  if (status === 'HEALTHY') return 'green';
  if (status === 'DRAINING') return 'orange';
  return 'red';
}

function nodeStatusLabel(status: string) {
  if (status === 'HEALTHY') return '健康可调度';
  if (status === 'DRAINING') return '排空维护中';
  return '过载保护';
}

function formatTime(val: any) {
  if (!val) return '-';
  try {
    return new Date(val).toLocaleString();
  } catch {
    return String(val);
  }
}

async function loadAll() {
  loading.value = true;
  try {
    const [j, l] = await Promise.all([dmpApi.listJobs(), dmpApi.listJobLogs()]);
    jobs.value = j.items || [];
    logs.value = l.items || [];
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    loading.value = false;
  }
}

async function loadCluster() {
  clusterLoading.value = true;
  try {
    cluster.value = await dmpApi.getClusterOverview();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    clusterLoading.value = false;
  }
}

function openThresholdModal() {
  thresholdForm.cpuThresholdPct = cluster.value.thresholds?.cpuThresholdPct ?? 85;
  thresholdForm.heapThresholdPct = cluster.value.thresholds?.heapThresholdPct ?? 80;
  thresholdForm.maxSlots = cluster.value.thresholds?.maxSlots ?? 8;
  thresholdModalVisible.value = true;
}

async function saveThresholds() {
  try {
    await dmpApi.updateClusterThresholds({ ...thresholdForm });
    Message.success('过载保护阈值已更新');
    thresholdModalVisible.value = false;
    await loadCluster();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function toggleDrain(nodeId: string, draining: boolean) {
  try {
    cluster.value = await dmpApi.setClusterNodeDrain(nodeId, draining);
    Message.success(draining ? '节点已切入排空维护模式，不再接收新任务' : '节点已恢复接收调度');
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function loadOps() {
  try {
    const [wf, ch, lg] = await Promise.all([
      dmpApi.listWorkflows(),
      dmpApi.listAlertChannels(),
      dmpApi.listAlertLogs(),
    ]);
    workflows.value = wf.items || [];
    if (workflows.value.length && !workflows.value.some((w) => w.workflow_code === backfillForm.workflowCode)) {
      backfillForm.workflowCode = workflows.value[0].workflow_code;
    }
    alertChannels.value = ch.items || [];
    alertLogs.value = lg.items || [];
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function runBackfill() {
  if (!backfillForm.workflowCode || !backfillForm.startDate || !backfillForm.endDate) {
    Message.warning('请选择工作流并填写起止日期');
    return;
  }
  backfilling.value = true;
  try {
    backfillResult.value = await dmpApi.backfillWorkflow(backfillForm.workflowCode, {
      startDate: backfillForm.startDate,
      endDate: backfillForm.endDate,
      stopOnError: backfillForm.stopOnError,
    });
    Message.success(`补数完成：成功 ${backfillResult.value.successDays} / ${backfillResult.value.totalDays} 天`);
    await loadOps();
  } catch (e: any) {
    Message.error(`补数失败：${e.message}`);
  } finally {
    backfilling.value = false;
  }
}

function openAlertModal(record?: any) {
  if (record) {
    alertForm.channelCode = record.channel_code;
    alertForm.channelName = record.channel_name;
    alertForm.channelType = record.channel_type;
    alertForm.webhookUrl = record.webhook_url;
    alertForm.enabled = Boolean(record.enabled);
  } else {
    Object.assign(alertForm, { channelCode: '', channelName: '', channelType: 'FEISHU', webhookUrl: '', enabled: true });
  }
  alertModalVisible.value = true;
}

async function saveAlertChannel() {
  try {
    await dmpApi.saveAlertChannel({ ...alertForm });
    alertModalVisible.value = false;
    Message.success('告警通道已保存');
    await loadOps();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function deleteChannel(code: string) {
  try {
    await dmpApi.deleteAlertChannel(code);
    Message.success('已删除告警通道');
    await loadOps();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function testChannel(code: string) {
  try {
    const res = await dmpApi.testAlertChannel(code);
    Message.success(`测试完成：${res.status} · ${res.responseMsg}`);
    await loadOps();
  } catch (e: any) {
    Message.error(e.message);
  }
}

function onTabChange(key: string | number) {
  if (key === 'cluster') {
    loadCluster();
  } else if (key === 'ops') {
    loadOps();
  } else {
    loadAll();
  }
}

function syncTimer() {
  if (timer) {
    clearInterval(timer);
    timer = null;
  }
  if (autoRefresh.value) {
    timer = setInterval(() => {
      if (activeTab.value === 'cluster') {
        loadCluster();
      }
    }, 5000);
  }
}

watch(autoRefresh, syncTimer);

async function submitJob() {
  try {
    await dmpApi.saveJob(jobForm);
    Message.success('定时任务已保存');
    modalVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function triggerNow(name: string) {
  try {
    await dmpApi.triggerJob(name);
    Message.success(`已触发执行 ${name}，稍后自动刷新日志`);
    setTimeout(loadAll, 1200);
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function pause(name: string) {
  try {
    await dmpApi.pauseJob(name);
    Message.success(`已暂停 ${name}`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function resume(name: string) {
  try {
    await dmpApi.resumeJob(name);
    Message.success(`已恢复 ${name}`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function remove(name: string) {
  try {
    await dmpApi.deleteJob(name);
    Message.success(`已删除 ${name}`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

onMounted(() => {
  loadAll();
  loadCluster();
  syncTimer();
});

onUnmounted(() => {
  if (timer) clearInterval(timer);
});
</script>
