<template>
  <div>
    <!-- ==================== 视图一：模型列表页 ==================== -->
    <div v-if="viewMode === 'list'" class="dmp-card dm-list-card">
      <div class="dm-list-toolbar">
        <div class="dm-toolbar-left">
          <a-input-search
            v-model="keyword"
            size="small"
            placeholder="搜索模型名称、编码或事实表..."
            style="width: 220px"
            allow-clear
          />
          <a-select v-model="domainFilter" size="small" placeholder="全部业务域" allow-clear style="width: 118px">
            <a-option v-for="dm in domainOptions" :key="dm" :value="dm">{{ dm }}</a-option>
          </a-select>
          <span class="dm-toolbar-meta">
            {{ filteredModels.length }} 模型 · {{ totalDimsCount }} 维度 · {{ allMetrics.length }} 指标
          </span>
        </div>
        <a-space wrap size="small">
          <a-button size="small" @click="openConformedDrawer">
            一致性维度 ({{ conformedDims.length }})
          </a-button>
          <a-button size="small" @click="openDrillAcrossDrawer">
            跨模型联合查询
          </a-button>
          <a-button size="small" @click="loadAll">刷新</a-button>
          <a-button type="primary" size="small" @click="openBuilder(null)">
            <template #icon><icon-plus /></template>
            新建语义模型
          </a-button>
        </a-space>
      </div>

      <a-table
        class="dm-clean-table"
        :data="filteredModels"
        :loading="loading"
        :pagination="{ pageSize: 10 }"
        :table-layout-fixed="true"
        size="medium"
        :bordered="false"
      >
        <template #columns>
          <a-table-column title="语义模型">
            <template #cell="{ record }">
              <div class="dm-model-cell">
                <div class="dm-model-title-row">
                  <a class="model-name-link" :title="record.model_name" @click="openBuilder(record)">
                    {{ record.model_name }}
                  </a>
                  <span class="dm-domain-pill">{{ record.domain_code || 'default' }}</span>
                  <a-tooltip v-if="record.default_filter" :content="`默认过滤: ${record.default_filter}`">
                    <span class="dm-filter-pill">过滤</span>
                  </a-tooltip>
                </div>
                <div class="dm-model-code" :title="record.model_code">{{ record.model_code }}</div>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="中心事实表">
            <template #cell="{ record }">
              <span
                class="dm-fact-table"
                :title="`${record.fact_schema}.${record.fact_table}`"
              >
                {{ record.fact_schema }}.{{ record.fact_table }}
              </span>
            </template>
          </a-table-column>

          <a-table-column title="维表与维度" :width="148">
            <template #cell="{ record }">
              <div class="dm-stat-cell">
                <span>{{ record.joins?.length || 0 }} 表 · {{ record.dimensions?.length || 0 }} 维</span>
                <a-tooltip
                  v-if="record.hasFanoutRisk"
                  content="存在 1:N 或 M:N 维表关联，聚合查询可能触发行数膨胀"
                >
                  <span class="dm-warn-pill">扇出</span>
                </a-tooltip>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="指标 / 预聚合" :width="134">
            <template #cell="{ record }">
              <div class="dm-stat-cell">
                <span :class="metricCountFor(record.model_code) ? 'dm-stat-strong' : 'dm-stat-muted'">
                  {{ metricCountFor(record.model_code) }} 指标
                </span>
                <span class="dm-stat-sep">/</span>
                <span :class="record.preAggs?.length ? 'dm-stat-accent' : 'dm-stat-muted'">
                  {{ record.preAggs?.length || 0 }} 宽表
                </span>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="健康度" :width="88">
            <template #cell="{ record }">
              <a-popover
                v-if="record.health?.issues?.length"
                title="语义模型健康体检明细"
                trigger="hover"
                position="left"
              >
                <span class="dm-health-badge is-clickable">
                  <span
                    class="dm-health-dot"
                    :class="record.health.status === 'ERROR' ? 'is-error' : 'is-warn'"
                  />
                  <span>{{ record.health.score }}</span>
                </span>
                <template #content>
                  <div class="health-popover-list">
                    <div v-for="(iss, iIdx) in record.health.issues" :key="iIdx" class="health-popover-item">
                      <a-tag size="small" :color="isIssueError(iss) ? 'red' : 'orange'" bordered>
                        {{ isIssueError(iss) ? '错误' : '提醒' }}
                      </a-tag>
                      <span>{{ iss.message }}</span>
                    </div>
                  </div>
                </template>
              </a-popover>
              <span v-else class="dm-health-badge">
                <span class="dm-health-dot is-ok" />
                <span>{{ record.health?.score ?? 100 }}</span>
              </span>
            </template>
          </a-table-column>

          <a-table-column title="操作" :width="156" align="right">
            <template #cell="{ record }">
              <div class="dm-row-actions">
                <a-button size="mini" type="text" @click="openBuilder(record)">建模</a-button>
                <a-button size="mini" type="text" @click="emit('navigate', 'adhoc')">分析</a-button>
                <a-dropdown trigger="click">
                  <a-button size="mini" type="text" class="dm-more-btn">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="emit('navigate', 'metrics')">配置指标</a-doption>
                    <a-doption @click="openYamlModal(record.model_code)">导出 YAML</a-doption>
                    <a-doption @click="cloneModel(record)">克隆模型</a-doption>
                    <a-doption
                      v-if="record.model_code !== 'sm_trade_order'"
                      style="color: #f53f3f"
                      @click="confirmRemoveModel(record)"
                    >
                      删除模型
                    </a-doption>
                  </template>
                </a-dropdown>
              </div>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- ==================== 视图二：全宽语义建模工作台 ==================== -->
    <div v-else class="studio-shell">
      <!-- 顶部吸顶操作条 -->
      <div class="studio-topbar dmp-card">
        <div class="studio-topbar-left">
          <a-button size="small" @click="backToList">
            <template #icon><icon-left /></template>
            返回列表
          </a-button>
          <div class="studio-title-wrap">
            <span class="studio-title">
              {{ form.modelName || (isEdit ? form.modelCode : '新建语义模型') }}
            </span>
            <code v-if="form.modelCode" class="studio-code">{{ form.modelCode }}</code>
            <a-popover
              v-if="editingModelHealth?.issues?.length"
              title="模型健康体检"
              trigger="hover"
              position="bottom"
            >
              <a-tag
                size="small"
                :color="editingModelHealth.status === 'ERROR' ? 'red' : 'orange'"
                bordered
                style="cursor: pointer"
              >
                健康度 {{ editingModelHealth.score }} · {{ editingModelHealth.issues.length }} 项
              </a-tag>
              <template #content>
                <div class="health-popover-list">
                  <div v-for="(iss, iIdx) in editingModelHealth.issues" :key="iIdx" class="health-popover-item">
                    <a-tag size="small" :color="isIssueError(iss) ? 'red' : 'orange'" bordered>
                      {{ isIssueError(iss) ? '错误' : '提醒' }}
                    </a-tag>
                    <span>{{ iss.message }}</span>
                  </div>
                </div>
              </template>
            </a-popover>
            <a-tag v-else-if="editingModelHealth" size="small" color="green" bordered>
              健康度 {{ editingModelHealth.score }}
            </a-tag>
            <a-tag v-if="hasFanoutRisk" size="small" color="orange" bordered>含扇出风险</a-tag>
          </div>
        </div>

        <a-space size="small" wrap>
          <a-button size="small" :loading="previewState.loading" @click="openPreviewAndRun">
            <template #icon><icon-play-arrow /></template>
            试跑预览 (10行)
          </a-button>
          <a-button v-if="isEdit" size="small" @click="openYamlModal(form.modelCode)">导出 YAML</a-button>
          <a-button v-if="isEdit" size="small" @click="emit('navigate', 'adhoc')">去自助分析</a-button>
          <a-button type="primary" size="small" :loading="saving" @click="submitModel">
            保存并发布
          </a-button>
        </a-space>
      </div>

      <!-- 引导导航条（新建模式仅展示 1~2 步；保存后解锁关联指标与预聚合） -->
      <div class="studio-steps dmp-card" :class="{ 'is-create-mode': !isEdit }">
        <button
          v-for="step in visibleStudioSteps"
          :key="step.key"
          type="button"
          class="studio-step-item"
          :class="{ 'is-active': activeStep === step.key }"
          @click="activeStep = step.key"
        >
          <span class="studio-step-num">{{ step.num }}</span>
          <div class="studio-step-text">
            <div class="studio-step-title">
              {{ step.title }}
              <a-tag size="small" :color="activeStep === step.key ? 'arcoblue' : 'gray'" bordered>
                {{ stepBadge(step.key) }}
              </a-tag>
            </div>
            <div class="studio-step-desc">{{ step.desc }}</div>
          </div>
        </button>
      </div>

      <!-- ==================== 步骤 1：表与关联 ==================== -->
      <div v-if="activeStep === 'schema'" class="studio-panel">
        <!-- 交互式星型 / 雪花 ER 拓扑画布 -->
        <div class="dmp-card er-canvas-card">
          <div class="er-canvas-head">
            <div style="display: flex; align-items: center; gap: 8px; flex-wrap: wrap">
              <span style="font-size: 13px; font-weight: 600">星型 / 雪花 ER 拓扑画布</span>
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">点击任意表节点可在下方编辑配置</span>
            </div>
            <a-space size="small">
              <a-tag size="small" bordered>事实表 {{ factColumns.length }} 列</a-tag>
              <a-tag size="small" bordered>关联维表 {{ form.joins.length }}</a-tag>
              <a-tag v-if="erLayout.maxDepth >= 2" size="small" color="arcoblue" bordered>雪花 {{ erLayout.maxDepth }} 跳</a-tag>
              <a-button size="small" type="outline" @click="addJoinAndSelect">
                <template #icon><icon-plus /></template>
                添加维表关联
              </a-button>
            </a-space>
          </div>

          <svg :viewBox="`0 0 840 ${erLayout.svgHeight}`" class="er-svg">
            <defs>
              <marker id="er-arrow" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#2563eb" />
              </marker>
              <marker id="er-arrow-warn" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#d97706" />
              </marker>
              <marker id="er-arrow-danger" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#dc2626" />
              </marker>
            </defs>

            <g
              v-for="(node, idx) in erLayout.nodes"
              :key="`edge-${idx}`"
              style="cursor: pointer"
              @click="selectedSchemaNode = idx"
            >
              <path
                :d="node.edgePath"
                fill="none"
                :stroke="node.edgeColor"
                :stroke-width="selectedSchemaNode === idx || node.isFanoutRisk ? 2.2 : 1.5"
                :stroke-dasharray="node.type === 'LEFT' ? '5 3' : ''"
                :marker-end="node.markerEnd"
              />
              <rect
                :x="node.labelX - node.labelHalfW"
                :y="node.labelY - 10"
                :width="node.labelHalfW * 2"
                height="20"
                rx="10"
                :fill="node.isFanoutRisk ? 'rgba(217, 119, 6, 0.08)' : 'var(--dmp-surface)'"
                :stroke="node.edgeColor"
              />
              <text :x="node.labelX" :y="node.labelY + 3.5" text-anchor="middle" font-size="9.5" font-weight="600" :fill="node.textColor">
                {{ node.joinLabel }}
              </text>
            </g>

            <g :transform="`translate(${erLayout.factX}, ${erLayout.factY})`" style="cursor: pointer" @click="selectedSchemaNode = 'fact'">
              <rect
                :width="erLayout.nodeW"
                height="72"
                rx="10"
                fill="var(--dmp-surface)"
                stroke="#2563eb"
                :stroke-width="selectedSchemaNode === 'fact' ? 2.6 : 1.6"
              />
              <rect :width="erLayout.nodeW" height="24" rx="9" fill="rgba(37, 99, 235, 0.1)" />
              <text x="10" y="16" font-size="10.5" font-weight="700" fill="#2563eb">FACT · 中心事实表 (t)</text>
              <text x="10" y="44" font-size="12" font-weight="600" fill="var(--dmp-text)">{{ truncate(selectedFactTableLabel, erLayout.maxDepth >= 2 ? 22 : 28) }}</text>
              <text x="10" y="61" font-size="10" fill="var(--dmp-text-secondary)">
                时间列：{{ form.timeColumn || '未选' }} · {{ factColumns.length }} 列
              </text>
            </g>

            <g
              v-for="(node, idx) in erLayout.nodes"
              :key="`dim-${idx}`"
              :transform="`translate(${node.x}, ${node.y})`"
              style="cursor: pointer"
              @click="selectedSchemaNode = idx"
            >
              <rect
                :width="erLayout.nodeW"
                height="62"
                rx="9"
                fill="var(--dmp-surface)"
                :stroke="selectedSchemaNode === idx ? '#2563eb' : node.depth >= 2 ? '#0f766e' : 'var(--dmp-border-strong)'"
                :stroke-width="selectedSchemaNode === idx ? 2.4 : 1.4"
              />
              <rect :width="erLayout.nodeW" height="22" rx="8" :fill="selectedSchemaNode === idx ? 'rgba(37, 99, 235, 0.1)' : node.depth >= 2 ? 'rgba(15, 118, 110, 0.08)' : 'var(--dmp-surface-subtle)'" />
              <text x="10" y="15" font-size="10" font-weight="700" :fill="selectedSchemaNode === idx ? '#2563eb' : node.depth >= 2 ? '#0f766e' : 'var(--dmp-text-secondary)'">
                {{ node.depth >= 2 ? 'SNOWFLAKE' : 'DIM' }} · {{ node.alias || 'alias' }}
              </text>
              <text x="10" y="39" font-size="11.5" font-weight="600" fill="var(--dmp-text)">{{ truncate(node.table || '未选维表', erLayout.maxDepth >= 2 ? 22 : 28) }}</text>
              <text x="10" y="54" font-size="9.5" fill="var(--dmp-text-secondary)">{{ truncate(node.on || '请在下方选择关联字段', erLayout.maxDepth >= 2 ? 26 : 32) }}</text>
            </g>

            <text v-if="!erLayout.nodes.length" x="670" :y="erLayout.factY + 40" text-anchor="middle" font-size="12" fill="var(--dmp-text-secondary)">
              点击右上角「+ 添加维表关联」扩展星型或雪花模型
            </text>
          </svg>
        </div>

        <!-- 主从分栏：左侧表节点列表 + 右侧清晰带标签表单 -->
        <div class="schema-split">
          <div class="dmp-card schema-node-list">
            <div class="schema-list-head">
              <span>模型包含的表</span>
              <a-button size="mini" type="text" @click="addJoinAndSelect">+ 加维表</a-button>
            </div>

            <div
              class="schema-node-item"
              :class="{ 'is-selected': selectedSchemaNode === 'fact' }"
              @click="selectedSchemaNode = 'fact'"
            >
              <div class="schema-node-row">
                <a-tag size="small" color="arcoblue" bordered>主表</a-tag>
                <span class="schema-node-title">{{ truncate(selectedFactTableLabel, 24) }}</span>
              </div>
              <div class="schema-node-sub">别名 t · 时间列 {{ form.timeColumn || '未选' }}</div>
            </div>

            <div
              v-for="(j, idx) in form.joins"
              :key="idx"
              class="schema-node-item"
              :class="{
                'is-selected': selectedSchemaNode === idx,
                'is-fanout': j.cardinality === '1:N' || j.cardinality === 'M:N',
              }"
              @click="selectedSchemaNode = idx"
            >
              <div class="schema-node-row">
                <a-tag size="small" :color="j.leftAlias && j.leftAlias !== 't' ? 'teal' : 'gray'" bordered>
                  {{ j.leftAlias && j.leftAlias !== 't' ? '雪花' : '维表' }}
                </a-tag>
                <span class="schema-node-title">{{ truncate(j.table || `未选择维表 #${idx + 1}`, 22) }}</span>
              </div>
              <div class="schema-node-sub">
                {{ j.type }} · {{ j.cardinality || 'N:1' }} · 别名 {{ j.name || '未命名' }}
                <span v-if="j.cardinality === '1:N' || j.cardinality === 'M:N'" style="color: #d97706">⚠ 扇出</span>
              </div>
            </div>
          </div>

          <div class="dmp-card schema-editor-card">
            <!-- 选中中心事实表 -->
            <template v-if="selectedSchemaNode === 'fact'">
              <div class="editor-card-head">
                <div>
                  <div class="editor-card-title">基础信息与中心事实表</div>
                  <div class="editor-card-sub">选择一张 DWD/DWS 事实表作为主表，系统会自动探测字段并推荐时间列</div>
                </div>
                <a-tag color="arcoblue" bordered>表别名固定为 t</a-tag>
              </div>

              <a-form :model="form" layout="vertical" size="small">
                <a-row :gutter="14">
                  <a-col :span="8">
                    <a-form-item label="模型名称" required>
                      <a-input v-model="form.modelName" placeholder="如 销售订单分析模型" />
                    </a-form-item>
                  </a-col>
                  <a-col :span="8">
                    <a-form-item label="模型编码" required>
                      <a-input v-model="form.modelCode" :disabled="isEdit" placeholder="如 sm_sales_order" />
                    </a-form-item>
                  </a-col>
                  <a-col :span="8">
                    <a-form-item label="所属业务域">
                      <a-input v-model="form.domainCode" placeholder="如 trade" />
                    </a-form-item>
                  </a-col>
                </a-row>

                <a-row :gutter="14">
                  <a-col :span="14">
                    <a-form-item label="中心事实表" required>
                      <a-select
                        v-model="form.primaryTableId"
                        allow-search
                        placeholder="选择 DWD/DWS 事实表"
                        @change="onFactTableChange"
                      >
                        <a-option v-for="t in tableAssets" :key="t.id" :value="t.id">
                          [{{ t.layer }}] {{ t.schema_name }}.{{ t.table_name }} {{ t.cn_name ? `(${t.cn_name})` : '' }}
                        </a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                  <a-col :span="10">
                    <a-form-item label="默认时间列（已高亮日期字段）" required>
                      <a-select v-model="form.timeColumn" allow-create allow-search placeholder="选择或输入时间列">
                        <a-option v-for="col in sortedFactColumns" :key="col.name" :value="col.name">
                          {{ col.name }} ({{ col.type }}){{ col.isDate ? ' ★ 时间' : '' }}
                        </a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                </a-row>

                <a-collapse :bordered="false" style="margin-top: 4px; background: var(--dmp-surface-subtle); border-radius: 8px">
                  <a-collapse-item header="高级设置：模型默认过滤条件（WHERE，可选）" key="default-filter">
                    <a-form-item
                      label="默认过滤表达式（在自助分析查询、明细穿透、预聚合物化中自动生效）"
                      style="margin-bottom: 0"
                    >
                      <a-input
                        v-model="form.defaultFilter"
                        allow-clear
                        placeholder="例如：t.order_status = 'PAID' AND t.is_deleted = 0"
                        style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
                      />
                    </a-form-item>
                  </a-collapse-item>
                </a-collapse>
              </a-form>
            </template>

            <!-- 选中某张关联维表 -->
            <template v-else-if="activeJoin">
              <div class="editor-card-head">
                <div>
                  <div class="editor-card-title">
                    维表关联配置 · {{ activeJoin.name || `维表 #${Number(selectedSchemaNode) + 1}` }}
                  </div>
                  <div class="editor-card-sub">选择目标维表和左右关联键后，系统会自动生成 SQL ON 条件</div>
                </div>
                <a-button size="small" status="danger" type="outline" @click="removeJoin(Number(selectedSchemaNode))">
                  移除此维表
                </a-button>
              </div>

              <a-alert
                v-if="activeJoin.cardinality === '1:N' || activeJoin.cardinality === 'M:N'"
                type="warning"
                style="margin-bottom: 12px"
              >
                当前关联基数为 {{ activeJoin.cardinality }}：与 SUM / COUNT 等可加指标联查时可能触发行数膨胀（Fan-out），系统会在查询时自动发出运行时告警。
              </a-alert>

              <a-form :model="activeJoin" layout="vertical" size="small">
                <a-row :gutter="14">
                  <a-col :span="12">
                    <a-form-item label="目标维表" required>
                      <a-select
                        v-model="activeJoin.table"
                        allow-create
                        allow-search
                        placeholder="选择维表"
                        @change="onJoinTableChange(activeJoin)"
                      >
                        <a-option v-for="t in tableAssets" :key="t.id" :value="`${t.schema_name}.${t.table_name}`">
                          [{{ t.layer }}] {{ t.schema_name }}.{{ t.table_name }} {{ t.cn_name ? `(${t.cn_name})` : '' }}
                        </a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                  <a-col :span="6">
                    <a-form-item label="维表别名" required>
                      <a-input v-model="activeJoin.name" placeholder="如 d_store" @input="syncJoinOn(activeJoin)" />
                    </a-form-item>
                  </a-col>
                  <a-col :span="6">
                    <a-form-item label="关联方式">
                      <a-select v-model="activeJoin.type">
                        <a-option value="LEFT">LEFT JOIN（按需裁剪）</a-option>
                        <a-option value="INNER">INNER JOIN</a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                </a-row>

                <a-row :gutter="14">
                  <a-col :span="8">
                    <a-form-item label="上游表（星型选 t，雪花选上级维表）">
                      <a-select
                        v-model="activeJoin.leftAlias"
                        placeholder="选择上游表"
                        @change="onLeftAliasChange(activeJoin)"
                      >
                        <a-option v-for="opt in getLeftAliasOptions(Number(selectedSchemaNode))" :key="opt.value" :value="opt.value">
                          {{ opt.label }}
                        </a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                  <a-col :span="8">
                    <a-form-item :label="`上游关联字段 (${activeJoin.leftAlias || 't'})`">
                      <a-select
                        v-model="activeJoin.factKey"
                        allow-clear
                        allow-search
                        placeholder="选择上游关联键"
                        @change="syncJoinOn(activeJoin)"
                      >
                        <a-option v-for="c in getLeftAliasColumns(activeJoin.leftAlias)" :key="c.name" :value="c.name">
                          {{ c.name }} ({{ c.type }})
                        </a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                  <a-col :span="8">
                    <a-form-item :label="`维表关联字段 (${activeJoin.name || 'dim'})`">
                      <a-select
                        v-model="activeJoin.dimKey"
                        allow-clear
                        allow-search
                        placeholder="选择维表关联键"
                        @change="syncJoinOn(activeJoin)"
                      >
                        <a-option v-for="c in (dimColumnsMap[activeJoin.table] || [])" :key="c.name" :value="c.name">
                          {{ c.name }} ({{ c.type }})
                        </a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                </a-row>

                <a-row :gutter="14">
                  <a-col :span="8">
                    <a-form-item label="关联基数（决定扇出校验）">
                      <a-select v-model="activeJoin.cardinality">
                        <a-option value="N:1">N:1 多对一（推荐）</a-option>
                        <a-option value="1:1">1:1 一对一</a-option>
                        <a-option value="1:N">1:N 一对多（扇出 ⚠）</a-option>
                        <a-option value="M:N">M:N 多对多（扇出 ⚠）</a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                  <a-col :span="16">
                    <a-form-item label="ON 条件表达式（选择上方字段自动生成，也可手动微调）" required>
                      <a-input
                        v-model="activeJoin.on"
                        placeholder="如 t.store_id = d_store.store_id"
                        style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
                      />
                    </a-form-item>
                  </a-col>
                </a-row>
              </a-form>
            </template>
          </div>
        </div>

        <div class="step-footer-nav">
          <span style="font-size: 12px; color: var(--dmp-text-secondary)">
            选好事实表和维表关联后，进入下一步批量导入分析维度
          </span>
          <a-button type="primary" size="small" @click="activeStep = 'dims'">
            下一步：维度设计 →
          </a-button>
        </div>
      </div>

      <!-- ==================== 步骤 2：维度设计 ==================== -->
      <div v-else-if="activeStep === 'dims'" class="dmp-card studio-panel">
        <div class="editor-card-head" style="margin-bottom: 12px">
          <div>
            <div class="editor-card-title">分析维度设计</div>
            <div class="editor-card-sub">定义用户在自助分析左侧字段树看到的维度名称、分组目录、时间粒度与下钻层级</div>
          </div>
          <a-space size="small">
            <a-button size="small" type="primary" status="success" @click="openImportDimsModal">
              <template #icon><icon-plus /></template>
              一键从表字段导入维度
            </a-button>
            <a-button size="small" type="outline" @click="addDim">+ 手动添加维度</a-button>
          </a-space>
        </div>

        <a-empty v-if="!form.dimensions.length" description="尚未配置任何分析维度">
          <template #extra>
            <a-space>
              <a-button type="primary" size="small" @click="openImportDimsModal">一键从表字段导入维度</a-button>
              <a-button size="small" @click="addDim">手动添加一条</a-button>
            </a-space>
          </template>
        </a-empty>

        <a-table
          v-else
          :data="form.dimensions"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
        >
          <template #columns>
            <a-table-column title="维度名称 / 编码" :width="210">
              <template #cell="{ record }">
                <div style="display: flex; flex-direction: column; gap: 4px">
                  <a-input v-model="record.dimName" size="small" placeholder="中文名（如 大区）" />
                  <a-input
                    v-model="record.dimCode"
                    size="mini"
                    placeholder="英文编码（如 region_name）"
                    style="font-family: ui-monospace, monospace"
                  />
                </div>
              </template>
            </a-table-column>

            <a-table-column title="来源字段 / SQL 表达式" :width="220">
              <template #cell="{ record }">
                <a-select v-model="record.sqlExpr" size="small" allow-create allow-search placeholder="选择表字段">
                  <a-option v-for="opt in allExprOptions" :key="opt.expr" :value="opt.expr">
                    {{ opt.expr }} ({{ opt.type }})
                  </a-option>
                </a-select>
              </template>
            </a-table-column>

            <a-table-column title="类型" :width="125">
              <template #cell="{ record }">
                <a-select v-model="record.dataType" size="small">
                  <a-option value="STRING">文本</a-option>
                  <a-option value="DATE">日期/时间</a-option>
                  <a-option value="NUMBER">数值</a-option>
                </a-select>
              </template>
            </a-table-column>

            <a-table-column title="一致性维度映射" :width="185">
              <template #cell="{ record }">
                <a-select
                  v-model="record.conformedCode"
                  size="small"
                  allow-clear
                  allow-search
                  placeholder="未绑定全局维度"
                >
                  <a-option
                    v-for="cd in conformedDims"
                    :key="cd.conformed_code"
                    :value="cd.conformed_code"
                    :label="`${cd.conformed_name} (${cd.conformed_code})`"
                  >
                    <span>{{ cd.conformed_name }}</span>
                    <span style="font-size: 11px; color: var(--dmp-text-secondary); margin-left: 6px">
                      {{ cd.conformed_code }}
                    </span>
                  </a-option>
                </a-select>
              </template>
            </a-table-column>

            <a-table-column title="分组目录" :width="140">
              <template #cell="{ record }">
                <a-select
                  v-model="record.folder"
                  size="small"
                  allow-create
                  allow-clear
                  placeholder="如 地理区域"
                >
                  <a-option v-for="fp in DIM_FOLDER_PRESETS" :key="fp" :value="fp">{{ fp }}</a-option>
                </a-select>
              </template>
            </a-table-column>

            <a-table-column title="时间粒度 / 下钻层级">
              <template #cell="{ record }">
                <a-select
                  v-if="record.dataType === 'DATE'"
                  v-model="record.granularities"
                  size="small"
                  multiple
                  :max-tag-count="3"
                  placeholder="day / week / month"
                >
                  <a-option value="day">按日</a-option>
                  <a-option value="week">按周</a-option>
                  <a-option value="month">按月</a-option>
                  <a-option value="quarter">按季</a-option>
                  <a-option value="year">按年</a-option>
                </a-select>
                <a-input
                  v-else
                  v-model="record.hierarchyText"
                  size="small"
                  placeholder="可选下钻路径，如 region, city"
                />
              </template>
            </a-table-column>

            <a-table-column title="操作" :width="120">
              <template #cell="{ record, rowIndex }">
                <a-space size="mini">
                  <a-popover title="维度业务口径说明" trigger="click" position="left">
                    <a-button size="mini" :type="record.description ? 'outline' : 'text'">
                      {{ record.description ? '已写说明' : '口径' }}
                    </a-button>
                    <template #content>
                      <a-textarea
                        v-model="record.description"
                        :auto-size="{ minRows: 2, maxRows: 4 }"
                        style="width: 260px"
                        placeholder="填写业务口径说明，将在自助分析字段树悬浮展示"
                      />
                    </template>
                  </a-popover>
                  <a-button size="mini" status="danger" type="text" @click="form.dimensions.splice(rowIndex, 1)">
                    删除
                  </a-button>
                </a-space>
              </template>
            </a-table-column>
          </template>
        </a-table>

        <div class="step-footer-nav">
          <a-button size="small" @click="activeStep = 'schema'">← 上一步：表与关联</a-button>
          <a-button v-if="isEdit" type="primary" size="small" @click="activeStep = 'metrics'">
            下一步：查看关联指标 →
          </a-button>
          <a-space v-else size="small" align="center">
            <span class="create-step-hint">保存后可前往指标中心绑定指标或配置预聚合</span>
            <a-button type="primary" size="small" :loading="saving" @click="submitModel">
              保存并发布模型
            </a-button>
          </a-space>
        </div>
      </div>

      <!-- ==================== 步骤 3：关联指标总览 ==================== -->
      <div v-else-if="activeStep === 'metrics'" class="dmp-card studio-panel">
        <div class="editor-card-head" style="margin-bottom: 12px">
          <div>
            <div class="editor-card-title">当前模型已绑定指标（{{ boundMetrics.length }} 个）</div>
            <div class="editor-card-sub">
              维度在模型里定义，指标在「指标中心」绑定到模型；自助分析将自动合并该模型的维度与已发布指标
            </div>
          </div>
          <a-space size="small">
            <a-button size="small" type="primary" @click="emit('navigate', 'metrics')">
              前往指标中心配置指标
            </a-button>
            <a-button v-if="isEdit" size="small" @click="emit('navigate', 'adhoc')">
              去自助分析验证
            </a-button>
          </a-space>
        </div>

        <a-empty v-if="!boundMetrics.length" description="当前模型暂未绑定指标">
          <template #extra>
            <div style="font-size: 12px; color: var(--dmp-text-secondary); margin-bottom: 10px">
              请先点击右上角「保存并发布」保存模型，再前往指标中心新建原子/派生指标并绑定到此模型。
            </div>
            <a-button type="primary" size="small" @click="emit('navigate', 'metrics')">前往指标中心</a-button>
          </template>
        </a-empty>

        <a-table
          v-else
          :data="boundMetrics"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
        >
          <template #columns>
            <a-table-column title="指标名称 / 编码" :width="210">
              <template #cell="{ record }">
                <div style="display: flex; align-items: center; gap: 6px">
                  <span style="font-weight: 600">{{ record.metric_name }}</span>
                  <a-tag v-if="isMetricNonAdditive(record)" size="small" color="orange" bordered>非可加</a-tag>
                </div>
                <div style="font-size: 11.5px; color: var(--dmp-text-secondary)"><code>{{ record.metric_code }}</code></div>
              </template>
            </a-table-column>
            <a-table-column title="类型" :width="95">
              <template #cell="{ record }">
                <a-tag size="small" :color="record.metric_type === 'ATOMIC' ? 'arcoblue' : 'purple'" bordered>
                  {{ record.metric_type }}
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="计算公式">
              <template #cell="{ record }">
                <code style="font-size: 12px">{{ record.formula_expr }}</code>
              </template>
            </a-table-column>
            <a-table-column title="状态" :width="90">
              <template #cell="{ record }">
                <a-tag size="small" :color="record.status === 'published' ? 'green' : 'gray'" bordered>
                  {{ record.status === 'published' ? '已发布' : record.status }}
                </a-tag>
              </template>
            </a-table-column>
          </template>
        </a-table>

        <div class="step-footer-nav">
          <a-button size="small" @click="activeStep = 'dims'">← 上一步：维度设计</a-button>
          <a-button type="primary" size="small" @click="activeStep = 'preagg'">下一步：预聚合加速（可选）→</a-button>
        </div>
      </div>

      <!-- ==================== 步骤 4：预聚合加速（进阶） ==================== -->
      <div v-else-if="activeStep === 'preagg'" class="dmp-card studio-panel">
        <div class="editor-card-head" style="margin-bottom: 12px">
          <div>
            <div class="editor-card-title">DWS 物化预聚合加速（进阶 · 可选）</div>
            <div class="editor-card-sub">
              为高频查询配置轻度汇总宽表，查询命中时自动路由提速；包含 COUNT(DISTINCT) 等非可加指标时会自动安全回退明细表
            </div>
          </div>
          <a-button size="small" type="outline" @click="addPreAgg">
            <template #icon><icon-plus /></template>
            添加预聚合宽表
          </a-button>
        </div>

        <a-alert v-if="!isEdit" type="info" style="margin-bottom: 12px">
          当前为新建草稿态：请先点击右上角「保存并发布」持久化模型，随后即可在这里预览 DDL 或一键在 DuckDB 物化建表。
        </a-alert>

        <a-alert
          v-if="preAggWarnings.length"
          type="warning"
          closable
          style="margin-bottom: 12px"
          @close="preAggWarnings = []"
        >
          <div v-for="(w, wIdx) in preAggWarnings" :key="wIdx">{{ w }}</div>
        </a-alert>

        <a-empty v-if="!form.preAggs.length" description="暂未配置预聚合加速表（中小数据量可跳过此步直接发布）">
          <template #extra>
            <a-button size="small" type="outline" @click="addPreAgg">+ 添加一张预聚合表</a-button>
          </template>
        </a-empty>

        <div v-for="(p, idx) in form.preAggs" :key="idx" class="preagg-card">
          <a-form :model="p" layout="vertical" size="small">
            <a-row :gutter="12">
              <a-col :span="8">
                <a-form-item label="目标 DWS 表名" required>
                  <a-select v-model="p.targetTable" allow-create allow-search placeholder="如 dws.dws_order_1d">
                    <a-option v-for="t in tableAssets" :key="t.id" :value="`${t.schema_name}.${t.table_name}`">
                      [{{ t.layer }}] {{ t.schema_name }}.{{ t.table_name }}
                    </a-option>
                  </a-select>
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item label="覆盖维度（多选）">
                  <a-select v-model="p.dims" multiple allow-create :max-tag-count="3" placeholder="选择覆盖维度">
                    <a-option v-for="d in form.dimensions" :key="d.dimCode" :value="d.dimCode">
                      {{ d.dimName || d.dimCode }}
                    </a-option>
                  </a-select>
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item label="覆盖指标（非可加已标橙色提示）">
                  <a-select v-model="p.metrics" multiple allow-create :max-tag-count="3" placeholder="选择覆盖指标">
                    <a-option
                      v-for="m in modelMetricOptions"
                      :key="m.metric_code"
                      :value="m.metric_code"
                      :label="`${m.metric_name} (${m.metric_code})`"
                    >
                      <span style="display: inline-flex; align-items: center; gap: 6px">
                        <span>{{ m.metric_name }} ({{ m.metric_code }})</span>
                        <a-tag v-if="isMetricNonAdditive(m)" size="small" color="orange" bordered>非可加</a-tag>
                      </span>
                    </a-option>
                  </a-select>
                </a-form-item>
              </a-col>
            </a-row>
          </a-form>

          <div class="preagg-card-footer">
            <span style="font-size: 12px; color: var(--dmp-text-secondary)">
              {{ p.lastResult || '可先预览生成的 CREATE TABLE DDL，确认无误后一键在 DuckDB 物化' }}
            </span>
            <a-space size="small">
              <a-button size="small" :disabled="!isEdit" :loading="p.loadingDdl" @click="runPreAggMaterialize(p, true)">
                预览 DDL
              </a-button>
              <a-button
                size="small"
                type="primary"
                status="success"
                :disabled="!isEdit"
                :loading="p.loadingRun"
                @click="runPreAggMaterialize(p, false)"
              >
                一键物化建表
              </a-button>
              <a-button size="small" status="danger" type="text" @click="form.preAggs.splice(idx, 1)">删除</a-button>
            </a-space>
          </div>
        </div>

        <div v-if="preAggDdlPreview" class="preview-box">
          <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px">
            <span style="font-size: 12.5px; font-weight: 600">DWS 预聚合物化 DDL 预览</span>
            <a-space size="small">
              <a-button size="small" @click="copyText(preAggDdlPreview, '已复制 DDL')">复制 DDL</a-button>
              <a-button size="small" type="text" @click="preAggDdlPreview = ''">收起</a-button>
            </a-space>
          </div>
          <div class="dmp-code-block" style="font-size: 12px">{{ preAggDdlPreview }}</div>
        </div>

        <div class="step-footer-nav">
          <a-button size="small" @click="activeStep = 'metrics'">← 上一步：关联指标</a-button>
          <a-button type="primary" size="small" :loading="saving" @click="submitModel">保存并发布模型</a-button>
        </div>
      </div>
    </div>

    <!-- ==================== 试跑预览抽屉 ==================== -->
    <a-drawer
      v-model:visible="previewDrawerVisible"
      title="宽表 SQL 校验与 DuckDB 样本试跑（前 10 行）"
      :width="820"
      :footer="false"
    >
      <a-spin :loading="previewState.loading" style="width: 100%">
        <a-alert v-if="previewState.ran" :type="previewState.error ? 'error' : 'success'" style="margin-bottom: 12px">
          <template v-if="previewState.error">
            模型 SQL 校验失败：{{ previewState.error }}
          </template>
          <template v-else>
            校验通过 · DuckDB 执行耗时 {{ previewState.durationMs }} ms · 返回 {{ previewState.rows.length }} 行宽表样本
          </template>
        </a-alert>

        <div v-if="previewState.sql" style="margin-bottom: 14px">
          <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px">
            <span style="font-size: 12.5px; font-weight: 600">编译宽表 SQL</span>
            <a-space size="small">
              <a-button size="small" @click="copyText(previewState.sql, '已复制 SQL')">复制 SQL</a-button>
              <a-button size="small" type="primary" :loading="previewState.loading" @click="validateAndPreview">重新试跑</a-button>
            </a-space>
          </div>
          <div class="dmp-code-block" style="font-size: 12px">{{ previewState.sql }}</div>
        </div>

        <a-table
          v-if="previewState.rows.length"
          :data="previewState.rows"
          :columns="previewColumns"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
          :scroll="{ x: 'max-content' }"
        />
      </a-spin>
    </a-drawer>

    <!-- ==================== 一键从表字段导入维度弹窗 ==================== -->
    <a-modal
      v-model:visible="importModalVisible"
      title="一键从事实表 / 维表字段导入分析维度"
      :width="660"
      ok-text="导入选中字段"
      @ok="confirmImportDims"
    >
      <div style="font-size: 12.5px; color: var(--dmp-text-secondary); margin-bottom: 10px">
        勾选字段后自动生成维度编码、SQL 表达式（带表别名）与推荐数据类型，已存在的维度不会重复导入。
      </div>
      <div class="import-list">
        <a-checkbox-group v-model="selectedImportExprs" style="width: 100%">
          <div v-for="grp in importableFieldGroups" :key="grp.groupName" style="margin-bottom: 12px">
            <div class="import-group-title">{{ grp.groupName }}</div>
            <a-row :gutter="[8, 6]">
              <a-col v-for="f in grp.fields" :key="f.expr" :span="12">
                <a-checkbox :value="f.expr" :disabled="existingDimExprs.has(f.expr)">
                  <span style="font-family: ui-monospace, monospace; font-size: 12px">{{ f.expr }}</span>
                  <a-tag size="small" style="margin-left: 4px">{{ f.inferredType }}</a-tag>
                  <span v-if="existingDimExprs.has(f.expr)" style="font-size: 11px; opacity: 0.55; margin-left: 4px">已有</span>
                </a-checkbox>
              </a-col>
            </a-row>
          </div>
        </a-checkbox-group>
      </div>
    </a-modal>

    <!-- ==================== 模型标准 YAML 预览与下载弹窗 ==================== -->
    <a-modal
      v-model:visible="yamlModalVisible"
      :title="`语义模型标准 YAML · ${yamlModelCode}`"
      :width="680"
      :footer="false"
    >
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          包含星型/雪花 Join、默认过滤、维度分组与下钻层级、指标口径与 DWS 预聚合定义，可直接纳入 Git 管理
        </span>
        <a-space size="small">
          <a-button size="small" @click="copyText(yamlContent, '已复制 YAML')">复制 YAML</a-button>
          <a-button size="small" type="primary" @click="downloadYaml">下载 .yaml</a-button>
        </a-space>
      </div>
      <a-spin :loading="yamlLoading" style="width: 100%">
        <div class="dmp-code-block" style="max-height: 460px; overflow: auto">{{ yamlContent }}</div>
      </a-spin>
    </a-modal>

    <!-- ==================== 全局一致性维度注册抽屉 ==================== -->
    <a-drawer
      v-model:visible="conformedDrawerVisible"
      title="全局一致性维度注册中心（Conformed Dimensions）"
      :width="860"
      :footer="false"
    >
      <a-alert type="info" style="margin-bottom: 12px">
        在不同语义模型的「步骤 2：维度设计」中，将本地维度映射到同一个全局一致性维度后，即可在「跨模型联合查询」中按公共维度对多个事实模型的指标做 Kimball Drill-Across 对齐分析。
      </a-alert>

      <div class="preview-box" style="margin-top: 0; margin-bottom: 14px">
        <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
          <span style="font-size: 13px; font-weight: 600">
            {{ conformedEditing ? `编辑一致性维度 · ${conformedForm.conformedCode}` : '注册新的一致性维度' }}
          </span>
          <a-button v-if="conformedEditing" size="mini" @click="resetConformedForm">切换为新建</a-button>
        </div>
        <a-form :model="conformedForm" layout="vertical" size="small">
          <a-row :gutter="12">
            <a-col :span="7">
              <a-form-item label="一致性维度编码" required>
                <a-input
                  v-model="conformedForm.conformedCode"
                  :disabled="conformedEditing"
                  placeholder="如 cd_product"
                />
              </a-form-item>
            </a-col>
            <a-col :span="7">
              <a-form-item label="中文名称" required>
                <a-input v-model="conformedForm.conformedName" placeholder="如 商品" />
              </a-form-item>
            </a-col>
            <a-col :span="5">
              <a-form-item label="数据类型">
                <a-select v-model="conformedForm.dataType">
                  <a-option value="STRING">STRING</a-option>
                  <a-option value="DATE">DATE</a-option>
                  <a-option value="NUMBER">NUMBER</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="5">
              <a-form-item label="所属业务域">
                <a-input v-model="conformedForm.domainCode" placeholder="global" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="12">
            <a-col :span="7">
              <a-form-item label="标准维表（可选）">
                <a-input v-model="conformedForm.standardTable" placeholder="如 dim.dim_product" />
              </a-form-item>
            </a-col>
            <a-col :span="5">
              <a-form-item label="标准主键列">
                <a-input v-model="conformedForm.standardKeyCol" placeholder="如 product_id" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="口径说明">
                <a-input v-model="conformedForm.description" placeholder="跨主题共享的维度业务定义" />
              </a-form-item>
            </a-col>
            <a-col :span="4">
              <a-form-item label="时间维度">
                <a-switch v-model="conformedForm.isTimeDim" size="small" />
              </a-form-item>
            </a-col>
          </a-row>
          <div style="display: flex; justify-content: flex-end; gap: 8px">
            <a-button size="small" @click="resetConformedForm">重置</a-button>
            <a-button size="small" type="primary" :loading="conformedSaving" @click="saveConformedDim">
              {{ conformedEditing ? '保存修改' : '注册一致性维度' }}
            </a-button>
          </div>
        </a-form>
      </div>

      <a-table
        :data="conformedDims"
        :pagination="false"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="一致性维度" :width="180">
            <template #cell="{ record }">
              <div style="font-weight: 600">{{ record.conformed_name }}</div>
              <div style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                <code>{{ record.conformed_code }}</code>
              </div>
            </template>
          </a-table-column>
          <a-table-column title="类型" :width="105">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-tag size="small" bordered>{{ record.data_type || 'STRING' }}</a-tag>
                <a-tag v-if="record.is_time_dim" size="small" color="arcoblue" bordered>时间</a-tag>
              </a-space>
            </template>
          </a-table-column>
          <a-table-column title="标准维表" :width="150">
            <template #cell="{ record }">
              <span v-if="record.standard_table" style="font-size: 12px; font-family: ui-monospace, monospace">
                {{ record.standard_table }}<span v-if="record.standard_key_col">.{{ record.standard_key_col }}</span>
              </span>
              <span v-else style="color: var(--dmp-text-secondary); font-size: 12px">—</span>
            </template>
          </a-table-column>
          <a-table-column title="已绑定模型维度">
            <template #cell="{ record }">
              <a-space v-if="record.bindings?.length" wrap size="mini">
                <a-tag v-for="(b, bIdx) in record.bindings" :key="bIdx" size="small" color="green" bordered>
                  {{ b.modelCode }}.{{ b.dimCode }}
                </a-tag>
              </a-space>
              <span v-else style="color: var(--dmp-text-secondary); font-size: 12px">暂未绑定</span>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="120">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="mini" type="text" @click="editConformedDim(record)">编辑</a-button>
                <a-popconfirm
                  :content="`确认删除一致性维度 ${record.conformed_code}？已被模型绑定时将被拒绝。`"
                  @ok="deleteConformedDim(record.conformed_code)"
                >
                  <a-button size="mini" status="danger" type="text">删除</a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </a-drawer>

    <!-- ==================== 跨模型 Drill-Across 联合查询抽屉 ==================== -->
    <a-drawer
      v-model:visible="drillAcrossDrawerVisible"
      title="跨模型指标联合查询"
      :width="920"
      :footer="false"
    >
      <a-alert type="info" style="margin-bottom: 12px">
        可跨多个语义模型任选已发布指标；系统自动计算各模型共享的「公共一致性维度交集」，分别编译各模型聚合子查询（CTE）并通过 <code>FULL OUTER JOIN + COALESCE</code> 对齐输出逻辑宽表，避免不同粒度事实表直接 Join 造成扇出。
      </a-alert>

      <a-form :model="drillForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="选择要联合查询的指标（支持跨模型多选）" required>
              <a-select
                v-model="drillForm.metricCodes"
                multiple
                allow-search
                placeholder="选择 1 个或多个已发布指标"
                @change="onDrillMetricsChange"
              >
                <a-option
                  v-for="m in publishedMetricOptions"
                  :key="m.metric_code"
                  :value="m.metric_code"
                  :label="`${m.metric_name} (${m.model_code})`"
                >
                  <span>{{ m.metric_name }}</span>
                  <a-tag size="small" style="margin-left: 6px" bordered>{{ m.model_code }}</a-tag>
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="公共一致性维度（自动求交集，留空则查总计）">
              <a-select
                v-model="drillForm.conformedDims"
                multiple
                allow-clear
                :loading="commonDimsLoading"
                placeholder="先选指标以自动发现公共维度"
              >
                <a-option
                  v-for="cd in commonDimsState.commonDimensions"
                  :key="cd.conformedCode"
                  :value="cd.conformedCode"
                  :label="`${cd.conformedName} (${cd.conformedCode})`"
                >
                  <span>{{ cd.conformedName }}</span>
                  <span style="font-size: 11px; color: var(--dmp-text-secondary); margin-left: 6px">
                    {{ cd.conformedCode }}
                  </span>
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <div v-if="commonDimsState.models.length" style="margin-bottom: 10px; display: flex; align-items: center; gap: 6px; flex-wrap: wrap">
          <span style="font-size: 12px; color: var(--dmp-text-secondary)">涉及模型：</span>
          <a-tag v-for="m in commonDimsState.models" :key="m.modelCode" size="small" color="arcoblue" bordered>
            {{ m.modelName }} ({{ m.metrics.join(', ') }})
          </a-tag>
          <a-tag v-if="commonDimsState.crossModel" size="small" color="purple" bordered>跨模型 Drill-Across</a-tag>
          <span style="font-size: 12px; color: var(--dmp-text-secondary)">{{ commonDimsState.message }}</span>
        </div>

        <a-row :gutter="12">
          <a-col :span="5">
            <a-form-item label="开始日期（可选）">
              <a-input v-model="drillForm.startDate" placeholder="YYYY-MM-DD" allow-clear />
            </a-form-item>
          </a-col>
          <a-col :span="5">
            <a-form-item label="结束日期（可选）">
              <a-input v-model="drillForm.endDate" placeholder="YYYY-MM-DD" allow-clear />
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="时间粒度">
              <a-select v-model="drillForm.timeGranularity" allow-clear placeholder="默认">
                <a-option value="day">按日</a-option>
                <a-option value="week">按周</a-option>
                <a-option value="month">按月</a-option>
                <a-option value="quarter">按季</a-option>
                <a-option value="year">按年</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="5">
            <a-form-item label="公共维度过滤（可选）">
              <a-select v-model="drillForm.filterDim" allow-clear placeholder="选择过滤维度">
                <a-option v-for="cd in commonDimsState.commonDimensions" :key="cd.conformedCode" :value="cd.conformedCode">
                  {{ cd.conformedName }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="5">
            <a-form-item label="过滤值">
              <a-input v-model="drillForm.filterVal" placeholder="如 华东" allow-clear />
            </a-form-item>
          </a-col>
        </a-row>

        <div style="display: flex; justify-content: flex-end; gap: 8px; margin-bottom: 12px">
          <a-button size="small" :loading="drillLoading" @click="runDrillAcross(true)">预览编译 SQL</a-button>
          <a-button size="small" type="primary" :loading="drillLoading" @click="runDrillAcross(false)">
            执行跨模型联合查询
          </a-button>
        </div>
      </a-form>

      <a-alert v-if="drillResult.error" type="error" style="margin-bottom: 12px">
        {{ drillResult.error }}
      </a-alert>

      <a-alert v-else-if="drillResult.ran" type="success" style="margin-bottom: 12px">
        {{ drillResult.dryRun ? 'SQL 编译预览成功' : `查询成功 · 返回 ${drillResult.rows.length} 行 · 耗时 ${drillResult.durationMs} ms` }}
        · 涉及模型：{{ drillResult.modelsInvolved.join(' ⋈ ') }}
      </a-alert>

      <div v-if="drillResult.compiledSql" style="margin-bottom: 14px">
        <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 6px">
          <span style="font-size: 12.5px; font-weight: 600">Drill-Across 编译 SQL（多 CTE + FULL OUTER JOIN）</span>
          <a-button size="small" @click="copyText(drillResult.compiledSql, '已复制 Drill-Across SQL')">复制 SQL</a-button>
        </div>
        <div class="dmp-code-block" style="font-size: 12px; max-height: 240px; overflow: auto">
          {{ drillResult.compiledSql }}
        </div>
      </div>

      <a-table
        v-if="drillResult.rows.length"
        :data="drillResult.rows"
        :columns="drillResultColumns"
        :pagination="{ pageSize: 15 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
        :scroll="{ x: 'max-content' }"
      />
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

interface ColInfo {
  name: string;
  type: string;
  isDate: boolean;
  inferredType: 'DATE' | 'NUMBER' | 'STRING';
}

interface DimFormItem {
  dimCode: string;
  dimName: string;
  conformedCode: string;
  sqlExpr: string;
  dataType: string;
  folder: string;
  hierarchyText: string;
  granularities: string[];
  description: string;
}

interface PreAggFormItem {
  name: string;
  targetTable: string;
  dims: string[];
  metrics: string[];
  loadingDdl?: boolean;
  loadingRun?: boolean;
  lastResult?: string;
}

type StepKey = 'schema' | 'dims' | 'metrics' | 'preagg';

const STUDIO_STEPS: Array<{ key: StepKey; num: string; title: string; desc: string }> = [
  { key: 'schema', num: '1', title: '表与关联', desc: '选主事实表 · 挂星型/雪花维表' },
  { key: 'dims', num: '2', title: '维度设计', desc: '导入分析字段 · 目录分组与下钻' },
  { key: 'metrics', num: '3', title: '关联指标', desc: '核对已绑原子/派生指标口径' },
  { key: 'preagg', num: '4', title: '预聚合加速', desc: '可选 DWS 汇总路由与一键物化' },
];

const DIM_FOLDER_PRESETS = ['时间维度', '地理区域', '渠道来源', '商品属性', '用户画像'];

const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();

const viewMode = ref<'list' | 'studio'>('list');
const activeStep = ref<StepKey>('schema');
const selectedSchemaNode = ref<'fact' | number>('fact');

const models = ref<any[]>([]);
const tableAssets = ref<any[]>([]);
const allMetrics = ref<any[]>([]);
const keyword = ref('');
const domainFilter = ref<string | undefined>(undefined);
const loading = ref(false);
const isEdit = ref(false);
const saving = ref(false);
const editingModelHealth = ref<any>(null);

const factColumns = ref<ColInfo[]>([]);
const dimColumnsMap = reactive<Record<string, ColInfo[]>>({});

const importModalVisible = ref(false);
const selectedImportExprs = ref<string[]>([]);
const preAggDdlPreview = ref('');
const preAggWarnings = ref<string[]>([]);
const previewDrawerVisible = ref(false);

const yamlModalVisible = ref(false);
const yamlModelCode = ref('');
const yamlContent = ref('');
const yamlLoading = ref(false);

// 全局一致性维度注册状态
const conformedDims = ref<any[]>([]);
const conformedDrawerVisible = ref(false);
const conformedSaving = ref(false);
const conformedEditing = ref(false);
const conformedForm = reactive({
  conformedCode: '',
  conformedName: '',
  dataType: 'STRING',
  isTimeDim: false,
  standardTable: '',
  standardKeyCol: '',
  domainCode: 'global',
  description: '',
});

// 跨模型 Drill-Across 联合查询状态
const drillAcrossDrawerVisible = ref(false);
const drillLoading = ref(false);
const commonDimsLoading = ref(false);
const drillForm = reactive({
  metricCodes: [] as string[],
  conformedDims: [] as string[],
  startDate: '',
  endDate: '',
  timeGranularity: '' as string | undefined,
  filterDim: '' as string | undefined,
  filterVal: '',
});
const commonDimsState = reactive({
  models: [] as Array<{ modelCode: string; modelName: string; metrics: string[] }>,
  crossModel: false,
  commonDimensions: [] as Array<{ conformedCode: string; conformedName: string; dataType: string; isTimeDim: boolean }>,
  message: '',
});
const drillResult = reactive({
  ran: false,
  dryRun: false,
  error: '',
  durationMs: 0,
  modelsInvolved: [] as string[],
  compiledSql: '',
  rows: [] as any[],
});

const previewState = reactive({
  ran: false,
  loading: false,
  sql: '',
  rows: [] as any[],
  durationMs: 0,
  error: '',
});

const form = reactive({
  modelCode: '',
  modelName: '',
  domainCode: 'trade',
  primaryTableId: 1 as number,
  timeColumn: 'pay_date',
  defaultFilter: '',
  joins: [] as Array<{
    type: string;
    cardinality: string;
    leftAlias: string;
    table: string;
    name: string;
    on: string;
    factKey?: string;
    dimKey?: string;
  }>,
  dimensions: [] as DimFormItem[],
  preAggs: [] as PreAggFormItem[],
});

function isIssueError(iss: any): boolean {
  const lvl = String(iss?.level || iss?.severity || '').toUpperCase();
  return lvl === 'ERROR';
}

const activeJoin = computed(() => {
  if (typeof selectedSchemaNode.value !== 'number') return null;
  return form.joins[selectedSchemaNode.value] || null;
});

const hasFanoutRisk = computed(() =>
  form.joins.some((j) => j.cardinality === '1:N' || j.cardinality === 'M:N')
);

const totalDimsCount = computed(() => models.value.reduce((acc, m) => acc + (m.dimensions?.length || 0), 0));
const domainOptions = computed(() => Array.from(new Set(models.value.map((m) => m.domain_code || 'default'))));

const filteredModels = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return models.value.filter((m) => {
    if (domainFilter.value && (m.domain_code || 'default') !== domainFilter.value) return false;
    if (kw) {
      const hay = `${m.model_code} ${m.model_name} ${m.fact_schema}.${m.fact_table}`.toLowerCase();
      if (!hay.includes(kw)) return false;
    }
    return true;
  });
});

