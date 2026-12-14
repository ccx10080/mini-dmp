<template>
  <a-tabs v-model:active-key="wbTab" type="rounded">
    <a-tab-pane key="job" title="作业编排（Job DAG）">
  <!-- 一级视图：工作流管理列表（默认入口） -->
  <div v-if="viewMode === 'list'" class="wb-list-page">
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px; flex-wrap: wrap; gap: 10px">
        <a-space wrap size="small">
          <a-input-search
            v-model="searchKeyword"
            size="small"
            placeholder="搜索工作流名称或编码..."
            style="width: 240px"
            allow-clear
          />
          <a-button size="small" @click="loadAll">刷新</a-button>
          <a-space size="mini">
            <a-tag size="small" bordered>工作流 {{ workflows.length }}</a-tag>
            <a-tag size="small" color="green" bordered>定时调度 {{ workflows.filter((w) => w.cron_expression).length }}</a-tag>
            <a-tag size="small" color="purple" bordered>节点 {{ totalNodesCount }}</a-tag>
            <a-tag size="small" color="cyan" bordered>集成任务 {{ syncTasks.length }}</a-tag>
          </a-space>
        </a-space>
        <a-button type="primary" size="small" @click="openNewModal">
          <template #icon><icon-plus /></template>
          新建工作流
        </a-button>
      </div>

      <a-table
        :data="filteredWorkflows"
        :loading="listLoading"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="工作流名称" :width="220">
            <template #cell="{ record }">
              <a-link style="font-weight: 600" @click="enterCanvas(record.workflow_code)">
                {{ record.workflow_name }}
              </a-link>
              <div style="font-size: 11px; color: var(--dmp-text-muted)">{{ record.workflow_code }}</div>
            </template>
          </a-table-column>
          <a-table-column title="链路说明" data-index="description">
            <template #cell="{ record }">{{ record.description || '-' }}</template>
          </a-table-column>
          <a-table-column title="DAG 规模" :width="125">
            <template #cell="{ record }">
              <a-tag color="arcoblue" bordered size="small">
                {{ (record.dag?.nodes || []).length }} 节点 / {{ (record.dag?.edges || []).length }} 边
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="总调度 Cron" :width="145">
            <template #cell="{ record }">
              <a-tag v-if="record.cron_expression" color="green" bordered size="small">
                {{ record.cron_expression }}
              </a-tag>
              <a-tag v-else color="gray" bordered size="small">仅手动触发</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="更新时间" data-index="updated_at" :width="165">
            <template #cell="{ record }">{{ formatTime(record.updated_at) }}</template>
          </a-table-column>
          <a-table-column title="操作" :width="210">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="mini" type="primary" @click="enterCanvas(record.workflow_code)">画布编排</a-button>
                <a-button
                  size="mini"
                  type="outline"
                  :loading="runningCode === record.workflow_code"
                  @click="runWorkflowFromList(record.workflow_code)"
                >
                  运行
                </a-button>
                <a-dropdown trigger="click">
                  <a-button size="mini">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="openHistory(record)">运行历史</a-doption>
                    <a-doption style="color: #f53f3f" @click="confirmDeleteWf(record)">删除工作流</a-doption>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>
  </div>

  <!-- 二级视图：全屏沉浸式 DAG 编排画布 -->
  <div v-else class="wb-editor-shell">
    <!-- 顶部精简工具栏 -->
    <div class="wb-toolbar">
      <div class="wb-tb-left">
        <a-button size="small" style="flex-shrink: 0" @click="exitCanvas">
          <template #icon><icon-left /></template>
          返回
        </a-button>
        <div class="wb-wf-title" :title="`${currentWf.workflowName} (${currentWf.workflowCode})`">
          <strong class="wb-wf-name">{{ currentWf.workflowName }}</strong>
          <span class="wb-wf-code">{{ currentWf.workflowCode }}</span>
        </div>
      </div>

      <div class="wb-tb-right">
        <a-tag v-if="activeInstanceStatus" :color="instanceStatusColor(activeInstanceStatus)" bordered size="small">
          {{ activeInstanceStatus }}
        </a-tag>
        <a-tooltip
          :content="`Cron: ${currentWf.cronExpression || '仅手动'} · 重试 ${currentWf.maxRetries} 次 · 整体超时 ${currentWf.timeoutSec || '不限'}s · 节点超时 ${currentWf.nodeTimeoutSec || '不限'}s`"
        >
          <a-button size="small" @click="cronModal = true">定时与超时</a-button>
        </a-tooltip>
        <a-button size="small" @click="openDependencyModal">上游依赖</a-button>
        <a-button size="small" @click="openHistory({ workflow_code: currentWf.workflowCode, workflow_name: currentWf.workflowName })">
          历史
        </a-button>
        <a-button size="small" type="outline" :loading="saving" @click="saveCurrent">保存发布</a-button>
        <a-button
          v-if="activeInstanceId && activeInstanceStatus === 'WAITING'"
          size="small"
          type="outline"
          status="warning"
          @click="forceRunActiveInstance(activeInstanceId)"
        >
          强制运行
        </a-button>
        <a-button
          v-if="activeInstanceId && (activeInstanceStatus === 'RUNNING' || activeInstanceStatus === 'WAITING')"
          size="small"
          status="danger"
          @click="stopActiveInstance(activeInstanceId)"
        >
          停止
        </a-button>
        <a-button type="primary" size="small" :loading="running" @click="runCurrent">
          <template #icon><icon-play-arrow /></template>
          试运行
        </a-button>
      </div>
    </div>

    <div class="wb-editor-body">
      <!-- 左侧紧凑组件库 -->
      <div class="wb-palette">
        <div class="wb-palette-title">节点组件（拖入画布）</div>
        <div
          v-for="item in paletteItems"
          :key="item.type"
          class="wb-p-item"
          draggable="true"
          @dragstart="(e) => e.dataTransfer?.setData('nodeType', item.type)"
        >
          <div class="wb-p-dot" :style="{ background: item.color }">{{ item.short }}</div>
          <div class="wb-p-meta">
            <div class="wb-p-name">{{ item.label }}</div>
            <div class="wb-p-desc">{{ item.desc }}</div>
          </div>
        </div>
        <div class="wb-tip">
          <div><strong>画布操作指南</strong></div>
          • 拖拽组件到画布新增节点<br />
          • <strong>双击节点</strong>打开详细配置<br />
          • 从节点右侧圆点<strong>拖到目标节点</strong>连线<br />
          • 选中连线或节点可删除
        </div>
      </div>

      <!-- 中央全宽画布 + 底部可折叠日志 -->
      <div class="wb-canvas-col" style="position: relative">
        <div class="wb-canvas-hud">
          <div class="wb-hud-pill">
            <a-button-group size="mini">
              <a-button @click="zoomOut">-</a-button>
              <a-button @click="zoom = 1">{{ Math.round(zoom * 100) }}%</a-button>
              <a-button @click="zoomIn">+</a-button>
            </a-button-group>
            <a-button size="mini" type="text" @click="autoLayout">自动排版</a-button>
          </div>
        </div>
        <div
          ref="canvasRef"
          class="wb-canvas"
          @dragover.prevent
          @drop="onDropNode"
          @click="clearSelection"
        >
          <div class="wb-stage" :style="{ transform: `scale(${zoom})`, transformOrigin: '0 0' }">
            <svg class="wb-edges" width="2400" height="1400">
              <defs>
                <marker id="arrDefault" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                  <path d="M 0 1 L 10 5 L 0 9 z" fill="#94a3b8" />
                </marker>
                <marker id="arrActive" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                  <path d="M 0 1 L 10 5 L 0 9 z" fill="#165dff" />
                </marker>
                <marker id="arrSuccess" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                  <path d="M 0 1 L 10 5 L 0 9 z" fill="#00b42a" />
                </marker>
                <marker id="arrError" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                  <path d="M 0 1 L 10 5 L 0 9 z" fill="#f53f3f" />
                </marker>
              </defs>

              <!-- 已有依赖边（宽透明热区方便点击选中/删除） -->
              <g v-for="(edge, idx) in currentWf.edges" :key="`${edge.from}-${edge.to}`">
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
                  :stroke="selectedEdgeIdx === idx ? '#165dff' : edgeColor(edge)"
                  :stroke-width="selectedEdgeIdx === idx ? 3 : 2"
                  :marker-end="edgeMarker(edge, idx)"
                  style="pointer-events: none"
                />
              </g>

              <!-- 实时拖拽连线预览 -->
              <path
                v-if="dragLink"
                :d="dragLinkPath"
                fill="none"
                stroke="#165dff"
                stroke-width="2"
                stroke-dasharray="5 4"
                marker-end="url(#arrActive)"
              />
            </svg>

            <!-- 节点卡片 -->
            <div
              v-for="n in currentWf.nodes"
              :key="n.id"
              class="wb-node"
              :class="[nodeStateClass(n.id), { selected: selectedNodeId === n.id }]"
              :style="{ left: n.x + 'px', top: n.y + 'px' }"
              @click.stop="selectedNodeId = n.id; selectedEdgeIdx = null"
              @mousedown.stop="onNodeMouseDown($event, n)"
              @mouseup.stop="onNodeMouseUp(n)"
              @dblclick.stop="openNodeConfig(n)"
            >
              <div class="wb-node-bar" :style="{ background: metaOf(n.type).color }" />
              <div
                class="wb-port wb-port-in"
                title="拖入此处建立上游依赖"
                @mouseup.stop="finishLinkTo(n.id)"
              />
              <div
                class="wb-port wb-port-out"
                title="按住拖向目标节点连线"
                @mousedown.stop="startDragLink($event, n)"
              />

              <div class="wb-node-body">
                <div class="wb-node-head">
                  <div class="wb-node-dot" :style="{ background: metaOf(n.type).color }">{{ metaOf(n.type).short }}</div>
                  <div class="wb-node-title" :title="n.title">{{ n.title }}</div>
                  <a-button
                    size="mini"
                    type="text"
                    class="wb-node-cfg-btn"
                    title="配置节点"
                    @mousedown.stop
                    @click.stop="openNodeConfig(n)"
                  >
                    <icon-settings />
                  </a-button>
                </div>
                <div class="wb-node-summary">{{ nodeSummary(n) }}</div>
                <div class="wb-node-foot">
                  <span class="wb-state-pill" :class="nodeStateClass(n.id)">{{ nodeStateLabel(n.id) }}</span>
                  <span v-if="nodeStates[n.id]?.executedNode" class="wb-exec-host">
                    {{ shortHost(nodeStates[n.id].executedNode) }}
                  </span>
                </div>
              </div>
            </div>
          </div>

          <!-- 悬浮快捷操作条（选中节点或连线时出现） -->
          <div v-if="selectedNode || selectedEdgeIdx !== null" class="wb-float-bar" @click.stop>
            <template v-if="selectedNode">
              <span style="font-size: 12px; font-weight: 600">{{ selectedNode.title }}</span>
              <a-button size="mini" type="primary" @click="openNodeConfig(selectedNode)">配置属性</a-button>
              <a-button size="mini" status="danger" @click="deleteSelectedNode">删除节点</a-button>
            </template>
            <template v-else-if="selectedEdgeIdx !== null">
              <span style="font-size: 12px">已选中依赖连线</span>
              <a-button size="mini" status="danger" @click="removeSelectedEdge">删除连线</a-button>
            </template>
          </div>
        </div>

        <!-- 底部可折叠执行日志面板 -->
        <div class="wb-logs" :class="{ collapsed: !logsExpanded }">
          <div class="wb-logs-head" @click="logsExpanded = !logsExpanded">
            <a-space>
              <icon-code />
              <span>运行日志（Kahn 拓扑并发 · {{ currentWf.nodes.length }} 节点 / {{ currentWf.edges.length }} 边）</span>
            </a-space>
            <a-space>
              <span style="font-size: 11px; opacity: 0.75">{{ logsExpanded ? '点击收起' : '点击展开' }}</span>
            </a-space>
          </div>
          <div v-if="logsExpanded" class="wb-logs-body">
            <div v-for="(line, i) in execLogs" :key="i">{{ line }}</div>
          </div>
        </div>
      </div>
    </div>
  </div>

  <!-- 产品级节点配置宽抽屉（元数据联动） -->
  <a-drawer
    v-model:visible="nodeDrawerVisible"
    :title="selectedNode ? `${metaOf(selectedNode.type).label} · 节点配置` : '节点配置'"
    :width="780"
    :footer="false"
  >
    <template v-if="selectedNode">
      <a-form :model="selectedNode" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="节点名称" required>
              <a-input v-model="selectedNode.title" />
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="节点类型">
              <a-input :model-value="`${metaOf(selectedNode.type).label} (${selectedNode.type})`" disabled />
            </a-form-item>
          </a-col>
        </a-row>

        <!-- 1. 入仓采集 / 数据共享：关联数据集成任务并回显详情卡片 -->
        <template v-if="selectedNode.type === 'INGEST' || selectedNode.type === 'SHARE'">
          <a-form-item label="绑定数据集成任务" required>
            <a-select
              v-model="selectedNode.cfg.syncTaskCode"
              placeholder="选择在「数据集成」中创建的原子同步任务"
              allow-search
            >
              <a-option
                v-for="t in syncTasks"
                :key="t.task_code"
                :value="t.task_code"
              >
                [{{ t.direction }}] {{ t.task_name }} ({{ t.task_code }})
              </a-option>
            </a-select>
          </a-form-item>

          <div v-if="boundSyncTask" class="cfg-preview-card">
            <div class="cfg-preview-title">已绑定任务摘要</div>
            <div class="cfg-flow-line">
              <code>{{ boundSyncTask.source_ds_code }}.{{ boundSyncTask.source_table }}</code>
              <span style="color: var(--dmp-accent); font-weight: 700"> ── {{ boundSyncTask.sync_mode }} ──▶ </span>
              <code>{{ boundSyncTask.target_ds_code }}.{{ boundSyncTask.target_table }}</code>
            </div>
            <a-space wrap style="margin-top: 8px">
              <a-tag size="small" bordered>并发通道: {{ boundSyncTask.parallelism || 4 }}</a-tag>
              <a-tag size="small" bordered>批大小: {{ boundSyncTask.batch_size || 2000 }}</a-tag>
              <a-tag size="small" bordered>
                限速: {{ boundSyncTask.max_rows_per_sec > 0 ? `${boundSyncTask.max_rows_per_sec} 行/s` : '不限' }}
              </a-tag>
              <a-tag size="small" bordered>水位线: {{ boundSyncTask.last_watermark || '未推进' }}</a-tag>
            </a-space>
          </div>
        </template>

        <!-- 2. 可视化清洗：资产表下拉 + 自动拉取真实字段列表 -->
        <template v-else-if="selectedNode.type === 'CLEAN'">
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="源表（从数据资产选择）" required>
                <a-select
                  v-model="selectedNode.cfg.sourceTable"
                  allow-create
                  allow-search
                  placeholder="选择或输入源表"
                  @change="onCleanSourceTableChange"
                >
                  <a-option v-for="t in fullTableNames" :key="t" :value="t">{{ t }}</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="合格目标表" required>
                <a-input v-model="selectedNode.cfg.targetTable" placeholder="如 dwd.dwd_order_cleaned" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="脏数据隔离表（自动附加 _dirty_reason）" required>
                <a-input v-model="selectedNode.cfg.dirtyTable" placeholder="如 ods.ods_order_dirty" />
              </a-form-item>
            </a-col>
          </a-row>

          <a-form-item label="主键去重字段（按字段保留最新 1 条，留空不去重）">
            <a-select
              v-model="selectedNode.cfg.dedupKey"
              allow-clear
              allow-create
              allow-search
              placeholder="选择去重主键字段（自动从源表加载）"
            >
              <a-option v-for="c in cleanSourceColumns" :key="c" :value="c">{{ c }}</a-option>
            </a-select>
          </a-form-item>

          <div class="cfg-section-hdr">
            <span>清洗校验规则（不满足任一规则自动分流到脏数据隔离表）</span>
            <a-space>
              <a-button size="mini" @click="loadCleanColumns(selectedNode.cfg.sourceTable)">刷新源表字段</a-button>
              <a-button size="mini" type="primary" @click="addCleanRule">+ 添加清洗规则</a-button>
            </a-space>
          </div>

          <a-table
            :data="selectedNode.cfg.rules || []"
            :pagination="false"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="规则类型" :width="190">
                <template #cell="{ record }">
                  <a-select v-model="record.type" size="mini">
                    <a-option value="NOT_NULL">非空校验 (NOT_NULL)</a-option>
                    <a-option value="NON_NEGATIVE">非负数 (NON_NEGATIVE)</a-option>
                    <a-option value="MIN_VALUE">最小值 (>=)</a-option>
                    <a-option value="MAX_VALUE">最大值 (&lt;=)</a-option>
                    <a-option value="IN_LIST">枚举范围 (IN)</a-option>
                    <a-option value="CUSTOM_EXPR">自定义条件表达式</a-option>
                  </a-select>
                </template>
              </a-table-column>
              <a-table-column title="校验字段" :width="180">
                <template #cell="{ record }">
                  <a-select
                    v-model="record.column"
                    size="mini"
                    allow-create
                    allow-search
                    placeholder="选择字段"
                  >
                    <a-option v-for="c in cleanSourceColumns" :key="c" :value="c">{{ c }}</a-option>
                  </a-select>
                </template>
              </a-table-column>
              <a-table-column title="参数 / 阈值 / 枚举值">
                <template #cell="{ record }">
                  <a-input
                    v-model="record.value"
                    size="mini"
                    :disabled="record.type === 'NOT_NULL' || record.type === 'NON_NEGATIVE'"
                    :placeholder="record.type === 'IN_LIST' ? 'PAID,COMPLETED' : '无需填写或填阈值'"
                  />
                </template>
              </a-table-column>
              <a-table-column title="操作" :width="68">
                <template #cell="{ rowIndex }">
                  <a-button size="mini" status="danger" type="text" @click="selectedNode.cfg.rules.splice(rowIndex, 1)">
                    删除
                  </a-button>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </template>

        <!-- 3. SQL 加工：带资产快捷插入 + 试运行前 20 行结果预览 -->
        <template v-else-if="selectedNode.type === 'SQL_ETL'">
          <a-form-item label="产出目标表（执行后自动解析字段级血缘并刷新查询缓存）" required>
            <a-input v-model="selectedNode.cfg.targetTable" placeholder="如 dws.dws_trade_order_1d" />
          </a-form-item>

          <div class="cfg-section-hdr">
            <span>快速插入资产表名（点击追加到 SQL 末尾）</span>
            <a-button size="mini" type="outline" :loading="sqlPreviewLoading" @click="previewSql">
              试运行预览前 20 行
            </a-button>
          </div>
          <a-space wrap size="mini" style="margin-bottom: 10px">
            <a-tag
              v-for="t in fullTableNames"
              :key="t"
              size="small"
              checkable
              @click="appendSqlToken(t)"
            >
              {{ t }}
            </a-tag>
          </a-space>

          <a-form-item label="数仓加工 SQL（DuckDB SQL 方言）" required>
            <a-textarea
              v-model="selectedNode.cfg.sql"
              :auto-size="{ minRows: 9, maxRows: 18 }"
              class="sql-ide-input"
            />
          </a-form-item>

          <div v-if="sqlPreviewRows.length" class="cfg-preview-card">
            <div class="cfg-preview-title">SQL 试运行结果预览（共 {{ sqlPreviewRows.length }} 行）</div>
            <a-table
              :data="sqlPreviewRows"
              :pagination="false"
              size="mini"
              :scroll="{ x: 600, y: 180 }"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column v-for="col in sqlPreviewCols" :key="col" :title="col" :data-index="col" />
              </template>
            </a-table>
          </div>
        </template>

        <!-- 4. DQC 质量校验：按表名选择并实时回显已挂载 DQC 规则 -->
        <template v-else-if="selectedNode.type === 'DQC'">
          <a-form-item label="校验目标数据资产表" required>
            <a-select v-model="selectedNode.cfg.tableId" placeholder="选择需要质量门禁的数据表" allow-search>
              <a-option v-for="t in tableAssets" :key="t.id" :value="t.id">
                [{{ t.layer }}] {{ t.schema_name }}.{{ t.table_name }}（{{ t.cn_name || '物理表' }}）
              </a-option>
            </a-select>
          </a-form-item>

          <div class="cfg-preview-card">
            <div class="cfg-preview-title">
              该表已挂载的 DQC 规则（{{ boundDqcRules.length }} 条，BLOCK 规则失败将自动阻断下游节点）
            </div>
            <a-table
              v-if="boundDqcRules.length"
              :data="boundDqcRules"
              :pagination="false"
              size="mini"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="规则名称" data-index="rule_name" />
                <a-table-column title="类型" data-index="rule_type" :width="120" />
                <a-table-column title="级别" :width="90">
                  <template #cell="{ record }">
                    <a-tag :color="record.severity === 'BLOCK' ? 'red' : 'orange'" size="small" bordered>
                      {{ record.severity }}
                    </a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="期望阈值" data-index="threshold_expr" :width="110" />
              </template>
            </a-table>
            <div v-else style="font-size: 12px; color: var(--dmp-text-muted)">
              该表暂未配置 DQC 规则，可在「血缘与质量」菜单中新增规则。
            </div>
          </div>
        </template>

        <!-- 5. 可视化 ETL 转换（Kettle Transform） -->
        <template v-else-if="selectedNode.type === 'ETL_TRANSFORM'">
          <a-form-item label="绑定可视化 ETL 转换" required>
            <a-select v-model="selectedNode.cfg.transformCode" placeholder="选择在「可视化 ETL」中设计的转换" allow-search>
              <a-option v-for="tr in etlTransforms" :key="tr.transform_code" :value="tr.transform_code">
                {{ tr.transform_name }} ({{ tr.transform_code }})
              </a-option>
            </a-select>
          </a-form-item>
        </template>

        <!-- 6. 子工作流 -->
        <template v-else-if="selectedNode.type === 'SUB_FLOW'">
          <a-form-item label="引用已有工作流" required>
            <a-select v-model="selectedNode.cfg.subWorkflowCode" placeholder="选择需要嵌套调用的子工作流">
              <a-option
                v-for="wf in workflows.filter((w) => w.workflow_code !== currentWf.workflowCode)"
                :key="wf.workflow_code"
                :value="wf.workflow_code"
              >
                {{ wf.workflow_name }} ({{ wf.workflow_code }})
              </a-option>
            </a-select>
          </a-form-item>
        </template>
      </a-form>
    </template>
  </a-drawer>

  <!-- 运行历史实例抽屉 -->
  <a-drawer
    v-model:visible="historyVisible"
    :title="`运行历史实例 · ${historyWfName}`"
    :width="820"
    :footer="false"
  >
    <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
      <span style="font-size: 12px; color: var(--dmp-text-secondary)">
        支持 6 态生命周期（WAITING / RUNNING / SUCCESS / FAILED / TIMEOUT / INTERRUPTED）与主动干预
      </span>
      <a-space size="mini">
        <a-button size="mini" @click="triggerWaitingScan">立即扫描 WAITING</a-button>
        <a-button size="mini" type="outline" :loading="historyLoading" @click="refreshHistory">刷新</a-button>
      </a-space>
    </div>
    <a-table
      :data="historyInstances"
      :loading="historyLoading"
      :pagination="{ pageSize: 8 }"
      size="small"
      :bordered="{ wrapper: true, cell: false }"
    >
      <template #columns>
        <a-table-column title="触发方式" data-index="trigger_type" :width="110" />
        <a-table-column title="状态" :width="115">
          <template #cell="{ record }">
            <a-tag :color="instanceStatusColor(record.status)" bordered>{{ record.status }}</a-tag>
          </template>
        </a-table-column>
        <a-table-column title="耗时(ms)" data-index="duration_ms" :width="85" />
        <a-table-column title="执行节点 / 等待原因">
          <template #cell="{ record }">
            <span v-if="record.waiting_reason" style="color: #d25f00; font-size: 12px">{{ record.waiting_reason }}</span>
            <span v-else style="font-size: 12px; color: var(--dmp-text-secondary)">{{ record.executed_node || '-' }}</span>
          </template>
        </a-table-column>
        <a-table-column title="时间" :width="165">
          <template #cell="{ record }">{{ formatTime(record.finished_at || record.started_at) }}</template>
        </a-table-column>
        <a-table-column title="操作" :width="155">
          <template #cell="{ record }">
            <a-space size="mini">
              <a-button size="mini" type="text" @click="inspectInstanceLog = record">日志</a-button>
              <a-button
                v-if="record.status === 'WAITING'"
                size="mini"
                type="text"
                status="warning"
                @click="forceRunActiveInstance(record.id)"
              >
                强拉
              </a-button>
              <a-button
                v-if="record.status === 'RUNNING' || record.status === 'WAITING'"
                size="mini"
                type="text"
                status="danger"
                @click="stopActiveInstance(record.id)"
              >
                停止
              </a-button>
            </a-space>
          </template>
        </a-table-column>
      </template>
    </a-table>

    <div v-if="inspectInstanceLog" class="cfg-preview-card" style="margin-top: 14px">
      <div class="cfg-preview-title">
        实例日志详情（{{ inspectInstanceLog.status }} · {{ formatTime(inspectInstanceLog.finished_at || inspectInstanceLog.started_at) }}）
      </div>
      <pre class="history-log-pre">{{ inspectInstanceLog.logs_text || '暂无日志输出' }}</pre>
    </div>
  </a-drawer>

  <!-- 定时调度、重试与超时配置弹窗 -->
  <a-modal v-model:visible="cronModal" title="工作流调度、重试与超时配置" @ok="saveCurrent">
    <a-form :model="currentWf" layout="vertical" size="small">
      <a-form-item label="工作流名称">
        <a-input v-model="currentWf.workflowName" />
      </a-form-item>
      <a-form-item label="链路说明">
        <a-input v-model="currentWf.description" />
      </a-form-item>
      <a-form-item label="Cron 表达式（留空则仅手动运行，保存后自动同步至任务运维）">
        <a-input v-model="currentWf.cronExpression" placeholder="如 0 0 2 * * ?" />
      </a-form-item>
      <a-space wrap style="margin-bottom: 14px">
        <a-tag checkable @click="currentWf.cronExpression = ''">仅手动</a-tag>
        <a-tag checkable @click="currentWf.cronExpression = '0 0 * * * ?'">每小时</a-tag>
        <a-tag checkable @click="currentWf.cronExpression = '0 0 2 * * ?'">每天 02:00</a-tag>
      </a-space>
      <a-row :gutter="12">
        <a-col :span="12">
          <a-form-item label="节点失败自动重试次数 (0-5)">
            <a-input-number v-model="currentWf.maxRetries" :min="0" :max="5" />
          </a-form-item>
        </a-col>
        <a-col :span="12">
          <a-form-item label="重试间隔 (秒)">
            <a-input-number v-model="currentWf.retryIntervalSec" :min="0" :max="300" />
          </a-form-item>
        </a-col>
      </a-row>
      <a-row :gutter="12">
        <a-col :span="12">
          <a-form-item label="工作流整体超时 (秒，0 不限)">
            <a-input-number v-model="currentWf.timeoutSec" :min="0" :max="86400" />
          </a-form-item>
        </a-col>
        <a-col :span="12">
          <a-form-item label="单节点超时 (秒，0 不限)">
            <a-input-number v-model="currentWf.nodeTimeoutSec" :min="0" :max="86400" />
          </a-form-item>
        </a-col>
      </a-row>
    </a-form>
  </a-modal>

  <!-- 跨工作流 / 上游依赖配置弹窗 -->
  <a-modal
    v-model:visible="depModalVisible"
    :title="`上游依赖门禁 · ${currentWf.workflowName}`"
    :width="720"
    :ok-loading="depSaving"
    ok-text="保存依赖"
    @ok="saveDependencies"
  >
    <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
      <span style="font-size: 12px; color: var(--dmp-text-secondary)">
        运行前校验上游是否在时间窗口内成功；未就绪自动转入 WAITING，后台每 20 秒补偿扫描唤醒（内置跨工作流环路检测）。
      </span>
      <a-button size="mini" type="primary" @click="addDepRow">+ 添加上游</a-button>
    </div>
    <a-table
      :data="depItems"
      :loading="depLoading"
      :pagination="false"
      size="small"
      :bordered="{ wrapper: true, cell: false }"
    >
      <template #columns>
        <a-table-column title="上游类型" :width="135">
          <template #cell="{ record }">
            <a-select v-model="record.upstreamType" size="mini" @change="record.upstreamCode = ''">
              <a-option value="WORKFLOW">工作流 (WORKFLOW)</a-option>
              <a-option value="SYNC_TASK">集成任务 (SYNC_TASK)</a-option>
              <a-option value="JOB">调度作业 (JOB)</a-option>
            </a-select>
          </template>
        </a-table-column>
        <a-table-column title="上游编码">
          <template #cell="{ record }">
            <a-select
              v-if="record.upstreamType === 'WORKFLOW'"
              v-model="record.upstreamCode"
              size="mini"
              allow-search
              placeholder="选择上游工作流"
            >
              <a-option
                v-for="wf in workflows.filter((w) => w.workflow_code !== currentWf.workflowCode)"
                :key="wf.workflow_code"
                :value="wf.workflow_code"
              >
                {{ wf.workflow_name }} ({{ wf.workflow_code }})
              </a-option>
            </a-select>
            <a-select
              v-else-if="record.upstreamType === 'SYNC_TASK'"
              v-model="record.upstreamCode"
              size="mini"
              allow-search
              placeholder="选择上游同步任务"
            >
              <a-option v-for="t in syncTasks" :key="t.task_code" :value="t.task_code">
                {{ t.task_name }} ({{ t.task_code }})
              </a-option>
            </a-select>
            <a-input v-else v-model="record.upstreamCode" size="mini" placeholder="输入调度作业编码" />
          </template>
        </a-table-column>
        <a-table-column title="时间窗口(分)" :width="125">
          <template #cell="{ record }">
            <a-input-number v-model="record.windowMinutes" size="mini" :min="1" :max="43200" />
          </template>
        </a-table-column>
        <a-table-column title="启用" :width="68">
          <template #cell="{ record }">
            <a-switch v-model="record.enabled" size="small" />
          </template>
        </a-table-column>
        <a-table-column title="操作" :width="64">
          <template #cell="{ rowIndex }">
            <a-button size="mini" type="text" status="danger" @click="depItems.splice(rowIndex, 1)">移除</a-button>
          </template>
        </a-table-column>
      </template>
    </a-table>
  </a-modal>

  <!-- 新建工作流弹窗 -->
  <a-modal v-model:visible="newWfModal" title="新建数据研发工作流" @ok="createWorkflow">
    <a-form :model="newWfForm" layout="vertical">
      <a-form-item label="工作流编码" required>
        <a-input v-model="newWfForm.workflowCode" placeholder="如 wf_user_daily" />
      </a-form-item>
      <a-form-item label="工作流名称" required>
        <a-input v-model="newWfForm.workflowName" placeholder="如 用户域日加工全链路" />
      </a-form-item>
      <a-form-item label="链路说明">
        <a-input v-model="newWfForm.description" placeholder="简述采集、清洗与加工目标" />
      </a-form-item>
      <a-form-item label="总调度 Cron（可选）">
        <a-input v-model="newWfForm.cronExpression" placeholder="如 0 30 2 * * ?" />
      </a-form-item>
    </a-form>
  </a-modal>
    </a-tab-pane>
    <a-tab-pane key="etl" title="可视化 ETL（Kettle Transform）">
      <EtlCanvasView />
    </a-tab-pane>
  </a-tabs>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import EtlCanvasView from './EtlCanvasView.vue';

