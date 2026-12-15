<template>
  <div class="metrics-master-detail">
    <!-- 左侧纯语义模型目录 -->
    <aside class="dmp-card metrics-tree-card">
      <div class="mt-header">
        <span class="mt-section-label">语义模型目录</span>
        <span class="mt-model-total">{{ modelDirectoryItems.length }}</span>
      </div>
      <a-input
        v-model="modelSearchKeyword"
        size="mini"
        placeholder="搜索模型名称或编码..."
        allow-clear
        class="mt-search"
      />
      <div class="mt-tree-list">
        <button
          type="button"
          class="mt-tree-item"
          :class="{ 'is-active': !modelFilter }"
          @click="modelFilter = ''"
        >
          <span class="mt-tree-name">全部指标</span>
          <span class="mt-tree-cnt">{{ metrics.length }}</span>
        </button>
        <div v-if="filteredModelDirectoryItems.length" class="mt-divider" />
        <button
          v-for="m in filteredModelDirectoryItems"
          :key="m.code"
          type="button"
          class="mt-tree-item"
          :class="{ 'is-active': modelFilter === m.code }"
          @click="modelFilter = m.code"
        >
          <span class="mt-tree-name" :title="`${m.name} (${m.code})`">{{ m.name }}</span>
          <span class="mt-tree-cnt">{{ m.count }}</span>
        </button>
        <div v-if="!filteredModelDirectoryItems.length && modelSearchKeyword.trim()" class="mt-empty">
          无匹配语义模型
        </div>
      </div>
    </aside>

    <!-- 右侧主列表卡片 -->
    <div class="dmp-card metrics-main-card">
      <div class="dmp-page-header" style="margin-bottom: 10px; flex-wrap: wrap; gap: 10px">
        <a-space wrap size="small" align="center">
          <span class="metrics-scope-title">{{ currentModelTitle }}</span>
          <a-tag size="small" bordered>共 {{ filteredMetrics.length }} 项</a-tag>
          <a-tag size="small" color="green" bordered>已发布 {{ publishedCount }}</a-tag>
        </a-space>
        <a-space wrap size="small">
          <a-button size="small" type="outline" @click="openGovernanceDrawer()">
            治理大盘
          </a-button>
          <a-button size="small" type="outline" @click="openModifierDrawer()">
            限定词库 ({{ modifiers.length }})
          </a-button>
          <a-button
            size="small"
            :type="pendingApprovalCount > 0 ? 'primary' : 'outline'"
            :status="pendingApprovalCount > 0 ? 'warning' : 'normal'"
            @click="openApprovalDrawer()"
          >
            变更审批 ({{ pendingApprovalCount }})
          </a-button>
          <a-button size="small" type="outline" @click="openAlertDrawer()">
            指标告警 ({{ metricAlerts.length }})
          </a-button>
          <a-dropdown trigger="click">
            <a-button size="small" :loading="reloading">工具 ▾</a-button>
            <template #content>
              <a-doption @click="exportDictionary">导出指标字典 (JSON)</a-doption>
              <a-doption @click="openImportModal">导入指标字典</a-doption>
              <a-doption @click="reloadYaml">YAML 热加载</a-doption>
              <a-doption @click="loadAll">刷新列表</a-doption>
            </template>
          </a-dropdown>
          <a-button type="primary" size="small" @click="openEditModal(null)">
            <template #icon><icon-plus /></template>
            新建指标
          </a-button>
        </a-space>
      </div>

      <!-- 统一属性筛选栏 -->
      <div class="metrics-filter-bar">
        <a-space wrap size="small">
          <a-input-search
            v-model="keyword"
            size="small"
            placeholder="搜索指标编码、名称、公式、口径或标签..."
            style="width: 240px"
            allow-clear
          />
          <a-select v-model="typeFilter" size="small" placeholder="指标类型" allow-clear style="width: 118px">
            <a-option value="ATOMIC">原子指标 ({{ atomicCount }})</a-option>
            <a-option value="DERIVED">派生指标 ({{ derivedCount }})</a-option>
            <a-option value="COMPOSITE">复合指标 ({{ compositeCount }})</a-option>
          </a-select>
          <a-select v-model="certFilter" size="small" placeholder="认证等级" allow-clear style="width: 126px">
            <a-option value="GOLD">权威认证 ({{ goldCount }})</a-option>
            <a-option value="SILVER">团队认证 ({{ silverCount }})</a-option>
            <a-option value="NONE">未认证 ({{ uncertifiedCount }})</a-option>
          </a-select>
          <a-select v-model="heatFilter" size="small" placeholder="30日热度" allow-clear style="width: 132px">
            <a-option value="HOT">高频热点 ({{ hotCount }})</a-option>
            <a-option value="WARM">近期活跃 ({{ warmCount }})</a-option>
            <a-option value="ZOMBIE">零查询 ({{ zombieCount }})</a-option>
          </a-select>
          <a-select v-model="statusFilter" size="small" placeholder="发布状态" allow-clear style="width: 108px">
            <a-option value="published">已发布</a-option>
            <a-option value="draft">草稿</a-option>
            <a-option value="deprecated">已下线</a-option>
          </a-select>
          <a-button v-if="hasActiveFilters" size="small" type="text" @click="resetFilters">
            重置筛选
          </a-button>
        </a-space>
      </div>

      <!-- 批量治理工具条 -->
      <div v-if="selectedMetricCodes.length > 0" class="batch-bar">
        <a-space wrap size="small">
          <span class="batch-bar-title">已选 <b>{{ selectedMetricCodes.length }}</b> 个指标</span>
          <a-button size="small" type="outline" :loading="batchSubmitting" @click="runBatchAction('CERTIFY', { certLevel: 'GOLD' })">
            批量权威认证
          </a-button>
          <a-button size="small" type="outline" :loading="batchSubmitting" @click="runBatchAction('CERTIFY', { certLevel: 'SILVER' })">
            批量团队认证
          </a-button>
          <a-button size="small" @click="openBatchModal('ADD_TAG')">批量打标签</a-button>
          <a-button size="small" @click="openBatchModal('ASSIGN_OWNER')">批量指派负责人</a-button>
          <a-button size="small" status="success" :loading="batchSubmitting" @click="runBatchAction('PUBLISH')">
            批量发布
          </a-button>
          <a-button size="small" status="warning" :loading="batchSubmitting" @click="runBatchAction('DEPRECATE')">
            批量下线
          </a-button>
        </a-space>
        <a-button size="small" type="text" @click="selectedMetricCodes = []">取消选择</a-button>
      </div>

      <a-table
        v-model:selected-keys="selectedMetricCodes"
        row-key="metric_code"
        :row-selection="{ type: 'checkbox', showCheckedAll: true }"
        :data="filteredMetrics"
        :loading="loading"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="指标名称 / 编码与治理标签" :width="230">
            <template #cell="{ record }">
              <div style="display: flex; align-items: center; gap: 6px; flex-wrap: wrap">
                <span class="metric-name-link" @click="openDetailDrawer(record)">{{ record.metric_name }}</span>
                <a-tag v-if="record.certLevel === 'GOLD'" size="small" color="gold" bordered>权威</a-tag>
                <a-tag v-else-if="record.certLevel === 'SILVER'" size="small" color="arcoblue" bordered>团队</a-tag>
                <a-tag v-if="record.securityLevel" size="small" :color="securityColor(record.securityLevel)" bordered>
                  {{ record.securityLevel }}
                </a-tag>
              </div>
              <div style="font-size: 11.5px; color: var(--dmp-text-secondary); margin-top: 2px">
                <code>{{ record.metric_code }}</code>
                <span v-if="record.unit" style="margin-left: 6px">· {{ record.unit }}</span>
              </div>
              <div v-if="record.tags?.length" class="metric-dep-badges" style="margin-top: 3px">
                <a-tag v-for="tg in record.tags" :key="tg" size="small" color="gray" bordered>{{ tg }}</a-tag>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="类型" :width="88">
            <template #cell="{ record }">
              <a-tag :color="typeColor(record.metric_type)" size="small" bordered>
                {{ typeLabel(record.metric_type) }}
              </a-tag>
            </template>
          </a-table-column>

          <a-table-column title="所属模型" :width="132">
            <template #cell="{ record }">
              <a-tag color="arcoblue" size="small" bordered>{{ record.model_code }}</a-tag>
            </template>
          </a-table-column>

          <a-table-column title="SQL 公式 / 修饰词与依赖">
            <template #cell="{ record }">
              <div class="metric-formula-cell">
                <code class="metric-formula-code" :title="record.resolvedFormula || record.formula_expr || '-'">{{ record.formula_expr || '-' }}</code>
                <div
                  v-if="
                    record.modifierDetails?.length ||
                    (record.timeWindowCfg?.type && record.timeWindowCfg.type !== 'NONE') ||
                    record.dependsOn?.length ||
                    record.referencedBy?.length ||
                    record.resolveError
                  "
                  class="metric-dep-badges"
                >
                  <a-tag
                    v-for="mod in record.modifierDetails || []"
                    :key="mod.modifierCode"
                    size="small"
                    color="cyan"
                    bordered
                    :title="mod.filterExpr || mod.modifierCode"
                  >
                    限定: {{ mod.modifierName || mod.modifierCode }}
                  </a-tag>
                  <a-tag
                    v-if="record.timeWindowCfg?.type && record.timeWindowCfg.type !== 'NONE'"
                    size="small"
                    color="orange"
                    bordered
                  >
                    {{ timeWindowLabel(record.timeWindowCfg.type) }}
                  </a-tag>
                  <a-tag v-if="record.dependsOn?.length" size="small" color="arcoblue" bordered>
                    依赖 {{ record.dependsOn.length }}
                  </a-tag>
                  <a-tag v-if="record.referencedBy?.length" size="small" color="purple" bordered>
                    被引用 {{ record.referencedBy.length }}
                  </a-tag>
                  <a-tag v-if="record.resolveError" size="small" color="red" bordered :title="record.resolveError">
                    引用异常
                  </a-tag>
                </div>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="合规评分" :width="86">
            <template #cell="{ record }">
              <a-tooltip
                :content="
                  record.complianceIssues?.length
                    ? record.complianceIssues.join('；')
                    : '规范巡检全部通过'
                "
              >
                <a-tag :color="complianceColor(record.complianceLevel)" size="small" bordered>
                  {{ record.complianceScore ?? 100 }}分
                </a-tag>
              </a-tooltip>
            </template>
          </a-table-column>

          <a-table-column title="30日热度" :width="110">
            <template #cell="{ record }">
              <a-tooltip :content="record.lastQueriedAt ? `最近查询：${record.lastQueriedAt}` : '近30日暂无查询记录'">
                <a-space size="mini">
                  <a-tag :color="heatColor(record.heatLevel)" size="small" bordered>
                    {{ heatLabel(record.heatLevel) }}
                  </a-tag>
                  <span style="font-size: 12px; font-variant-numeric: tabular-nums; color: var(--dmp-text-secondary)">
                    {{ record.queryCount30d ?? 0 }}次
                  </span>
                </a-space>
              </a-tooltip>
            </template>
          </a-table-column>

          <a-table-column title="状态 / 版本" :width="112">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-tag :color="statusColor(record.status)" size="small" bordered>
                  {{ statusLabel(record.status) }}
                </a-tag>
                <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">v{{ record.current_version || 1 }}</span>
              </a-space>
            </template>
          </a-table-column>

          <a-table-column title="操作" :width="206">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="small" type="outline" @click="openDetailDrawer(record)">详情</a-button>
                <a-button size="small" @click="openEditModal(record)">编辑</a-button>
                <a-dropdown trigger="click">
                  <a-button size="small">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="openAttributionDrawer(record)">异动归因</a-doption>
                    <a-doption @click="openAlertDrawer(record.metric_code)">配置监控告警</a-doption>
                    <a-doption @click="emit('trace-lineage', `metric:${record.metric_code}`)">血缘溯源</a-doption>
                    <a-doption @click="openPhysicalTableForMetric(record)">查看物理表模型</a-doption>
                    <a-doption @click="openVersions(record)">版本历史</a-doption>
                    <a-doption @click="cloneMetric(record)">克隆指标</a-doption>
                    <a-doption
                      v-if="record.status === 'published'"
                      style="color: #ff7d00"
                      @click="submitDeprecateApproval(record)"
                    >
                      提交下线审批
                    </a-doption>
                    <a-doption
                      v-if="record.status === 'published'"
                      style="color: #ff7d00"
                      @click="requestDeprecate(record)"
                    >
                      直接下线指标
                    </a-doption>
                    <a-doption
                      v-else
                      style="color: #00b42a"
                      @click="changeStatus(record.metric_code, 'published', false)"
                    >
                      发布指标
                    </a-doption>
                    <a-doption
                      v-if="record.status !== 'published'"
                      style="color: #f53f3f"
                      @click="requestDeleteMetric(record)"
                    >
                      删除指标
                    </a-doption>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 批量打标签 / 指派负责人轻量弹窗 -->
    <a-modal
      v-model:visible="batchModalVisible"
      :title="batchModalAction === 'ADD_TAG' ? '批量添加治理标签' : '批量指派指标负责人'"
      :width="440"
      :ok-loading="batchSubmitting"
      @ok="confirmBatchModal"
    >
      <a-form :model="batchModalForm" layout="vertical" size="small">
        <template v-if="batchModalAction === 'ADD_TAG'">
          <a-form-item label="标签名称" required>
            <a-input v-model="batchModalForm.tag" placeholder="如：核心KPI、大促、财务对账" />
          </a-form-item>
        </template>
        <template v-else>
          <a-form-item label="业务负责人">
            <a-input v-model="batchModalForm.bizOwner" placeholder="留空表示不修改" />
          </a-form-item>
          <a-form-item label="技术负责人">
            <a-input v-model="batchModalForm.techOwner" placeholder="留空表示不修改" />
          </a-form-item>
        </template>
      </a-form>
    </a-modal>

    <!-- 新建 / 编辑指标弹窗（全字段 + OneData 结构化限定词/时间窗 + 认证/密级/标签 + 审批流提交） -->
    <a-modal
      v-model:visible="modalVisible"
      :title="isEdit ? `编辑指标 · ${metricForm.metricCode}` : '新建指标（自动生成版本快照）'"
      :width="820"
      :footer="false"
    >
      <a-form :model="metricForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="指标编码" required>
              <a-input v-model="metricForm.metricCode" :disabled="isEdit" placeholder="如 gross_profit" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="指标名称" required>
              <a-input v-model="metricForm.metricName" placeholder="如 毛利额" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="指标类型" required>
              <a-select v-model="metricForm.metricType">
                <a-option value="ATOMIC">ATOMIC · 原子指标</a-option>
                <a-option value="DERIVED">DERIVED · 派生指标</a-option>
                <a-option value="COMPOSITE">COMPOSITE · 复合指标</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="10">
            <a-form-item label="所属数据模型（自动加载事实表字段）" required>
              <a-select v-model="metricForm.modelCode" allow-search @change="onFormModelChange">
                <a-option v-for="m in models" :key="m.model_code" :value="m.model_code">
                  {{ m.model_name }} ({{ m.model_code }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="聚合方式">
              <a-select v-model="metricForm.aggType">
                <a-option value="SUM">SUM</a-option>
                <a-option value="COUNT">COUNT</a-option>
                <a-option value="COUNT_DISTINCT">COUNT DISTINCT</a-option>
                <a-option value="AVG">AVG</a-option>
                <a-option value="MAX">MAX</a-option>
                <a-option value="MIN">MIN</a-option>
                <a-option value="EXPR">EXPR (自定义)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="单位">
              <a-input v-model="metricForm.unit" placeholder="元 / 笔 / %" />
            </a-form-item>
          </a-col>
          <a-col :span="4">
            <a-form-item label="状态">
              <a-select v-model="metricForm.status">
                <a-option value="published">已发布</a-option>
                <a-option value="draft">草稿</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <!-- OneData 结构化业务限定词 + 标准时间窗 -->
        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item>
              <template #label>
                <div style="display: flex; align-items: center; justify-content: space-between; width: 100%">
                  <span>绑定可复用业务限定词（修改限定词将自动联动）</span>
                  <a-link style="font-size: 12px" @click="openModifierDrawer(metricForm.modelCode)">管理限定词库</a-link>
                </div>
              </template>
              <a-select
                v-model="metricForm.modifierCodes"
                multiple
                allow-clear
                placeholder="可选：选择一个或多个业务限定词（如 iOS 渠道、高客单）"
              >
                <a-option v-for="mod in modifiersInFormModel" :key="mod.modifier_code" :value="mod.modifier_code">
                  {{ mod.modifier_name }} ({{ mod.filter_expr }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="标准统计周期 (Time Window)">
              <a-select v-model="metricForm.timeWindowType">
                <a-option v-for="opt in timeWindowOptions" :key="opt.value" :value="opt.value">
                  {{ opt.label }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <!-- P1 认证等级、安全密级与治理标签 -->
        <a-row :gutter="12">
          <a-col :span="6">
            <a-form-item label="认证等级">
              <a-select v-model="metricForm.certLevel">
                <a-option value="NONE">未认证</a-option>
                <a-option value="SILVER">团队认证 (SILVER)</a-option>
                <a-option value="GOLD">权威认证 (GOLD)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="安全密级">
              <a-select v-model="metricForm.securityLevel">
                <a-option value="L1">L1 · 公开</a-option>
                <a-option value="L2">L2 · 内部</a-option>
                <a-option value="L3">L3 · 机密</a-option>
                <a-option value="L4">L4 · 绝密</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="治理标签（回车新增）">
              <a-input-tag v-model="metricForm.tags" allow-clear placeholder="如 核心KPI、大促、财务对账" />
            </a-form-item>
          </a-col>
        </a-row>

        <!-- 智能公式向导 -->
        <div class="formula-helper">
          <div v-if="metricForm.metricType === 'ATOMIC'">
            <div class="helper-title">快捷点击事实表字段生成聚合公式（当前聚合：{{ metricForm.aggType }}）：</div>
            <a-space wrap size="mini">
              <a-tag
                v-for="col in formFactColumns"
                :key="col.name"
                size="small"
                color="arcoblue"
                style="cursor: pointer"
                @click="applyAtomicField(col.name)"
              >
                t.{{ col.name }} ({{ col.type }})
              </a-tag>
              <span v-if="!formFactColumns.length" style="font-size: 11.5px; opacity: 0.65">未探测到事实表字段</span>
            </a-space>
          </div>

          <div v-else-if="metricForm.metricType === 'DERIVED'">
            <div class="helper-title">派生指标生成器（推荐直接引用 &#123;&#123;原子指标&#125;&#125; + 上方结构化限定词/时间窗，或使用自定义条件）：</div>
            <a-row :gutter="8" align="center">
              <a-col :span="9">
                <a-select v-model="derivedHelper.baseMetric" size="small" placeholder="选择基准原子指标">
                  <a-option v-for="m in atomicMetricsInModel" :key="m.metric_code" :value="m.metric_code">
                    {{ m.metric_name }} ({{ m.metric_code }})
                  </a-option>
                </a-select>
              </a-col>
              <a-col :span="11">
                <a-input v-model="derivedHelper.condition" size="small" placeholder="可选临时条件，留空则直接引用 {{原子指标}}" />
              </a-col>
              <a-col :span="4">
                <a-button size="small" type="outline" long @click="generateDerivedFormula">生成公式</a-button>
              </a-col>
            </a-row>
            <div v-if="modelMetricsForRef.length" class="ref-chip-bar">
              <span class="fsb-label">符号引用</span>
              <button
                v-for="m in modelMetricsForRef"
                :key="m.metric_code"
                type="button"
                class="fsb-chip ref-chip"
                @click="insertMetricRef(m.metric_code)"
              >
                {{ '{' + '{' + m.metric_code + '}' + '}' }} · {{ m.metric_name }}
              </button>
            </div>
          </div>

          <div v-else>
            <div class="helper-title">复合指标符号比率生成器（自动使用 &#123;&#123;metric_code&#125;&#125; 保持上游联动）：</div>
            <a-row :gutter="8" align="center">
              <a-col :span="9">
                <a-select v-model="compositeHelper.numerator" size="small" placeholder="分子指标">
                  <a-option v-for="m in modelMetricsForRef" :key="m.metric_code" :value="m.metric_code">
                    {{ m.metric_name }} ({{ m.metric_code }})
                  </a-option>
                </a-select>
              </a-col>
              <a-col :span="2" style="text-align: center; font-weight: 700">÷</a-col>
              <a-col :span="9">
                <a-select v-model="compositeHelper.denominator" size="small" placeholder="分母指标">
                  <a-option v-for="m in modelMetricsForRef" :key="m.metric_code" :value="m.metric_code">
                    {{ m.metric_name }} ({{ m.metric_code }})
                  </a-option>
                </a-select>
              </a-col>
              <a-col :span="4">
                <a-button size="small" type="outline" long @click="generateCompositeFormula">生成公式</a-button>
              </a-col>
            </a-row>
            <div v-if="modelMetricsForRef.length" class="ref-chip-bar">
              <span class="fsb-label">插入符号</span>
              <button
                v-for="m in modelMetricsForRef"
                :key="m.metric_code"
                type="button"
                class="fsb-chip ref-chip"
                @click="insertMetricRef(m.metric_code)"
              >
                {{ '{' + '{' + m.metric_code + '}' + '}' }} · {{ m.metric_name }}
              </button>
            </div>
          </div>
        </div>

        <div class="formula-snippet-bar">
          <span class="fsb-label">快捷函数</span>
          <button
            v-for="fn in formulaSnippets"
            :key="fn.label"
            type="button"
            class="fsb-chip"
            @click="insertFormulaSnippet(fn.tpl)"
          >
            {{ fn.label }}
          </button>
        </div>

        <a-form-item label="SQL 计算公式 (支持 {{metric_code}} 符号依赖)" required>
          <a-textarea
            v-model="metricForm.formulaExpr"
            :auto-size="{ minRows: 2, maxRows: 5 }"
            placeholder="例如：SUM(t.pay_amt) 或 {{pay_amount}} 或 ({{pay_amount}}) * 1.0 / NULLIF(({{paid_order_cnt}}), 0)"
            style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
          />
        </a-form-item>

        <div
          v-if="
            previewResolvedFormula.dependsOn.length ||
            metricForm.modifierCodes.length ||
            metricForm.timeWindowType !== 'NONE' ||
            previewResolvedFormula.error
          "
          class="resolved-preview-box"
        >
          <a-alert v-if="previewResolvedFormula.error" type="error" style="margin-bottom: 10px">
            依赖校验失败：{{ previewResolvedFormula.error }}
          </a-alert>
          <template v-else>
            <div class="resolved-preview-head">
              <span>编译展开后的可执行 SQL</span>
              <a-space size="mini" wrap>
                <a-tag v-for="dep in previewResolvedFormula.dependsOn" :key="dep" size="small" color="arcoblue" bordered>
                  依赖: {{ dep }}
                </a-tag>
                <a-tag v-for="mc in metricForm.modifierCodes" :key="mc" size="small" color="cyan" bordered>
                  限定: {{ mc }}
                </a-tag>
                <a-tag v-if="metricForm.timeWindowType !== 'NONE'" size="small" color="orange" bordered>
                  {{ timeWindowLabel(metricForm.timeWindowType) }}
                </a-tag>
              </a-space>
            </div>
            <div class="dmp-code-block" style="font-size: 11.5px; margin-bottom: 10px">
              {{ previewResolvedFormula.resolved }}
            </div>
          </template>
        </div>

        <a-alert
          v-if="trialResult"
          :type="trialResult.ok ? 'success' : 'error'"
          style="margin-bottom: 12px"
        >
          <template v-if="trialResult.ok">
            公式试算通过：当前全量汇总值 = <b>{{ trialResult.value }}</b> {{ metricForm.unit }}（DuckDB 耗时 {{ trialResult.durationMs }} ms）
          </template>
          <template v-else>
            公式试算失败：{{ trialResult.error }}
          </template>
        </a-alert>

        <a-form-item label="业务口径说明">
          <a-textarea v-model="metricForm.bizCaliber" :auto-size="{ minRows: 2, maxRows: 3 }" placeholder="供业务与 BI 用户悬浮查看的标准口径说明（建议 ≥ 8 字以通过合规巡检）" />
        </a-form-item>

        <a-row :gutter="12">
          <a-col :span="6">
            <a-form-item label="业务负责人">
              <a-input v-model="metricForm.bizOwner" placeholder="biz_ops" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="技术负责人">
              <a-input v-model="metricForm.techOwner" placeholder="data_team" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="数值格式">
              <a-input v-model="metricForm.formatPattern" placeholder="#,##0.00" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="变更说明 / 审批理由">
              <a-input v-model="metricForm.changeLog" placeholder="版本变更或审批说明" />
            </a-form-item>
          </a-col>
        </a-row>

        <div class="modal-footer-bar">
          <a-button size="small" :loading="trialLoading" @click="runFormulaTrial">
            <template #icon><icon-play-arrow /></template>
            公式试算校验
          </a-button>
          <a-space>
            <a-button size="small" @click="modalVisible = false">取消</a-button>
            <a-button size="small" type="outline" status="warning" :loading="approvalSubmitting" @click="submitMetricForApproval">
              提交变更审批
            </a-button>
            <a-button type="primary" size="small" :loading="saving" @click="submitMetric">
              {{ isEdit ? '直接保存新版本' : '直接创建' }}
            </a-button>
          </a-space>
        </div>
      </a-form>
    </a-modal>

    <!-- P1 指标发布与变更审批中心抽屉 -->
    <a-drawer
      v-model:visible="approvalDrawerVisible"
      title="指标变更审批中心（字段级 Diff 与审核生效）"
      :width="780"
      :footer="false"
    >
      <div class="modifier-drawer-head">
        <a-radio-group v-model="approvalStatusFilter" type="button" size="small" @change="loadApprovals">
          <a-radio value="ALL">全部</a-radio>
          <a-radio value="PENDING">待审批 ({{ pendingApprovalCount }})</a-radio>
          <a-radio value="APPROVED">已通过</a-radio>
          <a-radio value="REJECTED">已驳回</a-radio>
          <a-radio value="WITHDRAWN">已撤回</a-radio>
        </a-radio-group>
        <a-button size="small" :loading="approvalsLoading" @click="loadApprovals">刷新</a-button>
      </div>

      <a-spin :loading="approvalsLoading" style="width: 100%">
        <a-empty v-if="!approvals.length" description="暂无指标变更审批单" />
        <div v-else class="version-list">
          <div v-for="apr in approvals" :key="apr.request_id" class="version-card">
            <div class="version-head" style="flex-wrap: wrap; gap: 8px">
              <a-space size="small" wrap>
                <a-tag :color="approvalActionColor(apr.action_type)" size="small" bordered>
                  {{ approvalActionLabel(apr.action_type) }}
                </a-tag>
                <span style="font-weight: 600; font-size: 13px">{{ apr.metric_name }}</span>
                <code style="font-size: 11.5px; color: var(--dmp-text-secondary)">{{ apr.metric_code }}</code>
                <a-tag :color="approvalStatusColor(apr.status)" size="small">
                  {{ approvalStatusLabel(apr.status) }}
                </a-tag>
              </a-space>
              <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                申请人：{{ apr.applicant }} · {{ apr.created_at }}
              </span>
            </div>

            <div style="font-size: 12px; color: var(--dmp-text-secondary); margin-bottom: 8px">
              申请理由：{{ apr.reason || '-' }}
            </div>

            <!-- 字段级 Before / After Diff 表 -->
            <a-table
              v-if="apr.diffItems?.length"
              :data="apr.diffItems"
              :pagination="false"
              size="mini"
              :bordered="{ wrapper: true, cell: true }"
              style="margin-bottom: 10px"
            >
              <template #columns>
                <a-table-column title="变更字段" data-index="label" :width="120" />
                <a-table-column title="变更前 (Before)">
                  <template #cell="{ record }">
                    <span style="color: var(--dmp-text-secondary); font-size: 11.5px">{{ record.before }}</span>
                  </template>
                </a-table-column>
                <a-table-column title="变更后 (After)">
                  <template #cell="{ record }">
                    <span style="color: #165dff; font-weight: 500; font-size: 11.5px">{{ record.after }}</span>
                  </template>
                </a-table-column>
              </template>
            </a-table>

            <div v-if="apr.status === 'PENDING'" class="approval-action-bar">
              <a-input
                v-model="approvalComments[apr.request_id]"
                size="small"
                placeholder="填写审批意见（可选）"
                style="flex: 1"
              />
              <a-space size="mini">
                <a-button
                  size="small"
                  type="primary"
                  status="success"
                  :loading="reviewingId === apr.request_id"
                  @click="handleReviewApproval(apr.request_id, 'APPROVE')"
                >
                  审批通过并生效
                </a-button>
                <a-button
                  size="small"
                  status="danger"
                  :loading="reviewingId === apr.request_id"
                  @click="handleReviewApproval(apr.request_id, 'REJECT')"
                >
                  驳回
                </a-button>
                <a-button
                  size="small"
                  :loading="reviewingId === apr.request_id"
                  @click="handleWithdrawApproval(apr.request_id)"
                >
                  撤回
                </a-button>
              </a-space>
            </div>
            <div v-else style="font-size: 11.5px; color: var(--dmp-text-secondary)">
              处理人：{{ apr.reviewer || '-' }} · 意见：{{ apr.review_comment || '无' }} · {{ apr.reviewed_at || '' }}
            </div>
          </div>
        </div>
      </a-spin>
    </a-drawer>

    <!-- P1 指标阈值与波动异常监控告警抽屉 -->
    <a-drawer
      v-model:visible="alertDrawerVisible"
      title="指标异常监控告警规则（DuckDB 实时巡检）"
      :width="820"
      :footer="false"
    >
      <div class="modifier-drawer-head">
        <a-space size="small">
          <a-select v-model="alertMetricFilter" size="small" allow-clear placeholder="全部监控指标" style="width: 220px">
            <a-option v-for="m in metrics" :key="m.metric_code" :value="m.metric_code">
              {{ m.metric_name }} ({{ m.metric_code }})
            </a-option>
          </a-select>
          <a-tag size="small" bordered>共 {{ filteredMetricAlerts.length }} 条规则</a-tag>
        </a-space>
        <a-space size="small">
          <a-button size="small" type="outline" :loading="evaluatingAllAlerts" @click="evaluateAllAlertsNow">
            一键全量巡检
          </a-button>
          <a-button type="primary" size="small" @click="startNewAlertRule">新建告警规则</a-button>
        </a-space>
      </div>

      <!-- 新建 / 编辑告警规则内联表单 -->
      <div v-if="alertFormVisible" class="modifier-form-card">
        <div class="detail-section-title" style="margin-bottom: 10px">
          {{ alertIsEdit ? `编辑告警规则 · ${alertForm.ruleCode}` : '新建指标异常告警规则' }}
        </div>
        <a-form :model="alertForm" layout="vertical" size="small">
          <a-row :gutter="10">
            <a-col :span="8">
              <a-form-item label="规则编码" required>
                <a-input v-model="alertForm.ruleCode" :disabled="alertIsEdit" placeholder="如 alert_gmv_drop" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="规则名称" required>
                <a-input v-model="alertForm.ruleName" placeholder="如 实付金额日环比暴跌监控" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="监控指标" required>
                <a-select v-model="alertForm.metricCode" allow-search>
                  <a-option v-for="m in metrics" :key="m.metric_code" :value="m.metric_code">
                    {{ m.metric_name }} ({{ m.metric_code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="10">
            <a-col :span="7">
              <a-form-item label="监控类型" required>
                <a-select v-model="alertForm.checkType">
                  <a-option value="THRESHOLD_GT">指标值大于阈值 (&gt;)</a-option>
                  <a-option value="THRESHOLD_LT">指标值小于阈值 (&lt;)</a-option>
                  <a-option value="DOD_DROP_PCT">日环比下跌超 (%)</a-option>
                  <a-option value="DOD_SPIKE_PCT">日环比飙升超 (%)</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="5">
              <a-form-item label="阈值" required>
                <a-input-number v-model="alertForm.thresholdValue" style="width: 100%" />
              </a-form-item>
            </a-col>
            <a-col :span="5">
              <a-form-item label="告警级别">
                <a-select v-model="alertForm.severity">
                  <a-option value="WARN">WARN · 警告</a-option>
                  <a-option value="CRITICAL">CRITICAL · 严重</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="7">
              <a-form-item label="通知渠道">
                <a-select v-model="alertForm.channelCode" allow-clear placeholder="可选：选择告警渠道">
                  <a-option v-for="ch in alertChannels" :key="ch.channel_code" :value="ch.channel_code">
                    {{ ch.channel_name }} ({{ ch.channel_type }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <div style="display: flex; justify-content: flex-end; gap: 8px">
            <a-button size="small" @click="alertFormVisible = false">取消</a-button>
            <a-button type="primary" size="small" :loading="alertSaving" @click="submitAlertRule">
              {{ alertIsEdit ? '更新规则' : '创建规则' }}
            </a-button>
          </div>
        </a-form>
      </div>

      <a-table
        :data="filteredMetricAlerts"
        :pagination="false"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="规则 / 目标指标" :width="190">
            <template #cell="{ record }">
              <div style="font-weight: 600">{{ record.rule_name }}</div>
              <div style="font-size: 11px; color: var(--dmp-text-secondary)">
                <code>{{ record.metric_code }}</code> · {{ record.severity }}
              </div>
            </template>
          </a-table-column>
          <a-table-column title="检测条件" :width="150">
            <template #cell="{ record }">
              <a-tag size="small" color="arcoblue" bordered>
                {{ checkTypeLabel(record.check_type) }} {{ record.threshold_value }}{{ record.check_type?.includes('PCT') ? '%' : '' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="最近巡检结果">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-tag :color="alertStatusColor(record.last_status)" size="small" bordered>
                  {{ record.last_status || 'PENDING' }}
                </a-tag>
                <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                  {{ record.last_message || '尚未巡检' }}
                </span>
              </a-space>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="180">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button
                  size="small"
                  type="outline"
                  :loading="evaluatingRuleCode === record.rule_code"
                  @click="evaluateAlertNow(record.rule_code)"
                >
                  立即巡检
                </a-button>
                <a-button size="small" @click="editAlertRule(record)">编辑</a-button>
                <a-popconfirm content="确认删除该告警规则？" type="warning" @ok="removeAlertRule(record.rule_code)">
                  <a-button size="small" status="danger">删除</a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </a-drawer>

    <!-- 指标下线变更影响面警告弹窗 -->
    <a-modal
      v-model:visible="impactModalVisible"
      :title="`下线影响面评估 · ${impactTarget?.metric_name || ''} (${impactTarget?.metric_code || ''})`"
      :width="620"
      :footer="false"
    >
      <a-spin :loading="impactLoading" style="width: 100%">
        <template v-if="impactData">
          <a-alert v-if="impactData.blockingCount > 0" type="warning" style="margin-bottom: 14px">
            检测到 <b>{{ impactData.blockingCount }}</b> 处下游资产正在引用该指标，直接下线可能导致下游指标或看板/报表异常。
          </a-alert>
          <a-alert v-else type="success" style="margin-bottom: 14px">
            影响面检查通过：当前无下游活跃指标、数据应用或报表引用，可安全下线。
          </a-alert>

          <div v-if="impactData.downstreamMetrics?.length" class="impact-block">
            <div class="impact-block-title">下游派生/复合指标（{{ impactData.downstreamMetrics.length }}）</div>
            <a-space wrap size="mini">
              <a-tag v-for="m in impactData.downstreamMetrics" :key="m.metricCode" color="purple" bordered>
                {{ m.metricName }} ({{ m.metricCode }}) · {{ statusLabel(m.status) }}
              </a-tag>
            </a-space>
          </div>

          <div v-if="impactData.dataApps?.length" class="impact-block">
            <div class="impact-block-title">关联数据应用 / 分析视图（{{ impactData.dataApps.length }}）</div>
            <a-space wrap size="mini">
              <a-tag v-for="a in impactData.dataApps" :key="a.appId" color="arcoblue" bordered>
                {{ a.name }} ({{ a.owner || '未指定负责人' }})
              </a-tag>
            </a-space>
          </div>

          <div v-if="impactData.reports?.length" class="impact-block">
            <div class="impact-block-title">关联中国式报表模板（{{ impactData.reports.length }}）</div>
            <a-space wrap size="mini">
              <a-tag v-for="r in impactData.reports" :key="r.reportId" color="orange" bordered>
                {{ r.name }} ({{ r.status || '-' }})
              </a-tag>
            </a-space>
          </div>

          <div class="modal-footer-bar" style="margin-top: 14px">
            <a-button size="small" @click="impactModalVisible = false">取消</a-button>
            <a-space>
              <a-button
                v-if="impactData.blockingCount === 0"
                type="primary"
                status="warning"
                size="small"
                :loading="impactSubmitting"
                @click="confirmDeprecate(false)"
              >
                确认下线
              </a-button>
              <a-button
                v-else
                type="primary"
                status="danger"
                size="small"
                :loading="impactSubmitting"
                @click="confirmDeprecate(true)"
              >
                已知晓风险，强制下线
              </a-button>
            </a-space>
          </div>
        </template>
      </a-spin>
    </a-modal>

    <!-- 业务限定词库管理抽屉 -->
    <a-drawer
      v-model:visible="modifierDrawerVisible"
      title="可复用业务限定词库（OneData Modifiers）"
      :width="760"
      :footer="false"
    >
      <div class="modifier-drawer-head">
        <a-space size="small">
          <a-select v-model="modifierModelFilter" size="small" allow-clear placeholder="全部语义模型" style="width: 220px">
            <a-option v-for="m in models" :key="m.model_code" :value="m.model_code">
              {{ m.model_name }} ({{ m.model_code }})
            </a-option>
          </a-select>
          <a-tag size="small" bordered>共 {{ filteredModifiers.length }} 条限定词</a-tag>
        </a-space>
        <a-button type="primary" size="small" @click="startNewModifier">新建限定词</a-button>
      </div>

      <!-- 新建 / 编辑限定词内联表单 -->
      <div v-if="modifierFormVisible" class="modifier-form-card">
        <div class="detail-section-title" style="margin-bottom: 10px">
          {{ modifierIsEdit ? `编辑业务限定词 · ${modifierForm.modifierCode}` : '新建业务限定词' }}
        </div>
        <a-form :model="modifierForm" layout="vertical" size="small">
          <a-row :gutter="10">
            <a-col :span="8">
              <a-form-item label="限定词编码" required>
                <a-input v-model="modifierForm.modifierCode" :disabled="modifierIsEdit" placeholder="如 mod_channel_ios" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="限定词名称" required>
                <a-input v-model="modifierForm.modifierName" placeholder="如 iOS 端渠道" />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="所属语义模型" required>
                <a-select v-model="modifierForm.modelCode">
                  <a-option v-for="m in models" :key="m.model_code" :value="m.model_code">
                    {{ m.model_name }} ({{ m.model_code }})
                  </a-option>
                </a-select>
              </a-form-item>
            </a-col>
          </a-row>
          <a-row :gutter="10">
            <a-col :span="16">
              <a-form-item label="SQL 限定条件表达式（事实表别名为 t）" required>
                <a-input
                  v-model="modifierForm.filterExpr"
                  placeholder="例如：t.channel_code = 'IOS' 或 t.pay_amt >= 500"
                  style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
                />
              </a-form-item>
            </a-col>
            <a-col :span="8">
              <a-form-item label="负责人">
                <a-input v-model="modifierForm.owner" placeholder="biz_ops" />
              </a-form-item>
            </a-col>
          </a-row>
          <a-form-item label="口径说明">
            <a-input v-model="modifierForm.description" placeholder="说明该业务限定条件的业务含义与适用场景" />
          </a-form-item>
          <div style="display: flex; justify-content: flex-end; gap: 8px">
            <a-button size="small" @click="modifierFormVisible = false">取消</a-button>
            <a-button type="primary" size="small" :loading="modifierSaving" @click="submitModifier">
              {{ modifierIsEdit ? '保存并联动派生指标' : '创建限定词' }}
            </a-button>
          </div>
        </a-form>
      </div>

      <a-table
        :data="filteredModifiers"
        :pagination="false"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="限定词" :width="170">
            <template #cell="{ record }">
              <div style="font-weight: 600">{{ record.modifier_name }}</div>
              <code style="font-size: 11px; color: var(--dmp-text-secondary)">{{ record.modifier_code }}</code>
            </template>
          </a-table-column>
          <a-table-column title="所属模型" :width="130">
            <template #cell="{ record }">
              <a-tag color="arcoblue" size="small" bordered>{{ record.model_code }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="SQL 条件表达式">
            <template #cell="{ record }">
              <code style="font-size: 11.5px">{{ record.filter_expr }}</code>
              <div v-if="record.description" style="font-size: 11px; color: var(--dmp-text-secondary); margin-top: 2px">
                {{ record.description }}
              </div>
            </template>
          </a-table-column>
          <a-table-column title="引用指标" :width="95">
            <template #cell="{ record }">
              <a-tooltip
                :content="
                  record.referencedMetrics?.length
                    ? `引用指标：${record.referencedMetrics.join(', ')}`
                    : '暂未被指标引用'
                "
              >
                <a-tag :color="record.referencedCount > 0 ? 'purple' : 'gray'" size="small" bordered>
                  {{ record.referencedCount || 0 }} 个
                </a-tag>
              </a-tooltip>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="130">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="small" @click="editModifier(record)">编辑</a-button>
                <a-popconfirm
                  content="确认删除该业务限定词？"
                  type="warning"
                  @ok="removeModifier(record.modifier_code)"
                >
                  <a-button size="small" status="danger" :disabled="record.referencedCount > 0">删除</a-button>
                </a-popconfirm>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </a-drawer>

    <!-- 指标详情抽屉（实时汇总值 + 按日趋势微图 + 口径、限定词、合规巡检、热度与 DWS 加速覆盖） -->
    <a-drawer
      v-model:visible="detailVisible"
      :title="`指标详情 · ${detailMetric?.metric_name || ''} (${detailMetric?.metric_code || ''})`"
      :width="660"
      :footer="false"
    >
      <template v-if="detailMetric">
        <!-- 实时数值与快捷下钻 -->
        <div class="detail-hero">
          <div>
            <div style="font-size: 12px; color: var(--dmp-text-secondary)">当前全量实时试算值</div>
            <div class="detail-hero-val">
              {{ detailLoading ? '计算中...' : detailTotalDisplay }}
              <span class="detail-hero-unit">{{ detailMetric.unit || '' }}</span>
            </div>
          </div>
          <a-space wrap size="mini">
            <a-button size="small" @click="openAttributionDrawer(detailMetric)">异动归因</a-button>
            <a-button size="small" @click="openAlertDrawer(detailMetric.metric_code)">配置告警</a-button>
            <a-button size="small" @click="emit('trace-lineage', `metric:${detailMetric.metric_code}`)">血缘溯源</a-button>
            <a-button size="small" @click="openEditModal(detailMetric)">编辑口径</a-button>
            <a-button type="primary" size="small" @click="emit('navigate', 'adhoc')">自助下钻</a-button>
          </a-space>
        </div>

        <!-- 合规巡检诊断 -->
        <div v-if="detailMetric.complianceIssues?.length" class="detail-section">
          <a-alert :type="detailMetric.complianceLevel === 'FAIL' ? 'error' : 'warning'">
            <div style="font-weight: 600; margin-bottom: 4px">
              规范巡检评分：{{ detailMetric.complianceScore }} 分（待改进 {{ detailMetric.complianceIssues.length }} 项）
            </div>
            <ul style="margin: 0; padding-left: 16px; font-size: 12px">
              <li v-for="(iss, idx) in detailMetric.complianceIssues" :key="idx">{{ iss }}</li>
            </ul>
          </a-alert>
        </div>

        <!-- 按日趋势微图 -->
        <div class="detail-section">
          <div class="detail-section-title">近期按日趋势预览</div>
          <a-spin :loading="detailLoading" style="width: 100%">
            <div v-if="detailTrendPoints.length" class="trend-box">
              <svg viewBox="0 0 560 155" class="trend-svg" preserveAspectRatio="none">
                <path :d="detailTrendAreaPath" fill="rgba(22, 93, 255, 0.10)" />
                <path :d="detailTrendPath" fill="none" stroke="#165dff" stroke-width="2.2" />
                <g v-for="(pt, idx) in detailTrendPoints" :key="idx">
                  <circle :cx="pt.x" :cy="pt.y" r="3.5" fill="#fff" stroke="#165dff" stroke-width="2">
                    <title>{{ pt.label }}: {{ formatNum(pt.raw) }}</title>
                  </circle>
                  <text
                    v-if="detailTrendPoints.length <= 10 || idx % Math.ceil(detailTrendPoints.length / 6) === 0"
                    :x="pt.x"
                    y="146"
                    text-anchor="middle"
                    font-size="10"
                    fill="var(--dmp-text-secondary)"
                  >
                    {{ pt.shortLabel }}
                  </text>
                </g>
              </svg>
            </div>
            <a-empty v-else description="暂无趋势数据" />
          </a-spin>
        </div>

        <!-- 业务口径与技术元数据 -->
        <div class="detail-section">
          <div class="detail-section-title">口径与治理元数据</div>
          <a-descriptions :column="2" size="small" bordered>
            <a-descriptions-item label="指标类型">{{ typeLabel(detailMetric.metric_type) }}</a-descriptions-item>
            <a-descriptions-item label="状态 / 版本">
              <a-tag :color="statusColor(detailMetric.status)" size="small" bordered>{{ statusLabel(detailMetric.status) }}</a-tag>
              v{{ detailMetric.current_version || 1 }}
            </a-descriptions-item>
            <a-descriptions-item label="认证 / 安全密级">
              <a-space size="mini">
                <a-tag :color="certColor(detailMetric.certLevel)" size="small" bordered>
                  {{ certLabel(detailMetric.certLevel) }}
                </a-tag>
                <a-tag :color="securityColor(detailMetric.securityLevel)" size="small" bordered>
                  {{ detailMetric.securityLevel || 'L2' }}
                </a-tag>
              </a-space>
            </a-descriptions-item>
            <a-descriptions-item label="合规巡检">
              <a-tag :color="complianceColor(detailMetric.complianceLevel)" size="small" bordered>
                {{ detailMetric.complianceScore ?? 100 }} 分 ({{ detailMetric.complianceLevel || 'PASS' }})
              </a-tag>
            </a-descriptions-item>
            <a-descriptions-item label="所属模型">{{ detailMetric.model_code }}</a-descriptions-item>
            <a-descriptions-item label="底层物理表">
              <a-link v-if="detailPhysicalTable" @click="openPhysicalTableForMetric(detailMetric)">
                {{ detailPhysicalTable }}
              </a-link>
              <span v-else>-</span>
            </a-descriptions-item>
            <a-descriptions-item label="30日查询热度">
              <a-space size="mini">
                <a-tag :color="heatColor(detailMetric.heatLevel)" size="small" bordered>
                  {{ heatLabel(detailMetric.heatLevel) }}
                </a-tag>
                <span>{{ detailMetric.queryCount30d ?? 0 }} 次</span>
              </a-space>
            </a-descriptions-item>
            <a-descriptions-item label="最近查询时间">{{ detailMetric.lastQueriedAt || '近30日无记录' }}</a-descriptions-item>
            <a-descriptions-item label="业务限定词">
              <a-space v-if="detailMetric.modifierDetails?.length" wrap size="mini">
                <a-tag
                  v-for="mod in detailMetric.modifierDetails"
                  :key="mod.modifierCode"
                  size="small"
                  color="cyan"
                  bordered
                  :title="mod.filterExpr"
                >
                  {{ mod.modifierName }}
                </a-tag>
              </a-space>
              <span v-else>无</span>
            </a-descriptions-item>
            <a-descriptions-item label="统计时间窗">
              <a-tag
                v-if="detailMetric.timeWindowCfg?.type && detailMetric.timeWindowCfg.type !== 'NONE'"
                size="small"
                color="orange"
                bordered
              >
                {{ timeWindowLabel(detailMetric.timeWindowCfg.type) }}
              </a-tag>
              <span v-else>随查询日期范围</span>
            </a-descriptions-item>
            <a-descriptions-item label="治理标签" :span="2">
              <a-space v-if="detailMetric.tags?.length" wrap size="mini">
                <a-tag v-for="tg in detailMetric.tags" :key="tg" size="small" color="gray" bordered>{{ tg }}</a-tag>
              </a-space>
              <span v-else>暂无标签</span>
            </a-descriptions-item>
            <a-descriptions-item label="业务域">{{ detailMetric.domain_code || '-' }}</a-descriptions-item>
            <a-descriptions-item label="负责人">{{ detailMetric.biz_owner || '-' }} / {{ detailMetric.tech_owner || '-' }}</a-descriptions-item>
            <a-descriptions-item label="业务口径" :span="2">{{ detailMetric.biz_caliber || '暂无说明' }}</a-descriptions-item>
          </a-descriptions>
        </div>

        <div v-if="detailMetric.dependsOn?.length || detailMetric.referencedBy?.length" class="detail-section">
          <div class="detail-section-title">指标依赖与血缘影响</div>
          <div class="detail-dep-grid">
            <div class="detail-dep-row">
              <span class="detail-dep-lbl">上游依赖指标</span>
              <a-space v-if="detailMetric.dependsOn?.length" wrap size="mini">
                <a-tag
                  v-for="dep in detailMetric.dependsOn"
                  :key="'up_' + dep"
                  size="small"
                  color="arcoblue"
                  bordered
                  style="cursor: pointer"
                  @click="jumpToMetricByCode(dep)"
                >
                  {{ metricNameByCode(dep) }} ({{ dep }})
                </a-tag>
              </a-space>
              <span v-else class="detail-dep-empty">无（原子定义）</span>
            </div>
            <div class="detail-dep-row">
              <span class="detail-dep-lbl">下游引用影响</span>
              <a-space v-if="detailMetric.referencedBy?.length" wrap size="mini">
                <a-tag
                  v-for="refCode in detailMetric.referencedBy"
                  :key="'dn_' + refCode"
                  size="small"
                  color="purple"
                  bordered
                  style="cursor: pointer"
                  @click="jumpToMetricByCode(refCode)"
                >
                  {{ metricNameByCode(refCode) }} ({{ refCode }})
                </a-tag>
              </a-space>
              <span v-else class="detail-dep-empty">暂无下游复合指标引用</span>
            </div>
          </div>
        </div>

        <div class="detail-section">
          <div class="detail-section-title">技术计算公式 (SQL)</div>
          <div class="dmp-code-block" style="font-size: 12px">{{ detailMetric.formula_expr || '-' }}</div>
          <template v-if="detailMetric.resolveError">
            <a-alert type="error" style="margin-top: 8px">{{ detailMetric.resolveError }}</a-alert>
          </template>
          <template v-else-if="detailMetric.resolvedFormula && detailMetric.resolvedFormula !== detailMetric.formula_expr">
            <div class="detail-section-title" style="margin-top: 10px; font-size: 12px; color: var(--dmp-text-secondary)">
              展开后的可执行 SQL（含限定词与时间窗）
            </div>
            <div class="dmp-code-block" style="font-size: 11.5px">{{ detailMetric.resolvedFormula }}</div>
          </template>
        </div>

        <div class="detail-section">
          <div class="detail-section-title">DWS 预聚合加速覆盖</div>
          <a-space v-if="coveringPreAggs.length" wrap>
            <a-tag v-for="pa in coveringPreAggs" :key="pa" color="purple" bordered>{{ pa }}</a-tag>
          </a-space>
          <span v-else style="font-size: 12px; color: var(--dmp-text-secondary)">
            暂未被 DWS 预聚合宽表覆盖（查询时将自动回退明细表动态计算）
          </span>
        </div>
      </template>
    </a-drawer>

    <!-- 版本历史与快照 Diff 对比抽屉 -->
    <a-drawer
      v-model:visible="verDrawerVisible"
      :title="`版本历史与快照对比 · ${activeVersionMetric?.metric_code || ''}`"
      :width="680"
      :footer="false"
    >
      <a-empty v-if="!versions.length" description="暂无历史版本快照" />
      <div v-else class="version-list">
        <div v-for="ver in versions" :key="ver.version_no" class="version-card">
          <div class="version-head">
            <a-space size="small">
              <a-tag color="arcoblue" bordered>v{{ ver.version_no }}</a-tag>
              <span style="font-weight: 600; font-size: 13px">{{ ver.change_log || '更新指标' }}</span>
              <a-tag v-if="ver.version_no === activeVersionMetric?.current_version" color="green" size="small">当前生效</a-tag>
            </a-space>
            <a-space size="small">
              <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                {{ ver.published_by }} · {{ ver.published_at || '' }}
              </span>
              <a-button
                v-if="ver.version_no !== activeVersionMetric?.current_version"
                size="small"
                type="outline"
                @click="rollback(ver.version_no)"
              >
                回滚至此版本
              </a-button>
            </a-space>
          </div>

          <div v-if="ver.parsed" class="version-body">
            <div v-if="ver.diffs.length" style="margin-bottom: 8px">
              <a-space wrap size="mini">
                <a-tag v-for="d in ver.diffs" :key="d" size="small" color="orange" bordered>{{ d }}</a-tag>
              </a-space>
            </div>
            <div class="ver-row">
              <span class="ver-lbl">公式：</span>
              <code class="ver-code">{{ ver.parsed.formulaExpr || '-' }}</code>
            </div>
            <div class="ver-row">
              <span class="ver-lbl">口径：</span>
              <span>{{ ver.parsed.bizCaliber || '-' }}</span>
            </div>
            <div class="ver-row">
              <span class="ver-lbl">单位 / 状态：</span>
              <span>{{ ver.parsed.unit || '-' }} · {{ ver.parsed.status || 'published' }}</span>
            </div>
          </div>
        </div>
      </div>
    </a-drawer>

    <!-- P2 治理健康大盘与重复口径检测抽屉 -->
    <a-drawer
      v-model:visible="govDrawerVisible"
      title="指标治理健康大盘与重复口径检测"
      :width="880"
      :footer="false"
    >
      <div class="modifier-drawer-head">
        <a-space size="small">
          <a-select
            v-model="govModelFilter"
            size="small"
            allow-clear
            placeholder="全部语义模型"
            style="width: 220px"
            @change="loadGovernanceOverview"
          >
            <a-option v-for="m in models" :key="m.model_code" :value="m.model_code">
              {{ m.model_name }} ({{ m.model_code }})
            </a-option>
          </a-select>
          <a-button size="small" :loading="govLoading" @click="loadGovernanceOverview">刷新大盘</a-button>
        </a-space>
        <a-space size="small">
          <a-button size="small" type="outline" @click="exportDictionary">导出字典 (JSON)</a-button>
          <a-button size="small" type="outline" @click="openImportModal">导入字典</a-button>
        </a-space>
      </div>

      <a-spin :loading="govLoading" style="width: 100%">
        <template v-if="govData">
          <div class="gov-kpi-grid">
            <div class="gov-kpi-card">
              <div class="gov-kpi-label">总指标 / 已发布</div>
              <div class="gov-kpi-val">
                {{ govData.kpis?.totalMetrics ?? 0 }}
                <span class="gov-kpi-sub">/ {{ govData.kpis?.publishedCount ?? 0 }}</span>
              </div>
            </div>
            <div class="gov-kpi-card">
              <div class="gov-kpi-label">认证覆盖率</div>
              <div class="gov-kpi-val">
                {{ govData.kpis?.certifiedRate ?? 0 }}%
                <span class="gov-kpi-sub">(金{{ govData.kpis?.goldCount ?? 0 }}/银{{ govData.kpis?.silverCount ?? 0 }})</span>
              </div>
            </div>
            <div class="gov-kpi-card">
              <div class="gov-kpi-label">平均合规评分</div>
              <div class="gov-kpi-val">
                {{ govData.kpis?.avgComplianceScore ?? 0 }}
                <span class="gov-kpi-sub">分</span>
              </div>
            </div>
            <div class="gov-kpi-card">
              <div class="gov-kpi-label">零查询僵尸指标</div>
              <div class="gov-kpi-val" style="color: #ff7d00">
                {{ govData.kpis?.zombieCount ?? 0 }}
              </div>
            </div>
            <div class="gov-kpi-card">
              <div class="gov-kpi-label">疑似重复口径组</div>
              <div class="gov-kpi-val" :style="{ color: (govData.kpis?.duplicateGroupCount ?? 0) > 0 ? '#f53f3f' : '#00b42a' }">
                {{ govData.kpis?.duplicateGroupCount ?? 0 }}
              </div>
            </div>
            <div class="gov-kpi-card">
              <div class="gov-kpi-label">待审批 / 启用告警</div>
              <div class="gov-kpi-val">
                {{ govData.kpis?.pendingApprovals ?? 0 }}
                <span class="gov-kpi-sub">/ {{ govData.kpis?.enabledAlerts ?? 0 }}</span>
              </div>
            </div>
          </div>

          <div v-if="govData.issueBreakdown?.length" class="detail-section">
            <div class="detail-section-title">规范巡检问题分布</div>
            <a-space wrap size="small">
              <a-tag v-for="iss in govData.issueBreakdown" :key="iss.category" color="orange" bordered>
                {{ iss.category }} · {{ iss.count }} 项
              </a-tag>
            </a-space>
          </div>

          <div class="detail-section">
            <div class="detail-section-title">
              疑似重复口径组（{{ govData.duplicates?.length || 0 }}）
            </div>
            <a-empty v-if="!govData.duplicates?.length" description="未检测到公式完全一致或名称高度相似的重复指标" />
            <div v-else class="version-list">
              <div v-for="(grp, gIdx) in govData.duplicates" :key="gIdx" class="dup-group-card">
                <div class="version-head" style="margin-bottom: 6px">
                  <a-space size="small">
                    <a-tag :color="grp.groupType === 'EXACT_FORMULA' ? 'red' : 'orange'" size="small">
                      {{ grp.groupType === 'EXACT_FORMULA' ? '公式完全一致' : '名称高度相似' }}
                    </a-tag>
                    <span style="font-size: 12.5px; font-weight: 600">{{ grp.reason }}</span>
                  </a-space>
                  <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                    共 {{ grp.metrics?.length || 0 }} 个成员
                  </span>
                </div>
                <div class="dup-member-list">
                  <div v-for="mem in grp.metrics || []" :key="mem.metricCode" class="dup-member-row">
                    <a-space size="small" wrap>
                      <span style="font-weight: 600">{{ mem.metricName }}</span>
                      <code style="font-size: 11.5px">{{ mem.metricCode }}</code>
                      <a-tag size="small" :color="statusColor(mem.status)" bordered>{{ statusLabel(mem.status) }}</a-tag>
                      <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                        近30日 {{ mem.queryCount30d ?? 0 }} 次
                      </span>
                    </a-space>
                    <a-space size="mini">
                      <a-button size="mini" type="outline" @click="jumpToMetricByCode(mem.metricCode)">详情</a-button>
                      <a-button
                        v-if="mem.status === 'published'"
                        size="mini"
                        status="warning"
                        @click="submitDeprecateForCode(mem.metricCode, mem.metricName)"
                      >
                        提交下线审批
                      </a-button>
                    </a-space>
                  </div>
                </div>
              </div>
            </div>
          </div>

          <div class="detail-section">
            <div class="detail-section-title">待关注指标清单（低合规分或零查询）</div>
            <a-table
              :data="govData.attentionMetrics || []"
              :pagination="{ pageSize: 6 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="指标" :width="200">
                  <template #cell="{ record }">
                    <div style="font-weight: 600">{{ record.metricName }}</div>
                    <code style="font-size: 11px; color: var(--dmp-text-secondary)">{{ record.metricCode }}</code>
                  </template>
                </a-table-column>
                <a-table-column title="合规分" :width="82">
                  <template #cell="{ record }">
                    <a-tag :color="complianceColor(record.complianceLevel)" size="small" bordered>
                      {{ record.complianceScore ?? 0 }}分
                    </a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="热度" :width="88">
                  <template #cell="{ record }">
                    <a-tag :color="heatColor(record.heatLevel)" size="small" bordered>
                      {{ heatLabel(record.heatLevel) }}
                    </a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="问题明细">
                  <template #cell="{ record }">
                    <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                      {{ (record.complianceIssues || []).join('；') || '近30日零查询' }}
                    </span>
                  </template>
                </a-table-column>
                <a-table-column title="操作" :width="80">
                  <template #cell="{ record }">
                    <a-button size="mini" @click="editMetricByCode(record.metricCode)">编辑</a-button>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </div>
        </template>
      </a-spin>
    </a-drawer>

    <!-- P2 多维异动归因分析抽屉 -->
    <a-drawer
      v-model:visible="attrDrawerVisible"
      :title="`多维异动归因分析 · ${attrMetric?.metric_name || ''} (${attrMetric?.metric_code || ''})`"
      :width="840"
      :footer="false"
    >
      <div class="modifier-drawer-head" style="flex-wrap: wrap">
        <a-space wrap size="small">
          <a-input
            v-model="attrParams.baselineDate"
            size="small"
            allow-clear
            placeholder="基期 YYYY-MM-DD（留空自动取倒数第2日）"
            style="width: 215px"
          />
          <a-input
            v-model="attrParams.currentDate"
            size="small"
            allow-clear
            placeholder="当期 YYYY-MM-DD（留空自动取最新日）"
            style="width: 215px"
          />
          <a-input
            v-model="attrParams.dimension"
            size="small"
            allow-clear
            placeholder="指定维度编码（可选）"
            style="width: 150px"
          />
        </a-space>
        <a-button type="primary" size="small" :loading="attrLoading" @click="runAttribution">
          重新归因分析
        </a-button>
      </div>

      <a-spin :loading="attrLoading" style="width: 100%">
        <template v-if="attrData">
          <a-alert v-if="!attrData.sufficientData" type="warning" style="margin-bottom: 12px">
            {{ attrData.message || '可用日期数据不足两期，暂无法进行日对比归因分析' }}
          </a-alert>
          <template v-else>
            <div class="attr-hero">
              <div>
                <div style="font-size: 12px; color: var(--dmp-text-secondary)">
                  对比周期：{{ attrData.baselineDate }} → {{ attrData.currentDate }}
                </div>
                <div style="display: flex; align-items: baseline; gap: 12px; margin-top: 4px; flex-wrap: wrap">
                  <span style="font-size: 13px; color: var(--dmp-text-secondary)">
                    基期：<b>{{ formatNum(attrData.baselineTotal) }}</b>
                  </span>
                  <span style="font-size: 13px; color: var(--dmp-text-secondary)">
                    当期：<b>{{ formatNum(attrData.currentTotal) }}</b> {{ attrData.unit || '' }}
                  </span>
                  <a-tag
                    size="small"
                    :color="(attrData.totalDelta ?? 0) >= 0 ? 'green' : 'red'"
                    bordered
                  >
                    变化 {{ (attrData.totalDelta ?? 0) >= 0 ? '+' : '' }}{{ formatNum(attrData.totalDelta) }}
                    ({{ attrData.totalDeltaPct !== null && attrData.totalDeltaPct !== undefined ? `${attrData.totalDeltaPct}%` : '-' }})
                  </a-tag>
                </div>
              </div>
            </div>

            <a-empty v-if="!attrData.dimensions?.length" description="当前模型暂无可下钻的业务维度" />
            <div v-else class="version-list">
              <div v-for="dim in attrData.dimensions" :key="dim.dimCode" class="version-card">
                <div class="version-head" style="margin-bottom: 8px; flex-wrap: wrap; gap: 8px">
                  <a-space size="small">
                    <span style="font-weight: 600; font-size: 13px">{{ dim.dimName }}</span>
                    <code style="font-size: 11.5px; color: var(--dmp-text-secondary)">{{ dim.dimCode }}</code>
                  </a-space>
                  <a-tag v-if="dim.topDriver" size="small" color="purple" bordered>
                    头号归因项：{{ dim.topDriver.dimValue }}（贡献 {{ dim.topDriver.contributionPct }}%）
                  </a-tag>
                </div>
                <a-table
                  :data="dim.items || []"
                  :pagination="false"
                  size="mini"
                  :bordered="{ wrapper: true, cell: false }"
                >
                  <template #columns>
                    <a-table-column title="维度值" data-index="dimValue" />
                    <a-table-column title="基期值" :width="110">
                      <template #cell="{ record }">{{ formatNum(record.baselineValue) }}</template>
                    </a-table-column>
                    <a-table-column title="当期值" :width="110">
                      <template #cell="{ record }">{{ formatNum(record.currentValue) }}</template>
                    </a-table-column>
                    <a-table-column title="变化额" :width="110">
                      <template #cell="{ record }">
                        <span :style="{ color: record.delta >= 0 ? '#00b42a' : '#f53f3f', fontWeight: 500 }">
                          {{ record.delta >= 0 ? '+' : '' }}{{ formatNum(record.delta) }}
                        </span>
                      </template>
                    </a-table-column>
                    <a-table-column title="变化率" :width="95">
                      <template #cell="{ record }">
                        {{ record.changePct !== null && record.changePct !== undefined ? `${record.changePct}%` : '-' }}
                      </template>
                    </a-table-column>
                    <a-table-column title="贡献度" :width="95">
                      <template #cell="{ record }">
                        <a-tag size="small" color="arcoblue" bordered>
                          {{ record.contributionPct !== null && record.contributionPct !== undefined ? `${record.contributionPct}%` : '-' }}
                        </a-tag>
                      </template>
                    </a-table-column>
                  </template>
                </a-table>
              </div>
            </div>
          </template>
        </template>
      </a-spin>
    </a-drawer>

    <!-- P2 导入指标字典 JSON 弹窗 -->
    <a-modal
      v-model:visible="importModalVisible"
      title="导入标准指标字典 (JSON)"
      :width="680"
      :footer="false"
    >
      <a-form :model="importForm" layout="vertical" size="small">
        <a-form-item label="选择本地 JSON 文件（支持导出文件或 metrics 数组）">
          <input type="file" accept=".json,application/json" @change="onImportFileSelected" />
        </a-form-item>
        <a-form-item label="指标字典 JSON 内容" required>
          <a-textarea
            v-model="importForm.jsonText"
            :auto-size="{ minRows: 7, maxRows: 12 }"
            placeholder='粘贴导出的指标字典 JSON（包含 { "metrics": [...] } 或直接为指标数组）'
            style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 11.5px"
          />
        </a-form-item>
        <a-form-item label="导入策略">
          <a-space size="small">
            <a-switch v-model="importForm.overwrite" size="small" />
            <span style="font-size: 12px; color: var(--dmp-text-secondary)">
              {{ importForm.overwrite ? '覆盖已存在指标（生成新版本）' : '跳过已存在指标（仅新增）' }}
            </span>
          </a-space>
        </a-form-item>

        <a-alert v-if="importResult" :type="importResult.failedCount > 0 ? 'warning' : 'success'" style="margin-bottom: 12px">
          <div>
            导入完成：共 {{ importResult.total }} 项，成功导入 <b>{{ importResult.importedCount }}</b> 项，跳过
            <b>{{ importResult.skippedCount }}</b> 项，失败 <b>{{ importResult.failedCount }}</b> 项。
          </div>
          <ul v-if="importResult.failed?.length" style="margin: 6px 0 0; padding-left: 16px; font-size: 12px">
            <li v-for="f in importResult.failed" :key="f.metricCode">
              {{ f.metricCode }}：{{ f.reason }}
            </li>
          </ul>
        </a-alert>

        <div class="modal-footer-bar">
          <span style="font-size: 11.5px; color: var(--dmp-text-secondary)">
            Schema: mini-dmp-metric-dict/v1
          </span>
          <a-space size="small">
            <a-button size="small" @click="importModalVisible = false">关闭</a-button>
            <a-button type="primary" size="small" :loading="importing" @click="submitImportDictionary">
              开始导入
            </a-button>
          </a-space>
        </div>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const props = defineProps<{ initialTarget?: string }>();
const emit = defineEmits<{
  (e: 'navigate', menu: string): void;
  (e: 'open-modeling', tableCode: string): void;
  (e: 'trace-lineage', nodeId: string): void;
}>();

const metrics = ref<any[]>([]);
const models = ref<any[]>([]);
const modifiers = ref<any[]>([]);
const approvals = ref<any[]>([]);
const metricAlerts = ref<any[]>([]);
const alertChannels = ref<any[]>([]);
const keyword = ref('');
const modelSearchKeyword = ref('');
const modelFilter = ref<string | undefined>(undefined);
const typeFilter = ref<string | undefined>(undefined);
const certFilter = ref<string | undefined>(undefined);
const heatFilter = ref<string | undefined>(undefined);
const statusFilter = ref<string | undefined>(undefined);
const loading = ref(false);
const reloading = ref(false);

// Batch selection & actions
const selectedMetricCodes = ref<string[]>([]);
const batchSubmitting = ref(false);
const batchModalVisible = ref(false);
const batchModalAction = ref<'ADD_TAG' | 'ASSIGN_OWNER'>('ADD_TAG');
const batchModalForm = reactive({ tag: '', bizOwner: '', techOwner: '' });

// Modal state
const modalVisible = ref(false);
const isEdit = ref(false);
const saving = ref(false);
const approvalSubmitting = ref(false);
const formFactColumns = ref<Array<{ name: string; type: string }>>([]);
const trialLoading = ref(false);
const trialResult = ref<{ ok: boolean; value?: string; durationMs?: number; error?: string } | null>(null);

const derivedHelper = reactive({ baseMetric: '', condition: '' });
const compositeHelper = reactive({ numerator: '', denominator: '' });

const timeWindowOptions = [
  { value: 'NONE', label: '无时间窗（随查询日期范围）' },
  { value: 'ROLLING_7D', label: '滚动近 7 天 (ROLLING_7D)' },
  { value: 'ROLLING_30D', label: '滚动近 30 天 (ROLLING_30D)' },
  { value: 'MTD', label: '月至今 (MTD)' },
  { value: 'QTD', label: '季至今 (QTD)' },
  { value: 'YTD', label: '年至今 (YTD)' },
  { value: 'CUMULATIVE', label: '历史累计至基准日 (CUMULATIVE)' },
];

const metricForm = reactive({
  metricCode: '',
  metricName: '',
  metricType: 'ATOMIC',
  domainCode: 'trade',
  modelCode: 'sm_trade_order',
  aggType: 'SUM',
  formulaExpr: 'SUM(t.pay_amt)',
  modifierCodes: [] as string[],
  timeWindowType: 'NONE',
  certLevel: 'NONE',
  securityLevel: 'L2',
  tags: [] as string[],
  unit: '元',
  formatPattern: '#,##0.00',
  bizCaliber: '',
  techOwner: 'data_team',
  bizOwner: 'biz_ops',
  status: 'published',
  changeLog: '控制台发布',
});

// Approval Center Drawer
const approvalDrawerVisible = ref(false);
const approvalStatusFilter = ref<string>('ALL');
const approvalsLoading = ref(false);
const reviewingId = ref('');
const approvalComments = reactive<Record<string, string>>({});

// Metric Alert Rules Drawer
const alertDrawerVisible = ref(false);
const alertMetricFilter = ref<string | undefined>(undefined);
const alertFormVisible = ref(false);
const alertIsEdit = ref(false);
const alertSaving = ref(false);
const evaluatingRuleCode = ref('');
const alertForm = reactive({
  ruleCode: '',
  ruleName: '',
  metricCode: '',
  checkType: 'THRESHOLD_GT' as 'THRESHOLD_GT' | 'THRESHOLD_LT' | 'DOD_DROP_PCT' | 'DOD_SPIKE_PCT',
  thresholdValue: 0,
  severity: 'WARN' as 'WARN' | 'CRITICAL',
  channelCode: '' as string | undefined,
});

// Impact Modal (Deprecate Guard)
const impactModalVisible = ref(false);
const impactLoading = ref(false);
const impactSubmitting = ref(false);
const impactTarget = ref<any>(null);
const impactData = ref<any>(null);

// Business Modifier Library Drawer
const modifierDrawerVisible = ref(false);
const modifierModelFilter = ref<string | undefined>(undefined);
const modifierFormVisible = ref(false);
const modifierIsEdit = ref(false);
const modifierSaving = ref(false);
const modifierForm = reactive({
  modifierCode: '',
  modifierName: '',
  modelCode: 'sm_trade_order',
  filterExpr: '',
  description: '',
  owner: 'biz_ops',
});

// Detail Drawer
const detailVisible = ref(false);
const detailMetric = ref<any>(null);
const detailLoading = ref(false);
const detailTotal = ref<number | null>(null);
const detailTrendRaw = ref<Array<{ label: string; raw: number }>>([]);

// Version Drawer
const verDrawerVisible = ref(false);
const activeVersionMetric = ref<any>(null);
const versions = ref<any[]>([]);

// KPIs & Directory Tree
const atomicCount = computed(() => metrics.value.filter((m) => m.metric_type === 'ATOMIC').length);
const derivedCount = computed(() => metrics.value.filter((m) => m.metric_type === 'DERIVED').length);
const compositeCount = computed(() => metrics.value.filter((m) => m.metric_type === 'COMPOSITE').length);
const publishedCount = computed(() => metrics.value.filter((m) => (m.status || 'published') === 'published').length);
const hotCount = computed(() => metrics.value.filter((m) => m.heatLevel === 'HOT').length);
const warmCount = computed(() => metrics.value.filter((m) => m.heatLevel === 'WARM').length);
const zombieCount = computed(() => metrics.value.filter((m) => (m.heatLevel || 'ZOMBIE') === 'ZOMBIE').length);
const goldCount = computed(() => metrics.value.filter((m) => m.certLevel === 'GOLD').length);
const silverCount = computed(() => metrics.value.filter((m) => m.certLevel === 'SILVER').length);
const uncertifiedCount = computed(() => metrics.value.filter((m) => !m.certLevel || m.certLevel === 'NONE').length);
const pendingApprovalCount = computed(() => approvals.value.filter((a) => a.status === 'PENDING').length);

const modelDirectoryItems = computed(() => {
  const countMap = new Map<string, number>();
  for (const item of metrics.value) {
    const code = item.model_code || '未归属';
    countMap.set(code, (countMap.get(code) || 0) + 1);
  }
  const list = models.value.map((m) => ({
    code: m.model_code,
    name: m.model_name || m.model_code,
    count: countMap.get(m.model_code) || 0,
  }));
  for (const [code, count] of countMap.entries()) {
    if (!list.some((x) => x.code === code)) {
      list.push({ code, name: code, count });
    }
  }
  return list;
});

const filteredModelDirectoryItems = computed(() => {
  const q = modelSearchKeyword.value.trim().toLowerCase();
  if (!q) return modelDirectoryItems.value;
  return modelDirectoryItems.value.filter(
    (m) => m.name.toLowerCase().includes(q) || m.code.toLowerCase().includes(q)
  );
});

const currentModelTitle = computed(() => {
  if (!modelFilter.value) return '全部指标';
  const found = modelDirectoryItems.value.find((m) => m.code === modelFilter.value);
  return found ? found.name : modelFilter.value;
});

const hasActiveFilters = computed(() =>
  Boolean(
    keyword.value.trim() ||
      typeFilter.value ||
      certFilter.value ||
      heatFilter.value ||
      statusFilter.value
  )
);

function resetFilters() {
  keyword.value = '';
  typeFilter.value = undefined;
  certFilter.value = undefined;
  heatFilter.value = undefined;
  statusFilter.value = undefined;
}

const filteredModifiers = computed(() => {
  if (!modifierModelFilter.value) return modifiers.value;
  return modifiers.value.filter((m) => m.model_code === modifierModelFilter.value);
});

const filteredMetricAlerts = computed(() => {
  if (!alertMetricFilter.value) return metricAlerts.value;
  return metricAlerts.value.filter((r) => r.metric_code === alertMetricFilter.value);
});

const modifiersInFormModel = computed(() =>
  modifiers.value.filter((m) => m.model_code === metricForm.modelCode)
);

const formulaSnippets = [
  { label: 'SUM()', tpl: 'SUM(t.field)' },
  { label: 'COUNT(DISTINCT)', tpl: 'COUNT(DISTINCT t.field)' },
  { label: 'AVG()', tpl: 'AVG(t.field)' },
  { label: 'CASE WHEN', tpl: 'SUM(CASE WHEN t.flag = 1 THEN t.amt ELSE 0 END)' },
  { label: 'NULLIF 防除零', tpl: 'SUM(t.a) * 1.0 / NULLIF(SUM(t.b), 0)' },
];

function insertFormulaSnippet(tpl: string) {
  const cur = (metricForm.formulaExpr || '').trim();
  metricForm.formulaExpr = cur ? `${cur} ${tpl}` : tpl;
}

function insertMetricRef(code: string) {
  const token = `{{${code}}}`;
  const cur = (metricForm.formulaExpr || '').trim();
  metricForm.formulaExpr = cur ? `${cur} ${token}` : token;
}

const METRIC_REF_REGEX = /\{\{\s*([a-zA-Z_][a-zA-Z0-9_]*)\s*\}\}/g;

function buildLocalTimeWindowPredicate(winType: string, timeCol: string): string | null {
  if (!winType || winType === 'NONE') return null;
  const col = `CAST(t.${timeCol || 'pay_date'} AS DATE)`;
  const today = new Date().toISOString().slice(0, 10);
  if (winType === 'ROLLING_7D') return `${col} BETWEEN (DATE '${today}' - INTERVAL '6' DAY) AND DATE '${today}'`;
  if (winType === 'ROLLING_30D') return `${col} BETWEEN (DATE '${today}' - INTERVAL '29' DAY) AND DATE '${today}'`;
  if (winType === 'MTD') {
    const start = `${today.slice(0, 8)}01`;
    return `${col} BETWEEN DATE '${start}' AND DATE '${today}'`;
  }
  if (winType === 'QTD') {
    const d = new Date();
    const qStartMonth = String(Math.floor(d.getMonth() / 3) * 3 + 1).padStart(2, '0');
    return `${col} BETWEEN DATE '${d.getFullYear()}-${qStartMonth}-01' AND DATE '${today}'`;
  }
  if (winType === 'YTD') return `${col} BETWEEN DATE '${today.slice(0, 4)}-01-01' AND DATE '${today}'`;
  if (winType === 'CUMULATIVE') return `${col} <= DATE '${today}'`;
  return null;
}

function applyLocalModifiersAndWindow(
  expr: string,
  modCodes: string[],
  winType: string,
  modelCode: string
): string {
  const predicates: string[] = [];
  for (const code of modCodes || []) {
    const mod = modifiers.value.find((m) => m.modifier_code === code && m.model_code === modelCode);
    if (mod && mod.filter_expr) {
      predicates.push(`(${mod.filter_expr})`);
    }
  }
  const model = models.value.find((m) => m.model_code === modelCode);
  const winPred = buildLocalTimeWindowPredicate(winType, model?.time_column || 'pay_date');
  if (winPred) predicates.push(`(${winPred})`);
  if (!predicates.length) return expr;

  const combined = predicates.join(' AND ');
  const trimmed = expr.trim();
  const unwrapped = trimmed.startsWith('(') && trimmed.endsWith(')') ? trimmed.slice(1, -1).trim() : trimmed;
  const cntDist = unwrapped.match(/^COUNT\(\s*DISTINCT\s+(.+)\)$/i);
  if (cntDist) return `COUNT(DISTINCT CASE WHEN ${combined} THEN ${cntDist[1]} ELSE NULL END)`;
  const agg = unwrapped.match(/^(SUM|AVG|MAX|MIN|COUNT)\((.+)\)$/i);
  if (agg) {
    const fn = agg[1].toUpperCase();
    const inner = agg[2].trim();
    if (fn === 'COUNT') {
      return `COUNT(CASE WHEN ${combined} THEN ${inner === '*' ? '1' : inner} ELSE NULL END)`;
    }
    const fallback = fn === 'SUM' ? '0' : 'NULL';
    return `${fn}(CASE WHEN ${combined} THEN ${inner} ELSE ${fallback} END)`;
  }
  return `CASE WHEN ${combined} THEN (${unwrapped}) ELSE NULL END`;
}

function resolveMetricFormulaLocal(
  rawFormula: string,
  modelCode: string,
  selfCode?: string,
  modCodes: string[] = [],
  winType = 'NONE'
): { resolved: string; dependsOn: string[]; error: string | null } {
  const expr = (rawFormula || '').trim();
  if (!expr) return { resolved: '', dependsOn: [], error: null };

  const directDeps: string[] = [];
  let m: RegExpExecArray | null;
  const scanRe = new RegExp(METRIC_REF_REGEX.source, 'g');
  while ((m = scanRe.exec(expr)) !== null) {
    if (!directDeps.includes(m[1])) directDeps.push(m[1]);
  }

  const formulaMap = new Map<string, string>();
  for (const item of metrics.value) {
    if (item.model_code === modelCode && item.metric_code) {
      formulaMap.set(String(item.metric_code), String(item.resolvedFormula || item.formula_expr || ''));
    }
  }
  const selfKey = (selfCode || '').trim();
  if (selfKey) formulaMap.set(selfKey, expr);

  const expand = (input: string, visiting: Set<string>, depth: number): string => {
    if (depth > 10) throw new Error('指标依赖嵌套层级超过 10 层限制');
    return input.replace(new RegExp(METRIC_REF_REGEX.source, 'g'), (_all, code: string) => {
      if (selfKey && code === selfKey) {
        throw new Error(`指标不允许引用自身: {{${code}}}`);
      }
      if (visiting.has(code)) {
        throw new Error(`检测到循环指标依赖: ${Array.from(visiting).join(' -> ')} -> ${code}`);
      }
      const upstream = formulaMap.get(code);
      if (!upstream || !upstream.trim()) {
        throw new Error(`同模型下未找到引用的上游指标: {{${code}}}`);
      }
      const nextVisiting = new Set(visiting);
      nextVisiting.add(code);
      const resolvedUp = expand(upstream, nextVisiting, depth + 1);
      return `(${resolvedUp})`;
    });
  };

  try {
    const initialVisiting = new Set<string>();
    if (selfKey) initialVisiting.add(selfKey);
    const expanded = directDeps.length ? expand(expr, initialVisiting, 0) : expr;
    const withMods = applyLocalModifiersAndWindow(expanded, modCodes, winType, modelCode);
    return { resolved: withMods, dependsOn: directDeps, error: null };
  } catch (e: any) {
    return { resolved: expr, dependsOn: directDeps, error: e?.message || '公式展开失败' };
  }
}

const filteredMetrics = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return metrics.value.filter((m) => {
    if (modelFilter.value && m.model_code !== modelFilter.value) return false;
    if (typeFilter.value && m.metric_type !== typeFilter.value) return false;
    if (certFilter.value && (m.certLevel || 'NONE') !== certFilter.value) return false;
    if (heatFilter.value && (m.heatLevel || 'ZOMBIE') !== heatFilter.value) return false;
    if (statusFilter.value && (m.status || 'published') !== statusFilter.value) return false;
    if (kw) {
      const tagsStr = Array.isArray(m.tags) ? m.tags.join(' ') : '';
      const hay = `${m.metric_code} ${m.metric_name} ${m.formula_expr || ''} ${m.biz_caliber || ''} ${tagsStr}`.toLowerCase();
      if (!hay.includes(kw)) return false;
    }
    return true;
  });
});

const atomicMetricsInModel = computed(() =>
  metrics.value.filter((m) => m.model_code === metricForm.modelCode && m.metric_type === 'ATOMIC')
);

const modelMetricsForRef = computed(() =>
  metrics.value.filter(
    (m) => m.model_code === metricForm.modelCode && m.metric_code !== metricForm.metricCode
  )
);

const previewResolvedFormula = computed(() =>
  resolveMetricFormulaLocal(
    metricForm.formulaExpr,
    metricForm.modelCode,
    metricForm.metricCode,
    metricForm.modifierCodes,
    metricForm.timeWindowType
  )
);

function metricNameByCode(code: string): string {
  return metrics.value.find((m) => m.metric_code === code)?.metric_name || code;
}

function jumpToMetricByCode(code: string) {
  const target = metrics.value.find((m) => m.metric_code === code);
  if (!target) {
    Message.warning(`未找到指标 ${code}`);
    return;
  }
  openDetailDrawer(target);
}

const detailTotalDisplay = computed(() => (detailTotal.value === null ? '-' : formatNum(detailTotal.value)));

const coveringPreAggs = computed(() => {
  if (!detailMetric.value) return [];
  const model = models.value.find((m) => m.model_code === detailMetric.value.model_code);
  if (!model || !Array.isArray(model.preAggs)) return [];
  return model.preAggs
    .filter((p: any) => Array.isArray(p.metrics) && p.metrics.includes(detailMetric.value.metric_code))
    .map((p: any) => p.targetTable || p.name);
});

const detailTrendPoints = computed(() => {
  const list = detailTrendRaw.value;
  if (!list.length) return [];
  const maxV = Math.max(...list.map((i) => i.raw), 1);
  const minV = Math.min(...list.map((i) => i.raw), 0);
  const span = Math.max(maxV - minV, 1);
  const left = 24;
  const right = 536;
  const top = 16;
  const bottom = 124;
  const step = list.length > 1 ? (right - left) / (list.length - 1) : 0;
  return list.map((item, idx) => ({
    ...item,
    shortLabel: item.label.length > 10 ? item.label.slice(-5) : item.label,
    x: list.length > 1 ? left + idx * step : (left + right) / 2,
    y: bottom - ((item.raw - minV) / span) * (bottom - top),
  }));
});

const detailTrendPath = computed(() =>
  detailTrendPoints.value.map((p, i) => `${i === 0 ? 'M' : 'L'} ${p.x.toFixed(1)} ${p.y.toFixed(1)}`).join(' ')
);

const detailTrendAreaPath = computed(() => {
  const pts = detailTrendPoints.value;
  if (pts.length < 2) return '';
  return `${detailTrendPath.value} L ${pts[pts.length - 1].x.toFixed(1)} 124 L ${pts[0].x.toFixed(1)} 124 Z`;
});

function formatNum(v: any): string {
  if (v === undefined || v === null || Number.isNaN(Number(v))) return '-';
  const num = Number(v);
  return Number.isInteger(num) ? num.toLocaleString() : num.toLocaleString(undefined, { maximumFractionDigits: 2 });
}

function typeColor(t: string) {
  return ({ ATOMIC: 'arcoblue', DERIVED: 'cyan', COMPOSITE: 'purple' } as Record<string, string>)[t] || 'gray';
}

function typeLabel(t: string) {
  return ({ ATOMIC: '原子指标', DERIVED: '派生指标', COMPOSITE: '复合指标' } as Record<string, string>)[t] || t;
}

function certColor(c?: string) {
  if (c === 'GOLD') return 'gold';
  if (c === 'SILVER') return 'arcoblue';
  return 'gray';
}

function certLabel(c?: string) {
  if (c === 'GOLD') return '权威认证 (GOLD)';
  if (c === 'SILVER') return '团队认证 (SILVER)';
  return '未认证';
}

function securityColor(s?: string) {
  if (s === 'L4') return 'red';
  if (s === 'L3') return 'orange';
  if (s === 'L2') return 'arcoblue';
  return 'gray';
}

function complianceColor(level?: string) {
  if (level === 'FAIL') return 'red';
  if (level === 'WARN') return 'orange';
  return 'green';
}

function heatColor(h?: string) {
  if (h === 'HOT') return 'orangered';
  if (h === 'WARM') return 'green';
  return 'gray';
}

function heatLabel(h?: string) {
  if (h === 'HOT') return '热点';
  if (h === 'WARM') return '活跃';
  return '零查询';
}

function timeWindowLabel(t?: string) {
  const map: Record<string, string> = {
    ROLLING_7D: '近7天',
    ROLLING_30D: '近30天',
    MTD: '月至今 MTD',
    QTD: '季至今 QTD',
    YTD: '年至今 YTD',
    CUMULATIVE: '历史累计',
  };
  return (t && map[t]) || t || '';
}

function statusColor(s?: string) {
  const v = (s || 'published').toLowerCase();
  if (v === 'published') return 'green';
  if (v === 'draft') return 'orange';
  return 'gray';
}

function statusLabel(s?: string) {
  const v = (s || 'published').toLowerCase();
  if (v === 'published') return '已发布';
  if (v === 'draft') return '草稿';
  return '已下线';
}

function approvalActionColor(a?: string) {
  if (a === 'PUBLISH') return 'green';
  if (a === 'DEPRECATE') return 'red';
  return 'arcoblue';
}

function approvalActionLabel(a?: string) {
  if (a === 'PUBLISH') return '发布申请';
  if (a === 'DEPRECATE') return '下线申请';
  return '变更申请';
}

function approvalStatusColor(s?: string) {
  if (s === 'APPROVED') return 'green';
  if (s === 'REJECTED') return 'red';
  if (s === 'PENDING') return 'orange';
  return 'gray';
}

function approvalStatusLabel(s?: string) {
  if (s === 'APPROVED') return '已通过';
  if (s === 'REJECTED') return '已驳回';
  if (s === 'PENDING') return '待审批';
  return '已撤回';
}

function checkTypeLabel(t?: string) {
  const map: Record<string, string> = {
    THRESHOLD_GT: '值 >',
    THRESHOLD_LT: '值 <',
    DOD_DROP_PCT: '日环比跌 ≥',
    DOD_SPIKE_PCT: '日环比涨 ≥',
  };
  return (t && map[t]) || t || '';
}

function alertStatusColor(s?: string) {
  if (s === 'TRIGGERED') return 'red';
  if (s === 'OK') return 'green';
  if (s === 'ERROR') return 'orange';
  return 'gray';
}

const detailPhysicalTable = computed(() => {
  if (!detailMetric.value) return '';
  return resolvePhysicalTableForModel(detailMetric.value.model_code);
});

function resolvePhysicalTableForModel(modelCode?: string): string {
  if (!modelCode) return '';
  const model = models.value.find((m) => m.model_code === modelCode);
  if (!model || !model.fact_table) return '';
  return model.fact_schema ? `${model.fact_schema}.${model.fact_table}` : String(model.fact_table);
}

function openPhysicalTableForMetric(record: any) {
  const fullTable = resolvePhysicalTableForModel(record?.model_code);
  if (!fullTable) {
    Message.warning(`未找到模型 ${record?.model_code || ''} 对应的底层物理表`);
    return;
  }
  detailVisible.value = false;
  emit('open-modeling', fullTable);
}

async function applyInitialTarget(rawTarget?: string) {
  if (!rawTarget || !rawTarget.trim()) return;
  const target = rawTarget.trim();
  if (target.startsWith('table:')) {
    const tbl = target.slice(6).toLowerCase();
    const shortTbl = tbl.includes('.') ? tbl.split('.').pop() || tbl : tbl;
    const matched = models.value.find((m) => {
      const full = `${m.fact_schema || ''}.${m.fact_table || ''}`.toLowerCase();
      return full === tbl || String(m.fact_table || '').toLowerCase() === shortTbl;
    });
    if (matched) {
      modelFilter.value = matched.model_code;
      keyword.value = '';
    } else {
      modelFilter.value = '';
      Message.info(`暂未发现以 ${target.slice(6)} 为主表的语义模型，可先在「数仓建模」中一键推送至语义模型`);
    }
  } else if (target.startsWith('model:')) {
    const code = target.slice(6);
    modelFilter.value = code;
    keyword.value = '';
  } else if (target.startsWith('metric:')) {
    const code = target.slice(7);
    modelFilter.value = '';
    keyword.value = code;
    const found = metrics.value.find((m) => String(m.metric_code || '').toLowerCase() === code.toLowerCase());
    if (found) {
      await openDetailDrawer(found);
    }
  } else {
    modelFilter.value = target;
  }
}

watch(
  () => props.initialTarget,
  async (val) => {
    if (val && (models.value.length || metrics.value.length)) {
      await applyInitialTarget(val);
    }
  }
);

async function loadAll() {
  loading.value = true;
  try {
    const [mdRes, mtRes, modRes, aprRes, alRes, chRes] = await Promise.all([
      dmpApi.listDataModels(),
      dmpApi.listAdminMetrics().catch(() => dmpApi.listMetrics()),
      dmpApi.listModifiers().catch(() => ({ items: [] })),
      dmpApi.listMetricApprovals().catch(() => ({ items: [] })),
      dmpApi.listMetricAlerts().catch(() => ({ items: [] })),
      dmpApi.listAlertChannels().catch(() => ({ items: [] })),
    ]);
    models.value = mdRes.items || [];
    metrics.value = mtRes.items || [];
    modifiers.value = modRes.items || [];
    approvals.value = aprRes.items || [];
    metricAlerts.value = alRes.items || [];
    alertChannels.value = chRes.items || [];
    if (props.initialTarget) {
      await applyInitialTarget(props.initialTarget);
    }
  } catch (e: any) {
    Message.error(e.message || '加载指标列表失败');
  } finally {
    loading.value = false;
  }
}

async function reloadYaml() {
  reloading.value = true;
  try {
    const res = await dmpApi.reloadSemanticYaml();
    Message.success(`热加载完成：${res.modelsLoaded} 个模型，${res.metricsLoaded} 个指标`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    reloading.value = false;
  }
}

// Batch Governance Actions
function openBatchModal(action: 'ADD_TAG' | 'ASSIGN_OWNER') {
  batchModalAction.value = action;
  batchModalForm.tag = '';
  batchModalForm.bizOwner = '';
  batchModalForm.techOwner = '';
  batchModalVisible.value = true;
}

async function confirmBatchModal() {
  if (batchModalAction.value === 'ADD_TAG') {
    if (!batchModalForm.tag.trim()) {
      Message.warning('请输入标签名称');
      return;
    }
    await runBatchAction('ADD_TAG', { tag: batchModalForm.tag.trim() });
  } else {
    if (!batchModalForm.bizOwner.trim() && !batchModalForm.techOwner.trim()) {
      Message.warning('请至少填写业务负责人或技术负责人');
      return;
    }
    await runBatchAction('ASSIGN_OWNER', {
      bizOwner: batchModalForm.bizOwner.trim(),
      techOwner: batchModalForm.techOwner.trim(),
    });
  }
  batchModalVisible.value = false;
}

async function runBatchAction(
  action: 'PUBLISH' | 'DEPRECATE' | 'CERTIFY' | 'ADD_TAG' | 'ASSIGN_OWNER',
  params?: Record<string, any>
) {
  if (!selectedMetricCodes.value.length) return;
  batchSubmitting.value = true;
  try {
    const res = await dmpApi.batchMetricAction({
      action,
      metricCodes: [...selectedMetricCodes.value],
      params: params || {},
    });
    if (res.failedCount > 0) {
      const reasons = res.failed.map((f) => `${f.metricCode}: ${f.reason}`).join('；');
      Message.warning(`批量操作完成：成功 ${res.succeededCount} 项，拦截/失败 ${res.failedCount} 项（${reasons}）`);
    } else {
      Message.success(`批量操作成功：共更新 ${res.succeededCount} 个指标`);
    }
    selectedMetricCodes.value = [];
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '批量治理操作失败');
  } finally {
    batchSubmitting.value = false;
  }
}

async function onFormModelChange() {
  const validModCodes = new Set(
    modifiers.value.filter((m) => m.model_code === metricForm.modelCode).map((m) => m.modifier_code)
  );
  metricForm.modifierCodes = metricForm.modifierCodes.filter((c) => validModCodes.has(c));

  const model = models.value.find((m) => m.model_code === metricForm.modelCode);
  if (!model) {
    formFactColumns.value = [];
    return;
  }
  metricForm.domainCode = model.domain_code || metricForm.domainCode;
  const fullTable = `${model.fact_schema}.${model.fact_table}`;
  try {
    const res = await dmpApi.introspectColumns('ds_local_duckdb', fullTable);
    formFactColumns.value = (res.items || [])
      .map((c: any) => ({
        name: String(c.column_name || c.COLUMN_NAME || c.columnName || ''),
        type: String(c.data_type || c.DATA_TYPE || c.dataType || ''),
      }))
      .filter((c) => c.name);
  } catch {
    formFactColumns.value = [];
  }
}

function applyAtomicField(col: string) {
  const agg = metricForm.aggType;
  if (agg === 'COUNT_DISTINCT') metricForm.formulaExpr = `COUNT(DISTINCT t.${col})`;
  else if (agg === 'EXPR') metricForm.formulaExpr = `SUM(t.${col})`;
  else metricForm.formulaExpr = `${agg}(t.${col})`;
}

function generateDerivedFormula() {
  const base = atomicMetricsInModel.value.find((m) => m.metric_code === derivedHelper.baseMetric);
  if (!base) {
    Message.warning('请先选择基准原子指标');
    return;
  }
  const cond = derivedHelper.condition.trim();
  if (!cond) {
    metricForm.formulaExpr = `{{${base.metric_code}}}`;
    Message.success('已生成原子指标符号引用，可配合上方结构化限定词与时间窗使用');
    return;
  }
  const f = String(base.formula_expr || '').trim();
  const sumMatch = f.match(/^(SUM|AVG|MAX|MIN)\((.+)\)$/i);
  const cntDistMatch = f.match(/^COUNT\(\s*DISTINCT\s+(.+)\)$/i);
  if (sumMatch) {
    metricForm.formulaExpr = `${sumMatch[1].toUpperCase()}(CASE WHEN ${cond} THEN ${sumMatch[2]} ELSE 0 END)`;
  } else if (cntDistMatch) {
    metricForm.formulaExpr = `COUNT(DISTINCT CASE WHEN ${cond} THEN ${cntDistMatch[1]} ELSE NULL END)`;
  } else {
    metricForm.formulaExpr = `SUM(CASE WHEN ${cond} THEN 1 ELSE 0 END)`;
  }
  metricForm.aggType = 'EXPR';
  Message.success('已生成派生指标条件聚合公式');
}

function generateCompositeFormula() {
  const num = modelMetricsForRef.value.find((m) => m.metric_code === compositeHelper.numerator);
  const den = modelMetricsForRef.value.find((m) => m.metric_code === compositeHelper.denominator);
  if (!num || !den) {
    Message.warning('请选择分子指标与分母指标');
    return;
  }
  metricForm.formulaExpr = `CASE WHEN ({{${den.metric_code}}}) = 0 THEN 0 ELSE ({{${num.metric_code}}}) * 1.0 / ({{${den.metric_code}}}) END`;
  metricForm.aggType = 'EXPR';
  Message.success('已生成基于符号引用的防除零复合比率公式');
}

function buildModelFromClause(modelCode: string): { fromClause: string; whereClause: string; timeCol: string } {
  const model = models.value.find((m) => m.model_code === modelCode);
  if (!model) throw new Error(`未找到数据模型: ${modelCode}`);
  const joins = (model.joins || [])
    .map((j: any) => `${j.type || 'LEFT'} JOIN ${j.table} ${j.name} ON ${j.on}`)
    .join(' ');
  const defaultFilter = String(model.default_filter || '').trim();
  return {
    fromClause: `FROM ${model.fact_schema}.${model.fact_table} t ${joins}`,
    whereClause: defaultFilter ? `WHERE (${defaultFilter})` : '',
    timeCol: model.time_column || 'pay_date',
  };
}

async function runFormulaTrial() {
  if (!metricForm.formulaExpr.trim()) {
    Message.warning('请先填写 SQL 计算公式');
    return;
  }
  const resolved = previewResolvedFormula.value;
  if (resolved.error) {
    trialResult.value = { ok: false, error: resolved.error };
    return;
  }
  trialLoading.value = true;
  trialResult.value = null;
  const t0 = performance.now();
  try {
    const { fromClause, whereClause } = buildModelFromClause(metricForm.modelCode);
    const sql = `SELECT ${resolved.resolved} AS metric_val ${fromClause} ${whereClause}`;
    const res = await dmpApi.queryDatasource('ds_local_duckdb', sql);
    const val = res.rows?.[0]?.metric_val;
    trialResult.value = {
      ok: true,
      value: formatNum(val),
      durationMs: Math.round(performance.now() - t0),
    };
  } catch (e: any) {
    trialResult.value = { ok: false, error: e.message || '公式试算失败' };
  } finally {
    trialLoading.value = false;
  }
}

async function openEditModal(record: any | null, asClone = false) {
  trialResult.value = null;
  if (record) {
    isEdit.value = !asClone;
    metricForm.metricCode = asClone ? `${record.metric_code}_copy` : record.metric_code;
    metricForm.metricName = asClone ? `${record.metric_name} (副本)` : record.metric_name;
    metricForm.metricType = record.metric_type || 'ATOMIC';
    metricForm.domainCode = record.domain_code || 'trade';
    metricForm.modelCode = record.model_code || models.value[0]?.model_code || 'sm_trade_order';
    metricForm.aggType = record.agg_type || 'SUM';
    metricForm.formulaExpr = record.formula_expr || '';
    metricForm.modifierCodes = Array.isArray(record.modifierCodes) ? [...record.modifierCodes] : [];
    metricForm.timeWindowType = record.timeWindowCfg?.type || 'NONE';
    metricForm.certLevel = record.certLevel || 'NONE';
    metricForm.securityLevel = record.securityLevel || 'L2';
    metricForm.tags = Array.isArray(record.tags) ? [...record.tags] : [];
    metricForm.unit = record.unit || '';
    metricForm.formatPattern = record.format_pattern || '#,##0.00';
    metricForm.bizCaliber = record.biz_caliber || '';
    metricForm.techOwner = record.tech_owner || 'data_team';
    metricForm.bizOwner = record.biz_owner || 'biz_ops';
    metricForm.status = record.status || 'published';
    metricForm.changeLog = asClone ? `克隆自 ${record.metric_code}` : '控制台更新口径';
  } else {
    isEdit.value = false;
    Object.assign(metricForm, {
      metricCode: '',
      metricName: '',
      metricType: 'ATOMIC',
      domainCode: models.value[0]?.domain_code || 'trade',
      modelCode: modelFilter.value || models.value[0]?.model_code || 'sm_trade_order',
      aggType: 'SUM',
      formulaExpr: 'SUM(t.pay_amt)',
      modifierCodes: [],
      timeWindowType: 'NONE',
      certLevel: 'NONE',
      securityLevel: 'L2',
      tags: [],
      unit: '元',
      formatPattern: '#,##0.00',
      bizCaliber: '',
      techOwner: 'data_team',
      bizOwner: 'biz_ops',
      status: 'published',
      changeLog: '新建指标发布',
    });
  }
  modalVisible.value = true;
  await onFormModelChange();
}

function cloneMetric(record: any) {
  openEditModal(record, true);
}

function buildMetricPayload() {
  return {
    metricCode: metricForm.metricCode.trim(),
    metricName: metricForm.metricName.trim(),
    metricType: metricForm.metricType,
    domainCode: metricForm.domainCode,
    modelCode: metricForm.modelCode,
    aggType: metricForm.aggType,
    formulaExpr: metricForm.formulaExpr.trim(),
    modifierCodes: metricForm.modifierCodes,
    timeWindowCfg: metricForm.timeWindowType && metricForm.timeWindowType !== 'NONE'
      ? { type: metricForm.timeWindowType }
      : {},
    certLevel: metricForm.certLevel,
    securityLevel: metricForm.securityLevel,
    tags: metricForm.tags,
    unit: metricForm.unit,
    formatPattern: metricForm.formatPattern,
    bizCaliber: metricForm.bizCaliber,
    techOwner: metricForm.techOwner,
    bizOwner: metricForm.bizOwner,
    status: metricForm.status,
    changeLog: metricForm.changeLog,
  };
}

async function submitMetric() {
  if (!metricForm.metricCode.trim() || !metricForm.metricName.trim() || !metricForm.formulaExpr.trim()) {
    Message.warning('请填写指标编码、名称与 SQL 公式');
    return;
  }
  if (previewResolvedFormula.value.error) {
    Message.error(previewResolvedFormula.value.error);
    return;
  }
  saving.value = true;
  try {
    await dmpApi.saveMetric(buildMetricPayload());
    Message.success('指标已保存并生成新版本快照');
    modalVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    saving.value = false;
  }
}

async function submitMetricForApproval() {
  if (!metricForm.metricCode.trim() || !metricForm.metricName.trim() || !metricForm.formulaExpr.trim()) {
    Message.warning('请填写指标编码、名称与 SQL 公式');
    return;
  }
  if (previewResolvedFormula.value.error) {
    Message.error(previewResolvedFormula.value.error);
    return;
  }
  approvalSubmitting.value = true;
  try {
    const actionType = isEdit.value ? 'UPDATE' : 'PUBLISH';
    await dmpApi.submitMetricApproval({
      actionType,
      metricCode: metricForm.metricCode.trim(),
      reason: metricForm.changeLog.trim() || (isEdit.value ? '申请变更指标定义' : '申请发布新指标'),
      payload: buildMetricPayload(),
    });
    Message.success('已提交指标变更审批单，审核通过后将自动生效');
    modalVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '提交审批失败');
  } finally {
    approvalSubmitting.value = false;
  }
}

async function submitDeprecateApproval(record: any) {
  try {
    await dmpApi.submitMetricApproval({
      actionType: 'DEPRECATE',
      metricCode: record.metric_code,
      reason: `申请下线指标 ${record.metric_name} (${record.metric_code})`,
    });
    Message.success('已提交下线审批单，请在「变更审批」中审核');
    await loadApprovals();
  } catch (e: any) {
    Message.error(e.message || '提交下线审批失败');
  }
}

// Approval Center Handlers
async function openApprovalDrawer() {
  approvalDrawerVisible.value = true;
  await loadApprovals();
}

async function loadApprovals() {
  approvalsLoading.value = true;
  try {
    const res = await dmpApi.listMetricApprovals({
      status: approvalStatusFilter.value === 'ALL' ? undefined : approvalStatusFilter.value,
    });
    approvals.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载审批单失败');
  } finally {
    approvalsLoading.value = false;
  }
}

async function handleReviewApproval(requestId: string, action: 'APPROVE' | 'REJECT') {
  reviewingId.value = requestId;
  try {
    await dmpApi.reviewMetricApproval(requestId, {
      action,
      reviewComment: approvalComments[requestId] || '',
    });
    Message.success(action === 'APPROVE' ? '审批已通过，指标变更已自动生效' : '已驳回该变更申请');
    await loadAll();
    await loadApprovals();
  } catch (e: any) {
    Message.error(e.message || '审批处理失败');
  } finally {
    reviewingId.value = '';
  }
}

async function handleWithdrawApproval(requestId: string) {
  reviewingId.value = requestId;
  try {
    await dmpApi.withdrawMetricApproval(requestId);
    Message.success('已撤回审批单');
    await loadApprovals();
  } catch (e: any) {
    Message.error(e.message || '撤回审批单失败');
  } finally {
    reviewingId.value = '';
  }
}

// Metric Alert Rules Handlers
function openAlertDrawer(defaultMetricCode?: string) {
  alertMetricFilter.value = defaultMetricCode || undefined;
  alertFormVisible.value = false;
  alertDrawerVisible.value = true;
}

function startNewAlertRule() {
  alertIsEdit.value = false;
  const targetCode = alertMetricFilter.value || metrics.value[0]?.metric_code || '';
  Object.assign(alertForm, {
    ruleCode: targetCode ? `alert_${targetCode}_${Date.now().toString().slice(-4)}` : '',
    ruleName: targetCode ? `${metricNameByCode(targetCode)} 异常监控` : '',
    metricCode: targetCode,
    checkType: 'THRESHOLD_GT',
    thresholdValue: 0,
    severity: 'WARN',
    channelCode: alertChannels.value[0]?.channel_code || undefined,
  });
  alertFormVisible.value = true;
}

function editAlertRule(record: any) {
  alertIsEdit.value = true;
  Object.assign(alertForm, {
    ruleCode: record.rule_code,
    ruleName: record.rule_name,
    metricCode: record.metric_code,
    checkType: record.check_type || 'THRESHOLD_GT',
    thresholdValue: Number(record.threshold_value ?? 0),
    severity: record.severity || 'WARN',
    channelCode: record.channel_code || undefined,
  });
  alertFormVisible.value = true;
}

async function submitAlertRule() {
  if (!alertForm.ruleCode.trim() || !alertForm.ruleName.trim() || !alertForm.metricCode) {
    Message.warning('请填写规则编码、名称与监控指标');
    return;
  }
  alertSaving.value = true;
  try {
    await dmpApi.saveMetricAlert({
      ruleCode: alertForm.ruleCode.trim(),
      ruleName: alertForm.ruleName.trim(),
      metricCode: alertForm.metricCode,
      checkType: alertForm.checkType,
      thresholdValue: Number(alertForm.thresholdValue ?? 0),
      severity: alertForm.severity,
      channelCode: alertForm.channelCode || undefined,
      enabled: true,
    });
    Message.success(alertIsEdit.value ? '告警规则已更新' : '告警规则已创建');
    alertFormVisible.value = false;
    const alRes = await dmpApi.listMetricAlerts();
    metricAlerts.value = alRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '保存告警规则失败');
  } finally {
    alertSaving.value = false;
  }
}

async function evaluateAlertNow(ruleCode: string) {
  evaluatingRuleCode.value = ruleCode;
  try {
    const res = await dmpApi.evaluateMetricAlert(ruleCode);
    if (res.triggered) {
      Message.warning(`触发告警：${res.message}`);
    } else {
      Message.success(`巡检正常：${res.message}`);
    }
    const alRes = await dmpApi.listMetricAlerts();
    metricAlerts.value = alRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '巡检执行失败');
  } finally {
    evaluatingRuleCode.value = '';
  }
}

async function removeAlertRule(ruleCode: string) {
  try {
    await dmpApi.deleteMetricAlert(ruleCode);
    Message.success(`告警规则 ${ruleCode} 已删除`);
    const alRes = await dmpApi.listMetricAlerts();
    metricAlerts.value = alRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '删除告警规则失败');
  }
}

async function changeStatus(code: string, targetStatus: string, force = false) {
  try {
    await dmpApi.changeMetricStatus(code, targetStatus, force);
    Message.success(`指标 ${code} 已切换为「${statusLabel(targetStatus)}」`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function requestDeprecate(record: any) {
  impactTarget.value = record;
  impactData.value = null;
  impactModalVisible.value = true;
  impactLoading.value = true;
  try {
    impactData.value = await dmpApi.getMetricImpact(record.metric_code);
  } catch (e: any) {
    Message.error(e.message || '评估指标下线影响面失败');
    impactModalVisible.value = false;
  } finally {
    impactLoading.value = false;
  }
}

async function confirmDeprecate(force: boolean) {
  if (!impactTarget.value) return;
  impactSubmitting.value = true;
  try {
    await dmpApi.changeMetricStatus(impactTarget.value.metric_code, 'deprecated', force);
    Message.success(`指标 ${impactTarget.value.metric_code} 已下线`);
    impactModalVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    impactSubmitting.value = false;
  }
}

function requestDeleteMetric(record: any) {
  Modal.confirm({
    title: `确认删除指标「${record.metric_name}」？`,
    content: `删除后将同步清理指标 ${record.metric_code} 及其版本历史快照，且不可恢复（仅无下游引用的草稿/已下线指标允许删除）。`,
    okText: '确认删除',
    okButtonProps: { status: 'danger' },
    onOk: async () => {
      try {
        await dmpApi.deleteMetric(record.metric_code);
        Message.success(`指标 ${record.metric_code} 已删除`);
        await loadAll();
      } catch (e: any) {
        Message.error(e.message || '删除指标失败');
      }
    },
  });
}

// Business Modifiers Drawer Handlers
function openModifierDrawer(defaultModelCode?: string) {
  modifierModelFilter.value = defaultModelCode || modelFilter.value || undefined;
  modifierFormVisible.value = false;
  modifierDrawerVisible.value = true;
}

function startNewModifier() {
  modifierIsEdit.value = false;
  Object.assign(modifierForm, {
    modifierCode: '',
    modifierName: '',
    modelCode: modifierModelFilter.value || models.value[0]?.model_code || 'sm_trade_order',
    filterExpr: '',
    description: '',
    owner: 'biz_ops',
  });
  modifierFormVisible.value = true;
}

function editModifier(record: any) {
  modifierIsEdit.value = true;
  Object.assign(modifierForm, {
    modifierCode: record.modifier_code,
    modifierName: record.modifier_name,
    modelCode: record.model_code,
    filterExpr: record.filter_expr,
    description: record.description || '',
    owner: record.owner || 'biz_ops',
  });
  modifierFormVisible.value = true;
}

async function submitModifier() {
  if (!modifierForm.modifierCode.trim() || !modifierForm.modifierName.trim() || !modifierForm.filterExpr.trim()) {
    Message.warning('请填写限定词编码、名称与 SQL 条件表达式');
    return;
  }
  modifierSaving.value = true;
  try {
    await dmpApi.saveModifier({
      modifierCode: modifierForm.modifierCode.trim(),
      modifierName: modifierForm.modifierName.trim(),
      modelCode: modifierForm.modelCode,
      filterExpr: modifierForm.filterExpr.trim(),
      description: modifierForm.description.trim(),
      owner: modifierForm.owner.trim() || 'biz_ops',
    });
    Message.success(modifierIsEdit.value ? '业务限定词已更新，关联派生指标公式已自动联动' : '业务限定词已创建');
    modifierFormVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '保存业务限定词失败');
  } finally {
    modifierSaving.value = false;
  }
}

async function removeModifier(code: string) {
  try {
    await dmpApi.deleteModifier(code);
    Message.success(`业务限定词 ${code} 已删除`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '删除业务限定词失败');
  }
}

async function openDetailDrawer(record: any) {
  detailMetric.value = record;
  detailTotal.value = null;
  detailTrendRaw.value = [];
  detailVisible.value = true;
  detailLoading.value = true;
  try {
    const { fromClause, whereClause, timeCol } = buildModelFromClause(record.model_code);
    const resolved = record.resolvedFormula
      ? String(record.resolvedFormula)
      : resolveMetricFormulaLocal(
          record.formula_expr || '',
          record.model_code,
          record.metric_code,
          record.modifierCodes || [],
          record.timeWindowCfg?.type || 'NONE'
        ).resolved;
    if (resolved) {
      const [totRes, trendRes] = await Promise.all([
        dmpApi.queryDatasource('ds_local_duckdb', `SELECT ${resolved} AS v ${fromClause} ${whereClause}`),
        dmpApi.queryDatasource(
          'ds_local_duckdb',
          `SELECT CAST(t.${timeCol} AS VARCHAR) AS dt, ${resolved} AS v ${fromClause} ${whereClause} GROUP BY 1 ORDER BY 1 ASC LIMIT 30`
        ),
      ]);
      const v = totRes.rows?.[0]?.v;
      detailTotal.value = v !== undefined && v !== null ? Number(v) : null;
      detailTrendRaw.value = (trendRes.rows || []).map((r: any) => ({
        label: String(r.dt ?? ''),
        raw: Number(r.v ?? 0),
      }));
    }
  } catch {
    // non-fatal preview error
  } finally {
    detailLoading.value = false;
  }
}

async function openVersions(record: any) {
  activeVersionMetric.value = record;
  versions.value = [];
  verDrawerVisible.value = true;
  try {
    const res = await dmpApi.listMetricVersions(record.metric_code);
    versions.value = (res.items || []).map((v: any) => {
      let parsed: any = null;
      try {
        parsed = v.yaml_snapshot ? JSON.parse(v.yaml_snapshot) : null;
      } catch {
        parsed = null;
      }
      const diffs: string[] = [];
      if (parsed && record) {
        if ((parsed.formulaExpr || '') !== (record.formula_expr || '')) diffs.push('公式与当前不同');
        if ((parsed.bizCaliber || '') !== (record.biz_caliber || '')) diffs.push('口径与当前不同');
        if ((parsed.unit || '') !== (record.unit || '')) diffs.push('单位与当前不同');
      }
      return { ...v, parsed, diffs };
    });
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function rollback(versionNo: number) {
  if (!activeVersionMetric.value) return;
  try {
    await dmpApi.rollbackMetric(activeVersionMetric.value.metric_code, versionNo);
    Message.success(`已回滚至 v${versionNo}`);
    await loadAll();
    const updated = metrics.value.find((m) => m.metric_code === activeVersionMetric.value.metric_code);
    if (updated) await openVersions(updated);
  } catch (e: any) {
    Message.error(e.message);
  }
}

// P2 Governance Cockpit & Duplicate Detection
const govDrawerVisible = ref(false);
const govModelFilter = ref<string | undefined>(undefined);
const govLoading = ref(false);
const govData = ref<any>(null);

async function openGovernanceDrawer() {
  govModelFilter.value = modelFilter.value || undefined;
  govDrawerVisible.value = true;
  await loadGovernanceOverview();
}

async function loadGovernanceOverview() {
  govLoading.value = true;
  try {
    govData.value = await dmpApi.getMetricGovernanceOverview(govModelFilter.value || undefined);
  } catch (e: any) {
    Message.error(e.message || '加载治理健康大盘失败');
  } finally {
    govLoading.value = false;
  }
}

async function submitDeprecateForCode(metricCode: string, metricName: string) {
  try {
    await dmpApi.submitMetricApproval({
      actionType: 'DEPRECATE',
      metricCode,
      reason: `重复口径治理：申请下线指标 ${metricName} (${metricCode})`,
    });
    Message.success(`已为 ${metricCode} 提交下线审批单`);
    await Promise.all([loadApprovals(), loadGovernanceOverview()]);
  } catch (e: any) {
    Message.error(e.message || '提交下线审批失败');
  }
}

function editMetricByCode(code: string) {
  const target = metrics.value.find((m) => m.metric_code === code);
  if (!target) {
    Message.warning(`未找到指标 ${code}`);
    return;
  }
  openEditModal(target);
}

// P2 Multi-Dimensional Anomaly Attribution
const attrDrawerVisible = ref(false);
const attrLoading = ref(false);
const attrMetric = ref<any>(null);
const attrData = ref<any>(null);
const attrParams = reactive({
  baselineDate: '',
  currentDate: '',
  dimension: '',
});

async function openAttributionDrawer(record: any) {
  attrMetric.value = record;
  attrParams.baselineDate = '';
  attrParams.currentDate = '';
  attrParams.dimension = '';
  attrData.value = null;
  attrDrawerVisible.value = true;
  await runAttribution();
}

async function runAttribution() {
  if (!attrMetric.value?.metric_code) return;
  attrLoading.value = true;
  try {
    attrData.value = await dmpApi.analyzeMetricAttribution(attrMetric.value.metric_code, {
      baselineDate: attrParams.baselineDate.trim() || undefined,
      currentDate: attrParams.currentDate.trim() || undefined,
      dimension: attrParams.dimension.trim() || undefined,
      topN: 8,
    });
  } catch (e: any) {
    Message.error(e.message || '异动归因分析失败');
  } finally {
    attrLoading.value = false;
  }
}

// P2 Batch Alert Patrol
const evaluatingAllAlerts = ref(false);
async function evaluateAllAlertsNow() {
  evaluatingAllAlerts.value = true;
  try {
    const res = await dmpApi.evaluateAllMetricAlerts();
    const msg = `全量巡检完成：共检查 ${res.totalChecked} 条规则，触发告警 ${res.triggeredCount} 条，正常 ${res.okCount} 条，异常 ${res.errorCount} 条`;
    if (res.triggeredCount > 0 || res.errorCount > 0) {
      Message.warning(msg);
    } else {
      Message.success(msg);
    }
    const alRes = await dmpApi.listMetricAlerts();
    metricAlerts.value = alRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '批量巡检失败');
  } finally {
    evaluatingAllAlerts.value = false;
  }
}

// P2 Metric Dictionary Export & Import
const importModalVisible = ref(false);
const importing = ref(false);
const importResult = ref<any>(null);
const importForm = reactive({
  jsonText: '',
  overwrite: false,
});

async function exportDictionary() {
  try {
    const payload = await dmpApi.exportMetricDictionary(modelFilter.value || undefined);
    const blob = new Blob([JSON.stringify(payload, null, 2)], { type: 'application/json;charset=utf-8' });
    const url = URL.createObjectURL(blob);
    const a = document.createElement('a');
    const suffix = modelFilter.value || 'all';
    a.href = url;
    a.download = `mini-dmp-metrics-${suffix}.json`;
    a.click();
    URL.revokeObjectURL(url);
    Message.success(`已导出 ${payload.count} 个指标定义`);
  } catch (e: any) {
    Message.error(e.message || '导出指标字典失败');
  }
}

function openImportModal() {
  importForm.jsonText = '';
  importForm.overwrite = false;
  importResult.value = null;
  importModalVisible.value = true;
}

function onImportFileSelected(ev: Event) {
  const input = ev.target as HTMLInputElement;
  const file = input?.files?.[0];
  if (!file) return;
  const reader = new FileReader();
  reader.onload = () => {
    importForm.jsonText = String(reader.result || '');
  };
  reader.readAsText(file, 'utf-8');
}

async function submitImportDictionary() {
  const raw = importForm.jsonText.trim();
  if (!raw) {
    Message.warning('请先选择文件或粘贴指标字典 JSON');
    return;
  }
  let parsed: any;
  try {
    parsed = JSON.parse(raw);
  } catch {
    Message.error('JSON 格式不合法，请检查后重试');
    return;
  }
  const items = Array.isArray(parsed) ? parsed : parsed?.metrics;
  if (!Array.isArray(items) || !items.length) {
    Message.warning('未识别到有效的 metrics 数组');
    return;
  }
  importing.value = true;
  try {
    importResult.value = await dmpApi.importMetricDictionary({
      metrics: items,
      overwrite: importForm.overwrite,
    });
    Message.success(`导入完成：新增/更新 ${importResult.value.importedCount} 项`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '导入指标字典失败');
  } finally {
    importing.value = false;
  }
}

onMounted(loadAll);
</script>

<style scoped>
.metric-name-link {
  font-weight: 600;
  color: #165dff;
  cursor: pointer;
}
.metric-name-link:hover {
  text-decoration: underline;
}
.batch-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  margin-bottom: 10px;
  border-radius: 8px;
  border: 1px solid rgba(22, 93, 255, 0.28);
  background: rgba(22, 93, 255, 0.05);
}
.batch-bar-title {
  font-size: 12.5px;
  color: var(--dmp-text);
}
.approval-action-bar {
  display: flex;
  align-items: center;
  gap: 8px;
}
.formula-helper {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px dashed var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 12px;
}
.helper-title {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-bottom: 7px;
}
.modal-footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: 10px;
  border-top: 1px solid var(--dmp-border);
}
.detail-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  border-radius: 10px;
  background: linear-gradient(135deg, rgba(22, 93, 255, 0.08), rgba(15, 198, 194, 0.06));
  border: 1px solid rgba(22, 93, 255, 0.2);
  margin-bottom: 16px;
}
.detail-hero-val {
  font-size: 26px;
  font-weight: 700;
  color: var(--dmp-text);
  font-variant-numeric: tabular-nums;
  margin-top: 2px;
}
.detail-hero-unit {
  font-size: 13px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
  margin-left: 4px;
}
.detail-section {
  margin-bottom: 16px;
}
.detail-section-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 8px;
  color: var(--dmp-text);
}
.impact-block {
  margin-bottom: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.impact-block-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-bottom: 6px;
}
.modifier-drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}
.modifier-form-card {
  padding: 12px 14px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 14px;
}
.trend-box {
  padding: 8px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.trend-svg {
  width: 100%;
  height: 150px;
  display: block;
}
.version-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.version-card {
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  padding: 12px 14px;
  background: var(--dmp-surface-subtle);
}
.version-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}
.version-body {
  font-size: 12px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.ver-row {
  display: flex;
  gap: 6px;
}
.ver-lbl {
  color: var(--dmp-text-secondary);
  flex-shrink: 0;
}
.ver-code {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  word-break: break-all;
}
.metrics-master-detail {
  display: flex;
  align-items: flex-start;
  gap: 14px;
}
.metrics-tree-card {
  width: 216px;
  flex-shrink: 0;
  padding: 12px 10px;
}
.metrics-main-card {
  flex: 1;
  min-width: 0;
}
.mt-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 6px 8px;
}
.mt-section-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text);
}
.mt-model-total {
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  color: var(--dmp-text-muted);
  background: var(--dmp-surface-subtle);
  padding: 1px 6px;
  border-radius: 10px;
}
.mt-search {
  margin-bottom: 8px;
}
.mt-tree-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.mt-tree-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  padding: 6px 8px;
  border: none;
  border-radius: 6px;
  background: transparent;
  color: var(--dmp-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
  text-align: left;
  transition: background-color 0.14s ease, color 0.14s ease;
}
.mt-tree-item:hover {
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text);
}
.mt-tree-item.is-active {
  background: var(--dmp-accent-soft);
  color: var(--dmp-accent);
  font-weight: 600;
}
.mt-tree-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.mt-tree-cnt {
  font-size: 11px;
  font-variant-numeric: tabular-nums;
  opacity: 0.72;
  flex-shrink: 0;
}
.mt-divider {
  height: 1px;
  background: var(--dmp-border);
  margin: 6px 4px;
}
.mt-empty {
  font-size: 12px;
  color: var(--dmp-text-muted);
  text-align: center;
  padding: 14px 6px;
}
.metrics-scope-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
}
.metrics-filter-bar {
  margin-bottom: 12px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
}
.formula-snippet-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 10px;
}
.fsb-label {
  font-size: 11.5px;
  color: var(--dmp-text-muted);
}
.fsb-chip {
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 5px;
  cursor: pointer;
  transition: all 0.12s ease;
}
.fsb-chip:hover {
  border-color: var(--dmp-accent);
  color: var(--dmp-accent);
  background: var(--dmp-accent-soft);
}
.ref-chip-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed var(--dmp-border);
}
.ref-chip {
  color: #1d4ed8;
  border-color: rgba(37, 99, 235, 0.28);
  background: rgba(37, 99, 235, 0.05);
}
.metric-formula-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.metric-formula-code {
  font-size: 11.5px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  display: block;
}
.metric-dep-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}
.resolved-preview-box {
  margin-top: -4px;
}
.resolved-preview-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  margin-bottom: 6px;
}
.detail-dep-grid {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.detail-dep-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}
.detail-dep-lbl {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  white-space: nowrap;
  min-width: 78px;
  padding-top: 2px;
}
.detail-dep-empty {
  font-size: 12px;
  color: var(--dmp-text-muted);
  padding-top: 2px;
}
.gov-kpi-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 16px;
}
.gov-kpi-card {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.gov-kpi-label {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.gov-kpi-val {
  font-size: 20px;
  font-weight: 700;
  margin-top: 4px;
  color: var(--dmp-text);
  font-variant-numeric: tabular-nums;
}
.gov-kpi-sub {
  font-size: 12px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
  margin-left: 4px;
}
.dup-group-card {
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  padding: 10px 12px;
  background: var(--dmp-surface-subtle);
}
.dup-member-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.dup-member-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 8px;
  border-radius: 6px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
}
.attr-hero {
  padding: 12px 14px;
  border-radius: 10px;
  background: linear-gradient(135deg, rgba(22, 93, 255, 0.08), rgba(114, 46, 209, 0.06));
  border: 1px solid rgba(22, 93, 255, 0.2);
  margin-bottom: 14px;
}
@media (max-width: 960px) {
  .metrics-master-detail {
    flex-direction: column;
  }
  .metrics-tree-card {
    width: 100%;
  }
  .gov-kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