function metricCountFor(modelCode: string) {
  return allMetrics.value.filter((m) => m.model_code === modelCode).length;
}

const boundMetrics = computed(() =>
  form.modelCode ? allMetrics.value.filter((m) => m.model_code === form.modelCode) : []
);

const visibleStudioSteps = computed(() =>
  isEdit.value ? STUDIO_STEPS : STUDIO_STEPS.filter((s) => s.key === 'schema' || s.key === 'dims')
);

function stepBadge(key: StepKey): string {
  if (key === 'schema') return `1+${form.joins.length} 表`;
  if (key === 'dims') return `${form.dimensions.length} 维`;
  if (key === 'metrics') return `${boundMetrics.value.length} 指标`;
  return `${form.preAggs.length} 宽表`;
}

const selectedFactTableLabel = computed(() => {
  const found = tableAssets.value.find((t) => t.id === form.primaryTableId);
  return found ? `${found.schema_name}.${found.table_name}` : '未选择事实表';
});

const sortedFactColumns = computed(() =>
  [...factColumns.value].sort((a, b) => Number(b.isDate) - Number(a.isDate))
);

const modelMetricOptions = computed(() => {
  const matched = allMetrics.value.filter((m) => !form.modelCode || m.model_code === form.modelCode);
  return matched.length ? matched : allMetrics.value;
});