const wbTab = ref<'job' | 'etl'>('job');
const etlTransforms = ref<any[]>([]);

const paletteItems = [
  { type: 'INGEST', label: '入仓采集', short: '采', color: '#0fc6c2', desc: '引用数据集成任务' },
  { type: 'ETL_TRANSFORM', label: 'ETL 转换', short: '转', color: '#00b42a', desc: '引用 Kettle 可视化转换' },
  { type: 'CLEAN', label: '可视化清洗', short: '洗', color: '#ff7d00', desc: '字段规则 + 脏数据隔离' },
  { type: 'SQL_ETL', label: 'SQL 加工', short: 'SQL', color: '#165dff', desc: 'DWD/DWS 分层聚合' },
  { type: 'DQC', label: 'DQC 校验', short: '质', color: '#f53f3f', desc: '强规则阻断下游' },
  { type: 'SUB_FLOW', label: '子工作流', short: '子', color: '#3491fa', desc: '嵌套复用已有流程' },
  { type: 'SHARE', label: '数据共享', short: '享', color: '#722ed1', desc: '对外推送共享任务' },
];

const viewMode = ref<'list' | 'canvas'>('list');
const searchKeyword = ref('');
const listLoading = ref(false);
const runningCode = ref('');

const workflows = ref<any[]>([]);
const syncTasks = ref<any[]>([]);
const tableAssets = ref<any[]>([]);
const dqcRules = ref<any[]>([]);

