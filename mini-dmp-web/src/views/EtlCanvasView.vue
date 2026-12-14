<template>
  <!-- 一级视图：ETL 转换列表 & 元数据注入（MDI 批量模板） -->
  <div v-if="viewMode === 'list'" class="etl-list-page">
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px">
        <a-space>
          <a-radio-group v-model="listSubTab" type="button" size="small">
            <a-radio value="transforms">ETL 转换（{{ transforms.length }}）</a-radio>
            <a-radio value="mdi">元数据注入 MDI（{{ mdiJobs.length }}）</a-radio>
          </a-radio-group>
          <a-input-search
            v-if="listSubTab === 'transforms'"
            v-model="keyword"
            size="small"
            placeholder="搜索 ETL 转换名称或编码..."
            style="width: 220px"
            allow-clear
          />
          <a-button size="small" @click="loadList">刷新</a-button>
        </a-space>
        <a-button v-if="listSubTab === 'transforms'" type="primary" size="small" @click="openNewModal">
          <template #icon><icon-plus /></template>
          新建 ETL 转换
        </a-button>
        <a-button v-else type="primary" size="small" @click="openMdiModal()">
          <template #icon><icon-plus /></template>
          新建 MDI 批量模板
        </a-button>
      </div>

      <a-table
        v-if="listSubTab === 'transforms'"
        :data="filteredTransforms"
        :loading="listLoading"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="转换名称" :width="230">
            <template #cell="{ record }">
              <a-link style="font-weight: 600" @click="enterCanvas(record.transform_code)">
                {{ record.transform_name }}
              </a-link>
              <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.transform_code }}</div>
            </template>
          </a-table-column>
          <a-table-column title="加工链路说明" data-index="description" />
          <a-table-column title="算子 / 连线" :width="120">
            <template #cell="{ record }">
              <a-tag color="arcoblue" bordered size="small">
                {{ (record.graph?.nodes || []).length }} 步 / {{ (record.graph?.edges || []).length }} 边
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="流控 / 脏数据熔断" :width="195">
            <template #cell="{ record }">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                {{ record.max_rows_per_sec > 0 ? `${record.max_rows_per_sec}行/s` : '不限速' }}
                · 错≤{{ record.max_error_records }}行/{{ record.max_error_pct }}%
              </span>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="230">
            <template #cell="{ record }">
              <a-space>
                <a-button size="mini" type="primary" @click="enterCanvas(record.transform_code)">画布设计</a-button>
                <a-button
                  size="mini"
                  type="outline"
                  :loading="runningCode === record.transform_code"
                  @click="runFromList(record.transform_code)"
                >
                  运行
                </a-button>
                <a-popconfirm content="确认删除该 ETL 转换？" @ok="deleteItem(record.transform_code)">
                  <a-button size="mini" status="danger">删除</a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>

      <!-- 元数据注入（MDI 批量表模板）列表 -->
      <div v-else>
        <a-table :data="mdiJobs" :loading="listLoading" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
          <template #columns>
            <a-table-column title="MDI 批量任务" :width="230">
              <template #cell="{ record }">
                <strong>{{ record.mdi_name }}</strong>
                <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.mdi_code }}</div>
              </template>
            </a-table-column>
            <a-table-column title="复用模板转换" :width="165">
              <template #cell="{ record }">
                <a-tag color="purple" bordered size="small">{{ record.template_transform_code }}</a-tag>
              </template>
            </a-table-column>
            <a-table-column title="注入表数量 / 并发" :width="140">
              <template #cell="{ record }">
                {{ (record.mappings || []).length }} 张表 · 并发 {{ record.parallelism }}
              </template>
            </a-table-column>
            <a-table-column title="最近执行" :width="260">
              <template #cell="{ record }">
                <a-tag v-if="record.last_status" :color="record.last_status === 'SUCCESS' ? 'green' : 'orange'" size="small" style="margin-right: 6px">
                  {{ record.last_status }}
                </a-tag>
                <span style="font-size: 12px; color: var(--dmp-text-secondary)">{{ record.last_summary || '尚未运行' }}</span>
              </template>
            </a-table-column>
            <a-table-column title="操作" :width="230">
              <template #cell="{ record }">
                <a-space size="mini">
                  <a-button size="mini" type="primary" :loading="runningMdiCode === record.mdi_code" @click="runMdiJob(record.mdi_code)">
                    批量执行
                  </a-button>
                  <a-button size="mini" @click="openMdiModal(record)">编辑映射</a-button>
                  <a-popconfirm content="确认删除该 MDI 批量任务？" @ok="deleteMdiJob(record.mdi_code)">
                    <a-button size="mini" status="danger">删除</a-button>
                  </a-popconfirm>
                </a-space>
              </template>
            </a-table-column>
          </template>
        </a-table>

        <div v-if="mdiLastResult" style="margin-top: 14px">
          <a-alert :type="mdiLastResult.status === 'SUCCESS' ? 'success' : 'warning'" closable style="margin-bottom: 8px" @close="mdiLastResult = null">
            <strong>{{ mdiLastResult.mdiCode }}</strong>：{{ mdiLastResult.summary }}
          </a-alert>
          <a-table :data="mdiLastResult.results || []" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="注入源表" data-index="sourceTable" />
              <a-table-column title="注入目标表" data-index="targetTable" />
              <a-table-column title="WHERE 条件" data-index="whereClause" />
              <a-table-column title="状态" :width="95">
                <template #cell="{ record }">
                  <a-tag :color="record.status === 'SUCCESS' ? 'green' : 'red'" size="small">{{ record.status }}</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="写入行数" data-index="writtenRows" :width="95" />
              <a-table-column title="耗时(ms)" data-index="durationMs" :width="85" />
              <a-table-column title="说明" data-index="message" :ellipsis="true" :tooltip="true" />
            </template>
          </a-table>
        </div>
      </div>
    </div>
  </div>

  <!-- 二级视图：全屏 Kettle 风格流式 ETL 画布 -->
  <div v-else class="etl-editor-shell">
    <div class="etl-toolbar">
      <div class="etl-tb-left">
        <a-button size="small" style="flex-shrink: 0" @click="exitCanvas">
          <template #icon><icon-left /></template>
          返回
        </a-button>
        <div class="etl-title-wrap" :title="`${current.transformName} (${current.transformCode})`">
          <strong class="etl-title-name">{{ current.transformName }}</strong>
          <span class="etl-code-tag">{{ current.transformCode }}</span>
        </div>
      </div>

      <div class="etl-tb-right">
        <a-tag v-if="isStreamRunning" color="green" size="small" bordered>
          流运行中 · Tick {{ streamStatus?.ticks ?? 0 }}
        </a-tag>
        <a-select v-model="current.runConfig" size="small" style="width: 146px">
          <a-option value="LOCAL_STREAM">流式行引擎 (Stream)</a-option>
          <a-option value="DUCKDB_ELT">DuckDB 下推 (ELT)</a-option>
          <a-option value="CLUSTER_DISTRIBUTED">集群分发 (Cluster)</a-option>
        </a-select>
        <a-button size="small" @click="inspectCompiledSql">下推 SQL</a-button>
        <a-tooltip :content="`流控: ${current.maxRowsPerSec > 0 ? current.maxRowsPerSec + '行/s' : '不限'} · 熔断≤${current.maxErrorRecords}行/${current.maxErrorPct}% · 攒批${current.flushIntervalMs}ms · 队列${current.channelCapacity}`">
          <a-button size="small" @click="settingsModal = true">流控/熔断</a-button>
        </a-tooltip>
        <a-button size="small" type="outline" :loading="saving" @click="saveCurrent">保存</a-button>
        <template v-if="hasStreamingInput || isStreamRunning">
          <a-button
            v-if="!isStreamRunning"
            size="small"
            status="success"
            type="primary"
            :loading="streamStarting"
            @click="startStreamJob"
          >
            <template #icon><icon-play-arrow /></template>
            启动长驻流
          </a-button>
          <a-button
            v-else
            size="small"
            status="danger"
            type="primary"
            :loading="streamStopping"
            @click="stopStreamJob"
          >
            停止流作业
          </a-button>
        </template>
        <a-button type="primary" size="small" :loading="running" @click="runCurrent">
          <template #icon><icon-play-arrow /></template>
          试运行
        </a-button>
      </div>
    </div>

    <div class="etl-body">
      <!-- 左侧 Kettle 分类算子面板 -->
      <div class="etl-palette">
        <div v-for="group in stepGroups" :key="group.title" class="etl-p-group">
          <div class="etl-p-group-title">{{ group.title }}</div>
          <div
            v-for="item in group.items"
            :key="item.type"
            class="etl-p-item"
            draggable="true"
            @dragstart="(e) => e.dataTransfer?.setData('etlStepType', item.type)"
          >
            <div class="etl-p-dot" :style="{ background: item.color }">{{ item.short }}</div>
            <div>
              <div class="etl-p-name">{{ item.label }}</div>
              <div class="etl-p-desc">{{ item.desc }}</div>
            </div>
          </div>
        </div>
      </div>

      <!-- 中央画布 + 底部 Step Metrics / 单步数据预览面板（支持占满画布/恢复默认/收起） -->
      <div ref="centerRef" class="etl-center">
        <!-- 画布顶部悬浮辅助条（快搜提示 + 缩放与自动排版，不挤占顶部工具栏） -->
        <div v-show="bottomMode !== 'maximized'" class="etl-canvas-hud">
          <div class="etl-canvas-pill etl-pill-btn" @click="openQuickAddAtCenter">
            双击画布或按 <code>/</code> 快搜算子
          </div>
          <div class="etl-canvas-pill">
            <a-button-group size="mini">
              <a-button @click="zoom = Math.max(0.5, Number((zoom - 0.1).toFixed(1)))">-</a-button>
              <a-button @click="zoom = 1">{{ Math.round(zoom * 100) }}%</a-button>
              <a-button @click="zoom = Math.min(1.5, Number((zoom + 0.1).toFixed(1)))">+</a-button>
            </a-button-group>
            <a-button size="mini" type="text" @click="autoLayout">自动排版</a-button>
          </div>
        </div>

        <div
          v-show="bottomMode !== 'maximized'"
          ref="canvasRef"
          class="etl-canvas"
          @dragover.prevent
          @drop="onDropStep"
          @click="onCanvasClick"
          @dblclick="onCanvasDblClick"
        >
          <div class="etl-stage" :style="{ transform: `scale(${zoom})`, transformOrigin: '0 0' }">
            <svg class="etl-edges" width="2400" height="1400">
              <defs>
                <marker id="etlArrMain" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                  <path d="M 0 1 L 10 5 L 0 9 z" fill="#64748b" />
                </marker>
                <marker id="etlArrTrue" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                  <path d="M 0 1 L 10 5 L 0 9 z" fill="#00b42a" />
                </marker>
                <marker id="etlArrFalse" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                  <path d="M 0 1 L 10 5 L 0 9 z" fill="#ff7d00" />
                </marker>
                <marker id="etlArrErr" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                  <path d="M 0 1 L 10 5 L 0 9 z" fill="#f53f3f" />
                </marker>
              </defs>

              <g v-for="(edge, idx) in current.edges" :key="`${edge.from}-${edge.to}-${idx}`">
                <path
                  :d="edgePath(edge)"
                  fill="none"
                  stroke="transparent"
                  stroke-width="14"
                  style="cursor: pointer; pointer-events: stroke"
                  @click.stop="selectedEdgeIdx = idx; selectedNodeId = null"
                />
                <path
                  :d="edgePath(edge)"
                  fill="none"
                  :stroke="hopColor(edge.hopType)"
                  :stroke-width="selectedEdgeIdx === idx ? 3.2 : 2"
                  :stroke-dasharray="edge.hopType === 'ERROR' ? '6 4' : undefined"
                  :marker-end="hopMarker(edge.hopType)"
                  style="pointer-events: none"
                />
              </g>

              <path
                v-if="dragLink"
                :d="dragLinkPath"
                fill="none"
                stroke="#165dff"
                stroke-width="2"
                stroke-dasharray="5 4"
              />
            </svg>

            <div
              v-for="n in current.nodes"
              :key="n.id"
              class="etl-node"
              :class="[stepStatusClass(n.id), { selected: selectedNodeId === n.id }]"
              :style="{ left: n.x + 'px', top: n.y + 'px' }"
              @click.stop="selectedNodeId = n.id; selectedEdgeIdx = null"
              @mousedown.stop="onNodeMouseDown($event, n)"
              @mouseup.stop="onNodeMouseUp(n)"
              @dblclick.stop="openStepDrawer(n)"
            >
              <div class="etl-node-bar" :style="{ background: stepMeta(n.type).color }" />
              <div class="etl-port etl-port-in" @mouseup.stop="finishLinkTo(n.id)" />
              <div class="etl-port etl-port-out" @mousedown.stop="startDragLink($event, n)" />

              <div class="etl-node-body">
                <div class="etl-node-head">
                  <div class="etl-node-dot" :style="{ background: stepMeta(n.type).color }">{{ stepMeta(n.type).short }}</div>
                  <div class="etl-node-title" :title="n.title">{{ n.title }}</div>
                  <a-button size="mini" type="text" class="etl-cfg-btn" @mousedown.stop @click.stop="openStepDrawer(n)">
                    <icon-settings />
                  </a-button>
                </div>
                <div class="etl-node-sub">{{ stepSummary(n) }}</div>
                <div class="etl-node-foot">
                  <span>{{ stepMeta(n.type).label }}</span>
                  <span v-if="metricsByStep[n.id]" class="etl-metric-badge">
                    读{{ metricsByStep[n.id].readRows }} / 写{{ metricsByStep[n.id].writtenRows }}
                  </span>
                </div>
              </div>
            </div>
          </div>

          <!-- 悬浮快捷操作条（选中节点可单步预览/配置/删；选中边可切换 Hop 类型） -->
          <div v-if="selectedNode || selectedEdge" class="etl-float-bar" @click.stop @dblclick.stop>
            <template v-if="selectedNode">
              <span style="font-size: 12px; font-weight: 600">{{ selectedNode.title }}</span>
              <a-button size="mini" type="outline" :loading="previewLoading" @click="previewNode(selectedNode)">
                预览前 50 行
              </a-button>
              <a-button size="mini" type="primary" @click="openStepDrawer(selectedNode)">配置</a-button>
              <a-button size="mini" status="danger" @click="deleteSelectedNode">删除</a-button>
            </template>
            <template v-else-if="selectedEdge">
              <span style="font-size: 12px">连线类型 (Hop)：</span>
              <a-radio-group v-model="selectedEdge.hopType" type="button" size="mini">
                <a-radio value="MAIN">主数据流</a-radio>
                <a-radio value="TRUE">满足条件</a-radio>
                <a-radio value="FALSE">不满足条件</a-radio>
                <a-radio value="ERROR">错误分流</a-radio>
              </a-radio-group>
              <a-button size="mini" status="danger" @click="removeSelectedEdge">删除连线</a-button>
            </template>
          </div>
        </div>

        <!-- Hop 风格算子快搜浮窗（双击画布空白处或按 / 呼出） -->
        <div
          v-if="quickAdd.visible"
          class="etl-quick-add"
          :style="{ left: quickAdd.popupX + 'px', top: quickAdd.popupY + 'px' }"
          @click.stop
          @dblclick.stop
        >
          <div class="etl-qa-input-wrap">
            <input
              ref="quickAddInputRef"
              v-model="quickAdd.query"
              class="etl-qa-input"
              placeholder="搜索算子名称 / 英文编码 / 功能…"
              @keydown.down.prevent="moveQuickAdd(1)"
              @keydown.up.prevent="moveQuickAdd(-1)"
              @keydown.enter.prevent="confirmQuickAdd()"
              @keydown.esc.prevent="quickAdd.visible = false"
            />
            <span class="etl-qa-kbd">ESC</span>
          </div>
          <div v-if="quickAddConnectFromTitle" class="etl-qa-connect-tip">
            添加后将自动连线自：<strong>{{ quickAddConnectFromTitle }}</strong>
          </div>
          <div class="etl-qa-list">
            <div
              v-for="(item, idx) in quickAddItems"
              :key="item.type"
              class="etl-qa-item"
              :class="{ active: idx === quickAdd.activeIdx }"
              @mouseenter="quickAdd.activeIdx = idx"
              @click="selectQuickAdd(item.type)"
            >
              <div class="etl-p-dot" :style="{ background: item.color }">{{ item.short }}</div>
              <div class="etl-qa-main">
                <div class="etl-qa-title">
                  <span>{{ item.label }}</span>
                  <span class="etl-qa-type">{{ item.type }}</span>
                </div>
                <div class="etl-qa-desc">{{ item.desc }}</div>
              </div>
              <span v-if="idx === quickAdd.activeIdx" class="etl-qa-enter">↵</span>
            </div>
            <div v-if="!quickAddItems.length" class="etl-qa-empty">无匹配算子</div>
          </div>
          <div class="etl-qa-foot">
            <span>↑↓ 切换</span>
            <span>Enter 插入</span>
            <span>/ 或 ⌘K 呼出</span>
          </div>
        </div>

        <!-- 底部面板：Step Metrics / 单步预览 / 错误样本 / 历史回放 / 单元测试（支持占满画布 / 恢复默认 / 收起） -->
        <div class="etl-bottom-panel" :class="bottomMode">
          <div class="etl-bottom-hdr">
            <a-space size="small">
              <a-radio-group v-model="bottomTab" type="button" size="mini" @change="() => { if (bottomMode === 'collapsed') bottomMode = 'normal'; }">
                <a-radio value="metrics">Step Metrics（{{ stepMetrics.length }}）</a-radio>
                <a-radio value="stream">
                  流批监控 / 背压{{ isStreamRunning ? ' · 运行中' : checkpoints.length ? ` (${checkpoints.length})` : '' }}
                </a-radio>
                <a-radio value="preview">
                  单步预览{{ previewData ? ` · ${previewData.stepName} (${previewData.totalPreviewed}行)` : '' }}
                </a-radio>
                <a-radio value="errors">错误样本（{{ errorSamples.length }}）</a-radio>
                <a-radio value="history">历史回放（{{ runLogs.length }}）</a-radio>
                <a-radio value="tests">单元测试（{{ unitTests.length }}）</a-radio>
              </a-radio-group>
              <a-tag v-if="replayRun" color="purple" size="small" closable @close="replayRun = null">
                回放 #{{ replayRun.id }} · {{ replayRun.engine_used || 'LOCAL_STREAM' }} · {{ replayRun.duration_ms }}ms
              </a-tag>
              <template v-if="bottomTab === 'stream'">
                <a-button size="mini" type="outline" @click="() => refreshStreamStatus(false)">刷新状态</a-button>
                <a-popconfirm content="确认清空该转换的持久化 Checkpoint 位点？" @ok="resetCurrentCheckpoints">
                  <a-button size="mini" status="warning" :disabled="!checkpoints.length">重置位点</a-button>
                </a-popconfirm>
              </template>
              <a-button
                v-if="bottomTab === 'preview' && previewData?.rows?.length"
                size="mini"
                type="text"
                @click="exportPreviewCsv"
              >
                导出 CSV
              </a-button>
              <template v-if="bottomTab === 'tests'">
                <a-button size="mini" type="primary" @click="openUnitTestModal()">+ 新建用例</a-button>
                <a-button size="mini" type="outline" :loading="runningTests" :disabled="!unitTests.length" @click="runAllTests">
                  一键全部回归
                </a-button>
              </template>
            </a-space>
            <a-space size="mini">
              <a-button
                v-if="bottomMode !== 'maximized'"
                size="mini"
                type="text"
                @click="bottomMode = 'maximized'"
              >
                <template #icon><icon-fullscreen /></template>
                占满画布
              </a-button>
              <a-button
                v-else
                size="mini"
                type="text"
                @click="bottomMode = 'normal'"
              >
                <template #icon><icon-fullscreen-exit /></template>
                恢复默认
              </a-button>
              <a-button
                size="mini"
                type="text"
                @click="bottomMode = bottomMode === 'collapsed' ? 'normal' : 'collapsed'"
              >
                {{ bottomMode === 'collapsed' ? '展开' : '收起' }}
              </a-button>
            </a-space>
          </div>

          <div v-if="bottomMode !== 'collapsed'" class="etl-bottom-body">
            <a-table
              v-if="bottomTab === 'metrics'"
              :data="stepMetrics"
              :pagination="false"
              size="mini"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="步骤名称" data-index="stepName" />
                <a-table-column title="类型" data-index="stepType" :width="135" />
                <a-table-column title="读入行数" data-index="readRows" :width="90" />
                <a-table-column title="写出行数" data-index="writtenRows" :width="90" />
                <a-table-column title="过滤分支" data-index="rejectedRows" :width="85" />
                <a-table-column title="错误/脏行" data-index="errorRows" :width="85" />
                <a-table-column title="速率(r/s)" data-index="rowsPerSec" :width="90" />
                <a-table-column title="状态" :width="90">
                  <template #cell="{ record }">
                    <a-tag :color="record.status === 'SUCCESS' ? 'green' : record.status === 'FAILED' ? 'red' : 'arcoblue'" size="small" bordered>
                      {{ record.status }}
                    </a-tag>
                  </template>
                </a-table-column>
              </template>
            </a-table>

            <a-spin v-else-if="bottomTab === 'preview'" :loading="previewLoading" style="width: 100%">
              <a-table
                v-if="previewData && previewData.rows.length"
                :data="previewData.rows"
                :pagination="bottomMode === 'maximized' ? { pageSize: 20 } : false"
                size="mini"
                :scroll="{ x: 860, y: bottomMode === 'maximized' ? 520 : 185 }"
                :bordered="{ wrapper: true, cell: false }"
              >
                <template #columns>
                  <a-table-column v-for="col in previewData.columns" :key="col" :title="col" :data-index="col" :ellipsis="true" :tooltip="true" />
                </template>
              </a-table>
              <a-empty v-else description="选中画布上任意算子并点击「预览前 50 行」，即可在此查看实时输出数据" />
            </a-spin>

            <div v-else-if="bottomTab === 'errors'">
              <a-table
                v-if="errorSamples.length"
                :data="errorSamples"
                :pagination="bottomMode === 'maximized' ? { pageSize: 20 } : false"
                size="mini"
                :scroll="{ x: 860, y: bottomMode === 'maximized' ? 520 : 185 }"
                :bordered="{ wrapper: true, cell: false }"
              >
                <template #columns>
                  <a-table-column v-for="col in errorSampleColumns" :key="col" :title="col" :data-index="col" :ellipsis="true" :tooltip="true" />
                </template>
              </a-table>
              <a-empty v-else description="当前运行无错误/脏数据样本" />
            </div>

            <div v-else-if="bottomTab === 'history'">
              <a-table
                :data="runLogs"
                :pagination="false"
                size="mini"
                :scroll="{ y: bottomMode === 'maximized' ? 520 : 185 }"
                :bordered="{ wrapper: true, cell: false }"
              >
                <template #columns>
                  <a-table-column title="ID" data-index="id" :width="65" />
                  <a-table-column title="执行引擎" :width="150">
                    <template #cell="{ record }">
                      <a-tag :color="record.engine_used === 'DUCKDB_ELT' ? 'green' : 'arcoblue'" size="small" bordered>
                        {{ record.engine_used || 'LOCAL_STREAM' }}
                      </a-tag>
                    </template>
                  </a-table-column>
                  <a-table-column title="状态" :width="90">
                    <template #cell="{ record }">
                      <a-tag :color="record.status === 'SUCCESS' ? 'green' : 'red'" size="small">{{ record.status }}</a-tag>
                    </template>
                  </a-table-column>
                  <a-table-column title="读 / 写 / 错" :width="150">
                    <template #cell="{ record }">{{ record.total_read_rows }} / {{ record.total_written_rows }} / {{ record.total_error_rows }}</template>
                  </a-table-column>
                  <a-table-column title="耗时(ms)" data-index="duration_ms" :width="85" />
                  <a-table-column title="说明" data-index="message" :ellipsis="true" :tooltip="true" />
                  <a-table-column title="操作" :width="110">
                    <template #cell="{ record }">
                      <a-button size="mini" type="outline" @click="replayHistoricalRun(record)">画布回放</a-button>
                    </template>
                  </a-table-column>
                </template>
              </a-table>
            </div>

            <div v-else-if="bottomTab === 'stream'">
              <div class="etl-stream-grid">
                <div class="etl-stream-kpi">
                  <div class="etl-stream-kpi-label">引擎模式 / 流状态</div>
                  <div class="etl-stream-kpi-val">
                    <a-tag :color="isStreamRunning ? 'green' : streamStatus?.status === 'STOPPED' ? 'orange' : 'arcoblue'" size="small">
                      {{ streamStatus?.status || 'IDLE' }}
                    </a-tag>
                    <span style="font-size: 11px; color: var(--dmp-text-muted); margin-left: 6px">
                      {{ activeTelemetry.engineMode }}
                    </span>
                  </div>
                  <div class="etl-stream-kpi-sub">
                    微批轮次 {{ activeTelemetry.ticks }} · 读 {{ activeTelemetry.totalReadRows }} / 写 {{ activeTelemetry.totalWrittenRows }}
                  </div>
                </div>
                <div class="etl-stream-kpi">
                  <div class="etl-stream-kpi-label">定时攒批 (Micro-Batch Flush)</div>
                  <div class="etl-stream-kpi-val">
                    {{ activeTelemetry.flushIntervalMs }} ms
                    <span style="font-size: 11px; font-weight: 500; color: var(--dmp-text-secondary); margin-left: 6px">
                      共 {{ activeTelemetry.flushCount }} 次
                    </span>
                  </div>
                  <div class="etl-stream-kpi-sub">
                    定时触发 {{ activeTelemetry.timeTriggeredFlushes }} 次 · 批满触发 {{ activeTelemetry.sizeTriggeredFlushes }} 次
                  </div>
                </div>
                <div class="etl-stream-kpi">
                  <div class="etl-stream-kpi-label">Changelog 语义 (+I / +U / -D)</div>
                  <div class="etl-stream-kpi-val" style="display: flex; gap: 4px; align-items: center">
                    <a-tag color="green" size="small">+I {{ activeTelemetry.changelogCounts.insert }}</a-tag>
                    <a-tag color="arcoblue" size="small">+U {{ activeTelemetry.changelogCounts.update }}</a-tag>
                    <a-tag color="red" size="small">-D {{ activeTelemetry.changelogCounts.delete }}</a-tag>
                  </div>
                  <div class="etl-stream-kpi-sub">
                    最新位点：{{ activeTelemetry.lastCheckpointOffset || '暂无' }}
                  </div>
                </div>
                <div class="etl-stream-kpi">
                  <div class="etl-stream-kpi-label">BoundedChannel 背压与队列</div>
                  <div class="etl-stream-kpi-val">
                    背压 {{ activeTelemetry.backpressureEvents }} 次
                    <span style="font-size: 11px; font-weight: 500; color: var(--dmp-text-secondary); margin-left: 6px">
                      等待 {{ activeTelemetry.backpressureWaitMs }} ms
                    </span>
                  </div>
                  <div class="etl-stream-kpi-sub">
                    队列峰值 {{ activeTelemetry.peakChannelDepth }} / 容量 {{ activeTelemetry.channelCapacity }}
                  </div>
                </div>
              </div>

              <template v-if="activeChannels.length">
                <div class="etl-stream-sec-title">有界队列 (BoundedChannel) 运行态</div>
                <a-table
                  :data="activeChannels"
                  :pagination="false"
                  size="mini"
                  style="margin-bottom: 10px"
                  :bordered="{ wrapper: true, cell: false }"
                >
                  <template #columns>
                    <a-table-column title="通道" data-index="channel" />
                    <a-table-column title="当前深度 / 容量" :width="125">
                      <template #cell="{ record }">{{ record.currentDepth }} / {{ record.capacity }}</template>
                    </a-table-column>
                    <a-table-column title="峰值深度" data-index="peakDepth" :width="85" />
                    <a-table-column title="入队 / 出队批次" :width="130">
                      <template #cell="{ record }">{{ record.enqueuedBatches }} / {{ record.dequeuedBatches }}</template>
                    </a-table-column>
                    <a-table-column title="背压事件" data-index="backpressureEvents" :width="85" />
                    <a-table-column title="背压阻塞(ms)" data-index="backpressureWaitMs" :width="105" />
                  </template>
                </a-table>
              </template>

              <div class="etl-stream-sec-title">持久化 Checkpoint 状态表（dmp_etl_checkpoint）</div>
              <a-table
                v-if="checkpoints.length"
                :data="checkpoints"
                :pagination="false"
                size="mini"
                :bordered="{ wrapper: true, cell: false }"
              >
                <template #columns>
                  <a-table-column title="步骤 ID" data-index="stepId" :width="110" />
                  <a-table-column title="源类型" data-index="sourceType" :width="120" />
                  <a-table-column title="位点 Offset / SCN" data-index="checkpointOffset" :ellipsis="true" :tooltip="true" />
                  <a-table-column title="累计批 / 行" :width="120">
                    <template #cell="{ record }">{{ record.totalBatches }} / {{ record.totalRows }}</template>
                  </a-table-column>
                  <a-table-column title="Changelog (+I/+U/-D)" :width="150">
                    <template #cell="{ record }">
                      {{ record.changelogInserts ?? 0 }} / {{ record.changelogUpdates ?? 0 }} / {{ record.changelogDeletes ?? 0 }}
                    </template>
                  </a-table-column>
                  <a-table-column title="背压" data-index="backpressureEvents" :width="70" />
                  <a-table-column title="更新时间" data-index="updatedAt" :width="170" />
                </template>
              </a-table>
              <a-empty v-else description="尚未产生 Checkpoint 位点；运行或启动含 CDC / Kafka 输入的转换后将自动持久化" />
            </div>

            <div v-else>
              <a-alert
                v-if="lastTestResult"
                :type="lastTestResult.passed ? 'success' : 'error'"
                closable
                style="margin-bottom: 8px"
                @close="lastTestResult = null"
              >
                <strong>{{ lastTestResult.testName }}</strong>：{{ lastTestResult.summary }}
              </a-alert>
              <a-table
                v-if="lastTestResult && !lastTestResult.passed && lastTestResult.diffs?.length"
                :data="lastTestResult.diffs"
                :pagination="false"
                size="mini"
                style="margin-bottom: 10px"
                :bordered="{ wrapper: true, cell: false }"
              >
                <template #columns>
                  <a-table-column title="行号" data-index="rowIndex" :width="65" />
                  <a-table-column title="字段" data-index="column" :width="140" />
                  <a-table-column title="差异类型" :width="135">
                    <template #cell="{ record }">
                      <a-tag color="red" size="small">{{ record.diffType }}</a-tag>
                    </template>
                  </a-table-column>
                  <a-table-column title="黄金集期望值" data-index="expected" :ellipsis="true" :tooltip="true" />
                  <a-table-column title="画布实际输出" data-index="actual" :ellipsis="true" :tooltip="true" />
                </template>
              </a-table>

              <a-table
                :data="unitTests"
                :pagination="false"
                size="mini"
                :bordered="{ wrapper: true, cell: false }"
              >
                <template #columns>
                  <a-table-column title="测试用例" :width="230">
                    <template #cell="{ record }">
                      <strong>{{ record.test_name }}</strong>
                      <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.test_code }}</div>
                    </template>
                  </a-table-column>
                  <a-table-column title="Mock 输入 → 断言节点" :width="210">
                    <template #cell="{ record }">
                      {{ nodeTitleById(record.input_step_id) }} → {{ nodeTitleById(record.assert_step_id) }}
                    </template>
                  </a-table-column>
                  <a-table-column title="上次结果" :width="95">
                    <template #cell="{ record }">
                      <a-tag v-if="record.last_status" :color="record.last_status === 'PASSED' ? 'green' : 'red'" size="small">
                        {{ record.last_status }}
                      </a-tag>
                      <span v-else style="color: var(--dmp-text-muted)">未运行</span>
                    </template>
                  </a-table-column>
                  <a-table-column title="断言摘要" data-index="last_summary" :ellipsis="true" :tooltip="true" />
                  <a-table-column title="操作" :width="185">
                    <template #cell="{ record }">
                      <a-space size="mini">
                        <a-button size="mini" type="primary" :loading="runningTests" @click="runSingleTest(record.test_code)">运行</a-button>
                        <a-button size="mini" @click="openUnitTestModal(record)">编辑</a-button>
                        <a-popconfirm content="确认删除该单元测试？" @ok="deleteUnitTest(record.test_code)">
                          <a-button size="mini" status="danger">删</a-button>
                        </a-popconfirm>
                      </a-space>
                    </template>
                  </a-table-column>
                </template>
              </a-table>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>

  <!-- 算子配置宽抽屉（字段沿连线自动向下游传递） -->
  <a-drawer
    v-model:visible="stepDrawerVisible"
    :title="selectedNode ? `${stepMeta(selectedNode.type).label} · 算子配置` : '算子配置'"
    :width="760"
    :footer="false"
  >
    <template v-if="selectedNode">
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 12px">
        <a-tag color="arcoblue" bordered>上游传入字段：{{ currentInputFields.length }} 个</a-tag>
        <a-space>
          <a-button size="mini" @click="refreshSchema">刷新上游字段</a-button>
          <a-button size="mini" type="primary" :loading="previewLoading" @click="previewNode(selectedNode)">
            单步预览前 50 行
          </a-button>
        </a-space>
      </div>

      <a-form :model="selectedNode" layout="vertical" size="small">
        <a-form-item label="步骤名称" required>
          <a-input v-model="selectedNode.title" />
        </a-form-item>

        <!-- 1. 表输入 -->
        <template v-if="selectedNode.type === 'TABLE_INPUT'">
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="源数据源" required>
                <a-select v-model="selectedNode.cfg.datasourceCode" @change="loadInputTables">
                  <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">
                    {{ ds.name }} ({{ ds.code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="源表" required>
                <a-select v-model="selectedNode.cfg.tableName" allow-create allow-search @change="refreshSchema">
                  <a-option v-for="t in inputTables" :key="t" :value="t">{{ t }}</a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <a-form-item label="WHERE 过滤条件（可选）">
            <a-input v-model="selectedNode.cfg.whereClause" placeholder="如 pay_date >= '2026-11-01'" />
          </a-form-item>
          <a-form-item label="或自定义输入 SQL（填写后优先于源表）">
            <a-textarea v-model="selectedNode.cfg.customSql" :auto-size="{ minRows: 3, maxRows: 6 }" />
          </a-form-item>
        </template>

        <!-- 2. 字段选择与类型转换 -->
        <template v-else-if="selectedNode.type === 'SELECT_VALUES'">
          <div class="cfg-hdr">
            <span>选择保留字段、重命名或转换类型（转换失败自动走错误流）</span>
            <a-button size="mini" type="outline" @click="populateSelectFields">从上游一键导入字段</a-button>
          </div>
          <a-table :data="selectedNode.cfg.fields || []" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="启用" :width="55">
                <template #cell="{ record }"><a-checkbox v-model="record.enabled" /></template>
              </a-table-column>
              <a-table-column title="上游字段" data-index="sourceField" />
              <a-table-column title="目标字段名">
                <template #cell="{ record }"><a-input v-model="record.targetField" size="mini" /></template>
              </a-table-column>
              <a-table-column title="类型转换" :width="130">
                <template #cell="{ record }">
                  <a-select v-model="record.targetType" size="mini" allow-clear placeholder="保持原样">
                    <a-option value="STRING">STRING</a-option>
                    <a-option value="LONG">LONG</a-option>
                    <a-option value="DOUBLE">DOUBLE</a-option>
                    <a-option value="BOOLEAN">BOOLEAN</a-option>
                  </a-select>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </template>

        <!-- 3. 过滤记录（True / False 双路分流） -->
        <template v-else-if="selectedNode.type === 'FILTER_ROWS'">
          <a-form-item label="多条件组合逻辑">
            <a-radio-group v-model="selectedNode.cfg.logic" type="button" size="small">
              <a-radio value="AND">同时满足全部条件 (AND)</a-radio>
              <a-radio value="OR">满足任一条件 (OR)</a-radio>
            </a-radio-group>
          </a-form-item>
          <div class="cfg-hdr">
            <span>过滤条件列表（满足走 TRUE/主数据流，不满足走 FALSE/ERROR 分流）</span>
            <a-button size="mini" type="primary" @click="addFilterCond">+ 添加条件</a-button>
          </div>
          <a-table :data="selectedNode.cfg.conditions || []" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="字段" :width="180">
                <template #cell="{ record }">
                  <a-select v-model="record.field" size="mini" allow-create allow-search>
                    <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
                  </a-select>
                </template>
              </a-table-column>
              <a-table-column title="操作符" :width="130">
                <template #cell="{ record }">
                  <a-select v-model="record.op" size="mini">
                    <a-option value="=">=</a-option>
                    <a-option value="!=">!=</a-option>
                    <a-option value=">">&gt;</a-option>
                    <a-option value=">=">&gt;=</a-option>
                    <a-option value="<">&lt;</a-option>
                    <a-option value="<=">&lt;=</a-option>
                    <a-option value="NOT_NULL">非空</a-option>
                    <a-option value="IS_NULL">为空</a-option>
                    <a-option value="CONTAINS">包含</a-option>
                    <a-option value="IN">枚举 IN</a-option>
                  </a-select>
                </template>
              </a-table-column>
              <a-table-column title="对比值">
                <template #cell="{ record }">
                  <a-input v-model="record.value" size="mini" placeholder="值或逗号分隔枚举" />
                </template>
              </a-table-column>
              <a-table-column title="操作" :width="60">
                <template #cell="{ rowIndex }">
                  <a-button size="mini" status="danger" type="text" @click="selectedNode.cfg.conditions.splice(rowIndex, 1)">删</a-button>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </template>

        <!-- 4. 值映射 -->
        <template v-else-if="selectedNode.type === 'VALUE_MAPPER'">
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="源字段" required>
                <a-select v-model="selectedNode.cfg.field" allow-create allow-search>
                  <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="输出字段名（留空覆盖源字段）">
                <a-input v-model="selectedNode.cfg.targetField" placeholder="如 channel_name" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="未命中默认值">
                <a-input v-model="selectedNode.cfg.defaultValue" placeholder="如 其他" />
              </a-form-item>
            </a-col>
          </a-row>
          <div class="cfg-hdr">
            <span>码值映射字典</span>
            <a-button size="mini" type="primary" @click="addMapperRow">+ 添加映射</a-button>
          </div>
          <a-table :data="selectedNode.cfg.mappings || []" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="原值"><template #cell="{ record }"><a-input v-model="record.source" size="mini" /></template></a-table-column>
              <a-table-column title="目标值"><template #cell="{ record }"><a-input v-model="record.target" size="mini" /></template></a-table-column>
              <a-table-column title="操作" :width="60">
                <template #cell="{ rowIndex }">
                  <a-button size="mini" status="danger" type="text" @click="selectedNode.cfg.mappings.splice(rowIndex, 1)">删</a-button>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </template>

        <!-- 5. 计算器 / 脱敏公式 -->
        <template v-else-if="selectedNode.type === 'FORMULA'">
          <div class="cfg-hdr">
            <span>受控白名单计算与脱敏（无 RCE 风险，高速执行）</span>
            <a-button size="mini" type="primary" @click="addFormulaRow">+ 添加计算列</a-button>
          </div>
          <a-table :data="selectedNode.cfg.formulas || []" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="目标新列" :width="125"><template #cell="{ record }"><a-input v-model="record.targetField" size="mini" placeholder="net_amt" /></template></a-table-column>
              <a-table-column title="运算/函数" :width="135">
                <template #cell="{ record }">
                  <a-select v-model="record.op" size="mini">
                    <a-option value="ADD">加 (A + B/常量)</a-option>
                    <a-option value="SUB">减 (A - B/常量)</a-option>
                    <a-option value="MUL">乘 (A * B/常量)</a-option>
                    <a-option value="DIV">除 (A / B/常量)</a-option>
                    <a-option value="IF_NULL">空值填充</a-option>
                    <a-option value="TRIM">去空格</a-option>
                    <a-option value="UPPER">转大写</a-option>
                    <a-option value="MASK_PHONE">手机脱敏</a-option>
                    <a-option value="MASK_NAME">姓名脱敏</a-option>
                    <a-option value="CONCAT">拼接</a-option>
                    <a-option value="CONST">固定常量</a-option>
                  </a-select>
                </template>
              </a-table-column>
              <a-table-column title="字段 A" :width="140">
                <template #cell="{ record }">
                  <a-select v-model="record.fieldA" size="mini" allow-clear allow-create allow-search>
                    <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
                  </a-select>
                </template>
              </a-table-column>
              <a-table-column title="字段 B / 常量参数">
                <template #cell="{ record }"><a-input v-model="record.param" size="mini" placeholder="如 0.94 或默认值" /></template>
              </a-table-column>
              <a-table-column title="操作" :width="55">
                <template #cell="{ rowIndex }">
                  <a-button size="mini" status="danger" type="text" @click="selectedNode.cfg.formulas.splice(rowIndex, 1)">删</a-button>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </template>

        <!-- 6. 去重记录 -->
        <template v-else-if="selectedNode.type === 'UNIQUE_ROWS'">
          <a-form-item label="去重联合主键字段（内置 50 万 Key 内存 OOM 护栏）" required>
            <a-select v-model="selectedNode.cfg.keyFields" multiple allow-create allow-search>
              <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
            </a-select>
          </a-form-item>
        </template>

        <!-- 7. 分组聚合 -->
        <template v-else-if="selectedNode.type === 'GROUP_BY'">
          <a-form-item label="分组维度字段（内置 50 万分组 OOM 护栏）">
            <a-select v-model="selectedNode.cfg.groupFields" multiple allow-create allow-search>
              <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
            </a-select>
          </a-form-item>
          <div class="cfg-hdr">
            <span>聚合指标</span>
            <a-button size="mini" type="primary" @click="addAggRow">+ 添加聚合</a-button>
          </div>
          <a-table :data="selectedNode.cfg.aggregations || []" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="函数" :width="115">
                <template #cell="{ record }">
                  <a-select v-model="record.func" size="mini">
                    <a-option value="SUM">SUM</a-option>
                    <a-option value="COUNT">COUNT</a-option>
                    <a-option value="AVG">AVG</a-option>
                    <a-option value="MIN">MIN</a-option>
                    <a-option value="MAX">MAX</a-option>
                  </a-select>
                </template>
              </a-table-column>
              <a-table-column title="聚合字段" :width="170">
                <template #cell="{ record }">
                  <a-select v-model="record.field" size="mini" allow-create allow-search>
                    <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
                  </a-select>
                </template>
              </a-table-column>
              <a-table-column title="输出别名"><template #cell="{ record }"><a-input v-model="record.alias" size="mini" placeholder="total_amt" /></template></a-table-column>
              <a-table-column title="操作" :width="55">
                <template #cell="{ rowIndex }">
                  <a-button size="mini" status="danger" type="text" @click="selectedNode.cfg.aggregations.splice(rowIndex, 1)">删</a-button>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </template>

        <!-- 8. 文件输入（CSV / Parquet） -->
        <template v-else-if="selectedNode.type === 'FILE_INPUT'">
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="文件格式" required>
                <a-select v-model="selectedNode.cfg.format">
                  <a-option value="CSV">CSV（自动探测表头与类型）</a-option>
                  <a-option value="PARQUET">Parquet（列存零拷贝）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="16">
              <a-form-item label="本地文件路径" required>
                <a-input v-model="selectedNode.cfg.filePath" placeholder="如 /tmp/orders.parquet 或 /tmp/orders.csv" @blur="refreshSchema" />
              </a-form-item>
            </a-col>
          </a-row>
        </template>

        <!-- 9. 维表流查询（Stream Lookup） -->
        <template v-else-if="selectedNode.type === 'STREAM_LOOKUP'">
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="维表数据源" required>
                <a-select v-model="selectedNode.cfg.datasourceCode" @change="loadLookupTables">
                  <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">
                    {{ ds.name }} ({{ ds.code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="维度表名（20万行内自动广播缓存 / ELT模式自动转LEFT JOIN）" required>
                <a-select v-model="selectedNode.cfg.lookupTable" allow-create allow-search>
                  <a-option v-for="t in lookupTables" :key="t" :value="t">{{ t }}</a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="主流关联字段" required>
                <a-select v-model="selectedNode.cfg.streamKey" allow-create allow-search>
                  <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="维表关联主键" required>
                <a-input v-model="selectedNode.cfg.lookupKey" placeholder="如 store_id" />
              </a-form-item>
            </a-col>
          </a-row>
          <div class="cfg-hdr">
            <span>从维表带出的附加字段</span>
            <a-button size="mini" type="primary" @click="addLookupReturnRow">+ 添加返回字段</a-button>
          </div>
          <a-table :data="selectedNode.cfg.returnFields || []" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="维表原字段"><template #cell="{ record }"><a-input v-model="record.sourceField" size="mini" placeholder="region_name" /></template></a-table-column>
              <a-table-column title="输出列名"><template #cell="{ record }"><a-input v-model="record.targetField" size="mini" placeholder="store_region" /></template></a-table-column>
              <a-table-column title="未命中默认值"><template #cell="{ record }"><a-input v-model="record.defaultValue" size="mini" placeholder="未知" /></template></a-table-column>
              <a-table-column title="操作" :width="55">
                <template #cell="{ rowIndex }">
                  <a-button size="mini" status="danger" type="text" @click="selectedNode.cfg.returnFields.splice(rowIndex, 1)">删</a-button>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </template>

        <!-- 9b. HTTP / REST API 输入 -->
        <template v-else-if="selectedNode.type === 'HTTP_INPUT'">
          <a-row :gutter="12">
            <a-col :span="6">
              <a-form-item label="请求方法">
                <a-select v-model="selectedNode.cfg.method">
                  <a-option value="GET">GET</a-option>
                  <a-option value="POST">POST</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="18">
              <a-form-item label="API URL（支持内置 mock://orders、mock://orders_dirty、mock://users 零网络演示）" required>
                <a-input v-model="selectedNode.cfg.url" placeholder="如 mock://orders 或 https://api.example.com/v1/orders" @blur="refreshSchema" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="16">
              <a-form-item label="数组根路径 dataPath（留空则直接解析根 JSON 数组）">
                <a-input v-model="selectedNode.cfg.dataPath" placeholder="如 data.items" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="超时时间 (秒)">
                <a-input-number v-model="selectedNode.cfg.timeoutSec" :min="1" :max="60" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-form-item label="自定义请求头 JSON（可选）">
            <a-input v-model="selectedNode.cfg.headersJson" placeholder='如 {"Authorization": "Bearer xxx"}' />
          </a-form-item>
          <a-form-item v-if="selectedNode.cfg.method === 'POST'" label="POST 请求体 JSON">
            <a-textarea v-model="selectedNode.cfg.bodyJson" :auto-size="{ minRows: 2, maxRows: 5 }" />
          </a-form-item>
        </template>

        <!-- 9b2. CDC 实时变更流输入 -->
        <template v-else-if="selectedNode.type === 'CDC_INPUT'">
          <a-alert type="info" style="margin-bottom: 12px">
            以 Changelog (+I / +U / -D) 语义拉取数据库变更流，配合下游 TABLE_OUTPUT (UPSERT) 自动应用插入、更新与物理删除，并持久化位点到 Checkpoint 表。
          </a-alert>
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="CDC 采集模式" required>
                <a-select v-model="selectedNode.cfg.sourceType">
                  <a-option value="ORACLE_SIMULATOR">内置模拟流 (ORACLE_SIMULATOR · 零依赖)</a-option>
                  <a-option value="MYSQL_BINLOG">MySQL Binlog</a-option>
                  <a-option value="PG_LOGICAL">PostgreSQL Logical Replication</a-option>
                  <a-option value="ORACLE_LOGMINER">Oracle LogMiner</a-option>
                  <a-option value="ORACLE_SCN">Oracle SCN 增量轮询</a-option>
                  <a-option value="JDBC_POLLING">通用 JDBC 增量轮询</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="关联 CDC 流编码（可选，复用已建 CDC 配置）">
                <a-select v-model="selectedNode.cfg.streamCode" allow-clear allow-create allow-search placeholder="留空则使用下方直连参数">
                  <a-option v-for="s in cdcStreams" :key="s.stream_code" :value="s.stream_code">
                    {{ s.stream_name || s.stream_code }} ({{ s.stream_code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="源数据源">
                <a-select v-model="selectedNode.cfg.sourceDsCode" allow-clear>
                  <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">
                    {{ ds.name }} ({{ ds.code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="源 Schema">
                <a-input v-model="selectedNode.cfg.sourceSchema" placeholder="如 public / scott" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="源表名">
                <a-input v-model="selectedNode.cfg.sourceTable" placeholder="如 orders" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="主键列（用于 -D 删除定位）">
                <a-input v-model="selectedNode.cfg.primaryKeyCol" placeholder="如 order_id" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="单次最大拉取批次数">
                <a-input-number v-model="selectedNode.cfg.maxPollBatches" :min="1" :max="100" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="写库成功后提交位点">
                <a-switch v-model="selectedNode.cfg.commitOffset" />
              </a-form-item>
            </a-col>
          </a-row>
        </template>

        <!-- 9b3. Kafka 实时消息流输入 -->
        <template v-else-if="selectedNode.type === 'KAFKA_INPUT'">
          <a-alert type="info" style="margin-bottom: 12px">
            支持内置零依赖模拟器（SIMULATOR）与真实 Kafka 集群（KAFKA），自动解析消息体中的 op / _op 字段为 Changelog (+I/+U/-D) 并续传位点。
          </a-alert>
          <a-row :gutter="12">
            <a-col :span="10">
              <a-form-item label="接入模式" required>
                <a-select v-model="selectedNode.cfg.sourceMode">
                  <a-option value="SIMULATOR">内置流模拟器 (SIMULATOR · 零依赖)</a-option>
                  <a-option value="KAFKA">真实 Kafka 集群 (KAFKA)</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="14">
              <a-form-item label="Topic 名称" required>
                <a-input v-model="selectedNode.cfg.topic" placeholder="如 ods_trade_events" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row v-if="selectedNode.cfg.sourceMode === 'KAFKA'" :gutter="12">
            <a-col :span="12">
              <a-form-item label="Kafka 数据源（可选）">
                <a-select v-model="selectedNode.cfg.kafkaDsCode" allow-clear>
                  <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">
                    {{ ds.name }} ({{ ds.code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="Bootstrap Servers">
                <a-input v-model="selectedNode.cfg.bootstrapServers" placeholder="如 localhost:9092" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="Consumer Group">
                <a-input v-model="selectedNode.cfg.groupId" placeholder="mini-dmp-etl-consumer" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="初始位点策略">
                <a-select v-model="selectedNode.cfg.autoOffsetReset">
                  <a-option value="earliest">earliest（从最早消费）</a-option>
                  <a-option value="latest">latest（仅消费最新）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item v-if="selectedNode.cfg.sourceMode !== 'KAFKA'" label="模拟单批消息数">
                <a-input-number v-model="selectedNode.cfg.simBatchSize" :min="1" :max="500" />
              </a-form-item>
              <a-form-item v-else label="单次最大拉取批次数">
                <a-input-number v-model="selectedNode.cfg.maxPollBatches" :min="1" :max="100" />
              </a-form-item>
            </a-col>
          </a-row>
        </template>

        <!-- 9c. JSON 解析展开 -->
        <template v-else-if="selectedNode.type === 'JSON_EXTRACT'">
          <a-form-item label="JSON 源字段（格式错误的行将自动走红色 ERROR 分流）" required>
            <a-select v-model="selectedNode.cfg.sourceField" allow-create allow-search>
              <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
            </a-select>
          </a-form-item>
          <div class="cfg-hdr">
            <span>JSON 路径提取映射（支持嵌套点号与数组下标，如 customer.city / items.0.sku）</span>
            <a-button size="mini" type="primary" @click="addJsonExtractRow">+ 添加解析路径</a-button>
          </div>
          <a-table :data="selectedNode.cfg.extractions || []" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
            <template #columns>
              <a-table-column title="JSON 路径 (path)"><template #cell="{ record }"><a-input v-model="record.path" size="mini" placeholder="customer.city" /></template></a-table-column>
              <a-table-column title="目标列名"><template #cell="{ record }"><a-input v-model="record.targetField" size="mini" placeholder="city" /></template></a-table-column>
              <a-table-column title="缺失默认值"><template #cell="{ record }"><a-input v-model="record.defaultValue" size="mini" placeholder="UNKNOWN" /></template></a-table-column>
              <a-table-column title="操作" :width="55">
                <template #cell="{ rowIndex }">
                  <a-button size="mini" status="danger" type="text" @click="selectedNode.cfg.extractions.splice(rowIndex, 1)">删</a-button>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </template>

        <!-- 9d. 多流合并（UNION_STREAMS） -->
        <template v-else-if="selectedNode.type === 'UNION_STREAMS'">
          <a-alert type="info" style="margin-bottom: 12px">
            将 2 条及以上上游分支连线汇入本算子，自动按字段并集对齐列结构后统一流向下游（支持下游自动 Schema Evolution 补列）。
          </a-alert>
          <a-form-item label="合并模式">
            <a-radio-group v-model="selectedNode.cfg.mode" type="button" size="small">
              <a-radio value="UNION_ALL">全量合并（UNION ALL · 零内存开销）</a-radio>
              <a-radio value="UNION_DISTINCT">去重合并（UNION DISTINCT · 50万Key护栏）</a-radio>
            </a-radio-group>
          </a-form-item>
        </template>

        <!-- 10. 文件输出（CSV / Parquet） -->
        <template v-else-if="selectedNode.type === 'FILE_OUTPUT'">
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="导出格式" required>
                <a-select v-model="selectedNode.cfg.format">
                  <a-option value="PARQUET">Parquet（推荐·高压缩列存）</a-option>
                  <a-option value="CSV">CSV（含表头）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="16">
              <a-form-item label="输出文件路径" required>
                <a-input v-model="selectedNode.cfg.filePath" placeholder="如 /tmp/dwd_order_out.parquet" />
              </a-form-item>
            </a-col>
          </a-row>
        </template>

        <!-- 11. 表输出 / 脏数据输出 -->
        <template v-else-if="selectedNode.type === 'TABLE_OUTPUT' || selectedNode.type === 'ERROR_OUTPUT'">
          <a-row :gutter="12">
            <a-col :span="12">
              <a-form-item label="目标数据源" required>
                <a-select v-model="selectedNode.cfg.datasourceCode">
                  <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">
                    {{ ds.name }} ({{ ds.code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="目标表名（支持自动建表与 Schema Evolution 补列）" required>
                <a-input v-model="selectedNode.cfg.targetTable" placeholder="如 dwd.dwd_order_enriched" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row v-if="selectedNode.type === 'TABLE_OUTPUT'" :gutter="12">
            <a-col :span="12">
              <a-form-item label="写入模式">
                <a-select v-model="selectedNode.cfg.writeMode">
                  <a-option value="FULL">全量覆盖（FULL · DuckDBAppender 加速）</a-option>
                  <a-option value="APPEND">增量追加（APPEND · 自动补列）</a-option>
                  <a-option value="UPSERT">方言原生幂等合并（UPSERT · 防死锁）</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="12">
              <a-form-item label="主键列（UPSERT 模式必填）">
                <a-select v-model="selectedNode.cfg.primaryKeyCol" allow-clear allow-create allow-search>
                  <a-option v-for="f in currentInputFields" :key="f.name" :value="f.name">{{ f.name }}</a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
        </template>
      </a-form>
    </template>
  </a-drawer>

  <!-- 新建转换弹窗 -->
  <a-modal v-model:visible="newModalVisible" title="新建可视化 ETL 转换" @ok="createTransform">
    <a-form :model="newForm" layout="vertical">
      <a-form-item label="转换编码" required><a-input v-model="newForm.transformCode" placeholder="如 etl_sales_clean" /></a-form-item>
      <a-form-item label="转换名称" required><a-input v-model="newForm.transformName" placeholder="如 销售明细可视化清洗加工" /></a-form-item>
      <a-form-item label="说明"><a-input v-model="newForm.description" /></a-form-item>
    </a-form>
  </a-modal>

  <!-- 流控与脏数据熔断设置弹窗 -->
  <a-modal v-model:visible="settingsModal" title="流批一体流控、攒批与熔断设置" @ok="saveCurrent">
    <a-form :model="current" layout="vertical">
      <a-form-item label="批处理大小（Batch Size）"><a-input-number v-model="current.batchSize" :min="100" :max="20000" /></a-form-item>
      <a-row :gutter="12">
        <a-col :span="12">
          <a-form-item label="定时攒批间隔（flushIntervalMs）">
            <a-input-number v-model="current.flushIntervalMs" :min="100" :max="60000" :step="200" />
          </a-form-item>
        </a-col>
        <a-col :span="12">
          <a-form-item label="有界队列容量（BoundedChannel）">
            <a-input-number v-model="current.channelCapacity" :min="1" :max="256" :step="2" />
          </a-form-item>
        </a-col>
      </a-row>
      <a-form-item label="限速（行/秒，0=不限）"><a-input-number v-model="current.maxRowsPerSec" :min="0" :step="5000" /></a-form-item>
      <a-form-item label="脏数据最大允许行数（超过自动熔断，0=不限）"><a-input-number v-model="current.maxErrorRecords" :min="0" :step="100" /></a-form-item>
      <a-form-item label="脏数据最大允许比例（%，超过自动熔断，0=不限）"><a-input-number v-model="current.maxErrorPct" :min="0" :max="100" :step="1" /></a-form-item>
    </a-form>
  </a-modal>

  <!-- DuckDB ELT SQL 下推编译预览弹窗 -->
  <a-modal v-model:visible="sqlModalVisible" title="DuckDB SQL 下推（ELT）编译结果" :width="760" :footer="false">
    <a-alert :type="sqlPreview?.eligible ? 'success' : 'warning'" style="margin-bottom: 12px">
      {{ sqlPreview?.reason || '' }}
    </a-alert>
    <pre v-if="sqlPreview?.executeSql" class="etl-sql-box">{{ sqlPreview.executeSql }}</pre>
  </a-modal>

  <!-- Apache Hop 风格画布单元测试编辑弹窗（Mock 输入 + 黄金数据集 Golden Data Set） -->
  <a-modal v-model:visible="unitTestModalVisible" title="配置画布单元测试（零写库纯内存断言）" :width="760" @ok="saveUnitTest">
    <a-form :model="unitTestForm" layout="vertical" size="small">
      <a-row :gutter="12">
        <a-col :span="12">
          <a-form-item label="用例编码" required>
            <a-input v-model="unitTestForm.testCode" placeholder="如 ut_order_clean_v1" />
          </a-form-item>
        </a-col>
        <a-col :span="12">
          <a-form-item label="用例名称" required>
            <a-input v-model="unitTestForm.testName" placeholder="如 异常订单过滤与税后净额基线" />
          </a-form-item>
        </a-col>
      </a-row>
      <a-row :gutter="12">
        <a-col :span="8">
          <a-form-item label="Mock 输入节点" required>
            <a-select v-model="unitTestForm.inputStepId">
              <a-option v-for="n in current.nodes" :key="n.id" :value="n.id">{{ n.title }} ({{ n.id }})</a-option>
            </a-select>
          </a-form-item>
        </a-col>
        <a-col :span="8">
          <a-form-item label="断言目标节点" required>
            <a-select v-model="unitTestForm.assertStepId">
              <a-option v-for="n in current.nodes" :key="n.id" :value="n.id">{{ n.title }} ({{ n.id }})</a-option>
            </a-select>
          </a-form-item>
        </a-col>
        <a-col :span="8">
          <a-form-item label="断言比对字段（逗号分隔，留空全比）">
            <a-input v-model="unitTestForm.compareColumns" placeholder="如 order_id,net_amt" />
          </a-form-item>
        </a-col>
      </a-row>
      <a-form-item label="Mock 输入数据集（JSON 数组，不连真实源库）" required>
        <a-textarea v-model="unitTestForm.mockInputText" :auto-size="{ minRows: 4, maxRows: 8 }" style="font-family: ui-monospace, monospace" />
      </a-form-item>
      <div class="cfg-hdr" style="margin-top: 2px">
        <span>黄金期望输出数据集（Golden Data Set · JSON 数组）</span>
        <a-button v-if="previewData?.rows?.length" size="mini" type="outline" @click="importPreviewAsGolden">
          从当前「单步预览」导入前 5 行作为黄金基线
        </a-button>
      </div>
      <a-textarea v-model="unitTestForm.goldenOutputText" :auto-size="{ minRows: 4, maxRows: 8 }" style="font-family: ui-monospace, monospace" />
    </a-form>
  </a-modal>

  <!-- 元数据注入（MDI 批量表模板）配置弹窗 -->
  <a-modal v-model:visible="mdiModalVisible" title="配置元数据注入（MDI 批量表模板）" :width="820" @ok="saveMdiJob">
    <a-form :model="mdiForm" layout="vertical" size="small">
      <a-row :gutter="12">
        <a-col :span="8">
          <a-form-item label="任务编码" required><a-input v-model="mdiForm.mdiCode" placeholder="如 mdi_ods_clean" /></a-form-item>
        </a-col>
        <a-col :span="8">
          <a-form-item label="任务名称" required><a-input v-model="mdiForm.mdiName" placeholder="如 ODS 批量表清洗" /></a-form-item>
        </a-col>
        <a-col :span="8">
          <a-form-item label="并发度 (1-8)"><a-input-number v-model="mdiForm.parallelism" :min="1" :max="8" /></a-form-item>
        </a-col>
      </a-row>
      <a-row :gutter="12">
        <a-col :span="12">
          <a-form-item label="复用模板 ETL 转换（自动覆盖其输入/输出表与 ${source_table}/${target_table}）" required>
            <a-select v-model="mdiForm.templateTransformCode">
              <a-option v-for="t in transforms" :key="t.transform_code" :value="t.transform_code">
                {{ t.transform_name }} ({{ t.transform_code }})
              </a-option>
            </a-select>
          </a-form-item>
        </a-col>
        <a-col :span="12">
          <a-form-item label="说明"><a-input v-model="mdiForm.description" /></a-form-item>
        </a-col>
      </a-row>
      <div class="cfg-hdr">
        <span>动态表映射清单（1 套模板同时驱动以下全部源表 → 目标表）</span>
        <a-button size="mini" type="primary" @click="addMdiMappingRow">+ 添加表映射</a-button>
      </div>
      <a-table :data="mdiForm.mappings" :pagination="false" size="mini" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="启用" :width="52">
            <template #cell="{ record }"><a-checkbox v-model="record.enabled" /></template>
          </a-table-column>
          <a-table-column title="注入源表 (sourceTable)">
            <template #cell="{ record }"><a-input v-model="record.sourceTable" size="mini" placeholder="dwd.dwd_trade_order_detail" /></template>
          </a-table-column>
          <a-table-column title="注入目标表 (targetTable)">
            <template #cell="{ record }"><a-input v-model="record.targetTable" size="mini" placeholder="dwd.dwd_mdi_out_1" /></template>
          </a-table-column>
          <a-table-column title="WHERE 过滤条件">
            <template #cell="{ record }"><a-input v-model="record.whereClause" size="mini" placeholder="如 pay_amt >= 200" /></template>
          </a-table-column>
          <a-table-column title="操作" :width="55">
            <template #cell="{ rowIndex }">
              <a-button size="mini" status="danger" type="text" @click="mdiForm.mappings.splice(rowIndex, 1)">删</a-button>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </a-form>
  </a-modal>

</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const stepGroups = [
  {
    title: '输入 (Input)',
    items: [
      { type: 'TABLE_INPUT', label: '表输入', short: '入', color: '#0fc6c2', desc: '流式游标读源表/SQL' },
      { type: 'CDC_INPUT', label: 'CDC 实时流', short: '流', color: '#00b96b', desc: 'Binlog/LogMiner Changelog 流' },
      { type: 'KAFKA_INPUT', label: 'Kafka 流输入', short: 'K', color: '#722ed1', desc: 'Kafka / 模拟事件流消费' },
      { type: 'FILE_INPUT', label: '文件输入', short: '文', color: '#14c9c9', desc: '读 CSV / Parquet 文件' },
      { type: 'HTTP_INPUT', label: 'HTTP 输入', short: '网', color: '#009a9a', desc: '拉取 REST API / mock://' },
    ],
  },
  {
    title: '转换清洗 (Transform)',
    items: [
      { type: 'SELECT_VALUES', label: '字段选择', short: '选', color: '#165dff', desc: '裁剪/改名/类型转换' },
      { type: 'FILTER_ROWS', label: '过滤记录', short: '滤', color: '#ff7d00', desc: 'True/False 双路分流' },
      { type: 'VALUE_MAPPER', label: '值映射', short: '映', color: '#3491fa', desc: '码值字典替换' },
      { type: 'FORMULA', label: '计算/脱敏', short: '算', color: '#722ed1', desc: '安全公式与字段脱敏' },
      { type: 'STREAM_LOOKUP', label: '维表流查询', short: '维', color: '#00a870', desc: '广播维表关联 / ELT JOIN' },
      { type: 'JSON_EXTRACT', label: 'JSON 解析', short: 'J', color: '#9f2aff', desc: '嵌套路径展开/错误分流' },
      { type: 'UNION_STREAMS', label: '多流合并', short: '并', color: '#13c2c2', desc: '多分支 UNION ALL/DISTINCT' },
    ],
  },
  {
    title: '聚合去重 (Stateful)',
    items: [
      { type: 'UNIQUE_ROWS', label: '去重记录', short: '去', color: '#eb2f96', desc: '按主键去重(OOM护栏)' },
      { type: 'GROUP_BY', label: '分组聚合', short: '聚', color: '#f77234', desc: 'SUM/COUNT/AVG 聚合' },
    ],
  },
  {
    title: '输出 (Output)',
    items: [
      { type: 'TABLE_OUTPUT', label: '表输出', short: '出', color: '#00b42a', desc: 'Appender/原生UPSERT' },
      { type: 'FILE_OUTPUT', label: '文件输出', short: '导', color: '#23c343', desc: '导出 Parquet / CSV 文件' },
      { type: 'ERROR_OUTPUT', label: '脏数据输出', short: '脏', color: '#f53f3f', desc: '承接错误流落隔离表' },
    ],
  },
];

const allSteps = stepGroups.flatMap((g) => g.items.map((item) => ({ ...item, groupTitle: g.title })));
const viewMode = ref<'list' | 'canvas'>('list');
const listSubTab = ref<'transforms' | 'mdi'>('transforms');
const keyword = ref('');
const listLoading = ref(false);
const runningCode = ref('');
const transforms = ref<any[]>([]);
const mdiJobs = ref<any[]>([]);
const runningMdiCode = ref('');
const mdiLastResult = ref<any | null>(null);
const mdiModalVisible = ref(false);
const mdiForm = reactive({
  mdiCode: '',
  mdiName: '',
  templateTransformCode: 'etl_order_enriched',
  description: '',
  parallelism: 2,
  mappings: [] as Array<{ enabled: boolean; sourceTable: string; targetTable: string; whereClause: string }>,
});
const datasources = ref<any[]>([]);
const inputTables = ref<string[]>([]);
const lookupTables = ref<string[]>([]);

const zoom = ref(1);
const saving = ref(false);
const running = ref(false);
const previewLoading = ref(false);
const bottomMode = ref<'collapsed' | 'normal' | 'maximized'>('collapsed');
const bottomTab = ref<'metrics' | 'stream' | 'preview' | 'errors' | 'history' | 'tests'>('metrics');
const stepDrawerVisible = ref(false);
const newModalVisible = ref(false);
const settingsModal = ref(false);
const sqlModalVisible = ref(false);
const sqlPreview = ref<{ eligible: boolean; reason: string; executeSql: string } | null>(null);
const unitTestModalVisible = ref(false);
const runningTests = ref(false);
const unitTests = ref<any[]>([]);
const lastTestResult = ref<any | null>(null);
const unitTestForm = reactive({
  testCode: '',
  testName: '',
  inputStepId: '',
  assertStepId: '',
  compareColumns: '',
  mockInputText: '[]',
  goldenOutputText: '[]',
});

const newForm = reactive({ transformCode: '', transformName: '', description: '' });
const current = reactive({
  transformCode: '',
  transformName: '',
  description: '',
  runConfig: 'LOCAL_STREAM',
  batchSize: 2000,
  flushIntervalMs: 1000,
  channelCapacity: 8,
  maxRowsPerSec: 0,
  maxErrorRecords: 1000,
  maxErrorPct: 10,
  nodes: [] as any[],
  edges: [] as Array<{ from: string; to: string; hopType: string }>,
});

const cdcStreams = ref<any[]>([]);
const streamStatus = ref<any | null>(null);
const lastRuntimeStats = ref<any | null>(null);
const checkpoints = ref<any[]>([]);
const streamStarting = ref(false);
const streamStopping = ref(false);
let streamPollTimer: number | null = null;

const hasStreamingInput = computed(() =>
  current.nodes.some((n) => n.type === 'CDC_INPUT' || n.type === 'KAFKA_INPUT')
);
const isStreamRunning = computed(() => streamStatus.value?.status === 'RUNNING');
const activeChannels = computed<any[]>(() => {
  const rs = lastRuntimeStats.value;
  return Array.isArray(rs?.channels) ? rs.channels : [];
});
const activeTelemetry = computed(() => {
  const st = streamStatus.value;
  const rs = lastRuntimeStats.value;
  const fromStream = st && (st.status === 'RUNNING' || (st.ticks && st.ticks > 0));
  const chs = activeChannels.value;
  const totalBp = fromStream
    ? st.backpressureEvents ?? 0
    : chs.reduce((acc, c) => acc + (Number(c.backpressureEvents) || 0), 0);
  const totalBpWait = fromStream
    ? st.backpressureWaitMs ?? 0
    : chs.reduce((acc, c) => acc + (Number(c.backpressureWaitMs) || 0), 0);
  const peakDepth = fromStream
    ? st.peakChannelDepth ?? 0
    : chs.reduce((acc, c) => Math.max(acc, Number(c.peakDepth) || 0), 0);
  const cl = (fromStream ? st.changelogCounts : rs?.changelogCounts) || { insert: 0, update: 0, delete: 0 };
  return {
    engineMode: rs?.engineMode || 'UNIFIED_STREAM_BATCH',
    ticks: st?.ticks ?? 0,
    totalReadRows: st?.totalReadRows ?? 0,
    totalWrittenRows: st?.totalWrittenRows ?? 0,
    flushIntervalMs: (fromStream ? st.flushIntervalMs : rs?.flushIntervalMs) ?? current.flushIntervalMs,
    channelCapacity: (fromStream ? st.channelCapacity : rs?.channelCapacity) ?? current.channelCapacity,
    flushCount: (fromStream ? st.flushCount : rs?.flushCount) ?? 0,
    timeTriggeredFlushes: (fromStream ? st.timeTriggeredFlushes : rs?.timeTriggeredFlushes) ?? 0,
    sizeTriggeredFlushes: rs?.sizeTriggeredFlushes ?? 0,
    backpressureEvents: totalBp,
    backpressureWaitMs: totalBpWait,
    peakChannelDepth: peakDepth,
    lastCheckpointOffset: (fromStream ? st.lastCheckpointOffset : rs?.lastCheckpointOffset) || checkpoints.value[0]?.checkpointOffset || '',
    changelogCounts: {
      insert: cl.insert ?? 0,
      update: cl.update ?? 0,
      delete: cl.delete ?? 0,
    },
  };
});

const selectedNodeId = ref<string | null>(null);
const selectedEdgeIdx = ref<number | null>(null);
const schemas = ref<Record<string, { inputFields: any[]; outputFields: any[] }>>({});
const stepMetrics = ref<any[]>([]);
const errorSamples = ref<any[]>([]);
const runLogs = ref<any[]>([]);
const replayRun = ref<any | null>(null);
const previewData = ref<{ stepId: string; stepName: string; columns: string[]; rows: any[]; totalPreviewed: number } | null>(null);
const errorSampleColumns = computed(() => (errorSamples.value.length ? Object.keys(errorSamples.value[0]) : []));

const canvasRef = ref<HTMLElement | null>(null);
const centerRef = ref<HTMLElement | null>(null);
const quickAddInputRef = ref<HTMLInputElement | null>(null);
let draggingNode: any = null;
let dragOffset = { x: 0, y: 0 };
const dragLink = ref<{ fromId: string; x1: number; y1: number; x2: number; y2: number } | null>(null);

const quickAdd = reactive({
  visible: false,
  query: '',
  activeIdx: 0,
  popupX: 160,
  popupY: 64,
  stageX: 160,
  stageY: 120,
  connectFromId: null as string | null,
});

const quickAddItems = computed(() => {
  const q = quickAdd.query.trim().toLowerCase();
  if (!q) return allSteps;
  return allSteps.filter(
    (s) =>
      s.label.toLowerCase().includes(q) ||
      s.type.toLowerCase().includes(q) ||
      s.desc.toLowerCase().includes(q) ||
      s.groupTitle.toLowerCase().includes(q)
  );
});

const quickAddConnectFromTitle = computed(() => {
  if (!quickAdd.connectFromId) return '';
  return current.nodes.find((n) => n.id === quickAdd.connectFromId)?.title || '';
});

watch(
  () => quickAdd.query,
  () => {
    quickAdd.activeIdx = 0;
  }
);

const filteredTransforms = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return transforms.value;
  return transforms.value.filter(
    (t) =>
      String(t.transform_name || '').toLowerCase().includes(kw) ||
      String(t.transform_code || '').toLowerCase().includes(kw)
  );
});

const selectedNode = computed(() => current.nodes.find((n) => n.id === selectedNodeId.value) || null);
const selectedEdge = computed(() => (selectedEdgeIdx.value === null ? null : current.edges[selectedEdgeIdx.value] || null));
const currentInputFields = computed(() => {
  if (!selectedNodeId.value) return [];
  const sc = schemas.value[selectedNodeId.value];
  return sc?.inputFields?.length ? sc.inputFields : sc?.outputFields || [];
});
const metricsByStep = computed(() => {
  const map: Record<string, any> = {};
  stepMetrics.value.forEach((m) => (map[m.stepId] = m));
  return map;
});
const dragLinkPath = computed(() => {
  if (!dragLink.value) return '';
  const { x1, y1, x2, y2 } = dragLink.value;
  const dx = Math.max(40, Math.abs(x2 - x1) * 0.45);
  return `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`;
});

function stepMeta(type: string) {
  return allSteps.find((s) => s.type === type) || allSteps[0];
}

function hopColor(type: string) {
  if (type === 'TRUE') return '#00b42a';
  if (type === 'FALSE') return '#ff7d00';
  if (type === 'ERROR') return '#f53f3f';
  return '#64748b';
}

function hopMarker(type: string) {
  if (type === 'TRUE') return 'url(#etlArrTrue)';
  if (type === 'FALSE') return 'url(#etlArrFalse)';
  if (type === 'ERROR') return 'url(#etlArrErr)';
  return 'url(#etlArrMain)';
}

function stepStatusClass(id: string) {
  const st = metricsByStep.value[id]?.status;
  if (st === 'SUCCESS') return 'success';
  if (st === 'FAILED') return 'failed';
  return '';
}

function stepSummary(n: any) {
  if (n.type === 'TABLE_INPUT') return n.cfg?.tableName || '自定义 SQL';
  if (n.type === 'CDC_INPUT') return `${n.cfg?.sourceType || 'ORACLE_SIMULATOR'} · ${n.cfg?.streamCode || n.cfg?.sourceTable || '默认流'}`;
  if (n.type === 'KAFKA_INPUT') return `${n.cfg?.sourceMode || 'SIMULATOR'} · ${n.cfg?.topic || '未填 Topic'}`;
  if (n.type === 'FILE_INPUT' || n.type === 'FILE_OUTPUT') return `${n.cfg?.format || 'CSV'} · ${n.cfg?.filePath || '未填路径'}`;
  if (n.type === 'HTTP_INPUT') return `${n.cfg?.method || 'GET'} ${n.cfg?.url || '未填 URL'}`;
  if (n.type === 'STREAM_LOOKUP') return `关联 ${n.cfg?.lookupTable || '未选维表'}`;
  if (n.type === 'JSON_EXTRACT') return `${n.cfg?.sourceField || '未选列'} → ${(n.cfg?.extractions || []).length} 列`;
  if (n.type === 'UNION_STREAMS') return n.cfg?.mode === 'UNION_DISTINCT' ? '多流去重合并' : '多流全量合并';
  if (n.type === 'FILTER_ROWS') return `${(n.cfg?.conditions || []).length} 条过滤条件`;
  if (n.type === 'VALUE_MAPPER') return `${n.cfg?.field || '-'} → ${n.cfg?.targetField || n.cfg?.field || '-'}`;
  if (n.type === 'FORMULA') return `${(n.cfg?.formulas || []).length} 个计算列`;
  if (n.type === 'TABLE_OUTPUT' || n.type === 'ERROR_OUTPUT') return n.cfg?.targetTable || '未填目标表';
  if (n.type === 'GROUP_BY') return `按 ${(n.cfg?.groupFields || []).join(', ') || '-'} 聚合`;
  return stepMeta(n.type).desc;
}

function edgePath(edge: { from: string; to: string }) {
  const a = current.nodes.find((n) => n.id === edge.from);
  const b = current.nodes.find((n) => n.id === edge.to);
  if (!a || !b) return '';
  const x1 = a.x + 210;
  const y1 = a.y + 42;
  const x2 = b.x;
  const y2 = b.y + 42;
  const dx = Math.max(44, Math.abs(x2 - x1) * 0.45);
  return `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`;
}

function toStageCoord(e: MouseEvent) {
  if (!canvasRef.value) return { x: 0, y: 0 };
  const rect = canvasRef.value.getBoundingClientRect();
  return {
    x: (e.clientX - rect.left + canvasRef.value.scrollLeft) / zoom.value,
    y: (e.clientY - rect.top + canvasRef.value.scrollTop) / zoom.value,
  };
}

function onNodeMouseDown(e: MouseEvent, node: any) {
  selectedNodeId.value = node.id;
  selectedEdgeIdx.value = null;
  draggingNode = node;
  const pt = toStageCoord(e);
  dragOffset = { x: pt.x - node.x, y: pt.y - node.y };
}

function startDragLink(e: MouseEvent, node: any) {
  const pt = toStageCoord(e);
  dragLink.value = { fromId: node.id, x1: node.x + 210, y1: node.y + 42, x2: pt.x, y2: pt.y };
}

function finishLinkTo(toId: string) {
  if (!dragLink.value) return;
  const fromId = dragLink.value.fromId;
  dragLink.value = null;
  if (fromId === toId) return;
  const toNode = current.nodes.find((n) => n.id === toId);
  const defaultHop = toNode?.type === 'ERROR_OUTPUT' ? 'ERROR' : 'MAIN';
  if (!current.edges.some((e) => e.from === fromId && e.to === toId)) {
    current.edges.push({ from: fromId, to: toId, hopType: defaultHop });
    refreshSchema();
  }
}

function onNodeMouseUp(node: any) {
  if (dragLink.value) finishLinkTo(node.id);
  draggingNode = null;
}

function onMouseMove(e: MouseEvent) {
  if (dragLink.value) {
    const pt = toStageCoord(e);
    dragLink.value.x2 = pt.x;
    dragLink.value.y2 = pt.y;
    return;
  }
  if (!draggingNode) return;
  const pt = toStageCoord(e);
  draggingNode.x = Math.max(16, Math.round(pt.x - dragOffset.x));
  draggingNode.y = Math.max(16, Math.round(pt.y - dragOffset.y));
}

function onMouseUp() {
  draggingNode = null;
  dragLink.value = null;
}

function addStepAt(type: string, stageX: number, stageY: number, connectFromId?: string | null) {
  const id = 's' + (Date.now() % 100000);
  const cfg: Record<string, any> =
    type === 'TABLE_INPUT'
      ? { datasourceCode: 'ds_local_duckdb', tableName: '', whereClause: '', customSql: '' }
      : type === 'CDC_INPUT'
      ? { sourceType: 'ORACLE_SIMULATOR', streamCode: '', sourceDsCode: '', sourceSchema: '', sourceTable: '', primaryKeyCol: 'order_id', maxPollBatches: 1, commitOffset: true }
      : type === 'KAFKA_INPUT'
      ? { sourceMode: 'SIMULATOR', kafkaDsCode: '', bootstrapServers: '', topic: 'ods_trade_events', groupId: 'mini-dmp-etl-consumer', autoOffsetReset: 'earliest', simBatchSize: 5, maxPollBatches: 1 }
      : type === 'FILE_INPUT'
      ? { format: 'CSV', filePath: '' }
      : type === 'HTTP_INPUT'
      ? { method: 'GET', url: 'mock://orders', dataPath: '', headersJson: '', bodyJson: '', timeoutSec: 10 }
      : type === 'STREAM_LOOKUP'
      ? { datasourceCode: 'ds_local_duckdb', lookupTable: '', streamKey: '', lookupKey: '', returnFields: [] }
      : type === 'JSON_EXTRACT'
      ? { sourceField: '', extractions: [] }
      : type === 'UNION_STREAMS'
      ? { mode: 'UNION_ALL' }
      : type === 'SELECT_VALUES'
      ? { fields: [] }
      : type === 'FILTER_ROWS'
      ? { logic: 'AND', conditions: [] }
      : type === 'VALUE_MAPPER'
      ? { field: '', targetField: '', defaultValue: '', mappings: [] }
      : type === 'FORMULA'
      ? { formulas: [] }
      : type === 'UNIQUE_ROWS'
      ? { keyFields: [] }
      : type === 'GROUP_BY'
      ? { groupFields: [], aggregations: [] }
      : type === 'TABLE_OUTPUT'
      ? { datasourceCode: 'ds_local_duckdb', targetTable: '', writeMode: 'FULL', primaryKeyCol: '' }
      : type === 'FILE_OUTPUT'
      ? { format: 'PARQUET', filePath: '' }
      : { datasourceCode: 'ds_local_duckdb', targetTable: 'ods.ods_etl_errors' };

  current.nodes.push({
    id,
    type,
    title: `${stepMeta(type).label}_${current.nodes.length + 1}`,
    x: Math.max(20, Math.round(stageX)),
    y: Math.max(20, Math.round(stageY)),
    cfg,
  });
  if (connectFromId && type !== 'TABLE_INPUT' && type !== 'CDC_INPUT' && type !== 'KAFKA_INPUT' && type !== 'FILE_INPUT' && type !== 'HTTP_INPUT') {
    const hopType = type === 'ERROR_OUTPUT' ? 'ERROR' : 'MAIN';
    current.edges.push({ from: connectFromId, to: id, hopType });
    refreshSchema();
  }
  selectedNodeId.value = id;
  selectedEdgeIdx.value = null;
}

function onDropStep(e: DragEvent) {
  const type = e.dataTransfer?.getData('etlStepType');
  if (!type) return;
  const pt = toStageCoord(e);
  addStepAt(type, pt.x - 105, pt.y - 42);
}

function onCanvasClick() {
  selectedNodeId.value = null;
  selectedEdgeIdx.value = null;
  quickAdd.visible = false;
}

function openQuickAdd(popupX: number, popupY: number, stageX: number, stageY: number, connectFromId: string | null) {
  const w = centerRef.value?.clientWidth || 800;
  const h = centerRef.value?.clientHeight || 540;
  quickAdd.popupX = Math.max(12, Math.min(popupX, w - 328));
  quickAdd.popupY = Math.max(12, Math.min(popupY, h - 380));
  quickAdd.stageX = stageX;
  quickAdd.stageY = stageY;
  quickAdd.connectFromId = connectFromId;
  quickAdd.query = '';
  quickAdd.activeIdx = 0;
  quickAdd.visible = true;
  nextTick(() => quickAddInputRef.value?.focus());
}

function onCanvasDblClick(e: MouseEvent) {
  const pt = toStageCoord(e);
  const cRect = centerRef.value?.getBoundingClientRect();
  const popX = cRect ? e.clientX - cRect.left : 160;
  const popY = cRect ? e.clientY - cRect.top : 64;
  openQuickAdd(popX, popY, pt.x - 105, pt.y - 42, null);
}

function openQuickAddAtCenter() {
  if (bottomMode.value === 'maximized') bottomMode.value = 'normal';
  const w = centerRef.value?.clientWidth || 800;
  const sel = selectedNode.value;
  const canConnect = sel && sel.type !== 'TABLE_OUTPUT' && sel.type !== 'ERROR_OUTPUT';
  let stageX = 120;
  let stageY = 100;
  if (canConnect && sel) {
    stageX = sel.x + 265;
    stageY = sel.y;
  } else if (canvasRef.value) {
    stageX = (canvasRef.value.scrollLeft + canvasRef.value.clientWidth / 2) / zoom.value - 105;
    stageY = (canvasRef.value.scrollTop + canvasRef.value.clientHeight / 2) / zoom.value - 42;
  }
  openQuickAdd(Math.round((w - 316) / 2), 56, stageX, stageY, canConnect && sel ? sel.id : null);
}

function moveQuickAdd(delta: number) {
  const len = quickAddItems.value.length;
  if (!len) return;
  quickAdd.activeIdx = (quickAdd.activeIdx + delta + len) % len;
}

function selectQuickAdd(type: string) {
  addStepAt(type, quickAdd.stageX, quickAdd.stageY, quickAdd.connectFromId);
  quickAdd.visible = false;
}

function confirmQuickAdd() {
  const item = quickAddItems.value[quickAdd.activeIdx];
  if (item) selectQuickAdd(item.type);
}

function onKeyDown(e: KeyboardEvent) {
  if (viewMode.value !== 'canvas') return;
  if (quickAdd.visible && e.key === 'Escape') {
    quickAdd.visible = false;
    return;
  }
  if (stepDrawerVisible.value || newModalVisible.value || settingsModal.value) return;
  const tag = (e.target as HTMLElement | null)?.tagName;
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || (e.target as HTMLElement | null)?.isContentEditable) {
    return;
  }
  const isSlash = e.key === '/' && !e.ctrlKey && !e.metaKey && !e.altKey;
  const isCmdK = e.key.toLowerCase() === 'k' && (e.metaKey || e.ctrlKey);
  if (isSlash || isCmdK) {
    e.preventDefault();
    openQuickAddAtCenter();
  }
}

function deleteSelectedNode() {
  if (!selectedNodeId.value) return;
  current.nodes = current.nodes.filter((n) => n.id !== selectedNodeId.value);
  current.edges = current.edges.filter((e) => e.from !== selectedNodeId.value && e.to !== selectedNodeId.value);
  selectedNodeId.value = null;
  stepDrawerVisible.value = false;
}

function removeSelectedEdge() {
  if (selectedEdgeIdx.value === null) return;
  current.edges.splice(selectedEdgeIdx.value, 1);
  selectedEdgeIdx.value = null;
}

function autoLayout() {
  const indeg = new Map<string, number>();
  const adj = new Map<string, string[]>();
  current.nodes.forEach((n) => {
    indeg.set(n.id, 0);
    adj.set(n.id, []);
  });
  current.edges.forEach((e) => {
    if (indeg.has(e.from) && indeg.has(e.to)) {
      adj.get(e.from)!.push(e.to);
      indeg.set(e.to, (indeg.get(e.to) || 0) + 1);
    }
  });
  const layers: string[][] = [];
  const rem = new Set(current.nodes.map((n) => n.id));
  while (rem.size > 0) {
    const ready = Array.from(rem).filter((id) => (indeg.get(id) || 0) === 0);
    if (!ready.length) {
      layers.push(Array.from(rem));
      break;
    }
    layers.push(ready);
    ready.forEach((id) => {
      rem.delete(id);
      (adj.get(id) || []).forEach((c) => indeg.set(c, (indeg.get(c) || 1) - 1));
    });
  }
  layers.forEach((ids, col) => {
    ids.forEach((id, row) => {
      const node = current.nodes.find((n) => n.id === id);
      if (node) {
        node.x = 40 + col * 265;
        node.y = 50 + row * 145;
      }
    });
  });
}

async function openStepDrawer(node: any) {
  selectedNodeId.value = node.id;
  selectedEdgeIdx.value = null;
  stepDrawerVisible.value = true;
  await refreshSchema();
  if (node.type === 'TABLE_INPUT') {
    await loadInputTables();
  } else if (node.type === 'STREAM_LOOKUP') {
    await loadLookupTables();
  }
}

async function loadInputTables() {
  const dsCode = selectedNode.value?.cfg?.datasourceCode || 'ds_local_duckdb';
  try {
    inputTables.value = (await dmpApi.introspectTables(dsCode)).items || [];
  } catch {
    inputTables.value = [];
  }
}

async function loadLookupTables() {
  const dsCode = selectedNode.value?.cfg?.datasourceCode || 'ds_local_duckdb';
  try {
    lookupTables.value = (await dmpApi.introspectTables(dsCode)).items || [];
  } catch {
    lookupTables.value = [];
  }
}

function addLookupReturnRow() {
  if (!selectedNode.value) return;
  if (!selectedNode.value.cfg.returnFields) selectedNode.value.cfg.returnFields = [];
  selectedNode.value.cfg.returnFields.push({ sourceField: '', targetField: '', defaultValue: '' });
}

function addJsonExtractRow() {
  if (!selectedNode.value) return;
  if (!selectedNode.value.cfg.extractions) selectedNode.value.cfg.extractions = [];
  selectedNode.value.cfg.extractions.push({ path: '', targetField: '', defaultValue: '' });
}

async function refreshSchema() {
  try {
    const res = await dmpApi.inferEtlSchema({ nodes: current.nodes, edges: current.edges });
    schemas.value = res.schemas || {};
  } catch {
    // ignore partial graph
  }
}

async function previewNode(node: any) {
  previewLoading.value = true;
  stepDrawerVisible.value = false;
  bottomTab.value = 'preview';
  if (bottomMode.value === 'collapsed') bottomMode.value = 'normal';
  try {
    previewData.value = await dmpApi.previewEtlStep({ nodes: current.nodes, edges: current.edges }, node.id, 50);
    Message.success(`预览成功：返回 ${previewData.value.totalPreviewed} 行`);
  } catch (e: any) {
    Message.error(`单步预览失败：${e.message}`);
  } finally {
    previewLoading.value = false;
  }
}

function exportPreviewCsv() {
  if (!previewData.value || !previewData.value.rows.length) return;
  const cols = previewData.value.columns;
  const header = cols.join(',');
  const body = previewData.value.rows
    .map((r) => cols.map((c) => `"${String(r[c] ?? '').replace(/"/g, '""')}"`).join(','))
    .join('\n');
  const blob = new Blob(['\uFEFF' + header + '\n' + body], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${previewData.value.stepName || 'preview'}.csv`;
  a.click();
  URL.revokeObjectURL(url);
}

function populateSelectFields() {
  if (!selectedNode.value) return;
  selectedNode.value.cfg.fields = currentInputFields.value.map((f) => ({
    enabled: true,
    sourceField: f.name,
    targetField: f.name,
    targetType: '',
  }));
}

function addFilterCond() {
  if (!selectedNode.value) return;
  if (!selectedNode.value.cfg.conditions) selectedNode.value.cfg.conditions = [];
  selectedNode.value.cfg.conditions.push({ field: currentInputFields.value[0]?.name || '', op: '=', value: '' });
}

function addMapperRow() {
  if (!selectedNode.value) return;
  if (!selectedNode.value.cfg.mappings) selectedNode.value.cfg.mappings = [];
  selectedNode.value.cfg.mappings.push({ source: '', target: '' });
}

function addFormulaRow() {
  if (!selectedNode.value) return;
  if (!selectedNode.value.cfg.formulas) selectedNode.value.cfg.formulas = [];
  selectedNode.value.cfg.formulas.push({ targetField: '', op: 'MUL', fieldA: currentInputFields.value[0]?.name || '', param: '' });
}

function addAggRow() {
  if (!selectedNode.value) return;
  if (!selectedNode.value.cfg.aggregations) selectedNode.value.cfg.aggregations = [];
  selectedNode.value.cfg.aggregations.push({ func: 'SUM', field: currentInputFields.value[0]?.name || '', alias: '' });
}

async function loadList() {
  listLoading.value = true;
  try {
    const [tr, ds, mdi, cdc] = await Promise.all([
      dmpApi.listEtlTransforms(),
      dmpApi.listDatasources(),
      dmpApi.listEtlMdiJobs(),
      dmpApi.listCdcStreams().catch(() => ({ items: [] })),
    ]);
    transforms.value = tr.items || [];
    datasources.value = ds.items || [];
    mdiJobs.value = mdi.items || [];
    cdcStreams.value = cdc.items || [];
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    listLoading.value = false;
  }
}

function openMdiModal(record?: any) {
  if (record) {
    mdiForm.mdiCode = record.mdi_code;
    mdiForm.mdiName = record.mdi_name;
    mdiForm.templateTransformCode = record.template_transform_code;
    mdiForm.description = record.description || '';
    mdiForm.parallelism = record.parallelism || 2;
    mdiForm.mappings = JSON.parse(JSON.stringify(record.mappings || []));
  } else {
    mdiForm.mdiCode = `mdi_batch_${Date.now() % 1000}`;
    mdiForm.mdiName = '';
    mdiForm.templateTransformCode = transforms.value[0]?.transform_code || 'etl_order_enriched';
    mdiForm.description = '';
    mdiForm.parallelism = 2;
    mdiForm.mappings = [{ enabled: true, sourceTable: '', targetTable: '', whereClause: '' }];
  }
  mdiModalVisible.value = true;
}

function addMdiMappingRow() {
  mdiForm.mappings.push({ enabled: true, sourceTable: '', targetTable: '', whereClause: '' });
}

async function saveMdiJob() {
  try {
    await dmpApi.saveEtlMdiJob({ ...mdiForm });
    mdiModalVisible.value = false;
    Message.success('MDI 批量模板任务已保存');
    await loadList();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function deleteMdiJob(code: string) {
  try {
    await dmpApi.deleteEtlMdiJob(code);
    Message.success(`已删除 MDI 任务 ${code}`);
    await loadList();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function runMdiJob(code: string) {
  runningMdiCode.value = code;
  try {
    mdiLastResult.value = await dmpApi.runEtlMdiJob(code);
    await loadList();
    if (mdiLastResult.value.status === 'SUCCESS') {
      Message.success(mdiLastResult.value.summary);
    } else {
      Message.warning(mdiLastResult.value.summary);
    }
  } catch (e: any) {
    Message.error(`MDI 批量执行失败：${e.message}`);
  } finally {
    runningMdiCode.value = '';
  }
}

function openNewModal() {
  Object.assign(newForm, { transformCode: '', transformName: '', description: '' });
  newModalVisible.value = true;
}

async function createTransform() {
  if (!newForm.transformCode || !newForm.transformName) {
    Message.warning('请填写转换编码与名称');
    return;
  }
  try {
    await dmpApi.saveEtlTransform({
      transformCode: newForm.transformCode,
      transformName: newForm.transformName,
      description: newForm.description,
      graph: { nodes: [], edges: [] },
    });
    newModalVisible.value = false;
    await loadList();
    enterCanvas(newForm.transformCode);
  } catch (e: any) {
    Message.error(e.message);
  }
}

function enterCanvas(code: string) {
  const row = transforms.value.find((t) => t.transform_code === code);
  if (!row) return;
  stopStreamPolling();
  current.transformCode = row.transform_code;
  current.transformName = row.transform_name;
  current.description = row.description || '';
  current.runConfig = row.run_config || 'LOCAL_STREAM';
  current.batchSize = row.batch_size || 2000;
  current.flushIntervalMs = row.flush_interval_ms ?? 1000;
  current.channelCapacity = row.channel_capacity ?? 8;
  current.maxRowsPerSec = row.max_rows_per_sec || 0;
  current.maxErrorRecords = row.max_error_records ?? 1000;
  current.maxErrorPct = row.max_error_pct ?? 10;
  current.nodes = JSON.parse(JSON.stringify(row.graph?.nodes || []));
  current.edges = JSON.parse(JSON.stringify(row.graph?.edges || []));
  selectedNodeId.value = null;
  selectedEdgeIdx.value = null;
  stepMetrics.value = [];
  errorSamples.value = [];
  replayRun.value = null;
  previewData.value = null;
  lastRuntimeStats.value = null;
  streamStatus.value = null;
  checkpoints.value = [];
  zoom.value = 1;
  viewMode.value = 'canvas';
  lastTestResult.value = null;
  refreshSchema();
  loadRunLogs();
  loadUnitTests();
  refreshStreamStatus();
}

function exitCanvas() {
  stopStreamPolling();
  viewMode.value = 'list';
  loadList();
}

function nodeTitleById(id: string) {
  return current.nodes.find((n) => n.id === id)?.title || id;
}

async function loadUnitTests() {
  if (!current.transformCode) return;
  try {
    unitTests.value = (await dmpApi.listEtlUnitTests(current.transformCode)).items || [];
  } catch {
    unitTests.value = [];
  }
}

function openUnitTestModal(record?: any) {
  if (record) {
    unitTestForm.testCode = record.test_code;
    unitTestForm.testName = record.test_name;
    unitTestForm.inputStepId = record.input_step_id;
    unitTestForm.assertStepId = record.assert_step_id;
    unitTestForm.compareColumns = record.compare_columns || '';
    unitTestForm.mockInputText = JSON.stringify(record.mockInput || [], null, 2);
    unitTestForm.goldenOutputText = JSON.stringify(record.goldenOutput || [], null, 2);
  } else {
    const firstIn = current.nodes.find((n) => n.type === 'TABLE_INPUT' || n.type === 'FILE_INPUT');
    const lastOut = [...current.nodes].reverse().find((n) => n.type === 'TABLE_OUTPUT' || n.type === 'FILE_OUTPUT') || current.nodes[current.nodes.length - 1];
    unitTestForm.testCode = `ut_${current.transformCode}_${Date.now() % 1000}`;
    unitTestForm.testName = `${current.transformName} 黄金基线用例`;
    unitTestForm.inputStepId = firstIn?.id || '';
    unitTestForm.assertStepId = lastOut?.id || '';
    unitTestForm.compareColumns = '';
    unitTestForm.mockInputText = JSON.stringify([{ order_id: 'T1', pay_amt: 100 }], null, 2);
    unitTestForm.goldenOutputText = JSON.stringify([{ order_id: 'T1', net_amt: 94 }], null, 2);
  }
  unitTestModalVisible.value = true;
}

function importPreviewAsGolden() {
  if (!previewData.value?.rows?.length) return;
  unitTestForm.assertStepId = previewData.value.stepId;
  unitTestForm.goldenOutputText = JSON.stringify(previewData.value.rows.slice(0, 5), null, 2);
  Message.success(`已导入「${previewData.value.stepName}」前 ${Math.min(5, previewData.value.rows.length)} 行作为黄金数据集`);
}

async function saveUnitTest() {
  let mockInput: any[] = [];
  let goldenOutput: any[] = [];
  try {
    mockInput = JSON.parse(unitTestForm.mockInputText || '[]');
    goldenOutput = JSON.parse(unitTestForm.goldenOutputText || '[]');
    if (!Array.isArray(mockInput) || !Array.isArray(goldenOutput)) {
      throw new Error('Mock 输入与黄金输出必须为 JSON 数组');
    }
  } catch (e: any) {
    Message.error(`JSON 格式错误：${e.message}`);
    return;
  }
  try {
    await dmpApi.saveEtlUnitTest({
      testCode: unitTestForm.testCode,
      testName: unitTestForm.testName,
      transformCode: current.transformCode,
      inputStepId: unitTestForm.inputStepId,
      assertStepId: unitTestForm.assertStepId,
      compareColumns: unitTestForm.compareColumns,
      mockInput,
      goldenOutput,
    });
    unitTestModalVisible.value = false;
    Message.success('单元测试用例已保存');
    await loadUnitTests();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function deleteUnitTest(testCode: string) {
  try {
    await dmpApi.deleteEtlUnitTest(testCode);
    Message.success('已删除单元测试用例');
    await loadUnitTests();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function runSingleTest(testCode: string) {
  runningTests.value = true;
  try {
    const res = await dmpApi.runEtlUnitTest(testCode, { nodes: current.nodes, edges: current.edges });
    lastTestResult.value = res;
    stepMetrics.value = res.stepMetrics || [];
    await loadUnitTests();
    if (res.passed) {
      Message.success(res.summary);
    } else {
      Message.error(res.summary);
    }
  } catch (e: any) {
    Message.error(`运行测试失败：${e.message}`);
  } finally {
    runningTests.value = false;
  }
}

async function runAllTests() {
  runningTests.value = true;
  try {
    const res = await dmpApi.runAllEtlUnitTests(current.transformCode, { nodes: current.nodes, edges: current.edges });
    await loadUnitTests();
    if (res.results?.length) {
      const firstFail = res.results.find((r: any) => !r.passed) || res.results[0];
      lastTestResult.value = firstFail;
      stepMetrics.value = firstFail.stepMetrics || [];
    }
    if (res.allPassed) {
      Message.success(`回归通过：全部 ${res.total} 个单元测试均与黄金数据集一致`);
    } else {
      Message.error(`回归失败：${res.passed}/${res.total} 通过，${res.failed} 个存在差异`);
    }
  } catch (e: any) {
    Message.error(`批量回归失败：${e.message}`);
  } finally {
    runningTests.value = false;
  }
}

async function loadRunLogs() {
  if (!current.transformCode) return;
  try {
    runLogs.value = (await dmpApi.listEtlLogs(current.transformCode)).items || [];
  } catch {
    runLogs.value = [];
  }
}

function replayHistoricalRun(logRow: any) {
  replayRun.value = logRow;
  stepMetrics.value = logRow.stepMetrics || [];
  errorSamples.value = logRow.errorSamples || [];
  bottomTab.value = 'metrics';
  if (bottomMode.value === 'collapsed') bottomMode.value = 'normal';
  Message.info(`已回放历史运行 #${logRow.id}（引擎：${logRow.engine_used || 'LOCAL_STREAM'}）`);
}

async function inspectCompiledSql() {
  try {
    sqlPreview.value = await dmpApi.compileEtlSql({ nodes: current.nodes, edges: current.edges });
    sqlModalVisible.value = true;
  } catch (e: any) {
    Message.error(`下推 SQL 编译检查失败：${e.message}`);
  }
}

async function saveCurrent() {
  saving.value = true;
  try {
    await dmpApi.saveEtlTransform({
      transformCode: current.transformCode,
      transformName: current.transformName,
      description: current.description,
      runConfig: current.runConfig,
      batchSize: current.batchSize,
      flushIntervalMs: current.flushIntervalMs,
      channelCapacity: current.channelCapacity,
      maxRowsPerSec: current.maxRowsPerSec,
      maxErrorRecords: current.maxErrorRecords,
      maxErrorPct: current.maxErrorPct,
      graph: { nodes: current.nodes, edges: current.edges },
    });
    settingsModal.value = false;
    Message.success('ETL 转换已保存');
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    saving.value = false;
  }
}

function stopStreamPolling() {
  if (streamPollTimer !== null) {
    window.clearInterval(streamPollTimer);
    streamPollTimer = null;
  }
}

function startStreamPolling() {
  stopStreamPolling();
  streamPollTimer = window.setInterval(() => {
    refreshStreamStatus(true);
  }, 1500);
}

async function refreshStreamStatus(silent = false) {
  if (!current.transformCode) return;
  try {
    const st = await dmpApi.getEtlStreamStatus(current.transformCode);
    streamStatus.value = st;
    if (Array.isArray(st?.checkpoints)) {
      checkpoints.value = st.checkpoints;
    }
    if (st?.status === 'RUNNING') {
      if (Array.isArray(st.stepMetrics) && st.stepMetrics.length) {
        stepMetrics.value = st.stepMetrics;
      }
      if (streamPollTimer === null) {
        startStreamPolling();
      }
    } else {
      stopStreamPolling();
    }
  } catch (e: any) {
    if (!silent) Message.error(e.message);
  }
}

async function startStreamJob() {
  streamStarting.value = true;
  try {
    await saveCurrent();
    const st = await dmpApi.startEtlStream(current.transformCode, {
      flushIntervalMs: current.flushIntervalMs,
      channelCapacity: current.channelCapacity,
    });
    streamStatus.value = st;
    if (Array.isArray(st?.checkpoints)) checkpoints.value = st.checkpoints;
    bottomTab.value = 'stream';
    if (bottomMode.value === 'collapsed') bottomMode.value = 'normal';
    startStreamPolling();
    Message.success(`长驻流作业已启动（攒批 ${current.flushIntervalMs}ms · 队列 ${current.channelCapacity}）`);
  } catch (e: any) {
    Message.error(`启动长驻流失败：${e.message}`);
  } finally {
    streamStarting.value = false;
  }
}

async function stopStreamJob() {
  streamStopping.value = true;
  try {
    const st = await dmpApi.stopEtlStream(current.transformCode);
    streamStatus.value = st;
    if (Array.isArray(st?.checkpoints)) checkpoints.value = st.checkpoints;
    stopStreamPolling();
    Message.success('长驻流作业已停止');
  } catch (e: any) {
    Message.error(`停止流作业失败：${e.message}`);
  } finally {
    streamStopping.value = false;
  }
}

async function resetCurrentCheckpoints() {
  if (!current.transformCode) return;
  try {
    const res = await dmpApi.resetEtlCheckpoint(current.transformCode);
    Message.success(`已重置 ${res.deletedCheckpoints ?? 0} 条 Checkpoint 位点`);
    await refreshStreamStatus(true);
  } catch (e: any) {
    Message.error(`重置位点失败：${e.message}`);
  }
}

async function runCurrent() {
  running.value = true;
  replayRun.value = null;
  bottomTab.value = hasStreamingInput.value ? 'stream' : 'metrics';
  if (bottomMode.value === 'collapsed') bottomMode.value = 'normal';
  try {
    await saveCurrent();
    const res = await dmpApi.runEtlTransform(current.transformCode);
    stepMetrics.value = res.stepMetrics || [];
    errorSamples.value = res.errorSamples || [];
    lastRuntimeStats.value = res.runtimeStats || null;
    await Promise.all([loadRunLogs(), refreshStreamStatus(true)]);
    if (res.status === 'SUCCESS') {
      Message.success(`[${res.engineUsed || current.runConfig}] 转换完成：读 ${res.totalReadRows} 行，写 ${res.totalWrittenRows} 行，错 ${res.totalErrorRows} 行 (${res.durationMs}ms)`);
    } else {
      Message.error(`转换失败：${res.message}`);
    }
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    running.value = false;
  }
}

async function runFromList(code: string) {
  runningCode.value = code;
  try {
    const res = await dmpApi.runEtlTransform(code);
    if (res.status === 'SUCCESS') {
      Message.success(`${code} 执行成功：写入 ${res.totalWrittenRows} 行 (${res.durationMs}ms)`);
    } else {
      Message.error(`${code} 执行失败：${res.message}`);
    }
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    runningCode.value = '';
  }
}

async function deleteItem(code: string) {
  try {
    await dmpApi.deleteEtlTransform(code);
    Message.success(`已删除转换 ${code}`);
    await loadList();
  } catch (e: any) {
    Message.error(e.message);
  }
}

onMounted(() => {
  window.addEventListener('mousemove', onMouseMove);
  window.addEventListener('mouseup', onMouseUp);
  window.addEventListener('keydown', onKeyDown);
  loadList();
});

onUnmounted(() => {
  stopStreamPolling();
  window.removeEventListener('mousemove', onMouseMove);
  window.removeEventListener('mouseup', onMouseUp);
  window.removeEventListener('keydown', onKeyDown);
});
</script>

<style scoped>
.etl-editor-shell {
  display: flex;
  flex-direction: column;
  height: calc(100vh - 156px);
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  border-radius: var(--dmp-radius);
  overflow: hidden;
}
.etl-toolbar {
  height: 50px;
  padding: 0 14px;
  gap: 12px;
  border-bottom: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.etl-tb-left {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 10px;
  overflow: hidden;
}
.etl-title-wrap {
  display: flex;
  align-items: baseline;
  min-width: 0;
  overflow: hidden;
}
.etl-title-name {
  font-size: 14px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.etl-tb-right {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}
.etl-code-tag {
  margin-left: 8px;
  font-size: 11.5px;
  color: var(--dmp-text-muted);
  font-family: ui-monospace, monospace;
  white-space: nowrap;
  flex-shrink: 0;
}
.etl-canvas-hud {
  position: absolute;
  top: 10px;
  left: 12px;
  right: 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  pointer-events: none;
  z-index: 15;
}
.etl-canvas-pill {
  pointer-events: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.92);
  border: 1px solid var(--dmp-border);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.08);
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  backdrop-filter: blur(6px);
}
.etl-pill-btn {
  cursor: pointer;
  color: #165dff;
}
.etl-pill-btn:hover {
  border-color: #165dff;
}
.etl-pill-btn code {
  padding: 0 5px;
  border-radius: 4px;
  background: rgba(22, 93, 255, 0.1);
  font-family: ui-monospace, monospace;
  font-weight: 700;
}
.etl-body {
  flex: 1;
  display: flex;
  min-height: 0;
}
.etl-palette {
  width: 208px;
  border-right: 1px solid var(--dmp-border);
  padding: 10px;
  overflow-y: auto;
  flex-shrink: 0;
}
.etl-p-group {
  margin-bottom: 12px;
}
.etl-p-group-title {
  font-size: 11px;
  font-weight: 700;
  color: var(--dmp-text-muted);
  margin: 0 4px 6px;
}
.etl-p-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 9px;
  margin-bottom: 6px;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  cursor: grab;
}
.etl-p-item:hover {
  border-color: var(--dmp-accent);
}
.etl-p-dot {
  width: 24px;
  height: 24px;
  border-radius: 6px;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.etl-p-name {
  font-size: 12px;
  font-weight: 600;
}
.etl-p-desc {
  font-size: 10.5px;
  color: var(--dmp-text-secondary);
}
.etl-center {
  flex: 1;
  position: relative;
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.etl-canvas {
  flex: 1;
  position: relative;
  overflow: auto;
  background-color: var(--dmp-bg);
  background-image: radial-gradient(var(--dmp-border) 1px, transparent 1px);
  background-size: 20px 20px;
}
.etl-stage {
  position: relative;
  width: 2400px;
  height: 1400px;
}
.etl-edges {
  position: absolute;
  inset: 0;
  pointer-events: none;
}
.etl-node {
  position: absolute;
  width: 210px;
  background: var(--dmp-surface);
  border: 1.5px solid var(--dmp-border);
  border-radius: 10px;
  box-shadow: var(--dmp-shadow);
  cursor: move;
  user-select: none;
}
.etl-node.selected {
  border-color: var(--dmp-accent);
  box-shadow: 0 0 0 3px var(--dmp-accent-soft);
}
.etl-node.success {
  border-color: #00b42a;
}
.etl-node.failed {
  border-color: #f53f3f;
}
.etl-node-bar {
  height: 3px;
  border-radius: 9px 9px 0 0;
}
.etl-node-body {
  padding: 8px 10px;
}
.etl-node-head {
  display: flex;
  align-items: center;
  gap: 6px;
}
.etl-node-dot {
  width: 20px;
  height: 20px;
  border-radius: 5px;
  color: #fff;
  font-size: 10px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.etl-node-title {
  flex: 1;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.etl-cfg-btn {
  padding: 0 4px !important;
}
.etl-node-sub {
  margin-top: 5px;
  font-size: 11px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  font-family: ui-monospace, monospace;
}
.etl-node-foot {
  margin-top: 7px;
  padding-top: 5px;
  border-top: 1px dashed var(--dmp-border);
  display: flex;
  justify-content: space-between;
  font-size: 10.5px;
  color: var(--dmp-text-muted);
}
.etl-metric-badge {
  color: #009a29;
  font-weight: 600;
  font-family: ui-monospace, monospace;
}
.etl-port {
  position: absolute;
  top: 42px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: #fff;
  border: 2px solid var(--dmp-accent);
  transform: translateY(-50%);
  cursor: crosshair;
  z-index: 5;
}
.etl-port-in {
  left: -7px;
}
.etl-port-out {
  right: -7px;
}
.etl-float-bar {
  position: sticky;
  bottom: 12px;
  left: 50%;
  transform: translateX(-50%);
  width: fit-content;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 14px;
  border-radius: 999px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  box-shadow: 0 6px 20px rgba(15, 23, 42, 0.14);
  z-index: 20;
}
.etl-bottom-panel {
  height: 260px;
  border-top: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  transition: height 0.18s ease;
}
.etl-bottom-panel.collapsed {
  height: 36px;
}
.etl-bottom-panel.maximized {
  flex: 1;
  height: 100%;
}
.etl-bottom-hdr {
  height: 36px;
  padding: 0 12px;
  border-bottom: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
}
.etl-bottom-body {
  flex: 1;
  overflow: auto;
  padding: 8px 12px;
}
.cfg-hdr {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12px;
  font-weight: 600;
  margin: 10px 0 8px;
}
.etl-quick-add {
  position: absolute;
  width: 316px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.18);
  z-index: 40;
  overflow: hidden;
}
.etl-qa-input-wrap {
  display: flex;
  align-items: center;
  padding: 8px 10px;
  border-bottom: 1px solid var(--dmp-border);
  gap: 6px;
}
.etl-qa-input {
  flex: 1;
  border: none;
  outline: none;
  background: transparent;
  font-size: 12.5px;
  color: var(--dmp-text);
}
.etl-qa-kbd {
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 4px;
  border: 1px solid var(--dmp-border);
  color: var(--dmp-text-muted);
  font-family: ui-monospace, monospace;
}
.etl-qa-connect-tip {
  padding: 5px 10px;
  font-size: 11px;
  color: #165dff;
  background: rgba(22, 93, 255, 0.06);
  border-bottom: 1px solid var(--dmp-border);
}
.etl-qa-list {
  max-height: 268px;
  overflow-y: auto;
  padding: 4px;
}
.etl-qa-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 8px;
  border-radius: 7px;
  cursor: pointer;
}
.etl-qa-item.active {
  background: var(--dmp-accent-soft);
}
.etl-qa-main {
  flex: 1;
  min-width: 0;
}
.etl-qa-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
}
.etl-qa-type {
  font-size: 10px;
  font-weight: 500;
  color: var(--dmp-text-muted);
  font-family: ui-monospace, monospace;
}
.etl-qa-desc {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.etl-qa-enter {
  font-size: 12px;
  font-weight: 700;
  color: var(--dmp-accent);
}
.etl-qa-empty {
  padding: 18px 0;
  text-align: center;
  font-size: 12px;
  color: var(--dmp-text-muted);
}
.etl-qa-foot {
  display: flex;
  justify-content: space-between;
  padding: 5px 10px;
  font-size: 10.5px;
  color: var(--dmp-text-muted);
  border-top: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.etl-sql-box {
  margin: 0;
  padding: 12px 14px;
  border-radius: 8px;
  background: #0f172a;
  color: #e2e8f0;
  font-size: 12px;
  line-height: 1.55;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  max-height: 420px;
  overflow: auto;
  white-space: pre-wrap;
}
.etl-stream-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 10px;
}
.etl-stream-kpi {
  padding: 8px 10px;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
}
.etl-stream-kpi-label {
  font-size: 11px;
  color: var(--dmp-text-muted);
  margin-bottom: 4px;
}
.etl-stream-kpi-val {
  font-size: 14px;
  font-weight: 700;
  color: var(--dmp-text);
}
.etl-stream-kpi-sub {
  margin-top: 4px;
  font-size: 11px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.etl-stream-sec-title {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin: 6px 0 6px;
}
</style>