const NON_ADDITIVE_PATTERN = /DISTINCT|\/|\bAVG\s*\(|\bMIN\s*\(|\bMAX\s*\(|\bSTDDEV|\bVARIANCE|\bPERCENTILE|\bMEDIAN|\bQUANTILE|\bAPPROX_/i;
function isMetricNonAdditive(m: any): boolean {
  const formula = String(m?.resolvedFormula || m?.formula_expr || '');
  return NON_ADDITIVE_PATTERN.test(formula);
}

function getLeftAliasOptions(currentIdx: number) {
  const opts: Array<{ value: string; label: string }> = [{ value: 't', label: 't (中心事实表)' }];
  for (let i = 0; i < currentIdx; i++) {
    const prev = form.joins[i];
    const alias = String(prev?.name || '').trim();
    if (alias && alias !== 't' && !opts.some((o) => o.value === alias)) {
      opts.push({ value: alias, label: `${alias} (雪花上级)` });
    }
  }
  return opts;
}

function getLeftAliasColumns(leftAlias: string): ColInfo[] {
  const alias = String(leftAlias || 't').trim();
  if (!alias || alias === 't') return factColumns.value;
  const parent = form.joins.find((j) => String(j.name || '').trim() === alias);
  return parent && parent.table ? dimColumnsMap[parent.table] || [] : [];
}

const allExprOptions = computed(() => {
  const opts: Array<{ expr: string; type: string }> = [];
  for (const c of factColumns.value) opts.push({ expr: `t.${c.name}`, type: c.type });
  for (const j of form.joins) {
    const alias = j.name || 'dim';
    for (const c of dimColumnsMap[j.table] || []) {
      opts.push({ expr: `${alias}.${c.name}`, type: c.type });
    }
  }
  return opts;
});

const existingDimExprs = computed(() => new Set(form.dimensions.map((d) => d.sqlExpr.trim())));

const importableFieldGroups = computed(() => {
  const groups: Array<{ groupName: string; fields: Array<{ col: string; expr: string; inferredType: 'DATE' | 'NUMBER' | 'STRING' }> }> = [];
  if (factColumns.value.length) {
    groups.push({
      groupName: `中心事实表 · ${selectedFactTableLabel.value} (t)`,
      fields: factColumns.value.map((c) => ({ col: c.name, expr: `t.${c.name}`, inferredType: c.inferredType })),
    });
  }
  for (const j of form.joins) {
    const cols = dimColumnsMap[j.table] || [];
    if (cols.length) {
      const alias = j.name || 'dim';
      groups.push({
        groupName: `关联维表 · ${j.table} (${alias})`,
        fields: cols.map((c) => ({ col: c.name, expr: `${alias}.${c.name}`, inferredType: c.inferredType })),
      });
    }
  }
  return groups;
});

const erLayout = computed(() => {
  const aliasDepth = new Map<string, number>([['t', 0]]);
  const depths = form.joins.map((j) => {
    const parent = String(j.leftAlias || 't').trim() || 't';
    const pDepth = aliasDepth.has(parent) ? aliasDepth.get(parent)! : 0;
    const d = Math.min(2, pDepth + 1);
    if (j.name?.trim()) aliasDepth.set(j.name.trim(), d);
    return d;
  });
  const maxDepth = depths.reduce((m, d) => Math.max(m, d), 0);
  const isSnowflake = maxDepth >= 2;
  const nodeW = isSnowflake ? 206 : 236;
  const factX = isSnowflake ? 24 : 36;
  const colX: Record<number, number> = isSnowflake ? { 1: 316, 2: 608 } : { 1: 568, 2: 568 };

  const byDepth: Record<number, number[]> = { 1: [], 2: [] };
  depths.forEach((d, idx) => byDepth[d >= 2 ? 2 : 1].push(idx));
  const maxRows = Math.max(1, byDepth[1].length, byDepth[2].length);
  const svgHeight = Math.max(146, maxRows * 76 + 32);
  const factY = Math.round((svgHeight - 72) / 2);

  const posMap = new Map<string, { rightX: number; centerY: number }>([
    ['t', { rightX: factX + nodeW, centerY: factY + 36 }],
  ]);
  const nodeCoords: Array<{ x: number; y: number; depth: number }> = new Array(form.joins.length);
  for (const colKey of [1, 2]) {
    const idxs = byDepth[colKey];
    const totalH = idxs.length * 74 - 12;
    const startY = Math.max(14, Math.round((svgHeight - totalH) / 2));
    idxs.forEach((jIdx, slot) => {
      const x = colX[colKey];
      const y = startY + slot * 74;
      nodeCoords[jIdx] = { x, y, depth: colKey };
      const alias = String(form.joins[jIdx]?.name || '').trim();
      if (alias) posMap.set(alias, { rightX: x + nodeW, centerY: y + 31 });
    });
  }

  const nodes = form.joins.map((j, idx) => {
    const { x, y, depth } = nodeCoords[idx];
    const parentKey = String(j.leftAlias || 't').trim() || 't';
    const parentPos = posMap.get(parentKey) || posMap.get('t')!;
    const fx = parentPos.rightX;
    const fy = parentPos.centerY;
    const dx = x;
    const dy = y + 31;
    const ctrl = Math.max(28, Math.round((dx - fx) * 0.45));
    const card = j.cardinality || 'N:1';
    const isDanger = card === 'M:N';
    const isWarn = card === '1:N';
    const isFanoutRisk = isDanger || isWarn;
    const edgeColor = isDanger
      ? '#dc2626'
      : isWarn
        ? '#d97706'
        : selectedSchemaNode.value === idx
          ? '#2563eb'
          : depth >= 2
            ? '#0f766e'
            : '#94a3b8';
    const textColor = isDanger
      ? '#dc2626'
      : isWarn
        ? '#b45309'
        : selectedSchemaNode.value === idx
          ? '#2563eb'
          : depth >= 2
            ? '#0f766e'
            : 'var(--dmp-text-secondary)';
    const markerEnd = isDanger
      ? 'url(#er-arrow-danger)'
      : isWarn
        ? 'url(#er-arrow-warn)'
        : 'url(#er-arrow)';
    return {
      ...j,
      alias: j.name,
      cardinality: card,
      depth,
      isFanoutRisk,
      edgeColor,
      textColor,
      markerEnd,
      x,
      y,
      edgePath: `M ${fx} ${fy} C ${fx + ctrl} ${fy}, ${dx - ctrl} ${dy}, ${dx} ${dy}`,
      labelX: Math.round((fx + dx) / 2),
      labelY: Math.round((fy + dy) / 2),
      labelHalfW: isSnowflake ? 44 : 62,
      joinLabel: `${j.type || 'LEFT'} · ${card}${isFanoutRisk ? ' ⚠' : ''}`,
    };
  });

  return { svgHeight, factX, factY, nodeW, maxDepth, nodes };
});

const previewColumns = computed(() =>
  previewState.rows.length ? Object.keys(previewState.rows[0]).map((k) => ({ title: k, dataIndex: k })) : []
);

const publishedMetricOptions = computed(() =>
  allMetrics.value.filter((m) => !m.status || m.status === 'published')
);

const drillResultColumns = computed(() =>
  drillResult.rows.length ? Object.keys(drillResult.rows[0]).map((k) => ({ title: k, dataIndex: k })) : []
);

function truncate(s: string, max: number) {
  return s && s.length > max ? s.slice(0, max - 1) + '…' : s;
}

function normalizeCol(raw: any): ColInfo {
  const name = String(raw.column_name || raw.COLUMN_NAME || raw.columnName || '');
  const type = String(raw.data_type || raw.DATA_TYPE || raw.dataType || 'VARCHAR').toUpperCase();
  const isDate = type.includes('DATE') || type.includes('TIME');
  const isNum = type.includes('INT') || type.includes('DEC') || type.includes('NUM') || type.includes('DOUBLE') || type.includes('FLOAT');
  return { name, type, isDate, inferredType: isDate ? 'DATE' : isNum ? 'NUMBER' : 'STRING' };
}

async function fetchColsForTable(fullTable: string, tableId?: number): Promise<ColInfo[]> {
  if (!fullTable || fullTable === '未选择事实表') return [];
  try {
    const res = await dmpApi.introspectColumns('ds_local_duckdb', fullTable);
    if (res.items?.length) return res.items.map(normalizeCol).filter((c) => c.name);
  } catch {
    // fallback
  }
  if (tableId) {
    try {
      const res = await dmpApi.listColumns(tableId);
      if (res.items?.length) return res.items.map(normalizeCol).filter((c) => c.name);
    } catch {
      // ignore
    }
  }
  return [];
}

async function onFactTableChange() {
  const found = tableAssets.value.find((t) => t.id === form.primaryTableId);
  if (!found) {
    factColumns.value = [];
    return;
  }
  factColumns.value = await fetchColsForTable(`${found.schema_name}.${found.table_name}`, found.id);
  if (!form.timeColumn || !factColumns.value.some((c) => c.name === form.timeColumn)) {
    const dateCol = factColumns.value.find((c) => c.isDate);
    if (dateCol) form.timeColumn = dateCol.name;
  }
  if (!isEdit.value && !form.modelCode.trim()) {
    form.modelCode = `sm_${String(found.table_name || 'model').replace(/^(dwd_|dws_|ods_)/, '')}`;
  }
  if (!isEdit.value && !form.modelName.trim()) {
    form.modelName = found.cn_name ? `${found.cn_name}语义模型` : `${found.table_name} 模型`;
  }
}

async function onJoinTableChange(j: any) {
  if (!j.table) return;
  const tbAsset = tableAssets.value.find((t) => `${t.schema_name}.${t.table_name}` === j.table);
  dimColumnsMap[j.table] = await fetchColsForTable(j.table, tbAsset?.id);
  if (!j.name || j.name.startsWith('d_dim_')) {
    const short = j.table.includes('.') ? j.table.split('.')[1] : j.table;
    j.name = short.startsWith('dim_') ? `d_${short.slice(4)}` : `d_${short}`;
  }
  const leftCols = getLeftAliasColumns(j.leftAlias);
  const commonKey = leftCols.find((fc) =>
    (dimColumnsMap[j.table] || []).some((dc) => dc.name.toLowerCase() === fc.name.toLowerCase())
  );
  if (commonKey && !j.on) {
    j.factKey = commonKey.name;
    j.dimKey = commonKey.name;
    syncJoinOn(j);
  }
}

function onLeftAliasChange(j: any) {
  const cols = getLeftAliasColumns(j.leftAlias);
  if (j.factKey && !cols.some((c) => c.name === j.factKey)) {
    j.factKey = '';
  }
  syncJoinOn(j);
}

function syncJoinOn(j: any) {
  if (j.factKey && j.dimKey) {
    j.on = `${j.leftAlias || 't'}.${j.factKey} = ${j.name || 'dim'}.${j.dimKey}`;
  }
}

function parseJoinKeys(j: any) {
  const m = String(j.on || '').match(/([a-zA-Z_][a-zA-Z0-9_]*)\.([a-zA-Z0-9_]+)\s*=\s*[a-zA-Z0-9_]+\.([a-zA-Z0-9_]+)/i);
  if (m) {
    if (!j.leftAlias) j.leftAlias = m[1];
    j.factKey = m[2];
    j.dimKey = m[3];
  }
  if (!j.leftAlias) j.leftAlias = 't';
}

async function loadConformedDims() {
  try {
    const res = await dmpApi.listConformedDimensions();
    conformedDims.value = res.items || [];
  } catch {
    conformedDims.value = [];
  }
}

async function loadAll() {
  loading.value = true;
  try {
    const [m, t, mt, cd] = await Promise.all([
      dmpApi.listDataModels(),
      dmpApi.listTables(),
      dmpApi.listAdminMetrics().catch(() => dmpApi.listMetrics()),
      dmpApi.listConformedDimensions().catch(() => ({ items: [] })),
    ]);
    models.value = m.items || [];
    tableAssets.value = t.items || [];
    allMetrics.value = mt.items || [];
    conformedDims.value = cd.items || [];
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    loading.value = false;
  }
}

function openConformedDrawer() {
  resetConformedForm();
  conformedDrawerVisible.value = true;
  loadConformedDims();
}

function resetConformedForm() {
  conformedEditing.value = false;
  conformedForm.conformedCode = '';
  conformedForm.conformedName = '';
  conformedForm.dataType = 'STRING';
  conformedForm.isTimeDim = false;
  conformedForm.standardTable = '';
  conformedForm.standardKeyCol = '';
  conformedForm.domainCode = 'global';
  conformedForm.description = '';
}

function editConformedDim(record: any) {
  conformedEditing.value = true;
  conformedForm.conformedCode = record.conformed_code || '';
  conformedForm.conformedName = record.conformed_name || '';
  conformedForm.dataType = record.data_type || 'STRING';
  conformedForm.isTimeDim = Boolean(record.is_time_dim);
  conformedForm.standardTable = record.standard_table || '';
  conformedForm.standardKeyCol = record.standard_key_col || '';
  conformedForm.domainCode = record.domain_code || 'global';
  conformedForm.description = record.description || '';
}

async function saveConformedDim() {
  if (!conformedForm.conformedCode.trim() || !conformedForm.conformedName.trim()) {
    Message.warning('请填写一致性维度编码和中文名称');
    return;
  }
  conformedSaving.value = true;
  try {
    await dmpApi.saveConformedDimension({
      conformedCode: conformedForm.conformedCode.trim(),
      conformedName: conformedForm.conformedName.trim(),
      dataType: conformedForm.dataType,
      isTimeDim: conformedForm.isTimeDim || conformedForm.dataType === 'DATE',
      standardTable: conformedForm.standardTable.trim(),
      standardKeyCol: conformedForm.standardKeyCol.trim(),
      domainCode: conformedForm.domainCode.trim() || 'global',
      description: conformedForm.description.trim(),
    });
    Message.success(conformedEditing.value ? '已更新一致性维度' : '已注册一致性维度');
    resetConformedForm();
    await loadConformedDims();
  } catch (e: any) {
    Message.error(e.message || '保存一致性维度失败');
  } finally {
    conformedSaving.value = false;
  }
}

async function deleteConformedDim(code: string) {
  try {
    await dmpApi.deleteConformedDimension(code);
    Message.success(`已删除一致性维度 ${code}`);
    await loadConformedDims();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

function openDrillAcrossDrawer() {
  drillAcrossDrawerVisible.value = true;
  if (!drillForm.metricCodes.length && publishedMetricOptions.value.length) {
    drillForm.metricCodes = publishedMetricOptions.value.slice(0, 2).map((m) => m.metric_code);
    onDrillMetricsChange();
  }
}

async function onDrillMetricsChange() {
  commonDimsState.models = [];
  commonDimsState.crossModel = false;
  commonDimsState.commonDimensions = [];
  commonDimsState.message = '';
  if (!drillForm.metricCodes.length) {
    drillForm.conformedDims = [];
    return;
  }
  commonDimsLoading.value = true;
  try {
    const res = await dmpApi.getCommonConformedDimensions(drillForm.metricCodes);
    commonDimsState.models = res.models || [];
    commonDimsState.crossModel = Boolean(res.crossModel);
    commonDimsState.commonDimensions = res.commonDimensions || [];
    commonDimsState.message = res.message || '';
    const validCodes = new Set(commonDimsState.commonDimensions.map((d) => d.conformedCode));
    drillForm.conformedDims = drillForm.conformedDims.filter((c) => validCodes.has(c));
    if (!drillForm.conformedDims.length && commonDimsState.commonDimensions.length) {
      const nonTime = commonDimsState.commonDimensions.find((d) => !d.isTimeDim);
      drillForm.conformedDims = [nonTime ? nonTime.conformedCode : commonDimsState.commonDimensions[0].conformedCode];
    }
  } catch (e: any) {
    Message.error(e.message || '查询公共一致性维度失败');
  } finally {
    commonDimsLoading.value = false;
  }
}

async function runDrillAcross(dryRun: boolean) {
  if (!drillForm.metricCodes.length) {
    Message.warning('请至少选择一个指标');
    return;
  }
  drillLoading.value = true;
  drillResult.error = '';
  drillResult.ran = false;
  try {
    const filters: Record<string, string> = {};
    if (drillForm.filterDim && drillForm.filterVal.trim()) {
      filters[drillForm.filterDim] = drillForm.filterVal.trim();
    }
    const res = await dmpApi.queryDrillAcross({
      metricCodes: drillForm.metricCodes,
      conformedDims: drillForm.conformedDims,
      startDate: drillForm.startDate.trim() || undefined,
      endDate: drillForm.endDate.trim() || undefined,
      timeGranularity: drillForm.timeGranularity || undefined,
      filters: Object.keys(filters).length ? filters : undefined,
      limit: 500,
      dryRun,
    });
    drillResult.ran = true;
    drillResult.dryRun = dryRun;
    drillResult.durationMs = res.meta?.durationMs || 0;
    drillResult.modelsInvolved = res.meta?.modelsInvolved || [];
    drillResult.compiledSql = res.meta?.compiledSql || '';
    drillResult.rows = res.rows || [];
  } catch (e: any) {
    drillResult.error = e.message || '跨模型联合查询失败';
    Message.error(drillResult.error);
  } finally {
    drillLoading.value = false;
  }
}

async function openBuilder(record: any | null, asClone = false) {
  previewState.ran = false;
  previewState.error = '';
  previewState.rows = [];
  previewState.sql = '';
  preAggDdlPreview.value = '';
  preAggWarnings.value = [];
  editingModelHealth.value = record && !asClone ? record.health || null : null;
  activeStep.value = 'schema';
  selectedSchemaNode.value = 'fact';

  if (record) {
    isEdit.value = !asClone;
    form.modelCode = asClone ? `${record.model_code}_copy` : record.model_code;
    form.modelName = asClone ? `${record.model_name} (副本)` : record.model_name;
    form.domainCode = record.domain_code || 'trade';
    form.primaryTableId = record.primary_table_id;
    form.timeColumn = record.time_column || 'pay_date';
    form.defaultFilter = record.default_filter || '';
    form.joins = (record.joins || []).map((j: any) => {
      const item = {
        type: j.type || 'LEFT',
        cardinality: j.cardinality || 'N:1',
        leftAlias: j.leftAlias || '',
        table: j.table || '',
        name: j.name || '',
        on: j.on || '',
        factKey: '',
        dimKey: '',
      };
      parseJoinKeys(item);
      return item;
    });
    form.dimensions = (record.dimensions || []).map((d: any) => ({
      dimCode: d.dim_code,
      dimName: d.dim_name,
      conformedCode: d.conformed_code || '',
      sqlExpr: d.sql_expr,
      dataType: d.data_type || 'STRING',
      folder: d.folder || '',
      hierarchyText: Array.isArray(d.hierarchy) ? d.hierarchy.join(', ') : '',
      granularities:
        Array.isArray(d.granularitiesList) && d.granularitiesList.length
          ? [...d.granularitiesList]
          : d.data_type === 'DATE'
            ? ['day', 'week', 'month']
            : [],
      description: d.description || '',
    }));
    form.preAggs = (record.preAggs || []).map((p: any) => ({
      name: p.name || p.targetTable,
      targetTable: p.targetTable || '',
      dims: Array.isArray(p.dimensions) ? [...p.dimensions] : [],
      metrics: Array.isArray(p.metrics) ? [...p.metrics] : [],
    }));
  } else {
    isEdit.value = false;
    form.modelCode = '';
    form.modelName = '';
    form.domainCode = 'trade';
    form.primaryTableId = tableAssets.value[0]?.id || 1;
    form.timeColumn = '';
    form.defaultFilter = '';
    form.joins = [];
    form.dimensions = [];
    form.preAggs = [];
  }

  viewMode.value = 'studio';
  await onFactTableChange();
  await Promise.all(
    form.joins.map(async (j) => {
      if (j.table) {
        const tbAsset = tableAssets.value.find((t) => `${t.schema_name}.${t.table_name}` === j.table);
        dimColumnsMap[j.table] = await fetchColsForTable(j.table, tbAsset?.id);
      }
    })
  );
}

function backToList() {
  viewMode.value = 'list';
}

function cloneModel(record: any) {
  openBuilder(record, true);
}

function addJoinAndSelect() {
  form.joins.push({
    type: 'LEFT',
    cardinality: 'N:1',
    leftAlias: 't',
    table: '',
    name: `d_dim_${form.joins.length + 1}`,
    on: '',
    factKey: '',
    dimKey: '',
  });
  selectedSchemaNode.value = form.joins.length - 1;
}

function removeJoin(idx: number) {
  form.joins.splice(idx, 1);
  if (form.joins.length === 0) {
    selectedSchemaNode.value = 'fact';
  } else if (typeof selectedSchemaNode.value === 'number' && selectedSchemaNode.value >= form.joins.length) {
    selectedSchemaNode.value = form.joins.length - 1;
  }
}

function addDim() {
  form.dimensions.push({
    dimCode: '',
    dimName: '',
    conformedCode: '',
    sqlExpr: '',
    dataType: 'STRING',
    folder: '',
    hierarchyText: '',
    granularities: [],
    description: '',
  });
}

function addPreAgg() {
  form.preAggs.push({ name: `pre_agg_${form.preAggs.length + 1}`, targetTable: '', dims: [], metrics: [] });
}

function openImportDimsModal() {
  if (!importableFieldGroups.value.length) {
    Message.warning('当前事实表/维表未探测到可用字段');
    return;
  }
  selectedImportExprs.value = [];
  importModalVisible.value = true;
}

function confirmImportDims() {
  const flatFields = importableFieldGroups.value.flatMap((g) => g.fields);
  let added = 0;
  for (const expr of selectedImportExprs.value) {
    if (existingDimExprs.value.has(expr)) continue;
    const found = flatFields.find((f) => f.expr === expr);
    if (!found) continue;
    form.dimensions.push({
      dimCode: found.col,
      dimName: found.col,
      conformedCode: '',
      sqlExpr: found.expr,
      dataType: found.inferredType,
      folder: found.inferredType === 'DATE' ? '时间维度' : '',
      hierarchyText: '',
      granularities: found.inferredType === 'DATE' ? ['day', 'week', 'month'] : [],
      description: '',
    });
    added++;
  }
  importModalVisible.value = false;
  if (added > 0) Message.success(`已导入 ${added} 个分析维度`);
}

async function runPreAggMaterialize(p: PreAggFormItem, dryRun: boolean) {
  if (!form.modelCode.trim() || !isEdit.value) {
    Message.warning('请先保存并发布模型后再执行 DWS 物化');
    return;
  }
  if (!p.targetTable.trim()) {
    Message.warning('请填写或选择目标 DWS 预聚合表名');
    return;
  }
  if (dryRun) p.loadingDdl = true;
  else p.loadingRun = true;
  preAggWarnings.value = [];

  try {
    const res = await dmpApi.materializePreAgg(form.modelCode.trim(), {
      targetTable: p.targetTable.trim(),
      dimensions: p.dims,
      metrics: p.metrics,
      dryRun,
    });
    preAggDdlPreview.value = res.sql;
    if (Array.isArray(res.warnings) && res.warnings.length) {
      preAggWarnings.value = res.warnings;
      Message.warning(`检测到 ${res.warnings.length} 项非可加指标提示，查询时将自动跳过预聚合回源计算`);
    }
    if (!dryRun) {
      p.lastResult = `已物化 ${res.targetTable} · 写入 ${res.rowCount} 行 · 耗时 ${res.durationMs}ms`;
      Message.success(p.lastResult);
    } else if (!preAggWarnings.value.length) {
      Message.info('已生成 DWS 预聚合 DDL，可在下方预览');
    }
  } catch (e: any) {
    Message.error(e.message || '预聚合物化失败');
  } finally {
    p.loadingDdl = false;
    p.loadingRun = false;
  }
}

async function openYamlModal(code: string) {
  yamlModelCode.value = code;
  yamlContent.value = '';
  yamlModalVisible.value = true;
  yamlLoading.value = true;
  try {
    const res = await dmpApi.exportModelYaml(code);
    yamlContent.value = res.yaml;
  } catch (e: any) {
    yamlContent.value = `# 导出失败: ${e.message}`;
  } finally {
    yamlLoading.value = false;
  }
}

async function copyText(text: string, msg: string) {
  await navigator.clipboard.writeText(text);
  Message.success(msg);
}

function downloadYaml() {
  if (!yamlContent.value) return;
  const blob = new Blob([yamlContent.value], { type: 'text/yaml;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${yamlModelCode.value || 'model'}.yaml`;
  a.click();
  URL.revokeObjectURL(url);
}

function buildPreviewSql(): string {
  const fact = selectedFactTableLabel.value;
  if (!fact || fact === '未选择事实表') {
    throw new Error('请先选择中心事实表');
  }
  const validDims = form.dimensions.filter((d) => d.dimCode.trim() && d.sqlExpr.trim());
  const selectClause = validDims.length
    ? validDims.map((d) => `${d.sqlExpr.trim()} AS ${d.dimCode.trim()}`).join(',\n       ')
    : 't.*';
  const joinClauses = form.joins
    .filter((j) => j.table && j.on)
    .map((j) => `${j.type || 'LEFT'} JOIN ${j.table} ${j.name || 'dim'} ON ${j.on}`)
    .join('\n');
  const defaultFilterClause = form.defaultFilter.trim() ? `\nWHERE (${form.defaultFilter.trim()})` : '';
  return `SELECT ${selectClause}\nFROM ${fact} t${joinClauses ? '\n' + joinClauses : ''}${defaultFilterClause}\nLIMIT 10`;
}

async function openPreviewAndRun() {
  previewDrawerVisible.value = true;
  await validateAndPreview();
}

async function validateAndPreview() {
  previewState.loading = true;
  previewState.ran = true;
  previewState.error = '';
  previewState.rows = [];
  const t0 = performance.now();
  try {
    const sql = buildPreviewSql();
    previewState.sql = sql;
    const res = await dmpApi.queryDatasource('ds_local_duckdb', sql);
    previewState.rows = res.rows || [];
    previewState.durationMs = Math.round(performance.now() - t0);
    Message.success(`模型校验通过，返回 ${previewState.rows.length} 行宽表样本`);
  } catch (e: any) {
    previewState.error = e.message || 'SQL 执行失败';
    Message.error(previewState.error);
  } finally {
    previewState.loading = false;
  }
}

async function submitModel() {
  if (!form.modelCode.trim() || !form.modelName.trim()) {
    Message.warning('请先在第 1 步填写模型名称和模型编码');
    activeStep.value = 'schema';
    selectedSchemaNode.value = 'fact';
    return;
  }
  saving.value = true;
  try {
    const payload = {
      modelCode: form.modelCode.trim(),
      modelName: form.modelName.trim(),
      domainCode: form.domainCode.trim() || 'trade',
      primaryTableId: form.primaryTableId,
      timeColumn: form.timeColumn,
      defaultFilter: form.defaultFilter.trim(),
      joins: form.joins
        .filter((j) => j.table && j.on)
        .map((j) => ({
          type: j.type,
          cardinality: j.cardinality || 'N:1',
          leftAlias: j.leftAlias || 't',
          table: j.table,
          name: j.name,
          on: j.on,
        })),
      dimensions: form.dimensions
        .filter((d) => d.dimCode.trim() && d.sqlExpr.trim())
        .map((d) => ({
          dimCode: d.dimCode.trim(),
          dimName: d.dimName.trim() || d.dimCode.trim(),
          conformedCode: (d.conformedCode || '').trim(),
          sqlExpr: d.sqlExpr.trim(),
          dataType: d.dataType,
          folder: (d.folder || '').trim(),
          isTimeDim: d.dataType === 'DATE',
          hierarchy: d.hierarchyText
            .split(/[,，>]/)
            .map((s) => s.trim())
            .filter(Boolean),
          granularities: d.dataType === 'DATE' ? d.granularities : [],
          description: d.description.trim(),
        })),
      preAggs: form.preAggs
        .filter((p) => p.targetTable)
        .map((p) => ({
          name: p.name || p.targetTable,
          targetTable: p.targetTable,
          dimensions: p.dims,
          metrics: p.metrics,
        })),
    };
    const wasNew = !isEdit.value;
    const saved = await dmpApi.saveDataModel(payload);
    isEdit.value = true;
    editingModelHealth.value = saved?.health || editingModelHealth.value;
    Message.success(
      wasNew
        ? '语义模型已创建并发布，已解锁「关联指标」与「预聚合加速」'
        : '语义模型已保存并发布生效'
    );
    await loadAll();
    const fresh = models.value.find((m) => m.model_code === form.modelCode.trim());
    if (fresh?.health) editingModelHealth.value = fresh.health;
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    saving.value = false;
  }
}

async function removeModel(code: string) {
  try {
    await dmpApi.deleteDataModel(code);
    Message.success(`已删除模型 ${code}`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

function confirmRemoveModel(record: any) {
  Modal.warning({
    title: `确认删除数据模型 · ${record.model_code}`,
    content: `删除后模型「${record.model_name}」的维度与预聚合定义将不可恢复。`,
    hideCancel: false,
    okText: '确认删除',
    cancelText: '取消',
    okButtonProps: { status: 'danger' },
    onOk: () => removeModel(record.model_code),
  });
}

onMounted(loadAll);
</script>

<style scoped>
.dm-list-card {
  padding: 16px 18px;
}
.dm-list-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 14px;
}
.dm-toolbar-left {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
}
.dm-toolbar-meta {
  font-size: 12px;
  color: var(--dmp-text-muted);
  font-variant-numeric: tabular-nums;
}
.dm-model-cell {
  min-width: 0;
}
.dm-model-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.model-name-link {
  font-weight: 600;
  font-size: 13.5px;
  color: var(--dmp-text);
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.model-name-link:hover {
  color: var(--dmp-accent);
}
.dm-model-code {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11.5px;
  color: var(--dmp-text-muted);
  margin-top: 2px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dm-domain-pill {
  flex-shrink: 0;
  font-size: 11px;
  line-height: 18px;
  padding: 0 6px;
  border-radius: 4px;
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
}
.dm-filter-pill {
  flex-shrink: 0;
  font-size: 11px;
  line-height: 18px;
  padding: 0 5px;
  border-radius: 4px;
  background: var(--dmp-accent-soft);
  color: var(--dmp-accent);
}
.dm-fact-table {
  display: block;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
  color: var(--dmp-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dm-stat-cell {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  font-variant-numeric: tabular-nums;
  white-space: nowrap;
}
.dm-stat-strong {
  color: var(--dmp-text);
  font-weight: 500;
}
.dm-stat-accent {
  color: var(--dmp-accent);
  font-weight: 500;
}
.dm-stat-muted {
  color: var(--dmp-text-muted);
}
.dm-stat-sep {
  color: var(--dmp-border);
}
.dm-warn-pill {
  font-size: 11px;
  line-height: 16px;
  padding: 0 5px;
  border-radius: 4px;
  background: rgba(255, 125, 0, 0.1);
  color: #d96b00;
}
.dm-health-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-variant-numeric: tabular-nums;
  color: var(--dmp-text);
}
.dm-health-badge.is-clickable {
  cursor: pointer;
}
.dm-health-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}
.dm-health-dot.is-ok {
  background: #00b42a;
}
.dm-health-dot.is-warn {
  background: #ff7d00;
}
.dm-health-dot.is-error {
  background: #f53f3f;
}
.dm-row-actions {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  gap: 2px;
}
.dm-more-btn {
  color: var(--dmp-text-secondary);
}

.studio-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.studio-topbar {
  position: sticky;
  top: 0;
  z-index: 20;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 16px;
}

.studio-topbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.studio-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.studio-title {
  font-size: 15px;
  font-weight: 700;
  color: var(--dmp-text);
}

.studio-code {
  font-size: 12px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
}

.studio-steps {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  padding: 10px 12px;
}
.studio-steps.is-create-mode {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}
.create-step-hint {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}

.studio-step-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  cursor: pointer;
  text-align: left;
  transition: all 0.15s ease;
}

.studio-step-item:hover {
  border-color: var(--dmp-accent);
}

.studio-step-item.is-active {
  border-color: var(--dmp-accent);
  background: rgba(37, 99, 235, 0.06);
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.1);
}

.studio-step-num {
  width: 24px;
  height: 24px;
  border-radius: 50%;
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
  font-weight: 700;
  background: var(--dmp-border);
  color: var(--dmp-text-secondary);
}

.studio-step-item.is-active .studio-step-num {
  background: var(--dmp-accent);
  color: #fff;
}

.studio-step-text {
  min-width: 0;
  flex: 1;
}

.studio-step-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--dmp-text);
}

.studio-step-desc {
  margin-top: 2px;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.studio-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.er-canvas-card {
  padding: 0;
  overflow: hidden;
}

.er-canvas-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 16px;
  border-bottom: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}

.er-svg {
  width: 100%;
  display: block;
  background: var(--dmp-surface-subtle);
}

.schema-split {
  display: grid;
  grid-template-columns: 260px minmax(0, 1fr);
  gap: 12px;
  align-items: start;
}

.schema-node-list {
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.schema-list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--dmp-text);
  padding-bottom: 4px;
  border-bottom: 1px solid var(--dmp-border);
}

.schema-node-item {
  padding: 9px 10px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  cursor: pointer;
  transition: all 0.15s ease;
}

.schema-node-item:hover {
  border-color: var(--dmp-accent);
}

.schema-node-item.is-selected {
  border-color: var(--dmp-accent);
  background: rgba(37, 99, 235, 0.06);
  box-shadow: 0 0 0 2px rgba(37, 99, 235, 0.1);
}

.schema-node-item.is-fanout {
  border-color: rgba(217, 119, 6, 0.5);
}

.schema-node-row {
  display: flex;
  align-items: center;
  gap: 6px;
}

.schema-node-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--dmp-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.schema-node-sub {
  margin-top: 4px;
  font-size: 11px;
  color: var(--dmp-text-secondary);
}

.schema-editor-card {
  padding: 16px;
}

.editor-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.editor-card-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
}

.editor-card-sub {
  margin-top: 2px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}

.preagg-card {
  margin-bottom: 10px;
  padding: 12px 14px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}

.preagg-card-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding-top: 8px;
  border-top: 1px dashed var(--dmp-border);
}

.step-footer-nav {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 12px;
  margin-top: 4px;
  border-top: 1px solid var(--dmp-border);
}

.preview-box {
  margin-top: 12px;
  padding: 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}

.import-list {
  max-height: 360px;
  overflow-y: auto;
  padding-right: 4px;
}

.import-group-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  padding: 4px 0 6px;
  border-bottom: 1px dashed var(--dmp-border);
  margin-bottom: 8px;
}

.health-popover-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-width: 340px;
}

.health-popover-item {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  font-size: 12px;
  line-height: 1.45;
}

@media (max-width: 1100px) {
  .studio-steps {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .schema-split {
    grid-template-columns: 1fr;
  }
}
</style>