const saving = ref(false);
const running = ref(false);
const zoom = ref(1);
const logsExpanded = ref(false);

const nodeDrawerVisible = ref(false);
const cronModal = ref(false);
const newWfModal = ref(false);
const newWfForm = reactive({ workflowCode: '', workflowName: '', description: '', cronExpression: '' });

const historyVisible = ref(false);
const historyLoading = ref(false);
const historyWfCode = ref('');
const historyWfName = ref('');
const historyInstances = ref<any[]>([]);
const inspectInstanceLog = ref<any | null>(null);

const activeInstanceId = ref<number | null>(null);
const activeInstanceStatus = ref<string>('');
let pollTimer: number | null = null;

const depModalVisible = ref(false);
const depLoading = ref(false);
const depSaving = ref(false);
const depItems = ref<Array<{ upstreamType: string; upstreamCode: string; windowMinutes: number; enabled: boolean }>>([]);

const cleanSourceColumns = ref<string[]>([]);
const sqlPreviewLoading = ref(false);
const sqlPreviewRows = ref<any[]>([]);

const currentWf = reactive({
  workflowCode: '',
  workflowName: '',
  description: '',
  cronExpression: '',
  maxRetries: 1,
  retryIntervalSec: 5,
  timeoutSec: 0,
  nodeTimeoutSec: 0,
  nodes: [] as any[],
  edges: [] as Array<{ from: string; to: string }>,
});

