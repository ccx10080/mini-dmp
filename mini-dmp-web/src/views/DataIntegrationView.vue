<template>
  <a-space direction="vertical" fill size="large">
    <a-radio-group v-model="integrationTab" type="button" size="small">
      <a-radio value="batch">离线批量同步（Batch / 水位线）</a-radio>
      <a-radio value="cdc">实时 CDC（Oracle / MySQL / PG）</a-radio>
      <a-radio value="kafka">Kafka 实时流（Hazelcast Jet）</a-radio>
    </a-radio-group>

    <CdcStreamsPanel v-if="integrationTab === 'cdc'" :datasources="datasources" />
    <KafkaStreamsPanel v-else-if="integrationTab === 'kafka'" :datasources="datasources" />

    <template v-else>
    <!-- KPI 概览 -->
    <a-row :gutter="16">
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">集成任务总数</div>
            <div class="dmp-kpi-value">{{ tasks.length }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(22, 93, 255, 0.1); color: #165dff"><icon-swap /></div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">入仓采集</div>
            <div class="dmp-kpi-value">{{ countByDir('INGEST') }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(15, 198, 194, 0.12); color: #0fc6c2"><icon-import /></div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">数据共享</div>
            <div class="dmp-kpi-value">{{ countByDir('SHARE') }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(114, 46, 209, 0.1); color: #722ed1"><icon-export /></div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">执行记录数</div>
            <div class="dmp-kpi-value">{{ logs.length }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(0, 180, 42, 0.1); color: #00b42a"><icon-check-circle /></div>
        </div>
      </a-col>
    </a-row>

    <!-- 任务列表 -->
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px; flex-wrap: wrap; gap: 8px">
        <a-space wrap>
          <a-radio-group v-model="dirFilter" type="button" size="small" @change="loadTasks">
            <a-radio value="ALL">全部任务</a-radio>
            <a-radio value="INGEST">入仓采集</a-radio>
            <a-radio value="SHARE">数据共享</a-radio>
            <a-radio value="TRANSFER">跨库直传</a-radio>
          </a-radio-group>
          <a-tag
            v-if="batchGroupFilter"
            color="arcoblue"
            closable
            @close="clearBatchGroupFilter"
          >
            批次组：{{ batchGroupFilter }}
          </a-tag>
          <a-button
            v-if="batchGroupFilter"
            size="mini"
            type="outline"
            :loading="batchRunning"
            @click="runBatchGroup(batchGroupFilter)"
          >
            整组运行
          </a-button>
        </a-space>
        <a-space wrap>
          <template v-if="selectedTaskCodes.length > 0">
            <a-button size="small" type="outline" status="success" :loading="batchRunning" @click="runSelectedTasks">
              批量运行 ({{ selectedTaskCodes.length }})
            </a-button>
            <a-popconfirm :content="`确认批量删除已选 ${selectedTaskCodes.length} 个任务？`" @ok="deleteSelectedTasks">
              <a-button size="small" status="danger">批量删除</a-button>
            </a-popconfirm>
          </template>
          <a-button size="small" @click="loadAll">刷新</a-button>
          <a-button size="small" type="outline" @click="batchWizardVisible = true">整库批量同步</a-button>
          <a-button type="primary" size="small" @click="openWizard(null)">+ 新建集成任务</a-button>
        </a-space>
      </div>

      <a-table
        v-model:selected-keys="selectedTaskCodes"
        row-key="task_code"
        :row-selection="{ type: 'checkbox', showCheckedAll: true }"
        :data="tasks"
        :loading="loading"
        :pagination="false"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="任务名称" :width="210">
            <template #cell="{ record }">
              <div style="font-weight: 600">{{ record.task_name }}</div>
              <div style="display: flex; align-items: center; gap: 6px; margin-top: 2px; flex-wrap: wrap">
                <span style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.task_code }}</span>
                <a-tag
                  v-if="record.batch_group"
                  size="small"
                  color="arcoblue"
                  style="cursor: pointer; font-size: 10px"
                  @click="filterByBatchGroup(record.batch_group)"
                >
                  {{ record.batch_group }}
                </a-tag>
              </div>
            </template>
          </a-table-column>
          <a-table-column title="方向" :width="95">
            <template #cell="{ record }">
              <a-tag :color="dirColor(record.direction)" bordered>{{ dirLabel(record.direction) }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="数据流向（源 → 目标）">
            <template #cell="{ record }">
              <span style="font-family: monospace; font-size: 12px">
                {{ record.source_ds_code }}.{{ record.source_table }}
                <strong style="color: var(--dmp-accent); margin: 0 4px">→</strong>
                {{ record.target_ds_code }}.{{ record.target_table }}
              </span>
            </template>
          </a-table-column>
          <a-table-column title="模式 / 引擎" :width="135">
            <template #cell="{ record }">
              <a-tag color="orange" bordered>{{ record.sync_mode }} / {{ record.engine_mode }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="当前水位线" data-index="last_watermark" :width="130">
            <template #cell="{ record }">{{ record.last_watermark || '未推进' }}</template>
          </a-table-column>
          <a-table-column title="调度" data-index="cron_expression" :width="120">
            <template #cell="{ record }">{{ record.cron_expression || '手动' }}</template>
          </a-table-column>
          <a-table-column title="操作" :width="210">
            <template #cell="{ record }">
              <a-space>
                <a-button size="mini" type="primary" :loading="runningCode === record.task_code" @click="runTask(record.task_code)">运行</a-button>
                <a-button size="mini" @click="openWizard(record)">配置</a-button>
                <a-popconfirm content="确认删除该集成任务？" @ok="removeTask(record.task_code)">
                  <a-button size="mini" status="danger">删除</a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 执行日志 -->
    <div class="dmp-card">
      <div class="dmp-section-title">最近执行日志</div>
      <a-table :data="logs" :pagination="{ pageSize: 8 }" size="small" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="任务编码" data-index="task_code" />
          <a-table-column title="触发" data-index="trigger_type" :width="85" />
          <a-table-column title="状态" :width="90">
            <template #cell="{ record }">
              <a-tag :color="record.status === 'SUCCESS' ? 'green' : 'red'" bordered>{{ record.status }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="读 / 写行数" :width="115">
            <template #cell="{ record }">{{ record.read_rows }} / {{ record.written_rows }}</template>
          </a-table-column>
          <a-table-column title="脏数据" :width="95">
            <template #cell="{ record }">
              <a-tag
                v-if="Number(record.dirty_rows || 0) > 0"
                color="orange"
                bordered
                style="cursor: pointer"
                @click="openDirtyDrawer(record)"
              >
                {{ record.dirty_rows }} 行
              </a-tag>
              <span v-else style="opacity: 0.45">0</span>
            </template>
          </a-table-column>
          <a-table-column title="写入策略" :width="165" ellipsis tooltip>
            <template #cell="{ record }">
              <a-tag v-if="record.write_strategy" size="small" color="arcoblue" bordered>{{ record.write_strategy }}</a-tag>
              <span v-else style="opacity: 0.45">-</span>
            </template>
          </a-table-column>
          <a-table-column title="演进 / 重试" :width="145" ellipsis tooltip>
            <template #cell="{ record }">
              <a-space size="mini" wrap>
                <a-tag v-if="record.evolved_columns" size="small" color="purple" bordered>+列: {{ record.evolved_columns }}</a-tag>
                <a-tag v-if="Number(record.retry_count || 0) > 0" size="small" color="gold" bordered>重试 {{ record.retry_count }} 次</a-tag>
                <a-tag v-if="record.resumed_from_run_id" size="small" color="cyan" bordered>续传</a-tag>
                <span v-if="!record.evolved_columns && !Number(record.retry_count || 0) && !record.resumed_from_run_id" style="opacity: 0.45">-</span>
              </a-space>
            </template>
          </a-table-column>
          <a-table-column title="新水位线" data-index="new_watermark" :width="115" />
          <a-table-column title="耗时(ms)" data-index="duration_ms" :width="80" />
          <a-table-column title="执行说明" data-index="message" ellipsis tooltip />
          <a-table-column title="操作" :width="155">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button v-if="record.run_id" size="mini" @click="openCheckpointDrawer(record)">分片</a-button>
                <a-button
                  v-if="record.status === 'FAILED' && record.run_id"
                  size="mini"
                  type="outline"
                  status="warning"
                  :loading="resumingRunId === record.run_id"
                  @click="resumeRun(record)"
                >
                  断点续传
                </a-button>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 分片级断点进度抽屉 -->
    <a-drawer
      v-model:visible="ckptDrawerVisible"
      :title="`分片断点进度 · ${activeCkptRun ? activeCkptRun.task_code : ''}`"
      :width="860"
      :footer="false"
    >
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px">
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          批次：{{ activeCkptRun?.run_id || '-' }}（共 {{ checkpoints.length }} 个分片）
        </span>
        <a-space>
          <a-button
            v-if="activeCkptRun?.status === 'FAILED'"
            size="mini"
            type="primary"
            status="warning"
            :loading="resumingRunId === activeCkptRun?.run_id"
            @click="activeCkptRun && resumeRun(activeCkptRun)"
          >
            从失败分片断点续传
          </a-button>
          <a-button size="mini" :loading="ckptLoading" @click="activeCkptRun && openCheckpointDrawer(activeCkptRun)">刷新</a-button>
        </a-space>
      </div>
      <a-table
        :data="checkpoints"
        :loading="ckptLoading"
        :pagination="{ pageSize: 12 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="分片" :width="75">
            <template #cell="{ record }">#{{ record.shard_index }} / {{ record.shard_total }}</template>
          </a-table-column>
          <a-table-column title="分片区间" :width="150">
            <template #cell="{ record }">
              <span v-if="record.range_low !== null && record.range_low !== undefined" style="font-family: monospace; font-size: 12px">
                [{{ record.range_low }}, {{ record.range_high }}]
              </span>
              <span v-else style="opacity: 0.5">全表流式</span>
            </template>
          </a-table-column>
          <a-table-column title="状态" :width="105">
            <template #cell="{ record }">
              <a-tag
                :color="record.status === 'COMPLETED' ? 'green' : record.status === 'FAILED' ? 'red' : record.status === 'RUNNING' ? 'arcoblue' : 'gray'"
                bordered
              >
                {{ record.status }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="读 / 写 / 脏" :width="125">
            <template #cell="{ record }">{{ record.read_rows }} / {{ record.written_rows }} / {{ record.dirty_rows }}</template>
          </a-table-column>
          <a-table-column title="重试" data-index="retry_count" :width="65" />
          <a-table-column title="异常说明" data-index="error_message" ellipsis tooltip />
        </template>
      </a-table>
    </a-drawer>

    <!-- 脏数据容错审计抽屉 -->
    <a-drawer
      v-model:visible="dirtyDrawerVisible"
      :title="`脏数据容错审计 · ${activeDirtyRun ? activeDirtyRun.task_code : ''}`"
      :width="820"
      :footer="false"
    >
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px">
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          批次：{{ activeDirtyRun?.run_id || '-' }}（隔离 {{ dirtyRecords.length }} 条样本）
        </span>
        <a-button size="mini" :loading="dirtyLoading" @click="activeDirtyRun && openDirtyDrawer(activeDirtyRun)">刷新</a-button>
      </div>
      <a-table
        :data="dirtyRecords"
        :loading="dirtyLoading"
        :pagination="{ pageSize: 12 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="行号" data-index="row_index" :width="75" />
          <a-table-column title="异常原因" data-index="error_reason" :width="260" ellipsis tooltip />
          <a-table-column title="原始行快照 (JSON)" ellipsis tooltip>
            <template #cell="{ record }">
              <code style="font-size: 11.5px">{{ record.row_json }}</code>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </a-drawer>

    <!-- 4 步向导抽屉 -->
    <a-drawer
      v-model:visible="drawerVisible"
      :title="isEdit ? `配置数据集成任务 · ${form.taskCode}` : '新建数据集成任务'"
      :width="780"
      :footer="false"
    >
      <a-steps :current="step" size="small" style="margin-bottom: 18px" changeable @change="(s: number) => (step = s)">
        <a-step title="源与目标" />
        <a-step title="字段映射" />
        <a-step title="同步策略" />
        <a-step title="调度治理" />
      </a-steps>

      <!-- 实时流向预览 -->
      <div class="flow-banner">
        <div class="flow-node">
          <div class="flow-label">源端（Source）</div>
          <div class="flow-val">{{ form.sourceDsCode }} · {{ form.sourceTable || '未选择源表' }}</div>
        </div>
        <div class="flow-mid">── {{ dirLabel(form.direction) }} ──▶</div>
        <div class="flow-node">
          <div class="flow-label">目标端（Target）</div>
          <div class="flow-val">{{ form.targetDsCode }} · {{ form.targetTable || '未填目标表' }}</div>
        </div>
      </div>

      <a-form :model="form" layout="vertical" size="small">
        <!-- Step 1 -->
        <div v-show="step === 1">
          <a-form-item label="任务方向" required>
            <a-radio-group v-model="form.direction" type="button">
              <a-radio value="INGEST">入仓采集（外部库 → 中台）</a-radio>
              <a-radio value="SHARE">数据共享（中台 → 外部库）</a-radio>
              <a-radio value="TRANSFER">跨库直传（源库 → 目标库）</a-radio>
            </a-radio-group>
          </a-form-item>
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="任务编码" required>
                <a-input v-model="form.taskCode" :disabled="isEdit" placeholder="如 share_trade_to_crm" />
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="任务名称" required>
                <a-input v-model="form.taskName" placeholder="交易汇总共享至 CRM" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="源数据源" required>
                <a-select v-model="form.sourceDsCode" @change="loadSourceTables">
                  <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">{{ ds.name }} ({{ ds.code }})</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="源表（自动拉取）" required>
                <a-select v-model="form.sourceTable" allow-create allow-search @change="loadSourceColumns">
                  <a-option v-for="t in sourceTables" :key="t" :value="t">{{ t }}</a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="目标数据源" required>
                <a-select v-model="form.targetDsCode">
                  <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">{{ ds.name }} ({{ ds.code }})</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="目标表名" required>
                <a-input v-model="form.targetTable" placeholder="如 ods.ods_orders 或 rpt_daily" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-form-item label="源端 WHERE 过滤条件（可选）">
            <a-input v-model="form.whereClause" placeholder="如 order_status = 'PAID'" />
          </a-form-item>
        </div>

        <!-- Step 2 -->
        <div v-show="step === 2">
          <div style="display: flex; justify-content: space-between; margin-bottom: 10px">
            <span style="font-size: 12.5px; color: var(--dmp-text-secondary)">勾选同步字段，支持重命名与脱敏表达式（留空则全字段同步）</span>
            <a-button size="mini" @click="loadSourceColumns">重新读取源表字段</a-button>
          </div>
          <a-table :data="form.fieldMappings" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="启用" :width="60">
                <template #cell="{ record }"><a-checkbox v-model="record.enabled" /></template>
              </a-table-column>
              <a-table-column title="源字段" data-index="sourceCol" />
              <a-table-column title="目标字段名">
                <template #cell="{ record }"><a-input v-model="record.targetCol" size="mini" /></template>
              </a-table-column>
              <a-table-column title="清洗/脱敏表达式（可选）">
                <template #cell="{ record }"><a-input v-model="record.expression" size="mini" placeholder="原样输出" /></template>
              </a-table-column>
            </template>
          </a-table>
        </div>

        <!-- Step 3 -->
        <div v-show="step === 3">
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="写入模式">
                <a-select v-model="form.syncMode">
                  <a-option value="FULL">全量覆盖（FULL）</a-option>
                  <a-option value="INCREMENTAL">增量追加（INCREMENTAL）</a-option>
                  <a-option value="UPSERT">增量主键合并（UPSERT · 去重推荐）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="执行引擎">
                <a-select v-model="form.engineMode">
                  <a-option value="JDBC">通用 JDBC 分批（支持双向共享）</a-option>
                  <a-option value="ATTACH">DuckDB ATTACH 直拉</a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <a-row v-if="form.syncMode !== 'FULL'" :gutter="12">
            <a-col :span="12">
              <a-form-item label="增量水位线列">
                <a-input v-model="form.incrementalCol" placeholder="如 updated_at 或 pay_date" />
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="去重主键列（UPSERT 必填）">
                <a-input v-model="form.primaryKeyCol" placeholder="如 order_id" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="当前水位线（自动推进）">
                <a-input v-model="form.lastWatermark" placeholder="留空表示首次全量拉取" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="水位回溯窗口（秒，防漏数）">
                <a-input-number v-model="form.watermarkLookbackSec" :min="0" :step="60" placeholder="0=不回溯" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="每批提交行数（Batch Size）">
                <a-input-number v-model="form.batchSize" :min="100" :max="50000" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="数值分片键 splitPk（可选，开启多线程并发读）">
                <a-input v-model="form.splitPk" placeholder="如自增主键 id（留空则单流式游标）" />
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="并发通道数（Parallelism）">
                <a-input-number v-model="form.parallelism" :min="1" :max="16" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="限速（行/秒，0=不限）">
                <a-input-number v-model="form.maxRowsPerSec" :min="0" :step="5000" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="带宽上限（MB/秒，0=不限）">
                <a-input-number v-model="form.maxMbPerSec" :min="0" :step="5" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="源库全局最大并发分片（0=不限）">
                <a-input-number v-model="form.maxSourceConcurrency" :min="0" :max="64" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="脏数据容忍条数（0=遇错即停）">
                <a-input-number v-model="form.maxDirtyRecords" :min="0" :step="10" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="脏数据比例阈值（%，0=不限）">
                <a-input-number v-model="form.maxDirtyRatioPct" :min="0" :max="100" :step="1" />
              </a-form-item>
            </a-col>
            <a-col v-if="form.syncMode === 'FULL'" :span="8">
              <a-form-item label="影子表原子切换（零空表窗口）">
                <a-switch v-model="form.atomicSwap" />
              </a-form-item>
            </a-col>
            <a-col v-else-if="form.syncMode === 'UPSERT'" :span="8">
              <a-form-item label="UPSERT 下推策略">
                <a-select v-model="form.upsertStrategy">
                  <a-option value="AUTO">原生方言下推（推荐）</a-option>
                  <a-option value="DELETE_INSERT">先删后插（兼容）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="源表加列演进（Schema Evolution）">
                <a-select v-model="form.schemaEvolution">
                  <a-option value="ADD_COLUMN">自动加列（ADD_COLUMN · 推荐）</a-option>
                  <a-option value="IGNORE">忽略新增列（IGNORE）</a-option>
                  <a-option value="STRICT">严格阻断（STRICT）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="单分片失败退避重试次数（0~5）">
                <a-input-number v-model="form.maxRetries" :min="0" :max="5" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="初始退避间隔（ms，指数退避）">
                <a-input-number v-model="form.retryBackoffMs" :min="0" :max="30000" :step="250" />
              </a-form-item>
            </a-col>
          </a-row>
        </div>

        <!-- Step 4 -->
        <div v-show="step === 4">
          <a-form-item label="Quartz 定时调度 Cron（留空则仅手动触发）">
            <a-space direction="vertical" fill>
              <a-input v-model="form.cronExpression" placeholder="例如 0 0 2 * * ?" />
              <a-space wrap>
                <a-tag checkable @click="form.cronExpression = ''">仅手动</a-tag>
                <a-tag checkable @click="form.cronExpression = '0 0 * * * ?'">每小时</a-tag>
                <a-tag checkable @click="form.cronExpression = '0 0 2 * * ?'">每天 02:00</a-tag>
              </a-space>
            </a-space>
          </a-form-item>
          <a-space direction="vertical" style="margin-top: 8px">
            <a-checkbox v-model="form.autoLineage">同步完成后自动登记表/字段级血缘（dmp_lineage_edge）</a-checkbox>
            <a-checkbox v-model="form.autoMetadata">同步完成后自动刷新目标数据源资产目录</a-checkbox>
            <a-checkbox v-model="form.autoDqc">同步完成后触发目标表 DQC 质量校验</a-checkbox>
          </a-space>
        </div>
      </a-form>

      <div style="display: flex; justify-content: space-between; margin-top: 24px; padding-top: 14px; border-top: 1px solid var(--dmp-border)">
        <a-button :disabled="step <= 1" @click="step--">上一步</a-button>
        <a-space>
          <a-button v-if="step < 4" type="outline" @click="step++">下一步</a-button>
          <a-button v-else type="primary" @click="submitTask">保存集成任务</a-button>
        </a-space>
      </div>
    </a-drawer>

    <!-- 整库批量同步向导 -->
    <BatchSyncWizardDrawer
      v-model:visible="batchWizardVisible"
      :datasources="datasources"
      @completed="onBatchWizardCompleted"
    />

    <!-- 整库/多表批量执行结果弹窗 -->
    <a-modal
      v-model:visible="batchResultVisible"
      title="批量同步执行报告"
      :width="820"
      :footer="false"
    >
      <template v-if="batchExecSummary">
        <a-row :gutter="12" style="margin-bottom: 14px">
          <a-col :span="6">
            <div class="dmp-kpi-card" style="padding: 10px 12px">
              <div>
                <div class="dmp-kpi-label">成功 / 总任务</div>
                <div class="dmp-kpi-value" style="font-size: 18px">
                  <span style="color: #00b42a">{{ batchExecSummary.successCount }}</span> / {{ batchExecSummary.total }}
                </div>
              </div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="dmp-kpi-card" style="padding: 10px 12px">
              <div>
                <div class="dmp-kpi-label">总写入行数</div>
                <div class="dmp-kpi-value" style="font-size: 18px">{{ batchExecSummary.totalWrittenRows }}</div>
              </div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="dmp-kpi-card" style="padding: 10px 12px">
              <div>
                <div class="dmp-kpi-label">总隔离脏数据</div>
                <div class="dmp-kpi-value" style="font-size: 18px; color: #ff7d00">{{ batchExecSummary.totalDirtyRows }}</div>
              </div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="dmp-kpi-card" style="padding: 10px 12px">
              <div>
                <div class="dmp-kpi-label">总耗时（并发={{ batchExecSummary.concurrency }}）</div>
                <div class="dmp-kpi-value" style="font-size: 18px">{{ batchExecSummary.durationMs }} ms</div>
              </div>
            </div>
          </a-col>
        </a-row>

        <a-table
          :data="batchExecSummary.results || []"
          :pagination="{ pageSize: 10 }"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
        >
          <template #columns>
            <a-table-column title="任务编码" data-index="taskCode" :width="150" ellipsis tooltip />
            <a-table-column title="源表 → 目标表" ellipsis tooltip>
              <template #cell="{ record }">
                <span style="font-family: monospace; font-size: 11.5px">
                  {{ record.sourceTable || '-' }} → {{ record.targetTable || '-' }}
                </span>
              </template>
            </a-table-column>
            <a-table-column title="状态" :width="85">
              <template #cell="{ record }">
                <a-tag :color="record.status === 'SUCCESS' ? 'green' : 'red'" bordered>{{ record.status }}</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="读 / 写" :width="95">
              <template #cell="{ record }">{{ record.readRows }} / {{ record.writtenRows }}</template>
            </a-table-column>
            <a-table-column title="策略 / 异常" :width="200" ellipsis tooltip>
              <template #cell="{ record }">
                <span v-if="record.status === 'SUCCESS'" style="font-size: 11.5px">{{ record.writeStrategy || '-' }}</span>
                <span v-else style="color: #f53f3f; font-size: 11.5px">{{ record.error || '执行失败' }}</span>
              </template>
            </a-table-column>
            <a-table-column title="耗时(ms)" data-index="durationMs" :width="80" />
          </template>
        </a-table>
      </template>
    </a-modal>
    </template>
  </a-space>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import CdcStreamsPanel from '../components/CdcStreamsPanel.vue';
import KafkaStreamsPanel from '../components/KafkaStreamsPanel.vue';
import BatchSyncWizardDrawer from '../components/BatchSyncWizardDrawer.vue';

const integrationTab = ref<'batch' | 'cdc' | 'kafka'>('batch');
const datasources = ref<any[]>([]);
const sourceTables = ref<string[]>([]);
const tasks = ref<any[]>([]);
const logs = ref<any[]>([]);
const dirFilter = ref('ALL');
const batchGroupFilter = ref('');
const selectedTaskCodes = ref<string[]>([]);
const loading = ref(false);
const runningCode = ref('');
const batchRunning = ref(false);

const drawerVisible = ref(false);
const batchWizardVisible = ref(false);
const batchResultVisible = ref(false);
const batchExecSummary = ref<any>(null);
const isEdit = ref(false);
const step = ref(1);
const dirtyDrawerVisible = ref(false);
const dirtyLoading = ref(false);
const dirtyRecords = ref<any[]>([]);
const activeDirtyRun = ref<any>(null);
const ckptDrawerVisible = ref(false);
const ckptLoading = ref(false);
const checkpoints = ref<any[]>([]);
const activeCkptRun = ref<any>(null);
const resumingRunId = ref('');

const form = reactive({
  taskCode: '',
  taskName: '',
  direction: 'INGEST',
  sourceDsCode: 'ds_local_duckdb',
  sourceTable: '',
  whereClause: '',
  targetDsCode: 'ds_local_duckdb',
  targetTable: '',
  fieldMappings: [] as Array<{ sourceCol: string; targetCol: string; expression: string; enabled: boolean }>,
  syncMode: 'UPSERT',
  engineMode: 'JDBC',
  incrementalCol: '',
  primaryKeyCol: '',
  lastWatermark: '',
  watermarkLookbackSec: 0,
  batchSize: 2000,
  splitPk: '',
  parallelism: 4,
  maxRowsPerSec: 0,
  maxMbPerSec: 0,
  maxSourceConcurrency: 0,
  maxDirtyRecords: 0,
  maxDirtyRatioPct: 0,
  atomicSwap: true,
  upsertStrategy: 'AUTO',
  schemaEvolution: 'ADD_COLUMN',
  maxRetries: 2,
  retryBackoffMs: 500,
  cronExpression: '',
  autoLineage: true,
  autoMetadata: true,
  autoDqc: false,
});

function countByDir(d: string) {
  return tasks.value.filter((t) => t.direction === d).length;
}
function dirLabel(d: string) {
  if (d === 'INGEST') return '入仓采集';
  if (d === 'SHARE') return '数据共享';
  return '跨库直传';
}
function dirColor(d: string) {
  if (d === 'INGEST') return 'cyan';
  if (d === 'SHARE') return 'purple';
  return 'arcoblue';
}

async function loadTasks() {
  loading.value = true;
  try {
    tasks.value = (await dmpApi.listSyncTasks(dirFilter.value, batchGroupFilter.value || undefined)).items || [];
    const existingSet = new Set(tasks.value.map((t) => t.task_code));
    selectedTaskCodes.value = selectedTaskCodes.value.filter((c) => existingSet.has(c));
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    loading.value = false;
  }
}

async function loadAll() {
  try {
    const [ds, lg] = await Promise.all([dmpApi.listDatasources(), dmpApi.listSyncLogs()]);
    datasources.value = ds.items || [];
    logs.value = lg.items || [];
  } catch {
    // ignore
  }
  await loadTasks();
}

async function loadSourceTables() {
  if (!form.sourceDsCode) return;
  try {
    sourceTables.value = (await dmpApi.introspectTables(form.sourceDsCode)).items || [];
  } catch {
    sourceTables.value = [];
  }
}

async function loadSourceColumns() {
  if (!form.sourceDsCode || !form.sourceTable) return;
  try {
    const cols = (await dmpApi.introspectColumns(form.sourceDsCode, form.sourceTable)).items || [];
    form.fieldMappings = cols.map((c: any) => {
      const colName = c.column_name || c.COLUMN_NAME;
      return { sourceCol: colName, targetCol: colName, expression: '', enabled: true };
    });
  } catch {
    // keep existing
  }
}

async function openWizard(record: any | null) {
  step.value = 1;
  if (record) {
    isEdit.value = true;
    form.taskCode = record.task_code;
    form.taskName = record.task_name;
    form.direction = record.direction;
    form.sourceDsCode = record.source_ds_code;
    form.sourceTable = record.source_table;
    form.whereClause = record.where_clause || '';
    form.targetDsCode = record.target_ds_code;
    form.targetTable = record.target_table;
    form.fieldMappings = record.fieldMappings || [];
    form.syncMode = record.sync_mode;
    form.engineMode = record.engine_mode;
    form.incrementalCol = record.incremental_col || '';
    form.primaryKeyCol = record.primary_key_col || '';
    form.lastWatermark = record.last_watermark || '';
    form.watermarkLookbackSec = Number(record.watermark_lookback_sec || 0);
    form.batchSize = record.batch_size || 2000;
    form.splitPk = record.split_pk || '';
    form.parallelism = record.parallelism || 4;
    form.maxRowsPerSec = Number(record.max_rows_per_sec || 0);
    form.maxMbPerSec = Math.round(Number(record.max_bytes_per_sec || 0) / (1024 * 1024));
    form.maxSourceConcurrency = Number(record.max_source_concurrency || 0);
    form.maxDirtyRecords = Number(record.max_dirty_records || 0);
    form.maxDirtyRatioPct = Math.round(Number(record.max_dirty_ratio || 0) * 100);
    form.atomicSwap = record.atomic_swap === undefined ? true : Boolean(record.atomic_swap);
    form.upsertStrategy = record.upsert_strategy || 'AUTO';
    form.schemaEvolution = record.schema_evolution || 'ADD_COLUMN';
    form.maxRetries = record.max_retries === undefined ? 2 : Number(record.max_retries);
    form.retryBackoffMs = record.retry_backoff_ms === undefined ? 500 : Number(record.retry_backoff_ms);
    form.cronExpression = record.cron_expression || '';
    form.autoLineage = Boolean(record.auto_lineage);
    form.autoMetadata = Boolean(record.auto_metadata);
    form.autoDqc = Boolean(record.auto_dqc);
  } else {
    isEdit.value = false;
    Object.assign(form, {
      taskCode: '',
      taskName: '',
      direction: 'INGEST',
      sourceDsCode: 'ds_local_duckdb',
      sourceTable: '',
      whereClause: '',
      targetDsCode: 'ds_local_duckdb',
      targetTable: '',
      fieldMappings: [],
      syncMode: 'UPSERT',
      engineMode: 'JDBC',
      incrementalCol: '',
      primaryKeyCol: '',
      lastWatermark: '',
      watermarkLookbackSec: 0,
      batchSize: 2000,
      splitPk: '',
      parallelism: 4,
      maxRowsPerSec: 0,
      maxMbPerSec: 0,
      maxSourceConcurrency: 0,
      maxDirtyRecords: 0,
      maxDirtyRatioPct: 0,
      atomicSwap: true,
      upsertStrategy: 'AUTO',
      schemaEvolution: 'ADD_COLUMN',
      maxRetries: 2,
      retryBackoffMs: 500,
      cronExpression: '',
      autoLineage: true,
      autoMetadata: true,
      autoDqc: false,
    });
  }
  drawerVisible.value = true;
  await loadSourceTables();
}

async function openDirtyDrawer(logRow: any) {
  activeDirtyRun.value = logRow;
  dirtyDrawerVisible.value = true;
  dirtyLoading.value = true;
  try {
    const res = await dmpApi.listSyncDirtyRecords({
      taskCode: logRow.task_code,
      runId: logRow.run_id || undefined,
      limit: 150,
    });
    dirtyRecords.value = res.items || [];
  } catch (e: any) {
    Message.error(`加载脏数据审计失败：${e.message}`);
  } finally {
    dirtyLoading.value = false;
  }
}

async function openCheckpointDrawer(logRow: any) {
  activeCkptRun.value = logRow;
  ckptDrawerVisible.value = true;
  ckptLoading.value = true;
  try {
    const res = await dmpApi.listSyncCheckpoints({
      taskCode: logRow.task_code,
      runId: logRow.run_id || undefined,
      limit: 100,
    });
    checkpoints.value = res.items || [];
  } catch (e: any) {
    Message.error(`加载分片进度失败：${e.message}`);
  } finally {
    ckptLoading.value = false;
  }
}

async function resumeRun(logRow: any) {
  if (!logRow?.task_code) return;
  resumingRunId.value = logRow.run_id || logRow.task_code;
  try {
    const res = await dmpApi.resumeSyncTask(logRow.task_code, logRow.run_id || undefined);
    Message.success(
      `断点续传完成：跳过 ${res.skippedShards || 0} 片，重跑写入 ${res.writtenRows} 行（${res.durationMs}ms）`
    );
    ckptDrawerVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(`断点续传失败：${e.message}`);
    await loadAll();
  } finally {
    resumingRunId.value = '';
  }
}

async function submitTask() {
  try {
    await dmpApi.saveSyncTask({
      ...form,
      maxBytesPerSec: (form.maxMbPerSec || 0) * 1024 * 1024,
      maxDirtyRatio: Number(((form.maxDirtyRatioPct || 0) / 100).toFixed(4)),
    });
    Message.success('数据集成任务已保存');
    drawerVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function runTask(code: string) {
  runningCode.value = code;
  try {
    const res = await dmpApi.runSyncTask(code);
    const dirtyTip = res.dirtyRows > 0 ? `，隔离脏数据 ${res.dirtyRows} 行` : '';
    const strategyTip = res.writeStrategy ? ` [${res.writeStrategy}]` : '';
    Message.success(`执行成功${strategyTip}：读 ${res.readRows} / 写 ${res.writtenRows}${dirtyTip} (${res.durationMs}ms)`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
    await loadAll();
  } finally {
    runningCode.value = '';
  }
}

async function removeTask(code: string) {
  try {
    await dmpApi.deleteSyncTask(code);
    Message.success(`已删除任务 ${code}`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function filterByBatchGroup(group: string) {
  batchGroupFilter.value = group;
  await loadTasks();
}

async function clearBatchGroupFilter() {
  batchGroupFilter.value = '';
  await loadTasks();
}

async function runBatchGroup(group: string) {
  batchRunning.value = true;
  try {
    const res = await dmpApi.runBatchSyncTasks({ batchGroup: group, concurrency: 2 });
    batchExecSummary.value = res;
    batchResultVisible.value = true;
    Message.success(`整组执行完成：成功 ${res.successCount} / ${res.total}，写入 ${res.totalWrittenRows} 行`);
    await loadAll();
  } catch (e: any) {
    Message.error(`整组执行失败：${e.message}`);
  } finally {
    batchRunning.value = false;
  }
}

async function runSelectedTasks() {
  if (selectedTaskCodes.value.length === 0) return;
  batchRunning.value = true;
  try {
    const res = await dmpApi.runBatchSyncTasks({ taskCodes: selectedTaskCodes.value, concurrency: 2 });
    batchExecSummary.value = res;
    batchResultVisible.value = true;
    Message.success(`批量执行完成：成功 ${res.successCount} / ${res.total}，写入 ${res.totalWrittenRows} 行`);
    await loadAll();
  } catch (e: any) {
    Message.error(`批量执行失败：${e.message}`);
  } finally {
    batchRunning.value = false;
  }
}

async function deleteSelectedTasks() {
  if (selectedTaskCodes.value.length === 0) return;
  try {
    const res = await dmpApi.deleteBatchSyncTasks(selectedTaskCodes.value);
    Message.success(`已批量删除 ${res.deletedCount} 个任务`);
    selectedTaskCodes.value = [];
    await loadAll();
  } catch (e: any) {
    Message.error(`批量删除失败：${e.message}`);
  }
}

async function onBatchWizardCompleted(res: any) {
  if (res?.batchGroup) {
    batchGroupFilter.value = res.batchGroup;
  }
  await loadAll();
  if (res?.execution) {
    batchExecSummary.value = res.execution;
    batchResultVisible.value = true;
  }
}

onMounted(loadAll);
</script>

<style scoped>
.flow-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-radius: 10px;
  background: var(--dmp-accent-soft);
  border: 1px dashed var(--dmp-accent);
  margin-bottom: 18px;
}
.flow-node {
  flex: 1;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  padding: 8px 12px;
}
.flow-label {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.flow-val {
  font-size: 12.5px;
  font-weight: 600;
  margin-top: 2px;
}
.flow-mid {
  font-size: 12px;
  font-weight: 700;
  color: var(--dmp-accent);
  white-space: nowrap;
}
</style>
