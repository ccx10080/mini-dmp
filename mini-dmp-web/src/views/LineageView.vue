<template>
  <div class="lineage-page">
    <!-- 主控栏（极简聚焦：仅留核心查询与影响评估，低频运维配置收归「血缘管理 ▾」） -->
    <div class="dmp-card">
      <div class="lin-toolbar">
        <a-space wrap size="small">
          <a-radio-group v-model="queryForm.mode" type="button" size="small" @change="onModeChange">
            <a-radio value="END_TO_END">6类资产全链路</a-radio>
            <a-radio value="TABLE">表资产血缘</a-radio>
            <a-radio value="COLUMN">字段级影响</a-radio>
            <a-radio value="METRIC">指标溯源</a-radio>
          </a-radio-group>

          <a-select
            v-if="queryForm.mode === 'END_TO_END'"
            v-model="queryForm.assetNodeId"
            size="small"
            style="width: 310px"
            allow-create
            allow-search
            placeholder="选择 6 类资产任意节点（表/模型/指标/API/报表/看板）"
            @change="queryLineage"
          >
            <a-option v-for="a in assetNodeOptions" :key="a.nodeId" :value="a.nodeId">
              [{{ assetTypeLabel(a.assetType) }}] {{ a.displayName }} (↑{{ a.upstreamCount }} / ↓{{ a.downstreamCount }})
            </a-option>
          </a-select>

          <a-select
            v-else-if="queryForm.mode === 'TABLE'"
            v-model="queryForm.nodeId"
            size="small"
            style="width: 280px"
            allow-create
            allow-search
            placeholder="选择资产表或输入节点名"
            @change="queryLineage"
          >
            <a-option v-for="t in tableOptions" :key="t.fullName" :value="t.fullName">
              [{{ t.layer }}] {{ t.fullName }}
            </a-option>
          </a-select>

          <a-select
            v-else-if="queryForm.mode === 'COLUMN'"
            v-model="queryForm.columnId"
            size="small"
            style="width: 310px"
            allow-create
            allow-search
            placeholder="选择字段节点 (schema.table.column)"
            @change="queryLineage"
          >
            <a-option v-for="c in columnOptions" :key="c.columnId" :value="c.columnId">
              [{{ c.layer }}] {{ c.columnId }} (↑{{ c.upstreamCount }} / ↓{{ c.downstreamCount }})
            </a-option>
          </a-select>

          <a-select
            v-else
            v-model="queryForm.metricCode"
            size="small"
            style="width: 280px"
            allow-search
            placeholder="选择指标查看端到端血缘"
            @change="queryLineage"
          >
            <a-option v-for="m in metricOptions" :key="m.metric_code" :value="m.metric_code">
              {{ m.metric_name }} ({{ m.metric_code }})
            </a-option>
          </a-select>

          <a-radio-group
            v-if="queryForm.mode !== 'METRIC'"
            v-model="queryForm.direction"
            type="button"
            size="small"
            @change="queryLineage"
          >
            <a-radio value="BOTH">双向</a-radio>
            <a-radio value="UPSTREAM">上游</a-radio>
            <a-radio value="DOWNSTREAM">下游</a-radio>
          </a-radio-group>

          <a-select v-model="queryForm.depth" size="small" style="width: 88px" @change="queryLineage">
            <a-option :value="1">深度 1</a-option>
            <a-option :value="2">深度 2</a-option>
            <a-option :value="3">深度 3</a-option>
            <a-option :value="5">深度 5</a-option>
            <a-option :value="8">深度 8</a-option>
          </a-select>

          <a-button type="primary" size="small" :loading="loading" @click="queryLineage">
            查询
          </a-button>
        </a-space>

        <a-space size="small">
          <a-tag size="small" color="arcoblue" bordered>
            {{ dagLayout.nodes.length }} 节点 · {{ dagLayout.edges.length }} 边 · ↑{{ upstreamCount }} / ↓{{ downstreamCount }}
          </a-tag>
          <a-button size="small" type="primary" status="warning" @click="openImpactDrawer(focusNodeId, 'WHAT_IF')">
            影响评估 (What-If)
          </a-button>
          <a-dropdown trigger="click">
            <a-button size="small" type="outline" :loading="syncing">
              血缘管理 ▾
            </a-button>
            <template #content>
              <a-doption @click="syncAllLineage">同步全链路血缘 (SPI)</a-doption>
              <a-doption @click="openRegisterModal">复杂 SQL 解析注册</a-doption>
              <a-doption @click="openImpactDrawer(focusNodeId, 'DRIFT')">Schema 漂移联动</a-doption>
              <a-doption @click="openSnapshotDrawer('SNAPSHOTS')">版本快照 / Diff 回溯</a-doption>
              <a-doption @click="openLineageDrawerVisible = true">OpenLineage 标准协议</a-doption>
              <a-doption @click="extractorModalVisible = true">SPI 采集插件清单 ({{ extractors.length }})</a-doption>
            </template>
          </a-dropdown>
        </a-space>
      </div>

      <!-- 6 类资产端到端过滤条 -->
      <div v-if="queryForm.mode === 'END_TO_END'" class="lin-asset-filter-bar">
        <a-space wrap size="small">
          <span class="lin-kpi-sub" style="font-weight: 600">资产类型筛选：</span>
          <a-checkbox-group v-model="selectedAssetTypes" @change="queryLineage">
            <a-checkbox v-for="t in sixAssetTypes" :key="t.key" :value="t.key">
              <span class="lin-legend-chip">
                <span class="lin-dot" :style="{ background: t.color }" />
                {{ t.label }}
                <span v-if="endToEndTypeCounts[t.key]" class="lin-count-pill">{{ endToEndTypeCounts[t.key] }}</span>
              </span>
            </a-checkbox>
          </a-checkbox-group>
        </a-space>
      </div>

      <!-- 字段级变更影响评估面板 -->
      <div v-if="queryForm.mode === 'COLUMN' && columnImpact" class="lin-impact-panel">
        <div class="lin-impact-head">
          <a-space wrap size="small">
            <span style="font-weight: 600; font-size: 13px">变更影响评估</span>
            <a-tag :color="riskMeta(columnImpact.riskLevel).color" size="small" bordered>
              {{ riskMeta(columnImpact.riskLevel).label }}
            </a-tag>
            <code class="lin-mono" style="color: #165dff; font-weight: 600">{{ columnImpact.rootColumn }}</code>
            <span class="lin-kpi-sub">
              上游来源 {{ columnImpact.upstreamCount }} 个字段 · 下游波及 {{ columnImpact.downstreamCount }} 个字段 / {{ columnImpact.affectedTables?.length || 0 }} 张表
            </span>
          </a-space>
        </div>

        <div class="lin-impact-grid">
          <div class="lin-impact-box">
            <div class="lin-impact-title">受影响下游表 ({{ columnImpact.affectedTables?.length || 0 }})</div>
            <div v-if="columnImpact.affectedTables?.length" class="lin-impact-tags">
              <a-tag
                v-for="t in columnImpact.affectedTables"
                :key="t"
                size="small"
                color="purple"
                bordered
                style="cursor: pointer"
                @click="drillToTable(t)"
              >
                {{ t }}
              </a-tag>
            </div>
            <div v-else class="lin-kpi-sub">无下游依赖表</div>
          </div>

          <div class="lin-impact-box">
            <div class="lin-impact-title">关联受影响 BI 指标 ({{ columnImpact.affectedMetrics?.length || 0 }})</div>
            <div v-if="columnImpact.affectedMetrics?.length" class="lin-impact-tags">
              <a-tag
                v-for="m in columnImpact.affectedMetrics"
                :key="m.metricCode"
                size="small"
                color="orange"
                bordered
                style="cursor: pointer"
                :title="m.formulaExpr"
                @click="drillToMetric(m.metricCode)"
              >
                {{ m.metricName }} ({{ m.metricCode }})
              </a-tag>
            </div>
            <div v-else class="lin-kpi-sub">未关联到受影响指标</div>
          </div>

          <div class="lin-impact-box">
            <div class="lin-impact-title">关联 DQC 质量规则 ({{ columnImpact.affectedDqcRules?.length || 0 }})</div>
            <div v-if="columnImpact.affectedDqcRules?.length" class="lin-impact-tags">
              <a-tag
                v-for="r in columnImpact.affectedDqcRules"
                :key="r.ruleCode"
                size="small"
                :color="r.severity === 'BLOCK' ? 'red' : 'gold'"
                bordered
              >
                {{ r.ruleCode }} [{{ r.severity }}]
              </a-tag>
            </div>
            <div v-else class="lin-kpi-sub">未关联到启用的 DQC 规则</div>
          </div>
        </div>
      </div>

      <!-- 时序回溯状态横幅 -->
      <div v-if="activeSnapshot" class="lin-timetravel-banner">
        <a-space size="small" wrap>
          <a-tag color="purple" size="small">时序回溯模式</a-tag>
          <span style="font-weight: 600">{{ activeSnapshot.snapshotName }}</span>
          <code class="lin-mono">{{ activeSnapshot.snapshotCode }}</code>
          <span class="lin-kpi-sub">采集时间：{{ activeSnapshot.createdAt }}</span>
        </a-space>
        <a-space size="mini">
          <a-button size="mini" type="outline" @click="openSnapshotDrawer('DIFF')">查看版本 Diff</a-button>
          <a-button size="mini" type="primary" @click="exitTimeTravel">退出回溯（恢复实时）</a-button>
        </a-space>
      </div>

      <!-- 可观测性异常摘要条（质量 / 同步 / 漂移叠加） -->
      <div v-if="overlayEnabled && overlayAlerts.length" class="lin-obs-alert-bar">
        <a-space wrap size="small">
          <a-tag color="red" size="small">可观测性异常 {{ overlayAlerts.length }}</a-tag>
          <span v-for="al in overlayAlerts.slice(0, 3)" :key="al.nodeId" class="lin-obs-alert-chip" @click="drillToNode(al.nodeId)">
            <span class="lin-dot" :style="{ background: healthColor(al.healthStatus) }" />
            <code class="lin-mono">{{ al.nodeId }}</code>：{{ al.issues[0] }}
          </span>
        </a-space>
      </div>

      <!-- 图例与画布控制 -->
      <div class="lin-legend-bar">
        <div class="lin-legend-items">
          <span v-for="item in activeLegends" :key="item.key" class="lin-legend-chip">
            <span class="lin-dot" :style="{ background: item.color }" />
            {{ item.label }}
          </span>
        </div>
        <a-space size="small" wrap>
          <a-input
            v-model="graphSearchKeyword"
            size="mini"
            allow-clear
            style="width: 165px"
            placeholder="图谱内定位节点..."
          />
          <a-space size="mini">
            <span class="lin-kpi-sub" style="font-weight: 600">质量/健康度叠加</span>
            <a-switch v-model="overlayEnabled" size="small" @change="onOverlayToggle" />
          </a-space>
          <a-space size="mini">
            <a-button size="mini" @click="zoom = Math.max(0.7, +(zoom - 0.15).toFixed(2))">-</a-button>
            <span class="lin-zoom-text">{{ Math.round(zoom * 100) }}%</span>
            <a-button size="mini" @click="zoom = Math.min(1.45, +(zoom + 0.15).toFixed(2))">+</a-button>
            <a-button size="mini" @click="zoom = 1">重置</a-button>
            <a-button size="mini" type="outline" @click="exportSvg">导出 SVG</a-button>
          </a-space>
        </a-space>
      </div>

      <!-- 交互式 SVG 血缘图谱 -->
      <div v-if="dagLayout.nodes.length" class="lin-dag-wrap">
        <div class="lin-svg-scroll">
          <svg
            ref="svgRef"
            :width="Math.round(dagLayout.width * zoom)"
            :height="Math.round(dagLayout.height * zoom)"
            :viewBox="`0 0 ${dagLayout.width} ${dagLayout.height}`"
          >
            <defs>
              <marker id="linArrowNormal" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#94a3b8" />
              </marker>
              <marker id="linArrowActive" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#165dff" />
              </marker>
            </defs>

            <path
              v-for="(e, idx) in dagLayout.edges"
              :key="idx"
              :d="e.path"
              fill="none"
              :stroke="isEdgeHighlighted(e) ? '#165dff' : '#94a3b8'"
              :stroke-width="isEdgeHighlighted(e) ? 2.4 : 1.6"
              :opacity="hasActiveHighlight && !isEdgeHighlighted(e) ? 0.2 : 0.92"
              :marker-end="isEdgeHighlighted(e) ? 'url(#linArrowActive)' : 'url(#linArrowNormal)'"
            />

            <g
              v-for="n in dagLayout.nodes"
              :key="n.id"
              :transform="`translate(${n.x}, ${n.y})`"
              class="lin-node-g"
              :opacity="hasActiveHighlight && !isNodeRelated(n.id) ? 0.28 : 1"
              @mouseenter="hoveredNodeId = n.id"
              @mouseleave="hoveredNodeId = ''"
              @click="selectNode(n)"
            >
              <rect
                :width="nodeWidth"
                height="62"
                rx="9"
                :fill="n.id === focusNodeId ? 'rgba(22,93,255,0.09)' : 'var(--dmp-surface)'"
                :stroke="n.id === focusNodeId || n.id === selectedNode?.id ? '#165dff' : n.color"
                :stroke-width="n.id === focusNodeId || n.id === selectedNode?.id ? 2.2 : 1.3"
              />
              <rect width="5" height="62" rx="3" :fill="n.color" />
              <text x="14" y="20" font-size="10.5" font-weight="700" :fill="n.color">{{ n.badge }}</text>
              <g v-if="overlayEnabled && nodeOverlayMap[n.id] && nodeOverlayMap[n.id].healthStatus !== 'UNKNOWN'">
                <circle :cx="nodeWidth - 14" cy="15" r="4.5" :fill="healthColor(nodeOverlayMap[n.id].healthStatus)" />
                <text
                  :x="nodeWidth - 23"
                  y="19"
                  text-anchor="end"
                  font-size="9.5"
                  font-weight="600"
                  :fill="healthColor(nodeOverlayMap[n.id].healthStatus)"
                >
                  {{ nodeOverlayMap[n.id].badges?.[0] || healthLabel(nodeOverlayMap[n.id].healthStatus) }}
                </text>
              </g>
              <text
                v-else-if="n.id === focusNodeId"
                :x="nodeWidth - 52"
                y="19"
                font-size="10"
                font-weight="600"
                fill="#165dff"
              >
                焦点节点
              </text>
              <template v-if="n.colName">
                <text x="14" y="38" font-size="10.5" fill="var(--dmp-text-secondary)" font-family="ui-monospace, monospace">
                  {{ truncate(n.tablePart, 31) }}
                </text>
                <text x="14" y="53" font-size="12.5" font-weight="700" fill="var(--dmp-text)" font-family="ui-monospace, monospace">
                  .{{ truncate(n.colName, 26) }}
                </text>
              </template>
              <template v-else-if="n.displayName && n.displayName !== n.id">
                <text x="14" y="38" font-size="12" font-weight="600" fill="var(--dmp-text)">
                  {{ truncate(n.displayName, 22) }}
                </text>
                <text x="14" y="53" font-size="10.5" fill="var(--dmp-text-secondary)" font-family="ui-monospace, monospace">
                  {{ truncate(n.id, 30) }}
                </text>
              </template>
              <text v-else x="14" y="44" font-size="12" fill="var(--dmp-text)" font-family="ui-monospace, monospace">
                {{ truncate(n.id, 28) }}
              </text>
              <title>{{ n.displayName ? `${n.displayName} (${n.id})` : n.id }}（点击选中或钻取）</title>
            </g>
          </svg>
        </div>

        <!-- 选中节点快速操作条 -->
        <div v-if="selectedNode" class="lin-selected-bar">
          <a-space wrap size="small">
            <a-tag :style="{ backgroundColor: selectedNode.color, color: '#fff' }" size="small">
              {{ selectedNode.badge }}
            </a-tag>
            <span v-if="selectedNode.displayName" style="font-weight: 600">{{ selectedNode.displayName }}</span>
            <span class="lin-mono" style="opacity: 0.75">{{ selectedNode.id }}</span>
            <a-tag
              v-if="overlayEnabled && nodeOverlayMap[selectedNode.id] && nodeOverlayMap[selectedNode.id].healthStatus !== 'UNKNOWN'"
              size="small"
              :color="healthTagColor(nodeOverlayMap[selectedNode.id].healthStatus)"
            >
              {{ healthLabel(nodeOverlayMap[selectedNode.id].healthStatus) }} ({{ nodeOverlayMap[selectedNode.id].healthScore }}分)
            </a-tag>
            <span
              v-if="overlayEnabled && nodeOverlayMap[selectedNode.id]?.issues?.length"
              class="lin-kpi-sub"
              style="color: #f53f3f"
            >
              {{ nodeOverlayMap[selectedNode.id].issues[0] }}
            </span>
          </a-space>
          <a-space size="small">
            <a-button size="mini" type="primary" status="warning" @click="openImpactDrawer(selectedNode.id, 'WHAT_IF')">
              模拟变更影响
            </a-button>
            <a-button size="mini" type="primary" @click="drillToNode(selectedNode.id)">
              以此节点为中心钻取
            </a-button>
            <a-button
              v-if="isPhysicalTableOrColNode(selectedNode.id)"
              size="mini"
              type="outline"
              @click="emit('open-modeling', extractPhysicalTableCode(selectedNode.id))"
            >
              在数仓建模中打开
            </a-button>
            <a-button
              v-if="isMetricOrModelNode(selectedNode.id)"
              size="mini"
              type="outline"
              @click="emit('open-metrics', selectedNode.id)"
            >
              查看指标定义
            </a-button>
            <a-button size="mini" @click="emit('navigate', 'assets')">
              前往资产目录
            </a-button>
          </a-space>
        </div>
      </div>

      <div v-else class="lin-empty">
        暂无血缘关系记录，可点击右上角「同步全链路血缘 (SPI)」或「复杂 SQL 解析注册」。
      </div>

      <!-- 血缘边明细表 -->
      <div class="lin-edges-header">
        <div class="dmp-section-title" style="margin: 0">血缘边明细（{{ mergedGraph.edges.length }} 条）</div>
        <a-input
          v-model="edgeKeyword"
          size="small"
          allow-clear
          style="width: 260px"
          placeholder="筛选上游 / 下游节点、转换类型或任务名"
        />
      </div>

      <a-table
        :data="filteredEdges"
        :pagination="{ pageSize: 8 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="层级" data-index="lineage_level" :width="86">
            <template #cell="{ record }">
              <a-tag size="small" :color="record.lineage_level === 'COLUMN' ? 'purple' : record.lineage_level === 'ASSET' ? 'green' : 'arcoblue'">
                {{ record.lineage_level || 'TABLE' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="转换类型" data-index="transform_type" :width="126">
            <template #cell="{ record }">
              <a-tag size="small" :color="transformTypeColor(record.transform_type)" bordered>
                {{ record.transform_type || 'DIRECT' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="上游节点" :width="220" ellipsis tooltip>
            <template #cell="{ record }">
              <a-link class="lin-mono" @click="drillToNode(record.upstream_id)">{{ record.upstream_id }}</a-link>
            </template>
          </a-table-column>
          <a-table-column title="下游节点" :width="220" ellipsis tooltip>
            <template #cell="{ record }">
              <a-link class="lin-mono" @click="drillToNode(record.downstream_id)">{{ record.downstream_id }}</a-link>
            </template>
          </a-table-column>
          <a-table-column title="转换表达式 / 关联说明" ellipsis tooltip>
            <template #cell="{ record }">
              <code v-if="record.transform_sql" class="lin-mono" style="color: var(--dmp-text-secondary)">
                {{ record.transform_sql }}
              </code>
              <span v-else style="opacity: 0.4">-</span>
            </template>
          </a-table-column>
          <a-table-column title="来源加工/采集器" data-index="source_job" :width="165" ellipsis tooltip />
        </template>
      </a-table>
    </div>

    <!-- 复杂 SQL 血缘解析与注册弹窗 -->
    <a-modal
      v-model:visible="registerModalVisible"
      title="复杂 SQL 血缘解析与注册（支持 CTE / 子查询 / UNION / 窗口函数 / CASE WHEN / SELECT *）"
      :width="720"
      :ok-loading="registering"
      ok-text="解析并注册血缘"
      @ok="submitRegister"
    >
      <a-form :model="registerForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="目标下游表 (schema.table)" required>
              <a-select v-model="registerForm.targetTable" allow-create allow-search placeholder="选择或输入目标表">
                <a-option v-for="t in tableOptions" :key="t.fullName" :value="t.fullName">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="来源作业标识">
              <a-input v-model="registerForm.sourceJob" placeholder="如 etl_trade_daily" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="加工 SQL（支持 WITH 多层 CTE、嵌套子查询、UNION ALL 与 OVER 窗口函数）" required>
          <a-textarea
            v-model="registerForm.sql"
            :auto-size="{ minRows: 5, maxRows: 10 }"
            placeholder="WITH base AS (...) SELECT ..."
          />
        </a-form-item>

        <div class="lin-parse-preview">
          <a-button size="mini" type="outline" :loading="parsing" @click="previewParse">
            试解析（表 + CTE + 字段转换）
          </a-button>
          <a-space v-if="parsedUpstreams.length" size="mini" wrap style="margin-left: 10px">
            <span class="lin-kpi-sub">上游表：</span>
            <a-tag v-for="u in parsedUpstreams" :key="u" color="green" size="small">{{ u }}</a-tag>
          </a-space>
          <a-space v-if="parsedCtes.length" size="mini" wrap style="margin-left: 10px">
            <span class="lin-kpi-sub">CTE：</span>
            <a-tag v-for="c in parsedCtes" :key="c" color="arcoblue" size="small">{{ c }}</a-tag>
          </a-space>
        </div>

        <div v-if="parsedColumnLineages.length" style="margin-top: 10px; max-height: 180px; overflow-y: auto">
          <a-table :data="parsedColumnLineages" :pagination="false" size="mini" :bordered="{ wrapper: true }">
            <template #columns>
              <a-table-column title="源字段" data-index="upstream" ellipsis tooltip />
              <a-table-column title="目标字段" data-index="downstream" ellipsis tooltip />
              <a-table-column title="转换类型" data-index="transformType" :width="110">
                <template #cell="{ record }">
                  <a-tag size="small" :color="transformTypeColor(record.transformType)" bordered>
                    {{ record.transformType }}
                  </a-tag>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
      </a-form>
    </a-modal>

    <!-- SPI 血缘采集器插件清单弹窗 -->
    <a-modal
      v-model:visible="extractorModalVisible"
      title="可插拔血缘采集器 SPI 插件清单（LineageExtractor）"
      :width="640"
      :footer="false"
    >
      <a-table :data="extractors" :pagination="false" size="small" :bordered="{ wrapper: true }">
        <template #columns>
          <a-table-column title="顺序" data-index="order" :width="68" />
          <a-table-column title="采集器编码" data-index="extractorCode" :width="140">
            <template #cell="{ record }">
              <code class="lin-mono">{{ record.extractorCode }}</code>
            </template>
          </a-table-column>
          <a-table-column title="名称" data-index="displayName" :width="155" />
          <a-table-column title="涵盖链路说明" data-index="description" />
        </template>
      </a-table>
    </a-modal>

    <!-- 全链路变更影响评估与 Schema 漂移联动抽屉 -->
    <LineageImpactDrawer
      v-model:visible="impactDrawerVisible"
      :initial-node-id="impactTargetNodeId"
      :initial-tab="impactDrawerTab"
      @drill="drillToNode"
    />

    <!-- 血缘版本快照、时序回溯与 Diff 对比抽屉 -->
    <LineageSnapshotDrawer
      v-model:visible="snapshotDrawerVisible"
      :initial-tab="snapshotDrawerTab"
      @time-travel="enterTimeTravel"
    />

    <!-- OpenLineage 标准协议接入与导出抽屉 -->
    <OpenLineageDrawer
      v-model:visible="openLineageDrawerVisible"
      :focus-node-id="focusNodeId"
      @ingested="onOpenLineageIngested"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import LineageImpactDrawer from '../components/lineage/LineageImpactDrawer.vue';
import LineageSnapshotDrawer from '../components/lineage/LineageSnapshotDrawer.vue';
import OpenLineageDrawer from '../components/lineage/OpenLineageDrawer.vue';

const props = defineProps<{ initialNode?: string }>();
const emit = defineEmits<{
  (e: 'navigate', menu: string): void;
  (e: 'open-modeling', tableCode: string): void;
  (e: 'open-metrics', target: string): void;
}>();

function isPhysicalTableOrColNode(nodeId: string): boolean {
  if (!nodeId) return false;
  if (nodeId.startsWith('col:')) return true;
  return !nodeId.includes(':');
}

function extractPhysicalTableCode(nodeId: string): string {
  const clean = nodeId.startsWith('col:') ? nodeId.slice(4) : nodeId;
  const parts = clean.split('.');
  if (parts.length >= 3) {
    return `${parts[0]}.${parts[1]}`;
  }
  return clean;
}

function isMetricOrModelNode(nodeId: string): boolean {
  return Boolean(nodeId && (nodeId.startsWith('metric:') || nodeId.startsWith('model:')));
}

const loading = ref(false);
const syncing = ref(false);
const zoom = ref(1);
const svgRef = ref<SVGSVGElement | null>(null);
const graphSearchKeyword = ref('');
const hoveredNodeId = ref('');
const selectedNode = ref<{ id: string; badge: string; color: string; displayName?: string } | null>(null);
const edgeKeyword = ref('');
const extractorModalVisible = ref(false);
const impactDrawerVisible = ref(false);
const impactTargetNodeId = ref('');
const impactDrawerTab = ref<'WHAT_IF' | 'DRIFT' | 'ALERTS'>('WHAT_IF');
const snapshotDrawerVisible = ref(false);
const openLineageDrawerVisible = ref(false);
const snapshotDrawerTab = ref<'SNAPSHOTS' | 'DIFF'>('SNAPSHOTS');
const activeSnapshot = ref<{ id: number; snapshotCode: string; snapshotName: string; createdAt: string } | null>(null);
const overlayEnabled = ref(true);
const nodeOverlayMap = ref<Record<string, any>>({});
const overlayAlerts = ref<Array<{ nodeId: string; assetType: string; healthStatus: string; healthScore: number; issues: string[] }>>([]);

function openImpactDrawer(nodeId: string, tab: 'WHAT_IF' | 'DRIFT' | 'ALERTS' = 'WHAT_IF') {
  impactTargetNodeId.value = nodeId || focusNodeId.value || 'dwd.dwd_trade_order_detail.pay_amt';
  impactDrawerTab.value = tab;
  impactDrawerVisible.value = true;
}

function openSnapshotDrawer(tab: 'SNAPSHOTS' | 'DIFF' = 'SNAPSHOTS') {
  snapshotDrawerTab.value = tab;
  snapshotDrawerVisible.value = true;
}

function healthColor(status?: string) {
  if (status === 'CRITICAL') return '#f53f3f';
  if (status === 'WARNING') return '#ff7d00';
  if (status === 'HEALTHY') return '#00b42a';
  return '#94a3b8';
}

function healthTagColor(status?: string) {
  if (status === 'CRITICAL') return 'red';
  if (status === 'WARNING') return 'orange';
  if (status === 'HEALTHY') return 'green';
  return 'gray';
}

function healthLabel(status?: string) {
  if (status === 'CRITICAL') return '异常';
  if (status === 'WARNING') return '告警';
  if (status === 'HEALTHY') return '健康';
  return '无监控';
}

async function refreshObservabilityOverlay() {
  if (!overlayEnabled.value || !mergedGraph.value.nodes.length) {
    nodeOverlayMap.value = {};
    overlayAlerts.value = [];
    return;
  }
  try {
    const res = await dmpApi.getLineageObservabilityOverlay(mergedGraph.value.nodes);
    nodeOverlayMap.value = res.nodes || {};
    overlayAlerts.value = res.alerts || [];
  } catch {
    // ignore overlay errors
  }
}

function onOverlayToggle() {
  if (overlayEnabled.value) refreshObservabilityOverlay();
  else {
    nodeOverlayMap.value = {};
    overlayAlerts.value = [];
  }
}

async function enterTimeTravel(snap: { id: number; snapshotCode: string; snapshotName: string; createdAt: string }) {
  activeSnapshot.value = snap;
  await queryLineage();
  Message.info(`已切换至历史快照：${snap.snapshotName}`);
}

async function exitTimeTravel() {
  activeSnapshot.value = null;
  await queryLineage();
  Message.success('已恢复实时血缘视图');
}

const extractors = ref<Array<{ extractorCode: string; displayName: string; description: string; order: number }>>([]);
const assetNodeOptions = ref<Array<{ nodeId: string; assetType: string; displayName: string; layer: string; upstreamCount: number; downstreamCount: number }>>([]);
const tableOptions = ref<Array<{ id: number; layer: string; fullName: string }>>([]);
const columnOptions = ref<Array<{ columnId: string; tableName: string; columnName: string; layer: string; upstreamCount: number; downstreamCount: number }>>([]);
const metricOptions = ref<Array<{ metric_code: string; metric_name: string }>>([]);

const sixAssetTypes = [
  { key: 'TABLE', label: 'TABLE 物理表', color: '#165dff' },
  { key: 'MODEL', label: 'MODEL 语义模型', color: '#531dab' },
  { key: 'METRIC', label: 'METRIC 指标', color: '#ff7d00' },
  { key: 'API', label: 'API 开放服务', color: '#0fc6c2' },
  { key: 'REPORT', label: 'REPORT 报表', color: '#eb2f96' },
  { key: 'DASHBOARD', label: 'DASHBOARD 看板', color: '#00b42a' },
];
const selectedAssetTypes = ref<string[]>(sixAssetTypes.map((t) => t.key));
const endToEndTypeCounts = ref<Record<string, number>>({});
const nodeMetaMap = ref<Map<string, { assetType: string; displayName: string; layer: string }>>(new Map());

const queryForm = reactive({
  mode: 'END_TO_END' as 'END_TO_END' | 'TABLE' | 'COLUMN' | 'METRIC',
  assetNodeId: 'dwd.dwd_trade_order_detail',
  nodeId: 'dwd.dwd_trade_order_detail',
  columnId: 'dwd.dwd_trade_order_detail.pay_amt',
  metricCode: '',
  direction: 'BOTH' as 'BOTH' | 'UPSTREAM' | 'DOWNSTREAM',
  depth: 5,
});

const mergedGraph = ref<{ nodes: string[]; edges: any[] }>({ nodes: [], edges: [] });
const columnImpact = ref<any>(null);

const registerModalVisible = ref(false);
const registering = ref(false);
const parsing = ref(false);
const parsedUpstreams = ref<string[]>([]);
const parsedCtes = ref<string[]>([]);
const parsedColumnLineages = ref<Array<{ upstream: string; downstream: string; expression: string; transformType: string }>>([]);
const registerForm = reactive({
  targetTable: 'ads.ads_region_window_kpi',
  sourceJob: 'etl_ads_region_window',
  sql: `WITH base_orders AS (
  SELECT o.pay_date, o.store_id, o.pay_amt,
         CASE WHEN o.pay_amt >= 1000 THEN 'VIP' ELSE 'NORMAL' END AS order_tier
  FROM dwd.dwd_trade_order_detail o
)
SELECT s.region_name AS region_name,
       b.order_tier AS order_tier,
       SUM(b.pay_amt) OVER (PARTITION BY s.region_name ORDER BY b.pay_date) AS running_gmv
FROM base_orders b
JOIN dim.dim_store s ON b.store_id = s.store_id`,
});

const layerLegends = [
  { key: 'ODS', label: 'ODS 贴源', color: '#0fc6c2' },
  { key: 'DWD', label: 'DWD 明细', color: '#165dff' },
  { key: 'DIM', label: 'DIM 维表', color: '#00a870' },
  { key: 'DWS', label: 'DWS 汇总', color: '#722ed1' },
  { key: 'ADS', label: 'ADS 应用', color: '#00b42a' },
  { key: 'METRIC', label: 'METRIC 指标', color: '#ff7d00' },
];

const activeLegends = computed(() => (queryForm.mode === 'END_TO_END' ? sixAssetTypes : layerLegends));
const nodeWidth = computed(() => (queryForm.mode === 'COLUMN' ? 256 : 244));

const focusNodeId = computed(() => {
  if (queryForm.mode === 'END_TO_END') return queryForm.assetNodeId;
  if (queryForm.mode === 'METRIC') return `metric:${queryForm.metricCode}`;
  if (queryForm.mode === 'COLUMN') return queryForm.columnId;
  return queryForm.nodeId;
});

const modeLabel = computed(() => {
  if (queryForm.mode === 'METRIC') return '指标血缘溯源';
  const dirLabel =
    queryForm.direction === 'BOTH' ? '双向全景' : queryForm.direction === 'UPSTREAM' ? '上游溯源' : '下游影响';
  if (queryForm.mode === 'END_TO_END') return `6类资产全链路 · ${dirLabel}`;
  return queryForm.mode === 'COLUMN' ? `字段级 · ${dirLabel}` : `表级 · ${dirLabel}`;
});

function assetTypeLabel(type: string) {
  const found = sixAssetTypes.find((t) => t.key === type);
  return found ? found.key : type || 'ASSET';
}

function transformTypeColor(type?: string) {
  switch ((type || '').toUpperCase()) {
    case 'WINDOW': return 'magenta';
    case 'UNION': return 'orange';
    case 'AGGREGATION': return 'purple';
    case 'EXPRESSION': return 'gold';
    case 'WILDCARD': return 'cyan';
    case 'SEMANTIC_BIND':
    case 'SEMANTIC_JOIN':
    case 'SEMANTIC_PRE_AGG': return 'arcoblue';
    case 'METRIC_DEFINE':
    case 'METRIC_DERIVE': return 'orangered';
    case 'API_QUERY': return 'cyan';
    case 'REPORT_DATASET': return 'pinkpurple';
    case 'DASHBOARD_WIDGET': return 'green';
    default: return 'gray';
  }
}

function applyInitialNode(val?: string) {
  if (!val) return;
  if (val.startsWith('col:')) {
    queryForm.mode = 'COLUMN';
    queryForm.columnId = val.slice(4);
    queryForm.direction = 'BOTH';
  } else if (val.startsWith('model:') || val.startsWith('api:') || val.startsWith('report:') || val.startsWith('dashboard:')) {
    queryForm.mode = 'END_TO_END';
    queryForm.assetNodeId = val;
    queryForm.direction = 'BOTH';
  } else if (val.startsWith('metric:')) {
    queryForm.mode = 'END_TO_END';
    queryForm.assetNodeId = val;
    queryForm.metricCode = val.slice(7);
  } else {
    queryForm.mode = 'END_TO_END';
    queryForm.assetNodeId = val;
    queryForm.nodeId = val;
    queryForm.direction = 'BOTH';
  }
}

watch(
  () => props.initialNode,
  (val) => {
    if (val) {
      applyInitialNode(val);
      queryLineage();
    }
  }
);

function riskMeta(level?: string) {
  if (level === 'HIGH') return { label: '高风险 · 波及指标/质量门禁', color: 'red' };
  if (level === 'MEDIUM') return { label: '中风险 · 存在下游字段依赖', color: 'orange' };
  return { label: '低风险 · 暂无下游依赖', color: 'green' };
}

function badgeAndColor(nodeId: string) {
  const lower = nodeId.toLowerCase();
  const meta = nodeMetaMap.value.get(nodeId);
  const type = meta?.assetType?.toUpperCase() || '';

  if (lower.startsWith('model:') || type === 'MODEL') return { layer: 'MODEL', badge: 'MODEL 语义模型', color: '#531dab' };
  if (lower.startsWith('metric:') || type === 'METRIC') return { layer: 'METRIC', badge: 'METRIC 指标', color: '#ff7d00' };
  if (lower.startsWith('api:') || type === 'API') return { layer: 'API', badge: 'API 开放服务', color: '#0fc6c2' };
  if (lower.startsWith('report:') || type === 'REPORT') return { layer: 'REPORT', badge: 'REPORT 报表', color: '#eb2f96' };
  if (lower.startsWith('dashboard:') || type === 'DASHBOARD') return { layer: 'DASHBOARD', badge: 'DASHBOARD 看板', color: '#00b42a' };

  const isCol = !lower.includes(':') && nodeId.split('.').length >= 3;
  const suffix = isCol ? ' 字段' : '';
  if (lower.startsWith('ods.') || lower.includes('_ods')) return { layer: 'ODS', badge: `ODS${suffix || ' 贴源'}`, color: '#0fc6c2' };
  if (lower.startsWith('dwd.') || lower.includes('_dwd')) return { layer: 'DWD', badge: `DWD${suffix || ' 明细'}`, color: '#165dff' };
  if (lower.startsWith('dim.') || lower.includes('_dim')) return { layer: 'DIM', badge: `DIM${suffix || ' 维表'}`, color: '#00a870' };
  if (lower.startsWith('dws.') || lower.includes('_dws')) return { layer: 'DWS', badge: `DWS${suffix || ' 汇总'}`, color: '#722ed1' };
  if (lower.startsWith('ads.') || lower.includes('_ads')) return { layer: 'ADS', badge: `ADS${suffix || ' 应用'}`, color: '#00b42a' };
  return { layer: type || 'OTHER', badge: isCol ? 'COLUMN 字段' : `${type || 'NODE'} 资产`, color: '#64748b' };
}

function splitColNode(nodeId: string) {
  if (nodeId.includes(':')) return { tablePart: '', colName: '' };
  const parts = nodeId.split('.');
  if (parts.length >= 3) {
    return { tablePart: parts.slice(0, -1).join('.'), colName: parts[parts.length - 1] };
  }
  return { tablePart: '', colName: '' };
}

function truncate(s: string, max: number) {
  return s.length > max ? s.slice(0, max - 1) + '…' : s;
}

const dagLayout = computed(() => {
  const rawNodes: string[] = mergedGraph.value.nodes || [];
  const rawEdges: any[] = mergedGraph.value.edges || [];
  if (!rawNodes.length) return { nodes: [], edges: [], width: 680, height: 180 };

  const indeg = new Map<string, number>();
  const adj = new Map<string, string[]>();
  rawNodes.forEach((id) => {
    indeg.set(id, 0);
    adj.set(id, []);
  });
  rawEdges.forEach((e) => {
    if (indeg.has(e.upstream_id) && indeg.has(e.downstream_id)) {
      adj.get(e.upstream_id)!.push(e.downstream_id);
      indeg.set(e.downstream_id, (indeg.get(e.downstream_id) || 0) + 1);
    }
  });

  const layers: string[][] = [];
  const rem = new Set(rawNodes);
  while (rem.size > 0) {
    const ready = Array.from(rem).filter((id) => (indeg.get(id) || 0) === 0);
    if (!ready.length) {
      layers.push(Array.from(rem));
      break;
    }
    layers.push(ready);
    ready.forEach((id) => {
      rem.delete(id);
      (adj.get(id) || []).forEach((nxt) => indeg.set(nxt, (indeg.get(nxt) || 1) - 1));
    });
  }

  const nw = nodeWidth.value;
  const colStep = nw + 66;
  const posMap = new Map<string, { x: number; y: number }>();
  const positioned: Array<{ id: string; x: number; y: number; layer: string; badge: string; color: string; tablePart: string; colName: string; displayName: string }> = [];
  let maxRows = 1;
  layers.forEach((col, cIdx) => {
    maxRows = Math.max(maxRows, col.length);
    col.forEach((id, rIdx) => {
      const x = 24 + cIdx * colStep;
      const y = 24 + rIdx * 86;
      posMap.set(id, { x, y });
      const meta = nodeMetaMap.value.get(id);
      positioned.push({
        id,
        x,
        y,
        ...badgeAndColor(id),
        ...splitColNode(id),
        displayName: meta?.displayName || '',
      });
    });
  });

  const edges = rawEdges
    .map((e) => {
      const a = posMap.get(e.upstream_id);
      const b = posMap.get(e.downstream_id);
      if (!a || !b) return null;
      const x1 = a.x + nw;
      const y1 = a.y + 31;
      const x2 = b.x;
      const y2 = b.y + 31;
      const dx = Math.max(38, Math.abs(x2 - x1) * 0.45);
      return {
        upstream_id: e.upstream_id,
        downstream_id: e.downstream_id,
        path: `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`,
      };
    })
    .filter(Boolean) as Array<{ upstream_id: string; downstream_id: string; path: string }>;

  return {
    nodes: positioned,
    edges,
    width: Math.max(680, layers.length * colStep + 40),
    height: Math.max(168, maxRows * 86 + 36),
  };
});

const touchedLayers = computed(() => {
  const s = new Set(dagLayout.value.nodes.map((n) => n.layer));
  return Array.from(s);
});

const upstreamCount = computed(() => {
  if (queryForm.mode === 'COLUMN' && columnImpact.value) {
    return Number(columnImpact.value.upstreamCount || 0);
  }
  const set = new Set<string>();
  mergedGraph.value.edges.forEach((e) => {
    if (e.downstream_id === focusNodeId.value) set.add(e.upstream_id);
  });
  return set.size;
});

const downstreamCount = computed(() => {
  if (queryForm.mode === 'COLUMN' && columnImpact.value) {
    return Number(columnImpact.value.downstreamCount || 0);
  }
  const set = new Set<string>();
  mergedGraph.value.edges.forEach((e) => {
    if (e.upstream_id === focusNodeId.value) set.add(e.downstream_id);
  });
  return set.size;
});

const filteredEdges = computed(() => {
  const kw = edgeKeyword.value.trim().toLowerCase();
  if (!kw) return mergedGraph.value.edges;
  return mergedGraph.value.edges.filter(
    (e) =>
      String(e.upstream_id || '').toLowerCase().includes(kw) ||
      String(e.downstream_id || '').toLowerCase().includes(kw) ||
      String(e.transform_sql || '').toLowerCase().includes(kw) ||
      String(e.transform_type || '').toLowerCase().includes(kw) ||
      String(e.source_job || '').toLowerCase().includes(kw)
  );
});

const activeHighlightRoot = computed(() => hoveredNodeId.value || selectedNode.value?.id || '');

const transitiveTraceNodes = computed(() => {
  const root = activeHighlightRoot.value;
  const set = new Set<string>();
  if (!root) return set;
  set.add(root);
  const edges = mergedGraph.value.edges || [];
  // 向上传递追踪全路径
  const upQ = [root];
  while (upQ.length) {
    const cur = upQ.shift()!;
    for (const e of edges) {
      if (e.downstream_id === cur && !set.has(e.upstream_id)) {
        set.add(e.upstream_id);
        upQ.push(e.upstream_id);
      }
    }
  }
  // 向下传递追踪全路径
  const downQ = [root];
  const downVisited = new Set<string>([root]);
  while (downQ.length) {
    const cur = downQ.shift()!;
    for (const e of edges) {
      if (e.upstream_id === cur && !downVisited.has(e.downstream_id)) {
        downVisited.add(e.downstream_id);
        set.add(e.downstream_id);
        downQ.push(e.downstream_id);
      }
    }
  }
  return set;
});

const matchedSearchNodes = computed(() => {
  const kw = graphSearchKeyword.value.trim().toLowerCase();
  const set = new Set<string>();
  if (!kw) return set;
  for (const n of dagLayout.value.nodes) {
    if (n.id.toLowerCase().includes(kw) || (n.displayName || '').toLowerCase().includes(kw)) {
      set.add(n.id);
    }
  }
  return set;
});

const hasActiveHighlight = computed(() => Boolean(activeHighlightRoot.value || graphSearchKeyword.value.trim()));

function isEdgeHighlighted(e: { upstream_id: string; downstream_id: string }) {
  if (!activeHighlightRoot.value) return false;
  return transitiveTraceNodes.value.has(e.upstream_id) && transitiveTraceNodes.value.has(e.downstream_id);
}

function isNodeRelated(nodeId: string) {
  if (graphSearchKeyword.value.trim()) {
    return matchedSearchNodes.value.has(nodeId);
  }
  if (!activeHighlightRoot.value) return true;
  return transitiveTraceNodes.value.has(nodeId);
}

function exportSvg() {
  if (!svgRef.value) return;
  const serializer = new XMLSerializer();
  const svgStr = serializer.serializeToString(svgRef.value);
  const blob = new Blob([svgStr], { type: 'image/svg+xml;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `lineage-${(focusNodeId.value || 'graph').replace(/[^a-zA-Z0-9._-]/g, '_')}.svg`;
  a.click();
  URL.revokeObjectURL(url);
  Message.success('血缘 SVG 矢量图已导出');
}

async function onOpenLineageIngested() {
  await loadOptions();
  await queryLineage();
}

function selectNode(n: { id: string; badge: string; color: string; displayName?: string }) {
  selectedNode.value = { id: n.id, badge: n.badge, color: n.color, displayName: n.displayName };
}

function drillToNode(nodeId: string) {
  if (queryForm.mode === 'END_TO_END' || nodeId.includes(':')) {
    queryForm.mode = 'END_TO_END';
    queryForm.assetNodeId = nodeId;
  } else if (queryForm.mode === 'COLUMN' || nodeId.split('.').length >= 3) {
    queryForm.mode = 'COLUMN';
    queryForm.columnId = nodeId;
  } else {
    queryForm.mode = 'TABLE';
    queryForm.nodeId = nodeId;
  }
  selectedNode.value = null;
  queryLineage();
}

function drillToTable(tableFullName: string) {
  queryForm.mode = 'TABLE';
  queryForm.nodeId = tableFullName;
  queryForm.direction = 'BOTH';
  selectedNode.value = null;
  queryLineage();
}

function drillToMetric(metricCode: string) {
  queryForm.mode = 'METRIC';
  queryForm.metricCode = metricCode;
  selectedNode.value = null;
  queryLineage();
}

function onModeChange() {
  selectedNode.value = null;
  if (queryForm.mode === 'METRIC' && !queryForm.metricCode && metricOptions.value.length) {
    queryForm.metricCode = metricOptions.value[0].metric_code;
  } else if (queryForm.mode === 'COLUMN' && !queryForm.columnId && columnOptions.value.length) {
    queryForm.columnId = columnOptions.value[0].columnId;
  } else if (queryForm.mode === 'END_TO_END' && !queryForm.assetNodeId && assetNodeOptions.value.length) {
    queryForm.assetNodeId = assetNodeOptions.value[0].nodeId;
  }
  queryLineage();
}

function dedupeGraph(graphs: Array<{ nodes?: string[]; edges?: any[] }>) {
  const nodeSet = new Set<string>();
  const edgeMap = new Map<string, any>();
  graphs.forEach((g) => {
    (g?.nodes || []).forEach((n) => nodeSet.add(n));
    (g?.edges || []).forEach((e) => {
      const key = `${e.upstream_id}->${e.downstream_id}::${e.lineage_level || ''}`;
      if (!edgeMap.has(key)) edgeMap.set(key, e);
    });
  });
  return { nodes: Array.from(nodeSet), edges: Array.from(edgeMap.values()) };
}

async function queryLineage() {
  loading.value = true;
  if (queryForm.mode !== 'COLUMN') {
    columnImpact.value = null;
  }
  try {
    if (activeSnapshot.value) {
      const res = await dmpApi.getLineageSnapshotGraph(
        activeSnapshot.value.id,
        focusNodeId.value || undefined,
        queryForm.direction,
        queryForm.depth
      );
      mergedGraph.value = dedupeGraph([{ nodes: res.nodes || [], edges: res.edges || [] }]);
      await refreshObservabilityOverlay();
      return;
    }
    if (queryForm.mode === 'END_TO_END') {
      if (!queryForm.assetNodeId.trim()) {
        mergedGraph.value = { nodes: [], edges: [] };
        return;
      }
      const filterTypes =
        selectedAssetTypes.value.length === sixAssetTypes.length ? undefined : selectedAssetTypes.value;
      const res = await dmpApi.traceEndToEndLineage(
        queryForm.assetNodeId.trim(),
        queryForm.direction,
        queryForm.depth,
        filterTypes
      );
      const nextMeta = new Map<string, { assetType: string; displayName: string; layer: string }>();
      (res.nodeDetails || []).forEach((nd) => {
        nextMeta.set(nd.id, { assetType: nd.assetType, displayName: nd.displayName, layer: nd.layer });
      });
      nodeMetaMap.value = nextMeta;
      endToEndTypeCounts.value = res.assetTypeCounts || {};
      mergedGraph.value = dedupeGraph([{ nodes: res.nodes || [], edges: res.edges || [] }]);
    } else if (queryForm.mode === 'METRIC') {
      if (!queryForm.metricCode) {
        mergedGraph.value = { nodes: [], edges: [] };
        return;
      }
      const res: any = await dmpApi.getMetricLineage(queryForm.metricCode, queryForm.depth);
      const base = res?.upstreamGraph || { nodes: [], edges: [] };
      const metricNode = `metric:${res?.metricCode || queryForm.metricCode}`;
      const nodes = [...(base.nodes || []), metricNode];
      const edges = [...(base.edges || [])];
      if (res?.primaryTable) {
        if (!nodes.includes(res.primaryTable)) nodes.push(res.primaryTable);
        edges.push({
          lineage_level: 'METRIC',
          transform_type: 'METRIC_DEFINE',
          upstream_id: res.primaryTable,
          downstream_id: metricNode,
          source_job: `semantic_model:${res.modelCode || ''}`,
          transform_sql: res.metricName || metricNode,
        });
      }
      mergedGraph.value = dedupeGraph([{ nodes, edges }]);
    } else if (queryForm.mode === 'COLUMN') {
      if (!queryForm.columnId.trim()) {
        columnImpact.value = null;
        mergedGraph.value = { nodes: [], edges: [] };
        return;
      }
      const res = await dmpApi.analyzeColumnImpact(queryForm.columnId.trim(), queryForm.direction, queryForm.depth);
      columnImpact.value = res;
      mergedGraph.value = dedupeGraph([{ nodes: res.nodes || [], edges: res.edges || [] }]);
    } else if (queryForm.direction === 'BOTH') {
      const [up, down] = await Promise.all([
        dmpApi.traceImpact(queryForm.nodeId, 'UPSTREAM', queryForm.depth),
        dmpApi.traceImpact(queryForm.nodeId, 'DOWNSTREAM', queryForm.depth),
      ]);
      mergedGraph.value = dedupeGraph([up, down]);
    } else {
      const res: any = await dmpApi.traceImpact(queryForm.nodeId, queryForm.direction, queryForm.depth);
      mergedGraph.value = dedupeGraph([res]);
    }
    await refreshObservabilityOverlay();
  } catch (e: any) {
    Message.error(e.message || '血缘查询失败');
  } finally {
    loading.value = false;
  }
}

async function syncAllLineage() {
  syncing.value = true;
  try {
    const res = await dmpApi.syncEndToEndLineage();
    Message.success(`SPI 全链路血缘同步完成：${res.totalExtractors} 个采集器共更新 ${res.totalEdges} 条血缘边`);
    await loadOptions();
    await queryLineage();
  } catch (e: any) {
    Message.error(e.message || '同步全链路血缘失败');
  } finally {
    syncing.value = false;
  }
}

function openRegisterModal() {
  parsedUpstreams.value = [];
  parsedCtes.value = [];
  parsedColumnLineages.value = [];
  registerModalVisible.value = true;
}

async function previewParse() {
  if (!registerForm.sql.trim()) return;
  parsing.value = true;
  try {
    const res = await dmpApi.parseLineageSql(registerForm.sql, registerForm.targetTable);
    parsedUpstreams.value = res.upstreamTables || [];
    parsedCtes.value = res.ctes || [];
    parsedColumnLineages.value = res.columnLineages || [];
    if (!parsedUpstreams.value.length) {
      Message.warning('未从 SQL 中识别到物理上游表');
    }
  } catch (e: any) {
    Message.error(e.message || 'SQL 解析失败');
  } finally {
    parsing.value = false;
  }
}

async function submitRegister() {
  if (!registerForm.targetTable.trim() || !registerForm.sql.trim()) {
    Message.warning('请填写目标表和加工 SQL');
    return;
  }
  registering.value = true;
  try {
    const res: any = await dmpApi.registerLineage({
      sql: registerForm.sql,
      targetTable: registerForm.targetTable,
      sourceJob: registerForm.sourceJob || 'manual_sql_lineage',
    });
    const tCnt = res?.tableEdges?.length ?? 0;
    const cCnt = res?.columnEdges?.length ?? 0;
    Message.success(`复杂 SQL 血缘注册成功：${tCnt} 条表级边、${cCnt} 条字段级边`);
    registerModalVisible.value = false;
    await loadOptions();
    queryForm.mode = 'TABLE';
    queryForm.nodeId = registerForm.targetTable;
    await queryLineage();
  } catch (e: any) {
    Message.error(e.message || '注册血缘失败');
  } finally {
    registering.value = false;
  }
}

async function loadOptions() {
  try {
    const [tblRes, metricRes, colRes, assetRes, extRes] = await Promise.all([
      dmpApi.listTables(),
      dmpApi.listMetrics(),
      dmpApi.listLineageColumns(),
      dmpApi.listEndToEndAssetNodes(),
      dmpApi.listLineageExtractors(),
    ]);
    tableOptions.value = (tblRes.items || []).map((t: any) => ({
      id: t.id,
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
    metricOptions.value = metricRes.items || [];
    columnOptions.value = colRes.items || [];
    assetNodeOptions.value = assetRes.items || [];
    extractors.value = extRes.items || [];
    if (!queryForm.columnId && columnOptions.value.length) {
      queryForm.columnId = columnOptions.value[0].columnId;
    }
    if (!queryForm.assetNodeId && assetNodeOptions.value.length) {
      queryForm.assetNodeId = assetNodeOptions.value[0].nodeId;
    }
  } catch {
    // ignore
  }
}

onMounted(async () => {
  applyInitialNode(props.initialNode);
  await loadOptions();
  await queryLineage();
});
</script>

<style scoped>
.lin-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.lin-kpi-card {
  padding: 12px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.lin-kpi-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.lin-kpi-val {
  font-size: 22px;
  font-weight: 700;
  margin: 4px 0 2px;
  color: var(--dmp-text);
}
.lin-kpi-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.is-blue { color: #165dff; }
.is-cyan { color: #0fc6c2; }
.is-purple { color: #722ed1; }

.lin-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.lin-asset-filter-bar {
  padding: 8px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 12px;
}
.lin-count-pill {
  display: inline-block;
  margin-left: 3px;
  padding: 0 5px;
  border-radius: 10px;
  font-size: 10.5px;
  background: rgba(22, 93, 255, 0.1);
  color: #165dff;
  font-weight: 600;
}
.lin-impact-panel {
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 12px;
}
.lin-impact-head {
  margin-bottom: 10px;
}
.lin-impact-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.lin-impact-box {
  padding: 9px 11px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.lin-impact-title {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-bottom: 6px;
}
.lin-impact-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}
.lin-legend-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 12px;
  border-radius: 8px 8px 0 0;
  border: 1px solid var(--dmp-border);
  border-bottom: none;
  background: var(--dmp-bg);
}
.lin-legend-items {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.lin-legend-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}
.lin-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}
.lin-zoom-text {
  font-size: 12px;
  min-width: 40px;
  text-align: center;
  color: var(--dmp-text-secondary);
}
.lin-dag-wrap {
  border: 1px solid var(--dmp-border);
  border-radius: 0 0 10px 10px;
  background: var(--dmp-bg);
  overflow: hidden;
}
.lin-svg-scroll {
  overflow-x: auto;
  padding: 6px;
}
.lin-node-g {
  cursor: pointer;
  transition: opacity 0.15s ease;
}
.lin-node-g:hover rect:first-child {
  filter: drop-shadow(0 4px 10px rgba(22, 93, 255, 0.2));
}
.lin-selected-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 14px;
  border-top: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.lin-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.lin-empty {
  padding: 40px 0;
  text-align: center;
  border: 1px solid var(--dmp-border);
  border-radius: 0 0 10px 10px;
  color: var(--dmp-text-secondary);
  font-size: 13px;
}
.lin-edges-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 16px 0 10px;
}
.lin-parse-preview {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
}
.lin-timetravel-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 8px 12px;
  border-radius: 8px;
  border: 1px solid rgba(114, 46, 209, 0.35);
  background: rgba(114, 46, 209, 0.06);
  margin-bottom: 10px;
}
.lin-obs-alert-bar {
  padding: 7px 12px;
  border-radius: 8px;
  border: 1px solid rgba(245, 63, 63, 0.3);
  background: rgba(245, 63, 63, 0.05);
  margin-bottom: 10px;
}
.lin-obs-alert-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  cursor: pointer;
}
.lin-obs-alert-chip:hover {
  text-decoration: underline;
}
</style>