const selectedNodeId = ref<string | null>(null);
const selectedEdgeIdx = ref<number | null>(null);
const nodeStates = ref<Record<string, any>>({});
const execLogs = ref<string[]>(['[INFO] 点击右上角「试运行」即可执行 Kahn 拓扑并发调度。']);

const canvasRef = ref<HTMLElement | null>(null);
let draggingNode: any = null;
let dragOffset = { x: 0, y: 0 };
const dragLink = ref<{ fromId: string; x1: number; y1: number; x2: number; y2: number } | null>(null);

const filteredWorkflows = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase();
  if (!kw) return workflows.value;
  return workflows.value.filter(
    (w) =>
      String(w.workflow_name || '').toLowerCase().includes(kw) ||
      String(w.workflow_code || '').toLowerCase().includes(kw)
  );
});

const totalNodesCount = computed(() =>
  workflows.value.reduce((acc, w) => acc + ((w.dag?.nodes || []).length as number), 0)
);

const selectedNode = computed(() => currentWf.nodes.find((n) => n.id === selectedNodeId.value) || null);

const fullTableNames = computed(() =>
  tableAssets.value.map((t) => `${t.schema_name}.${t.table_name}`)
);

const boundSyncTask = computed(() => {
  const code = selectedNode.value?.cfg?.syncTaskCode;
  if (!code) return null;
  return syncTasks.value.find((t) => t.task_code === code) || null;
});

