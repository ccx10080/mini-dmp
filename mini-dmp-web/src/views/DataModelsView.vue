<template>
  <div>
    <!-- 顶部建模概览 KPI -->
    <a-row :gutter="14" style="margin-bottom: 16px">
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">星型数据模型</div>
            <div class="dmp-kpi-value">{{ models.length }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(22, 93, 255, 0.1); color: #165dff">
            <icon-relation />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">已定义分析维度</div>
            <div class="dmp-kpi-value">{{ totalDimsCount }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(15, 198, 194, 0.12); color: #0fc6c2">
            <icon-layers />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">关联指标总数</div>
            <div class="dmp-kpi-value">{{ allMetrics.length }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(114, 46, 209, 0.1); color: #722ed1">
            <icon-bar-chart />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">开启 DWS 预聚合加速</div>
            <div class="dmp-kpi-value" style="color: #00b42a">{{ preAggModelCount }} / {{ models.length }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(0, 180, 42, 0.1); color: #00b42a">
            <icon-thunderbolt />
          </div>
        </div>
      </a-col>
    </a-row>

    <!-- 模型列表主卡片 -->
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px; flex-wrap: wrap; gap: 10px">
        <a-space wrap>
          <a-input-search
            v-model="keyword"
            size="small"
            placeholder="搜索模型编码、名称或事实表..."
            style="width: 240px"
            allow-clear
          />
          <a-select v-model="domainFilter" size="small" placeholder="全部业务域" allow-clear style="width: 130px">
            <a-option v-for="dm in domainOptions" :key="dm" :value="dm">{{ dm }}</a-option>
          </a-select>
          <a-button size="small" @click="loadAll">刷新</a-button>
        </a-space>
        <a-button type="primary" size="small" @click="openBuilder(null)">
          <template #icon><icon-plus /></template>
          新建数据模型
        </a-button>
      </div>

      <a-table
        :data="filteredModels"
        :loading="loading"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="数据模型" :width="200">
            <template #cell="{ record }">
              <div style="font-weight: 600; color: var(--dmp-text)">{{ record.model_name }}</div>
              <div style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                <code>{{ record.model_code }}</code>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="业务域" :width="90">
            <template #cell="{ record }">
              <a-tag size="small" color="cyan" bordered>{{ record.domain_code || 'default' }}</a-tag>
            </template>
          </a-table-column>

          <a-table-column title="中心事实表">
            <template #cell="{ record }">
              <a-tag color="arcoblue" bordered size="small">{{ record.fact_schema }}.{{ record.fact_table }}</a-tag>
            </template>
          </a-table-column>

          <a-table-column title="维表 / 维度" :width="120">
            <template #cell="{ record }">
              <span>{{ record.joins?.length || 0 }} 表 · {{ record.dimensions?.length || 0 }} 维</span>
            </template>
          </a-table-column>

          <a-table-column title="已绑指标" :width="90">
            <template #cell="{ record }">
              <a-tag :color="metricCountFor(record.model_code) ? 'green' : 'gray'" size="small" bordered>
                {{ metricCountFor(record.model_code) }} 个
              </a-tag>
            </template>
          </a-table-column>

          <a-table-column title="预聚合加速" :width="110">
            <template #cell="{ record }">
              <a-tag :color="record.preAggs?.length ? 'purple' : 'gray'" size="small" bordered>
                {{ record.preAggs?.length || 0 }} 张宽表
              </a-tag>
            </template>
          </a-table-column>

          <a-table-column title="操作" :width="210">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="mini" type="outline" @click="openBuilder(record)">星型配置</a-button>
                <a-button size="mini" @click="emit('navigate', 'adhoc')">即席分析</a-button>
                <a-dropdown trigger="click">
                  <a-button size="mini">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="openYamlModal(record.model_code)">导出 YAML</a-doption>
                    <a-doption @click="cloneModel(record)">克隆模型</a-doption>
                    <a-doption @click="emit('navigate', 'metrics')">配置指标</a-doption>
                    <a-doption
                      v-if="record.model_code !== 'sm_trade_order'"
                      style="color: #f53f3f"
                      @click="confirmRemoveModel(record)"
                    >
                      删除模型
                    </a-doption>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 星型数据模型可视化配置抽屉 -->
    <a-drawer
      v-model:visible="drawerVisible"
      :title="isEdit ? `配置星型数据模型 · ${form.modelCode}` : '新建星型数据模型'"
      :width="960"
      :footer="false"
    >
      <!-- 交互式 SVG 星型 ER 关系图 -->
      <div class="er-canvas-card">
        <div class="er-canvas-head">
          <span style="font-size: 12.5px; font-weight: 600">星型 ER 拓扑图（实时联动）</span>
          <a-space size="mini">
            <a-tag size="small" color="arcoblue" bordered>事实表字段 {{ factColumns.length }}</a-tag>
            <a-tag size="small" color="cyan" bordered>关联维表 {{ form.joins.length }}</a-tag>
            <a-tag size="small" color="green" bordered>已配维度 {{ form.dimensions.length }}</a-tag>
            <a-button v-if="isEdit" size="mini" type="text" @click="openYamlModal(form.modelCode)">导出 YAML</a-button>
          </a-space>
        </div>

        <svg :viewBox="`0 0 840 ${erSvgHeight}`" class="er-svg">
          <defs>
            <marker id="er-arrow" viewBox="0 0 10 10" refX="8" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
              <path d="M 0 1 L 10 5 L 0 9 z" fill="#165dff" />
            </marker>
          </defs>

          <g v-for="(node, idx) in erDimNodes" :key="`edge-${idx}`">
            <path
              :d="node.edgePath"
              fill="none"
              :stroke="node.type === 'INNER' ? '#722ed1' : '#165dff'"
              stroke-width="1.8"
              :stroke-dasharray="node.type === 'LEFT' ? '5 3' : ''"
              marker-end="url(#er-arrow)"
            />
            <rect
              :x="node.labelX - 58"
              :y="node.labelY - 11"
              width="116"
              height="22"
              rx="11"
              fill="var(--dmp-surface)"
              stroke="var(--dmp-border)"
            />
            <text :x="node.labelX" :y="node.labelY + 3.5" text-anchor="middle" font-size="10" font-weight="600" :fill="node.type === 'INNER' ? '#722ed1' : '#165dff'">
              {{ node.joinLabel }}
            </text>
          </g>

          <g :transform="`translate(36, ${erFactY})`">
            <rect width="236" height="72" rx="10" fill="var(--dmp-surface)" stroke="#165dff" stroke-width="2" />
            <rect width="236" height="24" rx="9" fill="rgba(22, 93, 255, 0.12)" />
            <text x="12" y="16" font-size="11" font-weight="700" fill="#165dff">FACT · 中心事实表 (t)</text>
            <text x="12" y="44" font-size="12.5" font-weight="600" fill="var(--dmp-text)">{{ truncate(selectedFactTableLabel, 28) }}</text>
            <text x="12" y="61" font-size="10.5" fill="var(--dmp-text-secondary)">
              时间列：{{ form.timeColumn || '未选' }} · {{ factColumns.length }} 列
            </text>
          </g>

          <g v-for="(node, idx) in erDimNodes" :key="`dim-${idx}`" :transform="`translate(568, ${node.y})`">
            <rect width="236" height="62" rx="9" fill="var(--dmp-surface)" stroke="#0fc6c2" stroke-width="1.6" />
            <rect width="236" height="22" rx="8" fill="rgba(15, 198, 194, 0.12)" />
            <text x="10" y="15" font-size="10.5" font-weight="700" fill="#0e9f9c">DIM · {{ node.alias || 'alias' }}</text>
            <text x="10" y="39" font-size="12" font-weight="600" fill="var(--dmp-text)">{{ truncate(node.table || '未选维表', 28) }}</text>
            <text x="10" y="54" font-size="10" fill="var(--dmp-text-secondary)">{{ truncate(node.on || '未配置 ON 条件', 32) }}</text>
          </g>

          <text v-if="!erDimNodes.length" x="686" :y="erFactY + 40" text-anchor="middle" font-size="12" fill="var(--dmp-text-secondary)">
            暂未关联维表，可在下方添加星型 Join
          </text>
        </svg>
      </div>

      <a-form :model="form" layout="vertical" size="small">
        <!-- 1. 基础信息与中心事实表 -->
        <div class="builder-section-title">1. 基础信息与中心事实表</div>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="模型编码" required>
              <a-input v-model="form.modelCode" :disabled="isEdit" placeholder="如 sm_sales_order" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="模型名称" required>
              <a-input v-model="form.modelName" placeholder="销售订单星型模型" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="所属业务域">
              <a-input v-model="form.domainCode" placeholder="trade" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="中心事实表（选择后自动加载字段）" required>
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

        <!-- 2. 维表关联（字段级下拉拼装） -->
        <div class="builder-section-header">
          <span class="builder-section-title" style="margin: 0">2. 维表关联（星型 Join · 支持字段下拉选择）</span>
          <a-button size="mini" type="outline" @click="addJoin">+ 添加维表关联</a-button>
        </div>
        <div v-for="(j, idx) in form.joins" :key="idx" class="builder-row">
          <a-row :gutter="8" align="center" style="margin-bottom: 6px">
            <a-col :span="4">
              <a-select v-model="j.type" size="small">
                <a-option value="LEFT">LEFT</a-option>
                <a-option value="INNER">INNER</a-option>
              </a-select>
            </a-col>
            <a-col :span="9">
              <a-select
                v-model="j.table"
                size="small"
                allow-create
                allow-search
                placeholder="选择维表"
                @change="onJoinTableChange(j)"
              >
                <a-option v-for="t in tableAssets" :key="t.id" :value="`${t.schema_name}.${t.table_name}`">
                  [{{ t.layer }}] {{ t.schema_name }}.{{ t.table_name }}
                </a-option>
              </a-select>
            </a-col>
            <a-col :span="5">
              <a-input v-model="j.name" size="small" placeholder="别名 d_store" @input="syncJoinOn(j)" />
            </a-col>
            <a-col :span="4" style="text-align: right">
              <a-tag size="small" color="cyan" bordered>{{ (dimColumnsMap[j.table] || []).length }} 字段</a-tag>
            </a-col>
            <a-col :span="2" style="text-align: right">
              <a-button size="mini" status="danger" @click="form.joins.splice(idx, 1)">删</a-button>
            </a-col>
          </a-row>
          <a-row :gutter="8" align="center">
            <a-col :span="6">
              <a-select
                v-model="j.factKey"
                size="mini"
                allow-clear
                allow-search
                placeholder="事实表关联键 (t.?)"
                @change="syncJoinOn(j)"
              >
                <a-option v-for="c in factColumns" :key="c.name" :value="c.name">t.{{ c.name }}</a-option>
              </a-select>
            </a-col>
            <a-col :span="1" style="text-align: center; font-weight: 700; color: var(--dmp-text-secondary)">=</a-col>
            <a-col :span="6">
              <a-select
                v-model="j.dimKey"
                size="mini"
                allow-clear
                allow-search
                placeholder="维表关联键"
                @change="syncJoinOn(j)"
              >
                <a-option v-for="c in (dimColumnsMap[j.table] || [])" :key="c.name" :value="c.name">
                  {{ j.name || 'dim' }}.{{ c.name }}
                </a-option>
              </a-select>
            </a-col>
            <a-col :span="11">
              <a-input v-model="j.on" size="mini" placeholder="ON 表达式，如 t.store_id = d_store.store_id" style="font-family: ui-monospace, monospace" />
            </a-col>
          </a-row>
        </div>

        <!-- 3. 分析维度配置 + 下钻层级 & 时间粒度 + 一键导入 -->
        <div class="builder-section-header">
          <span class="builder-section-title" style="margin: 0">3. 分析维度配置（含下钻层级与时间粒度）</span>
          <a-space size="mini">
            <a-button size="mini" type="primary" status="success" @click="openImportDimsModal">
              一键从表字段导入维度
            </a-button>
            <a-button size="mini" type="outline" @click="addDim">+ 手动添加</a-button>
          </a-space>
        </div>
        <div v-for="(d, idx) in form.dimensions" :key="idx" class="builder-row">
          <a-row :gutter="8" align="center" style="margin-bottom: 6px">
            <a-col :span="5"><a-input v-model="d.dimCode" size="small" placeholder="编码 region_name" /></a-col>
            <a-col :span="5"><a-input v-model="d.dimName" size="small" placeholder="中文名 大区" /></a-col>
            <a-col :span="7">
              <a-select v-model="d.sqlExpr" size="small" allow-create allow-search placeholder="SQL 表达式">
                <a-option v-for="opt in allExprOptions" :key="opt.expr" :value="opt.expr">
                  {{ opt.expr }} ({{ opt.type }})
                </a-option>
              </a-select>
            </a-col>
            <a-col :span="5">
              <a-select v-model="d.dataType" size="small">
                <a-option value="STRING">STRING</a-option>
                <a-option value="DATE">DATE（时间维）</a-option>
                <a-option value="NUMBER">NUMBER</a-option>
              </a-select>
            </a-col>
            <a-col :span="2" style="text-align: right">
              <a-button size="mini" status="danger" @click="form.dimensions.splice(idx, 1)">删</a-button>
            </a-col>
          </a-row>
          <!-- 下钻层级 / 时间粒度扩展行 -->
          <a-row :gutter="8" align="center">
            <a-col v-if="d.dataType === 'DATE'" :span="12">
              <a-select
                v-model="d.granularities"
                size="mini"
                multiple
                placeholder="支持时间粒度（如 day/week/month）"
              >
                <a-option value="day">按日 (day)</a-option>
                <a-option value="week">按周 (week)</a-option>
                <a-option value="month">按月 (month)</a-option>
                <a-option value="quarter">按季 (quarter)</a-option>
                <a-option value="year">按年 (year)</a-option>
              </a-select>
            </a-col>
            <a-col v-else :span="12">
              <a-input
                v-model="d.hierarchyText"
                size="mini"
                placeholder="下钻层级路径（逗号分隔，如 region_name, city_name, store_name）"
              >
                <template #prefix><span style="font-size: 11px; opacity: 0.65">下钻</span></template>
              </a-input>
            </a-col>
            <a-col :span="12">
              <a-input v-model="d.description" size="mini" placeholder="业务口径说明（可选，悬浮显示在即席查询字段树）" />
            </a-col>
          </a-row>
        </div>

        <!-- 4. 物化预聚合加速路由 + 一键生成 DDL & DuckDB 物化 -->
        <div class="builder-section-header">
          <span class="builder-section-title" style="margin: 0">4. 物化预聚合加速（DWS 路由与一键物化建表）</span>
          <a-button size="mini" type="outline" @click="addPreAgg">+ 添加预聚合表</a-button>
        </div>
        <div v-for="(p, idx) in form.preAggs" :key="idx" class="builder-row">
          <a-row :gutter="8" align="center" style="margin-bottom: 6px">
            <a-col :span="7">
              <a-select v-model="p.targetTable" size="small" allow-create allow-search placeholder="目标 DWS 表，如 dws.dws_order_1d">
                <a-option v-for="t in tableAssets" :key="t.id" :value="`${t.schema_name}.${t.table_name}`">
                  [{{ t.layer }}] {{ t.schema_name }}.{{ t.table_name }}
                </a-option>
              </a-select>
            </a-col>
            <a-col :span="8">
              <a-select
                v-model="p.dims"
                size="small"
                multiple
                allow-create
                :max-tag-count="2"
                placeholder="覆盖维度（多选）"
              >
                <a-option v-for="d in form.dimensions" :key="d.dimCode" :value="d.dimCode">
                  {{ d.dimName || d.dimCode }}
                </a-option>
              </a-select>
            </a-col>
            <a-col :span="7">
              <a-select
                v-model="p.metrics"
                size="small"
                multiple
                allow-create
                :max-tag-count="2"
                placeholder="覆盖指标（多选）"
              >
                <a-option v-for="m in modelMetricOptions" :key="m.metric_code" :value="m.metric_code">
                  {{ m.metric_name }} ({{ m.metric_code }})
                </a-option>
              </a-select>
            </a-col>
            <a-col :span="2" style="text-align: right">
              <a-button size="mini" status="danger" @click="form.preAggs.splice(idx, 1)">删</a-button>
            </a-col>
          </a-row>
          <div style="display: flex; align-items: center; justify-content: space-between">
            <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
              {{ p.lastResult || '支持一键生成 CREATE OR REPLACE TABLE 语句并在 DuckDB 执行物理构建' }}
            </span>
            <a-space size="mini">
              <a-button size="mini" :loading="p.loadingDdl" @click="runPreAggMaterialize(p, true)">预览 DDL</a-button>
              <a-button size="mini" type="primary" status="success" :loading="p.loadingRun" @click="runPreAggMaterialize(p, false)">
                一键物化建表
              </a-button>
            </a-space>
          </div>
        </div>

        <!-- 预聚合 DDL 预览区域 -->
        <div v-if="preAggDdlPreview" class="preview-box">
          <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px">
            <span style="font-size: 12px; font-weight: 600">DWS 预聚合物化 DDL 预览</span>
            <a-space size="mini">
              <a-button size="mini" @click="copyText(preAggDdlPreview, '已复制 DDL')">复制 DDL</a-button>
              <a-button size="mini" type="text" @click="preAggDdlPreview = ''">收起</a-button>
            </a-space>
          </div>
          <div class="dmp-code-block" style="font-size: 11.5px">{{ preAggDdlPreview }}</div>
        </div>

        <!-- 5. 模型校验与宽表试跑预览结果 -->
        <div v-if="previewState.ran" class="preview-box">
          <a-alert :type="previewState.error ? 'error' : 'success'" style="margin-bottom: 10px">
            <template v-if="previewState.error">
              模型 SQL 校验失败：{{ previewState.error }}
            </template>
            <template v-else>
              星型模型校验通过（DuckDB 试跑耗时 {{ previewState.durationMs }} ms，返回 {{ previewState.rows.length }} 行宽表样本）
            </template>
          </a-alert>
          <div class="dmp-code-block" style="margin-bottom: 10px; font-size: 11.5px">{{ previewState.sql }}</div>
          <a-table
            v-if="previewState.rows.length"
            :data="previewState.rows"
            :columns="previewColumns"
            :pagination="false"
            size="mini"
            :bordered="{ wrapper: true, cell: false }"
            :scroll="{ x: 'max-content' }"
          />
        </div>

        <!-- 抽屉底部操作条 -->
        <div class="drawer-footer-bar">
          <a-button size="small" :loading="previewState.loading" @click="validateAndPreview">
            <template #icon><icon-play-arrow /></template>
            校验并试跑预览（10 行）
          </a-button>
          <a-space>
            <a-button size="small" @click="drawerVisible = false">取消</a-button>
            <a-button type="primary" size="small" :loading="saving" @click="submitModel">
              保存并发布模型
            </a-button>
          </a-space>
        </div>
      </a-form>
    </a-drawer>

    <!-- 一键从表字段导入维度弹窗 -->
    <a-modal
      v-model:visible="importModalVisible"
      title="一键从事实表 / 维表字段导入分析维度"
      :width="640"
      ok-text="导入选中字段"
      @ok="confirmImportDims"
    >
      <div style="font-size: 12px; color: var(--dmp-text-secondary); margin-bottom: 10px">
        勾选字段后将自动生成维度编码、SQL 表达式（带表别名）及推断数据类型，已存在的维度不会重复导入。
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

    <!-- 模型标准 YAML 预览与下载弹窗 -->
    <a-modal
      v-model:visible="yamlModalVisible"
      :title="`语义模型标准 YAML · ${yamlModelCode}`"
      :width="680"
      :footer="false"
    >
      <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          包含星型 Join、维度下钻层级、时间粒度、指标口径与 DWS 预聚合定义，可直接纳入 Git 版本管理
        </span>
        <a-space size="mini">
          <a-button size="mini" @click="copyText(yamlContent, '已复制 YAML')">复制 YAML</a-button>
          <a-button size="mini" type="primary" @click="downloadYaml">下载 .yaml</a-button>
        </a-space>
      </div>
      <a-spin :loading="yamlLoading" style="width: 100%">
        <div class="dmp-code-block" style="max-height: 460px; overflow: auto">{{ yamlContent }}</div>
      </a-spin>
    </a-modal>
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
  sqlExpr: string;
  dataType: string;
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

const emit = defineEmits<{ (e: 'navigate', menu: string): void }>();

const models = ref<any[]>([]);
const tableAssets = ref<any[]>([]);
const allMetrics = ref<any[]>([]);
const keyword = ref('');
const domainFilter = ref<string | undefined>(undefined);
const loading = ref(false);
const drawerVisible = ref(false);
const isEdit = ref(false);
const saving = ref(false);

const factColumns = ref<ColInfo[]>([]);
const dimColumnsMap = reactive<Record<string, ColInfo[]>>({});

const importModalVisible = ref(false);
const selectedImportExprs = ref<string[]>([]);
const preAggDdlPreview = ref('');

const yamlModalVisible = ref(false);
const yamlModelCode = ref('');
const yamlContent = ref('');
const yamlLoading = ref(false);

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
  joins: [] as Array<{ type: string; table: string; name: string; on: string; factKey?: string; dimKey?: string }>,
  dimensions: [] as DimFormItem[],
  preAggs: [] as PreAggFormItem[],
});

const totalDimsCount = computed(() => models.value.reduce((acc, m) => acc + (m.dimensions?.length || 0), 0));
const preAggModelCount = computed(() => models.value.filter((m) => (m.preAggs?.length || 0) > 0).length);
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

const erSvgHeight = computed(() => Math.max(150, form.joins.length * 78 + 36));
const erFactY = computed(() => Math.round((erSvgHeight.value - 72) / 2));

const erDimNodes = computed(() => {
  const count = form.joins.length;
  const totalH = count * 76 - 14;
  const startY = Math.max(16, Math.round((erSvgHeight.value - totalH) / 2));
  const fx = 272;
  const fy = erFactY.value + 36;
  return form.joins.map((j, idx) => {
    const y = startY + idx * 76;
    const dx = 568;
    const dy = y + 31;
    return {
      ...j,
      alias: j.name,
      y,
      edgePath: `M ${fx} ${fy} C ${fx + 95} ${fy}, ${dx - 95} ${dy}, ${dx} ${dy}`,
      labelX: Math.round((fx + dx) / 2),
      labelY: Math.round((fy + dy) / 2),
      joinLabel: `${j.type || 'LEFT'} JOIN`,
    };
  });
});

const previewColumns = computed(() =>
  previewState.rows.length ? Object.keys(previewState.rows[0]).map((k) => ({ title: k, dataIndex: k })) : []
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
}

async function onJoinTableChange(j: any) {
  if (!j.table) return;
  const tbAsset = tableAssets.value.find((t) => `${t.schema_name}.${t.table_name}` === j.table);
  dimColumnsMap[j.table] = await fetchColsForTable(j.table, tbAsset?.id);
  if (!j.name || j.name.startsWith('d_dim_')) {
    const short = j.table.includes('.') ? j.table.split('.')[1] : j.table;
    j.name = short.startsWith('dim_') ? `d_${short.slice(4)}` : `d_${short}`;
  }
  const commonKey = factColumns.value.find((fc) =>
    (dimColumnsMap[j.table] || []).some((dc) => dc.name.toLowerCase() === fc.name.toLowerCase())
  );
  if (commonKey && !j.on) {
    j.factKey = commonKey.name;
    j.dimKey = commonKey.name;
    syncJoinOn(j);
  }
}

function syncJoinOn(j: any) {
  if (j.factKey && j.dimKey) {
    j.on = `t.${j.factKey} = ${j.name || 'dim'}.${j.dimKey}`;
  }
}

function parseJoinKeys(j: any) {
  const m = String(j.on || '').match(/t\.([a-zA-Z0-9_]+)\s*=\s*[a-zA-Z0-9_]+\.([a-zA-Z0-9_]+)/i);
  if (m) {
    j.factKey = m[1];
    j.dimKey = m[2];
  }
}

async function loadAll() {
  loading.value = true;
  try {
    const [m, t, mt] = await Promise.all([dmpApi.listDataModels(), dmpApi.listTables(), dmpApi.listMetrics()]);
    models.value = m.items || [];
    tableAssets.value = t.items || [];
    allMetrics.value = mt.items || [];
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    loading.value = false;
  }
}

async function openBuilder(record: any | null, asClone = false) {
  previewState.ran = false;
  previewState.error = '';
  previewState.rows = [];
  previewState.sql = '';
  preAggDdlPreview.value = '';

  if (record) {
    isEdit.value = !asClone;
    form.modelCode = asClone ? `${record.model_code}_copy` : record.model_code;
    form.modelName = asClone ? `${record.model_name} (副本)` : record.model_name;
    form.domainCode = record.domain_code || 'trade';
    form.primaryTableId = record.primary_table_id;
    form.timeColumn = record.time_column || 'pay_date';
    form.joins = (record.joins || []).map((j: any) => {
      const item = { type: j.type || 'LEFT', table: j.table || '', name: j.name || '', on: j.on || '', factKey: '', dimKey: '' };
      parseJoinKeys(item);
      return item;
    });
    form.dimensions = (record.dimensions || []).map((d: any) => ({
      dimCode: d.dim_code,
      dimName: d.dim_name,
      sqlExpr: d.sql_expr,
      dataType: d.data_type || 'STRING',
      hierarchyText: Array.isArray(d.hierarchy) ? d.hierarchy.join(', ') : '',
      granularities: Array.isArray(d.granularitiesList) && d.granularitiesList.length
        ? [...d.granularitiesList]
        : (d.data_type === 'DATE' ? ['day', 'week', 'month'] : []),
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
    form.joins = [];
    form.dimensions = [];
    form.preAggs = [];
  }

  drawerVisible.value = true;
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

function cloneModel(record: any) {
  openBuilder(record, true);
}

function addJoin() {
  form.joins.push({ type: 'LEFT', table: '', name: `d_dim_${form.joins.length + 1}`, on: '', factKey: '', dimKey: '' });
}

function addDim() {
  form.dimensions.push({
    dimCode: '',
    dimName: '',
    sqlExpr: '',
    dataType: 'STRING',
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
      sqlExpr: found.expr,
      dataType: found.inferredType,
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
  if (!form.modelCode.trim()) {
    Message.warning('请先保存模型后再执行 DWS 物化');
    return;
  }
  if (!p.targetTable.trim()) {
    Message.warning('请填写或选择目标 DWS 预聚合表名');
    return;
  }
  if (dryRun) p.loadingDdl = true;
  else p.loadingRun = true;

  try {
    const res = await dmpApi.materializePreAgg(form.modelCode.trim(), {
      targetTable: p.targetTable.trim(),
      dimensions: p.dims,
      metrics: p.metrics,
      dryRun,
    });
    preAggDdlPreview.value = res.sql;
    if (!dryRun) {
      p.lastResult = `已物化 ${res.targetTable} · 写入 ${res.rowCount} 行 · 耗时 ${res.durationMs}ms`;
      Message.success(p.lastResult);
    } else {
      Message.info('已生成 DWS 预聚合 DDL，可在下方预览');
    }
  } catch (e: any) {
    Message.error(e.message || '预聚合物化失败（若后端刚打包请先重启 8090 服务）');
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
  return `SELECT ${selectClause}\nFROM ${fact} t${joinClauses ? '\n' + joinClauses : ''}\nLIMIT 10`;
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
    Message.warning('请填写模型编码和模型名称');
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
      joins: form.joins
        .filter((j) => j.table && j.on)
        .map((j) => ({ type: j.type, table: j.table, name: j.name, on: j.on })),
      dimensions: form.dimensions
        .filter((d) => d.dimCode.trim() && d.sqlExpr.trim())
        .map((d) => ({
          dimCode: d.dimCode.trim(),
          dimName: d.dimName.trim() || d.dimCode.trim(),
          sqlExpr: d.sqlExpr.trim(),
          dataType: d.dataType,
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
    await dmpApi.saveDataModel(payload);
    Message.success('星型数据模型已保存生效');
    drawerVisible.value = false;
    await loadAll();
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
.er-canvas-card {
  margin-bottom: 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  overflow: hidden;
}
.er-canvas-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 14px;
  border-bottom: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.er-svg {
  width: 100%;
  display: block;
}
.builder-section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin: 16px 0 8px;
}
.builder-section-title {
  font-size: 13.5px;
  font-weight: 600;
  margin: 10px 0 10px;
  color: var(--dmp-text);
}
.builder-row {
  margin-bottom: 8px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
}
.preview-box {
  margin-top: 14px;
  padding: 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.drawer-footer-bar {
  margin-top: 18px;
  padding-top: 12px;
  border-top: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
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
</style>