const boundDqcRules = computed(() => {
  const tid = selectedNode.value?.cfg?.tableId;
  if (!tid) return [];
  return dqcRules.value.filter((r) => Number(r.table_id) === Number(tid));
});

const sqlPreviewCols = computed(() => (sqlPreviewRows.value.length ? Object.keys(sqlPreviewRows.value[0]) : []));

const dragLinkPath = computed(() => {
  if (!dragLink.value) return '';
  const { x1, y1, x2, y2 } = dragLink.value;
  const dx = Math.max(40, Math.abs(x2 - x1) * 0.45);
  return `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`;
});

function metaOf(type: string) {
  return paletteItems.find((p) => p.type === type) || paletteItems[2];
}

function formatTime(val: any) {
  if (!val) return '-';
  return String(val).replace('T', ' ').slice(0, 19);
}

function shortHost(addr: string) {
  const idx = addr.lastIndexOf(':');
  return idx >= 0 ? `:${addr.slice(idx + 1)}` : addr;
}

function nodeSummary(n: any) {
  if (n.type === 'INGEST' || n.type === 'SHARE') return n.cfg?.syncTaskCode || '未绑定集成任务';
  if (n.type === 'CLEAN') return `${n.cfg?.sourceTable || '未选源表'} (${(n.cfg?.rules || []).length} 条规则)`;
  if (n.type === 'SQL_ETL') return n.cfg?.targetTable || '未填目标表';
  if (n.type === 'DQC') {
    const tb = tableAssets.value.find((t) => Number(t.id) === Number(n.cfg?.tableId));
    return tb ? `${tb.schema_name}.${tb.table_name}` : `表ID: ${n.cfg?.tableId || '-'}`;
  }
  if (n.type === 'ETL_TRANSFORM') return n.cfg?.transformCode || '未绑定 ETL 转换';
  if (n.type === 'SUB_FLOW') return n.cfg?.subWorkflowCode || '未选子流水线';
  return '-';
}

function instanceStatusColor(status: string) {
  if (status === 'SUCCESS') return 'green';
  if (status === 'RUNNING') return 'arcoblue';
  if (status === 'WAITING') return 'gold';
  if (status === 'TIMEOUT') return 'orangered';
  if (status === 'INTERRUPTED') return 'purple';
  return 'red';
}

function nodeStateClass(id: string) {
  const s = nodeStates.value[id]?.status;
  if (s === 'SUCCESS') return 'success';
  if (s === 'RUNNING') return 'running';
  if (s === 'TIMEOUT') return 'timeout';
  if (s === 'INTERRUPTED') return 'interrupted';
  if (s === 'FAILED') return 'failed';
  if (s === 'BLOCKED') return 'blocked';
  return '';
}

function nodeStateLabel(id: string) {
  const st = nodeStates.value[id];
  if (!st) return '待运行';
  if (st.status === 'RUNNING') return '运行中...';
  if (st.status === 'SUCCESS') return `成功 ${st.durationMs}ms`;
  if (st.status === 'TIMEOUT') return '超时';
  if (st.status === 'INTERRUPTED') return '已终止';
  if (st.status === 'FAILED') return '失败';
  if (st.status === 'BLOCKED') return '已阻断';
  return st.status;
}

function edgePath(edge: { from: string; to: string }) {
  const a = currentWf.nodes.find((n) => n.id === edge.from);
  const b = currentWf.nodes.find((n) => n.id === edge.to);
  if (!a || !b) return '';
  const x1 = a.x + 216;
  const y1 = a.y + 44;
  const x2 = b.x;
  const y2 = b.y + 44;
  const dx = Math.max(48, Math.abs(x2 - x1) * 0.45);
  return `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`;
}

function edgeColor(edge: { from: string; to: string }) {
  const s1 = nodeStates.value[edge.from]?.status;
  const s2 = nodeStates.value[edge.to]?.status;
  if (s1 === 'FAILED' || s2 === 'BLOCKED') return '#f53f3f';
  if (s1 === 'SUCCESS') return '#00b42a';
  return '#94a3b8';
}

function edgeMarker(edge: { from: string; to: string }, idx: number) {
  if (selectedEdgeIdx.value === idx) return 'url(#arrActive)';
  const c = edgeColor(edge);
  if (c === '#00b42a') return 'url(#arrSuccess)';
  if (c === '#f53f3f') return 'url(#arrError)';
  return 'url(#arrDefault)';
}

function clearSelection() {
  selectedNodeId.value = null;
  selectedEdgeIdx.value = null;
}

function zoomIn() {
  zoom.value = Math.min(1.5, Number((zoom.value + 0.1).toFixed(1)));
}

function zoomOut() {
  zoom.value = Math.max(0.5, Number((zoom.value - 0.1).toFixed(1)));
}

function autoLayout() {
  const indeg = new Map<string, number>();
  const adj = new Map<string, string[]>();
  currentWf.nodes.forEach((n) => {
    indeg.set(n.id, 0);
    adj.set(n.id, []);
  });
  currentWf.edges.forEach((e) => {
    if (indeg.has(e.from) && indeg.has(e.to)) {
      adj.get(e.from)!.push(e.to);
      indeg.set(e.to, (indeg.get(e.to) || 0) + 1);
    }
  });
  const layers: string[][] = [];
  const remaining = new Set(currentWf.nodes.map((n) => n.id));
  while (remaining.size > 0) {
    const ready = Array.from(remaining).filter((id) => (indeg.get(id) || 0) === 0);
    if (!ready.length) {
      layers.push(Array.from(remaining));
      break;
    }
    layers.push(ready);
    ready.forEach((id) => {
      remaining.delete(id);
      (adj.get(id) || []).forEach((c) => indeg.set(c, (indeg.get(c) || 1) - 1));
    });
  }
  layers.forEach((layerIds, colIdx) => {
    layerIds.forEach((id, rowIdx) => {
      const node = currentWf.nodes.find((n) => n.id === id);
      if (node) {
        node.x = 48 + colIdx * 280;
        node.y = 56 + rowIdx * 136;
      }
    });
  });
  Message.success('已按拓扑层级自动排版');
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
  const x1 = node.x + 216;
  const y1 = node.y + 44;
  const pt = toStageCoord(e);
  dragLink.value = { fromId: node.id, x1, y1, x2: pt.x, y2: pt.y };
}

function finishLinkTo(toId: string) {
  if (!dragLink.value) return;
  const fromId = dragLink.value.fromId;
  dragLink.value = null;
  if (fromId === toId) return;
  if (!currentWf.edges.some((e) => e.from === fromId && e.to === toId)) {
    currentWf.edges.push({ from: fromId, to: toId });
  }
}

function onNodeMouseUp(node: any) {
  if (dragLink.value) {
    finishLinkTo(node.id);
  }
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

function onDropNode(e: DragEvent) {
  const type = e.dataTransfer?.getData('nodeType');
  if (!type) return;
  const pt = toStageCoord(e);
  const id = 'n' + (Date.now() % 100000);
  const defaultCfg: Record<string, any> =
    type === 'CLEAN'
      ? {
          sourceTable: fullTableNames.value[0] || 'ods.ods_order_snapshot',
          targetTable: 'dwd.dwd_cleaned',
          dirtyTable: 'ods.ods_dirty',
          dedupKey: '',
          rules: [],
        }
      : type === 'DQC'
      ? { tableId: tableAssets.value[0]?.id || 1 }
      : type === 'SQL_ETL'
      ? { targetTable: 'dws.dws_new_table', sql: 'SELECT * FROM dwd.dwd_trade_order_detail LIMIT 20' }
      : {};
  currentWf.nodes.push({
    id,
    type,
    title: `${metaOf(type).label}_${currentWf.nodes.length + 1}`,
    x: Math.max(20, Math.round(pt.x - 108)),
    y: Math.max(20, Math.round(pt.y - 44)),
    cfg: defaultCfg,
  });
  selectedNodeId.value = id;
  selectedEdgeIdx.value = null;
}

function removeSelectedEdge() {
  if (selectedEdgeIdx.value === null) return;
  currentWf.edges.splice(selectedEdgeIdx.value, 1);
  selectedEdgeIdx.value = null;
}

function deleteSelectedNode() {
  if (!selectedNodeId.value) return;
  currentWf.nodes = currentWf.nodes.filter((n) => n.id !== selectedNodeId.value);
  currentWf.edges = currentWf.edges.filter((e) => e.from !== selectedNodeId.value && e.to !== selectedNodeId.value);
  selectedNodeId.value = null;
  nodeDrawerVisible.value = false;
}

async function openNodeConfig(node: any) {
  selectedNodeId.value = node.id;
  selectedEdgeIdx.value = null;
  sqlPreviewRows.value = [];
  nodeDrawerVisible.value = true;
  if (node.type === 'CLEAN' && node.cfg?.sourceTable) {
    await loadCleanColumns(node.cfg.sourceTable);
  }
}

async function loadCleanColumns(fullTable: string) {
  if (!fullTable) {
    cleanSourceColumns.value = [];
    return;
  }
  const matched = tableAssets.value.find((t) => `${t.schema_name}.${t.table_name}` === fullTable);
  if (matched) {
    try {
      const res = await dmpApi.listColumns(matched.id);
      cleanSourceColumns.value = (res.items || []).map((c: any) => c.column_name);
      return;
    } catch {
      // fallback to introspect
    }
  }
  try {
    const res = await dmpApi.introspectColumns('ds_local_duckdb', fullTable);
    cleanSourceColumns.value = (res.items || []).map((c: any) => c.column_name || c.COLUMN_NAME);
  } catch {
    cleanSourceColumns.value = [];
  }
}

function onCleanSourceTableChange(val: string | number | boolean | Record<string, any>) {
  const tableName = String(val || '');
  loadCleanColumns(tableName);
}

function addCleanRule() {
  if (!selectedNode.value) return;
  if (!selectedNode.value.cfg.rules) selectedNode.value.cfg.rules = [];
  selectedNode.value.cfg.rules.push({
    type: 'NOT_NULL',
    column: cleanSourceColumns.value[0] || '',
    value: '',
  });
}

function appendSqlToken(token: string) {
  if (!selectedNode.value) return;
  selectedNode.value.cfg.sql = (selectedNode.value.cfg.sql || '') + ' ' + token;
}

async function previewSql() {
  const sql = String(selectedNode.value?.cfg?.sql || '').trim();
  if (!sql) return;
  const selectIdx = sql.toUpperCase().indexOf('SELECT');
  if (selectIdx < 0) {
    Message.warning('未检测到 SELECT 查询语句，无法试运行预览');
    return;
  }
  const previewQuery = `SELECT * FROM (${sql.slice(selectIdx).replace(/;+\s*$/, '')}) _preview LIMIT 20`;
  sqlPreviewLoading.value = true;
  try {
    const res = await dmpApi.queryDatasource('ds_local_duckdb', previewQuery);
    sqlPreviewRows.value = res.rows || [];
    Message.success(`试运行成功，返回 ${sqlPreviewRows.value.length} 行预览`);
  } catch (e: any) {
    Message.error(`SQL 试运行失败：${e.message}`);
  } finally {
    sqlPreviewLoading.value = false;
  }
}

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer);
    pollTimer = null;
  }
}

function startPollingInstance(instanceId: number) {
  stopPolling();
  pollTimer = window.setInterval(async () => {
    try {
      const inst = await dmpApi.getWorkflowInstance(instanceId);
      activeInstanceStatus.value = inst.status || '';
      nodeStates.value = inst.nodeStates || {};
      execLogs.value = inst.logs || (inst.logs_text ? String(inst.logs_text).split('\n') : []);
      if (inst.status && inst.status !== 'RUNNING' && inst.status !== 'WAITING') {
        stopPolling();
        running.value = false;
        if (inst.status === 'SUCCESS') {
          Message.success(`流水线执行成功 (${inst.duration_ms ?? 0}ms)`);
        } else if (inst.status === 'TIMEOUT') {
          Message.error(`流水线执行超时 (${inst.duration_ms ?? 0}ms)`);
        } else if (inst.status === 'INTERRUPTED') {
          Message.warning('流水线已被主动停止');
        } else {
          Message.warning(`流水线结束，状态：${inst.status}`);
        }
      }
    } catch {
      stopPolling();
      running.value = false;
    }
  }, 1500);
}

function enterCanvas(code: string) {
  const wf = workflows.value.find((w) => w.workflow_code === code);
  if (!wf) return;
  stopPolling();
  activeInstanceId.value = null;
  activeInstanceStatus.value = '';
  currentWf.workflowCode = wf.workflow_code;
  currentWf.workflowName = wf.workflow_name;
  currentWf.description = wf.description || '';
  currentWf.cronExpression = wf.cron_expression || '';
  currentWf.maxRetries = Number(wf.max_retries ?? 1);
  currentWf.retryIntervalSec = Number(wf.retry_interval_sec ?? 5);
  currentWf.timeoutSec = Number(wf.timeout_sec ?? 0);
  currentWf.nodeTimeoutSec = Number(wf.node_timeout_sec ?? 0);
  currentWf.nodes = JSON.parse(JSON.stringify(wf.dag?.nodes || []));
  currentWf.edges = JSON.parse(JSON.stringify(wf.dag?.edges || []));
  selectedNodeId.value = null;
  selectedEdgeIdx.value = null;
  nodeStates.value = {};
  zoom.value = 1;
  logsExpanded.value = false;
  viewMode.value = 'canvas';
}

function exitCanvas() {
  stopPolling();
  viewMode.value = 'list';
  loadAll();
}

function openNewModal() {
  Object.assign(newWfForm, { workflowCode: '', workflowName: '', description: '', cronExpression: '' });
  newWfModal.value = true;
}

async function loadAll() {
  listLoading.value = true;
  try {
    const [wfRes, stRes, tbRes, dqcRes, etlRes] = await Promise.all([
      dmpApi.listWorkflows(),
      dmpApi.listSyncTasks(),
      dmpApi.listTables(),
      dmpApi.listDqcRules(),
      dmpApi.listEtlTransforms(),
    ]);
    workflows.value = wfRes.items || [];
    syncTasks.value = stRes.items || [];
    tableAssets.value = tbRes.items || [];
    dqcRules.value = dqcRes.items || [];
    etlTransforms.value = etlRes.items || [];
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    listLoading.value = false;
  }
}

async function createWorkflow() {
  if (!newWfForm.workflowCode || !newWfForm.workflowName) {
    Message.warning('请填写工作流编码与名称');
    return;
  }
  try {
    await dmpApi.saveWorkflow({
      workflowCode: newWfForm.workflowCode,
      workflowName: newWfForm.workflowName,
      description: newWfForm.description,
      cronExpression: newWfForm.cronExpression,
      dag: { nodes: [], edges: [] },
    });
    newWfModal.value = false;
    Message.success('新工作流已创建，正在进入画布');
    await loadAll();
    enterCanvas(newWfForm.workflowCode);
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function saveCurrent() {
  saving.value = true;
  try {
    await dmpApi.saveWorkflow({
      workflowCode: currentWf.workflowCode,
      workflowName: currentWf.workflowName,
      description: currentWf.description,
      cronExpression: currentWf.cronExpression,
      maxRetries: currentWf.maxRetries,
      retryIntervalSec: currentWf.retryIntervalSec,
      timeoutSec: currentWf.timeoutSec,
      nodeTimeoutSec: currentWf.nodeTimeoutSec,
      dag: { nodes: currentWf.nodes, edges: currentWf.edges },
    });
    cronModal.value = false;
    Message.success('工作流已保存并同步发布至任务运维');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    saving.value = false;
  }
}

async function runCurrent() {
  if (!currentWf.workflowCode) return;
  running.value = true;
  logsExpanded.value = true;
  try {
    await saveCurrent();
    const res = await dmpApi.runWorkflow(currentWf.workflowCode, { async: true });
    const instId = Number(res.instanceId || 0);
    activeInstanceId.value = instId || null;
    activeInstanceStatus.value = res.status || 'RUNNING';
    if (res.nodeStates) nodeStates.value = res.nodeStates;
    if (res.logs) execLogs.value = res.logs;
    if (res.status === 'WAITING') {
      Message.warning(`上游依赖未就绪，已进入 WAITING：${res.waitingReason || ''}`);
      if (instId) startPollingInstance(instId);
    } else if (instId && res.status === 'RUNNING') {
      Message.info('流水线已异步提交，正在实时追踪节点状态');
      startPollingInstance(instId);
    } else {
      running.value = false;
      if (res.status === 'SUCCESS') {
        Message.success(`流水线执行成功 (${res.durationMs}ms)`);
      } else {
        Message.warning(`流水线结束，状态：${res.status}`);
      }
    }
  } catch (e: any) {
    running.value = false;
    Message.error(e.message);
  }
}

async function stopActiveInstance(instanceId: number) {
  try {
    await dmpApi.stopWorkflowInstance(instanceId);
    Message.warning('已下发集群停止指令');
    if (historyVisible.value) await refreshHistory();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function forceRunActiveInstance(instanceId: number) {
  try {
    await dmpApi.forceRunWorkflowInstance(instanceId);
    Message.success('已跳过上游门禁并强制拉起运行');
    if (activeInstanceId.value === instanceId) {
      activeInstanceStatus.value = 'RUNNING';
      running.value = true;
      startPollingInstance(instanceId);
    }
    if (historyVisible.value) await refreshHistory();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function openDependencyModal() {
  if (!currentWf.workflowCode) return;
  depModalVisible.value = true;
  depLoading.value = true;
  try {
    const res = await dmpApi.listWorkflowDependencies(currentWf.workflowCode);
    depItems.value = (res.items || []).map((d: any) => ({
      upstreamType: d.upstream_type || d.upstreamType || 'WORKFLOW',
      upstreamCode: d.upstream_code || d.upstreamCode || '',
      windowMinutes: Number(d.window_minutes ?? d.windowMinutes ?? 1440),
      enabled: d.enabled !== false,
    }));
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    depLoading.value = false;
  }
}

function addDepRow() {
  depItems.value.push({
    upstreamType: 'WORKFLOW',
    upstreamCode: '',
    windowMinutes: 1440,
    enabled: true,
  });
}

async function saveDependencies() {
  depSaving.value = true;
  try {
    const valid = depItems.value.filter((d) => d.upstreamCode && d.upstreamCode.trim());
    await dmpApi.saveWorkflowDependencies(currentWf.workflowCode, valid);
    depModalVisible.value = false;
    Message.success('上游依赖配置已保存（环路校验通过）');
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    depSaving.value = false;
  }
}

async function runWorkflowFromList(code: string) {
  runningCode.value = code;
  try {
    const res = await dmpApi.runWorkflow(code);
    if (res.status === 'SUCCESS') {
      Message.success(`工作流 ${code} 运行成功 (${res.durationMs}ms)`);
    } else if (res.status === 'WAITING') {
      Message.warning(`工作流 ${code} 上游未就绪，已进入 WAITING 等待补偿唤醒`);
    } else {
      Message.warning(`工作流 ${code} 结束，状态：${res.status}`);
    }
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    runningCode.value = '';
  }
}

async function deleteWf(code: string) {
  try {
    await dmpApi.deleteWorkflow(code);
    Message.success(`已删除工作流 ${code}`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

function confirmDeleteWf(record: any) {
  Modal.warning({
    title: `确认删除工作流 · ${record.workflow_code}`,
    content: `将同步移除工作流「${record.workflow_name}」及其关联的 Quartz 定时调度。`,
    hideCancel: false,
    okText: '确认删除',
    cancelText: '取消',
    okButtonProps: { status: 'danger' },
    onOk: () => deleteWf(record.workflow_code),
  });
}

async function refreshHistory() {
  if (!historyWfCode.value) return;
  historyLoading.value = true;
  try {
    const res = await dmpApi.listWorkflowInstances(historyWfCode.value);
    historyInstances.value = res.items || [];
    if (historyInstances.value.length) {
      const curId = inspectInstanceLog.value?.id;
      inspectInstanceLog.value = historyInstances.value.find((x) => x.id === curId) || historyInstances.value[0];
    }
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    historyLoading.value = false;
  }
}

async function triggerWaitingScan() {
  try {
    const res = await dmpApi.scanWaitingWorkflows();
    Message.success(`补偿扫描完成，唤醒 ${res.resumedCount ?? 0} 个 WAITING 实例`);
    await refreshHistory();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function openHistory(wf: any) {
  historyWfCode.value = wf.workflow_code;
  historyWfName.value = wf.workflow_name || wf.workflow_code;
  historyVisible.value = true;
  inspectInstanceLog.value = null;
  await refreshHistory();
}

onMounted(() => {
  window.addEventListener('mousemove', onMouseMove);
  window.addEventListener('mouseup', onMouseUp);
  loadAll();
});

onUnmounted(() => {
  stopPolling();
  window.removeEventListener('mousemove', onMouseMove);
  window.removeEventListener('mouseup', onMouseUp);
});
</script>

<style scoped>
.wb-list-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.wb-editor-shell {
  display: flex;
  flex-direction: column;
  height: calc(100vh - 104px);
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  border-radius: var(--dmp-radius);
  overflow: hidden;
}

.wb-toolbar {
  height: 50px;
  padding: 0 14px;
  gap: 12px;
  border-bottom: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-shrink: 0;
}
.wb-tb-left {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 10px;
  overflow: hidden;
}
.wb-tb-right {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}
.wb-wf-title {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 14px;
  min-width: 0;
  overflow: hidden;
}
.wb-wf-name {
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.wb-wf-code {
  font-size: 11.5px;
  color: var(--dmp-text-muted);
  font-family: ui-monospace, monospace;
  white-space: nowrap;
  flex-shrink: 0;
}
.wb-canvas-hud {
  position: absolute;
  top: 10px;
  right: 12px;
  z-index: 15;
  pointer-events: none;
}
.wb-hud-pill {
  pointer-events: auto;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, 0.92);
  border: 1px solid var(--dmp-border);
  box-shadow: 0 2px 10px rgba(15, 23, 42, 0.08);
}

.wb-editor-body {
  flex: 1;
  display: flex;
  min-height: 0;
}

.wb-palette {
  width: 210px;
  border-right: 1px solid var(--dmp-border);
  padding: 12px 10px;
  overflow-y: auto;
  flex-shrink: 0;
}

.wb-palette-title {
  font-size: 11px;
  font-weight: 700;
  color: var(--dmp-text-muted);
  margin: 0 4px 10px;
}

.wb-p-item {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 8px 10px;
  margin-bottom: 8px;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  cursor: grab;
  transition: border-color 0.15s;
}

.wb-p-item:hover {
  border-color: var(--dmp-accent);
}

.wb-p-dot {
  width: 26px;
  height: 26px;
  border-radius: 6px;
  color: #fff;
  font-size: 11px;
  font-weight: 700;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.wb-p-name {
  font-size: 12.5px;
  font-weight: 600;
}

.wb-p-desc {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}

.wb-tip {
  margin-top: 12px;
  padding: 10px;
  border-radius: 8px;
  background: var(--dmp-accent-soft);
  font-size: 11px;
  color: var(--dmp-text-secondary);
  line-height: 1.65;
}

.wb-canvas-col {
  flex: 1;
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.wb-canvas {
  flex: 1;
  position: relative;
  overflow: auto;
  background-color: var(--dmp-bg);
  background-image: radial-gradient(var(--dmp-border) 1px, transparent 1px);
  background-size: 20px 20px;
}

.wb-stage {
  position: relative;
  width: 2400px;
  height: 1400px;
}

.wb-edges {
  position: absolute;
  inset: 0;
  pointer-events: none;
}

.wb-node {
  position: absolute;
  width: 216px;
  background: var(--dmp-surface);
  border: 1.5px solid var(--dmp-border);
  border-radius: 10px;
  box-shadow: var(--dmp-shadow);
  cursor: move;
  user-select: none;
  overflow: visible;
  transition: box-shadow 0.15s, border-color 0.15s;
}

.wb-node.selected {
  border-color: var(--dmp-accent);
  box-shadow: 0 0 0 3px var(--dmp-accent-soft);
}

.wb-node.running {
  border-color: #165dff;
  box-shadow: 0 0 0 3px rgba(22, 93, 255, 0.16);
}

.wb-node.success {
  border-color: #00b42a;
}

.wb-node.timeout {
  border-color: #ff7d00;
}

.wb-node.interrupted {
  border-color: #722ed1;
  border-style: dashed;
}

.wb-node.failed {
  border-color: #f53f3f;
}

.wb-node.blocked {
  border-color: #ff7d00;
  border-style: dashed;
  opacity: 0.8;
}

.wb-node-bar {
  height: 3px;
  border-radius: 9px 9px 0 0;
}

.wb-node-body {
  padding: 8px 10px;
}

.wb-node-head {
  display: flex;
  align-items: center;
  gap: 7px;
}

.wb-node-dot {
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

.wb-node-title {
  flex: 1;
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.wb-node-cfg-btn {
  padding: 0 4px !important;
  color: var(--dmp-text-secondary) !important;
}

.wb-node-summary {
  margin-top: 6px;
  font-size: 11px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  font-family: ui-monospace, monospace;
}

.wb-node-foot {
  margin-top: 8px;
  padding-top: 6px;
  border-top: 1px dashed var(--dmp-border);
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 10.5px;
}

.wb-state-pill {
  padding: 1px 7px;
  border-radius: 99px;
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
}

.wb-state-pill.success {
  background: rgba(0, 180, 42, 0.12);
  color: #009a29;
}

.wb-state-pill.failed {
  background: rgba(245, 63, 63, 0.12);
  color: #f53f3f;
}

.wb-state-pill.blocked {
  background: rgba(255, 125, 0, 0.12);
  color: #d25f00;
}

.wb-exec-host {
  font-family: ui-monospace, monospace;
  color: var(--dmp-text-muted);
}

.wb-port {
  position: absolute;
  top: 44px;
  width: 12px;
  height: 12px;
  border-radius: 50%;
  background: #fff;
  border: 2px solid var(--dmp-accent);
  transform: translateY(-50%);
  cursor: crosshair;
  z-index: 5;
}

.wb-port:hover {
  transform: translateY(-50%) scale(1.25);
  background: var(--dmp-accent);
}

.wb-port-in {
  left: -7px;
}

.wb-port-out {
  right: -7px;
}

.wb-float-bar {
  position: sticky;
  bottom: 14px;
  left: 50%;
  transform: translateX(-50%);
  width: fit-content;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 7px 14px;
  border-radius: 999px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  box-shadow: 0 6px 20px rgba(15, 23, 42, 0.14);
  z-index: 20;
}

.wb-logs {
  height: 150px;
  background: var(--dmp-code-bg);
  color: var(--dmp-code-text);
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  transition: height 0.18s ease;
}

.wb-logs.collapsed {
  height: 32px;
}

.wb-logs-head {
  height: 32px;
  padding: 0 14px;
  background: rgba(255, 255, 255, 0.06);
  font-size: 11.5px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  cursor: pointer;
}

.wb-logs-body {
  flex: 1;
  overflow-y: auto;
  padding: 8px 14px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11.5px;
  line-height: 1.55;
}

.cfg-preview-card {
  padding: 12px 14px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  margin-bottom: 12px;
}

.cfg-preview-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-bottom: 8px;
}

.cfg-flow-line {
  font-size: 12.5px;
}

.cfg-section-hdr {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12.5px;
  font-weight: 600;
  margin: 12px 0 8px;
}

.sql-ide-input :deep(textarea) {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12.5px;
  line-height: 1.6;
}

.history-log-pre {
  margin: 0;
  max-height: 260px;
  overflow: auto;
  font-family: ui-monospace, monospace;
  font-size: 11.5px;
  line-height: 1.55;
  white-space: pre-wrap;
}
</style>
