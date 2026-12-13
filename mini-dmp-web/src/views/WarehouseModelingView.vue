<template>
  <div class="dw-modeling-root">
    <!-- 左侧分层目录树 -->
    <aside class="dw-sidebar">
      <div class="dw-sidebar-head">
        <a-input-search
          v-model="searchKeyword"
          size="small"
          placeholder="搜索物理表名 / 中文名..."
          allow-clear
        />
        <div class="dw-sidebar-actions">
          <a-button type="primary" size="small" style="flex: 1" @click="openCreateModal">
            <template #icon><icon-plus /></template>
            新建表
          </a-button>
          <a-button size="small" @click="openReverseModal">
            <template #icon><icon-import /></template>
            逆向导入
          </a-button>
          <a-tooltip content="数仓分层与命名规范配置">
            <a-button size="small" @click="openLayerModal">
              <template #icon><icon-settings /></template>
            </a-button>
          </a-tooltip>
        </div>
      </div>

      <div class="dw-tree-scroll">
        <a-spin :loading="listLoading" style="width: 100%">
          <div v-for="layer in layerGroups" :key="layer.layer_code" class="dw-layer-group">
            <div class="dw-layer-header" @click="toggleLayer(layer.layer_code)">
              <span class="dw-layer-arrow">{{ expandedLayers[layer.layer_code] ? '▾' : '▸' }}</span>
              <span class="dw-layer-code">{{ layer.layer_code }}</span>
              <span class="dw-layer-name">{{ layer.layer_name }}</span>
              <span class="dw-layer-count">{{ layer.tables.length }}</span>
            </div>

            <div v-if="expandedLayers[layer.layer_code]" class="dw-layer-items">
              <div
                v-for="t in layer.tables"
                :key="t.id"
                class="dw-table-item"
                :class="{ 'is-active': selectedId === t.id }"
                @click="selectTable(t.id)"
              >
                <span class="dw-status-dot" :class="`st-${String(t.status || 'DRAFT').toLowerCase()}`" :title="statusLabel(t.status)" />
                <div class="dw-table-item-main">
                  <div class="dw-table-item-name" :title="t.table_code">{{ t.table_name }}</div>
                  <div class="dw-table-item-sub">{{ t.cn_name || t.table_code }}</div>
                </div>
                <span class="dw-table-col-cnt">{{ t.columnCount ?? 0 }}列</span>
              </div>
              <div v-if="!layer.tables.length" class="dw-layer-empty">暂无表设计</div>
            </div>
          </div>
        </a-spin>
      </div>
    </aside>

    <!-- 右侧设计工作区 -->
    <main class="dw-main">
      <div v-if="!draft" class="dw-empty-wrap">
        <EmptyState
          title="选择或新建一张数仓物理表"
          description="按 ODS / DIM / DWD / DWS / ADS 规范设计物理表结构，支持命名合规校验、多方言 DDL 预览与一键物化下发。"
          action-text="新建物理表"
          @action="openCreateModal"
        />
      </div>

      <template v-else>
        <!-- 顶部摘要与主操作栏 -->
        <header class="dw-topbar">
          <div class="dw-topbar-left">
            <div class="dw-title-row">
              <span class="dw-table-title">{{ draft.schemaName }}.{{ draft.tableName }}</span>
              <a-tag size="small">{{ draft.layerCode }}</a-tag>
              <a-tag size="small">{{ tableTypeLabel(draft.tableType) }}</a-tag>
              <a-tag size="small" :color="statusTagColor(draft.status)">
                {{ statusLabel(draft.status) }}
                <template v-if="draft.currentVersion > 0"> · v{{ draft.currentVersion }}</template>
              </a-tag>
              <span v-if="isDirty" class="dw-dirty-badge">● 未保存更改</span>
            </div>
            <div class="dw-sub-row">
              <span>{{ draft.cnName || '未填写中文名' }}</span>
              <span class="dw-sep">·</span>
              <span>目标库：{{ currentDatasourceName }}</span>
              <span class="dw-sep">·</span>
              <button
                type="button"
                class="dw-score-pill"
                :class="scoreClass(compliance.score)"
                @click="complianceDrawerVisible = true"
              >
                规范得分 {{ compliance.score }} 分
                <span v-if="compliance.issueCount > 0">（{{ compliance.issueCount }} 项提示）</span>
              </button>
            </div>
          </div>

          <a-space size="small">
            <a-button size="small" :loading="validating" @click="runValidate(true)">
              <template #icon><icon-check-circle /></template>
              规范检查
            </a-button>
            <a-button size="small" :type="isDirty ? 'primary' : 'outline'" :loading="saving" @click="saveCurrent">
              <template #icon><icon-save /></template>
              保存
            </a-button>
            <a-button size="small" type="primary" :loading="materializing" @click="openMaterializeModal">
              <template #icon><icon-play-arrow /></template>
              物化到物理库
            </a-button>
            <a-dropdown trigger="click" position="br">
              <a-button size="small" :loading="linkageLoading">
                联动下发
                <template #icon><icon-send /></template>
              </a-button>
              <template #content>
                <a-doption @click="handleGenerateDqc">
                  <template #icon><icon-safe /></template>
                  一键生成基础 DQC 规则
                </a-doption>
                <a-doption @click="openWorkflowModal">
                  <template #icon><icon-code-square /></template>
                  生成加工流水线 (SQL DAG)
                </a-doption>
                <a-doption @click="openSemanticModal">
                  <template #icon><icon-mind-mapping /></template>
                  推送至语义模型
                </a-doption>
              </template>
            </a-dropdown>
            <a-dropdown trigger="click" position="br">
              <a-button size="small">
                <template #icon><icon-more /></template>
              </a-button>
              <template #content>
                <a-doption @click="traceCurrentTableLineage">
                  <template #icon><icon-share-internal /></template>
                  查看表级全链路血缘
                </a-doption>
                <a-doption @click="openRelatedMetrics">
                  <template #icon><icon-bar-chart /></template>
                  查看关联指标定义
                </a-doption>
                <a-doption @click="emit('navigate', 'models')">
                  <template #icon><icon-mind-mapping /></template>
                  前往语义模型引用
                </a-doption>
                <a-doption @click="emit('navigate', 'assets')">
                  <template #icon><icon-layers /></template>
                  前往资产目录查看
                </a-doption>
                <a-doption style="color: var(--color-danger-6)" @click="confirmDeleteCurrent">
                  <template #icon><icon-delete /></template>
                  删除设计稿
                </a-doption>
              </template>
            </a-dropdown>
          </a-space>
        </header>

        <!-- 主工作区 Tabs -->
        <div class="dw-tabs-wrap">
          <a-tabs v-model:active-key="activeTab" size="small" @change="onTabChange">
            <!-- Tab 1: 表结构设计 -->
            <a-tab-pane key="schema" title="表结构设计">
              <div class="dw-pane-body">
                <!-- 基础属性卡片 -->
                <div class="dw-section-card">
                  <div class="dw-section-title">基础属性</div>
                  <div class="dw-meta-grid">
                    <div class="dw-field">
                      <label>数仓分层</label>
                      <a-select v-model="draft.layerCode" size="small" @change="onLayerChanged">
                        <a-option v-for="l in layers" :key="l.layer_code" :value="l.layer_code">
                          {{ l.layer_code }} · {{ l.layer_name }}
                        </a-option>
                      </a-select>
                    </div>
                    <div class="dw-field">
                      <label>主题域</label>
                      <a-select v-model="draft.domainCode" size="small" allow-create @change="markDirty">
                        <a-option v-for="d in domains" :key="d.domain_code" :value="d.domain_code">
                          {{ d.domain_name }} ({{ d.domain_code }})
                        </a-option>
                      </a-select>
                    </div>
                    <div class="dw-field">
                      <label>模型类型</label>
                      <a-select v-model="draft.tableType" size="small" @change="markDirty">
                        <a-option value="SOURCE">贴源表 (ODS)</a-option>
                        <a-option value="DIM">维度表 (DIM)</a-option>
                        <a-option value="FACT_DETAIL">明细事实表 (DWD)</a-option>
                        <a-option value="FACT_AGG">汇总事实表 (DWS)</a-option>
                        <a-option value="APP">应用集市表 (ADS)</a-option>
                      </a-select>
                    </div>
                    <div class="dw-field">
                      <label>目标数据源</label>
                      <a-select v-model="draft.datasourceId" size="small" @change="markDirty">
                        <a-option v-for="ds in datasources" :key="ds.id" :value="ds.id">
                          {{ ds.name }} ({{ ds.engine_type }})
                        </a-option>
                      </a-select>
                    </div>
                    <div class="dw-field">
                      <label>Schema</label>
                      <a-input v-model="draft.schemaName" size="small" placeholder="例如 dwd" @input="markDirty" />
                    </div>
                    <div class="dw-field">
                      <label>物理表名</label>
                      <a-input v-model="draft.tableName" size="small" placeholder="例如 dwd_trade_order" @input="markDirty" />
                    </div>
                    <div class="dw-field">
                      <label>中文名称</label>
                      <a-input v-model="draft.cnName" size="small" placeholder="业务中文名" @input="markDirty" />
                    </div>
                    <div class="dw-field">
                      <label>分区键</label>
                      <a-input v-model="draft.partitionKey" size="small" placeholder="如 pay_date（可选）" @input="markDirty" />
                    </div>
                    <div class="dw-field">
                      <label>刷新周期</label>
                      <a-select v-model="draft.refreshCycle" size="small" @change="markDirty">
                        <a-option value="REALTIME">实时 (REALTIME)</a-option>
                        <a-option value="HOURLY">小时级 (HOURLY)</a-option>
                        <a-option value="DAILY">天级 (DAILY)</a-option>
                        <a-option value="WEEKLY">周级 (WEEKLY)</a-option>
                      </a-select>
                    </div>
                    <div class="dw-field dw-field-span3">
                      <label>业务口径说明</label>
                      <a-input v-model="draft.description" size="small" placeholder="描述表粒度、数据来源与核心口径..." @input="markDirty" />
                    </div>
                  </div>
                </div>

                <!-- 字段设计表格 -->
                <div class="dw-section-card">
                  <div class="dw-section-head">
                    <div class="dw-section-title">字段结构设计（{{ draft.columns.length }} 列）</div>
                    <a-space size="small">
                      <a-button size="mini" type="outline" @click="addColumn">
                        <template #icon><icon-plus /></template>
                        添加字段
                      </a-button>
                    </a-space>
                  </div>

                  <div class="dw-col-table-wrap">
                    <table class="dw-col-table">
                      <thead>
                        <tr>
                          <th style="width: 36px">#</th>
                          <th style="width: 150px">字段名</th>
                          <th style="width: 130px">中文名</th>
                          <th style="width: 145px">数据类型</th>
                          <th style="width: 52px; text-align: center">主键</th>
                          <th style="width: 52px; text-align: center">可空</th>
                          <th style="width: 84px">安全分级</th>
                          <th style="width: 140px">绑定术语</th>
                          <th>字段说明</th>
                          <th style="width: 84px; text-align: right">操作</th>
                        </tr>
                      </thead>
                      <tbody>
                        <tr v-for="(col, idx) in draft.columns" :key="idx">
                          <td class="dw-col-idx">{{ idx + 1 }}</td>
                          <td>
                            <a-input
                              v-model="col.columnName"
                              size="mini"
                              placeholder="snake_case"
                              @input="markDirty"
                            />
                          </td>
                          <td>
                            <a-input
                              v-model="col.cnName"
                              size="mini"
                              placeholder="中文名"
                              @input="markDirty"
                            />
                          </td>
                          <td>
                            <a-select
                              v-model="col.dataType"
                              size="mini"
                              allow-create
                              @change="markDirty"
                            >
                              <a-option v-for="dt in COMMON_DATA_TYPES" :key="dt" :value="dt">{{ dt }}</a-option>
                            </a-select>
                          </td>
                          <td style="text-align: center">
                            <a-checkbox v-model="col.isPrimaryKey" @change="markDirty" />
                          </td>
                          <td style="text-align: center">
                            <a-checkbox v-model="col.isNullable" :disabled="col.isPrimaryKey" @change="markDirty" />
                          </td>
                          <td>
                            <a-select v-model="col.securityLevel" size="mini" @change="markDirty">
                              <a-option value="L1">L1 公开</a-option>
                              <a-option value="L2">L2 内部</a-option>
                              <a-option value="L3">L3 敏感</a-option>
                              <a-option value="L4">L4 机密</a-option>
                            </a-select>
                          </td>
                          <td>
                            <a-select
                              v-model="col.glossaryTermId"
                              size="mini"
                              allow-clear
                              placeholder="关联术语"
                              @change="(val: any) => onBindGlossary(col, val)"
                            >
                              <a-option v-for="g in glossaryTerms" :key="g.termId || g.id" :value="String(g.termId || g.id)">
                                {{ g.name || g.termName }}
                              </a-option>
                            </a-select>
                          </td>
                          <td>
                            <a-input
                              v-model="col.description"
                              size="mini"
                              placeholder="注释说明"
                              @input="markDirty"
                            />
                          </td>
                          <td style="text-align: right; white-space: nowrap">
                            <a-tooltip content="查看该字段血缘">
                              <a-button
                                size="mini"
                                type="text"
                                :disabled="!col.columnName"
                                @click="traceColumnLineage(col.columnName)"
                              >
                                <template #icon><icon-share-internal /></template>
                              </a-button>
                            </a-tooltip>
                            <a-button size="mini" type="text" :disabled="idx === 0" @click="moveColumn(idx, -1)">↑</a-button>
                            <a-button size="mini" type="text" :disabled="idx === draft.columns.length - 1" @click="moveColumn(idx, 1)">↓</a-button>
                            <a-button size="mini" type="text" status="danger" @click="removeColumn(idx)">
                              <template #icon><icon-delete /></template>
                            </a-button>
                          </td>
                        </tr>
                      </tbody>
                    </table>
                  </div>
                </div>
              </div>
            </a-tab-pane>

            <!-- Tab 2: DDL 与 Diff -->
            <a-tab-pane key="ddl" title="DDL 与 Diff">
              <div class="dw-pane-body">
                <div class="dw-section-card">
                  <div class="dw-ddl-toolbar">
                    <a-space size="small">
                      <span class="dw-toolbar-label">目标方言</span>
                      <a-radio-group v-model="ddlDialect" type="button" size="small" @change="loadDdl">
                        <a-radio value="duckdb">DuckDB</a-radio>
                        <a-radio value="postgresql">PostgreSQL</a-radio>
                        <a-radio value="mysql">MySQL</a-radio>
                      </a-radio-group>
                      <a-radio-group v-model="ddlMode" type="button" size="small">
                        <a-radio value="CREATE">CREATE 建表</a-radio>
                        <a-radio value="ALTER">ALTER 增量 Diff</a-radio>
                      </a-radio-group>
                    </a-space>
                    <a-space size="small">
                      <a-button size="small" @click="loadDdl" :loading="ddlLoading">刷新 DDL</a-button>
                      <a-button size="small" type="outline" @click="copyDdl">
                        <template #icon><icon-copy /></template>
                        复制 SQL
                      </a-button>
                    </a-space>
                  </div>

                  <div v-if="ddlInfo" class="dw-diff-bar">
                    <span class="dw-diff-summary">{{ ddlInfo.diffSummary }}</span>
                    <a-space size="mini" v-if="ddlInfo.hasPhysicalDiff">
                      <a-tag v-if="ddlInfo.addedColumns?.length" size="small" color="green">
                        +{{ ddlInfo.addedColumns.length }} 新增
                      </a-tag>
                      <a-tag v-if="ddlInfo.modifiedColumns?.length" size="small" color="orangered">
                        ~{{ ddlInfo.modifiedColumns.length }} 变更
                      </a-tag>
                      <a-tag v-if="ddlInfo.removedColumns?.length" size="small" color="red">
                        -{{ ddlInfo.removedColumns.length }} 移除
                      </a-tag>
                    </a-space>
                  </div>

                  <pre class="dw-code-block">{{ activeDdlText }}</pre>
                </div>
              </div>
            </a-tab-pane>

            <!-- Tab 3: 关系预览 -->
            <a-tab-pane key="relations" title="关系预览">
              <div class="dw-pane-body">
                <div class="dw-section-card">
                  <div class="dw-section-head">
                    <div class="dw-section-title">轻量 ER 关系图</div>
                    <a-button size="mini" type="outline" @click="addRelation">
                      <template #icon><icon-plus /></template>
                      添加关联表
                    </a-button>
                  </div>

                  <div class="dw-er-canvas">
                    <svg :viewBox="`0 0 760 ${Math.max(220, draft.relations.length * 88 + 60)}`" class="dw-er-svg">
                      <!-- 中心主表节点 -->
                      <g :transform="`translate(40, ${Math.max(50, (draft.relations.length * 88) / 2 - 20)})`">
                        <rect width="230" height="76" rx="8" fill="#EFF6FF" stroke="#2563EB" stroke-width="1.5" />
                        <text x="14" y="26" font-size="11" font-weight="600" fill="#2563EB">{{ draft.layerCode }} · {{ tableTypeLabel(draft.tableType) }}</text>
                        <text x="14" y="47" font-size="13" font-weight="600" fill="#0F172A">{{ draft.tableName }}</text>
                        <text x="14" y="64" font-size="11" fill="#64748B">{{ draft.cnName || draft.schemaName }}</text>
                      </g>

                      <!-- 关联目标表与连线 -->
                      <g v-for="(rel, idx) in draft.relations" :key="idx">
                        <path
                          :d="`M 270 ${Math.max(88, (draft.relations.length * 88) / 2 + 18)} C 350 ${Math.max(88, (draft.relations.length * 88) / 2 + 18)}, 370 ${36 + idx * 88 + 34}, 470 ${36 + idx * 88 + 34}`"
                          fill="none"
                          stroke="#94A3B8"
                          stroke-width="1.5"
                        />
                        <rect
                          :x="335"
                          :y="(Math.max(88, (draft.relations.length * 88) / 2 + 18) + (36 + idx * 88 + 34)) / 2 - 11"
                          width="96"
                          height="22"
                          rx="11"
                          fill="#FFFFFF"
                          stroke="#CBD5E1"
                        />
                        <text
                          :x="383"
                          :y="(Math.max(88, (draft.relations.length * 88) / 2 + 18) + (36 + idx * 88 + 34)) / 2 + 4"
                          text-anchor="middle"
                          font-size="10.5"
                          fill="#475569"
                        >
                          {{ rel.relationType || 'N:1' }} · {{ rel.sourceColumn || 'fk' }}
                        </text>
                        <g :transform="`translate(470, ${36 + idx * 88})`">
                          <rect width="240" height="68" rx="8" fill="#FFFFFF" stroke="#CBD5E1" stroke-width="1.2" />
                          <text x="14" y="25" font-size="11" fill="#64748B">关联表</text>
                          <text x="14" y="45" font-size="13" font-weight="600" fill="#1E293B">{{ rel.targetTable }}</text>
                          <text x="14" y="60" font-size="10.5" fill="#64748B">{{ rel.sourceColumn }} → {{ rel.targetColumn || rel.sourceColumn }}</text>
                        </g>
                      </g>

                      <text v-if="!draft.relations.length" x="420" y="95" font-size="12.5" fill="#94A3B8">
                        尚未配置外键或维表关联，点击右上角「添加关联表」维护关系
                      </text>
                    </svg>
                  </div>

                  <div v-if="draft.relations.length" class="dw-rel-list">
                    <div v-for="(rel, idx) in draft.relations" :key="idx" class="dw-rel-row">
                      <a-select v-model="rel.sourceColumn" size="small" placeholder="本表字段" style="width: 160px" @change="markDirty">
                        <a-option v-for="c in draft.columns" :key="c.columnName" :value="c.columnName">{{ c.columnName }}</a-option>
                      </a-select>
                      <a-select v-model="rel.relationType" size="small" style="width: 110px" @change="markDirty">
                        <a-option value="N:1">N:1 (关联维表)</a-option>
                        <a-option value="1:1">1:1</a-option>
                        <a-option value="1:N">1:N</a-option>
                        <a-option value="AGG_FROM">汇总来源</a-option>
                      </a-select>
                      <a-select v-model="rel.targetTable" size="small" allow-create placeholder="目标表（如 dim.dim_store）" style="flex: 1" @change="markDirty">
                        <a-option v-for="t in tables" :key="t.table_code" :value="t.table_code">{{ t.table_code }}</a-option>
                      </a-select>
                      <a-input v-model="rel.targetColumn" size="small" placeholder="目标字段" style="width: 140px" @input="markDirty" />
                      <a-button size="small" type="text" status="danger" @click="removeRelation(idx)">
                        <template #icon><icon-delete /></template>
                      </a-button>
                    </div>
                  </div>
                </div>
              </div>
            </a-tab-pane>

            <!-- Tab 4: 版本历史 -->
            <a-tab-pane key="versions" title="版本历史">
              <div class="dw-pane-body">
                <div class="dw-section-card">
                  <div class="dw-section-head">
                    <div class="dw-section-title">物化发布版本快照</div>
                    <a-button size="mini" @click="loadVersions">刷新</a-button>
                  </div>
                  <a-table :data="versions" :pagination="false" size="small" :bordered="false">
                    <template #columns>
                      <a-table-column title="版本" :width="90">
                        <template #cell="{ record }">
                          <a-tag size="small">v{{ record.version_no }}</a-tag>
                        </template>
                      </a-table-column>
                      <a-table-column title="变更摘要" data-index="diff_summary" />
                      <a-table-column title="发布人" data-index="published_by" :width="110" />
                      <a-table-column title="发布时间" data-index="published_at" :width="180" />
                      <a-table-column title="操作" :width="100" align="right">
                        <template #cell="{ record }">
                          <a-button size="mini" type="text" @click="viewVersionDdl(record)">查看 DDL</a-button>
                        </template>
                      </a-table-column>
                    </template>
                  </a-table>
                </div>
              </div>
            </a-tab-pane>
          </a-tabs>
        </div>
      </template>
    </main>

    <!-- 规范检查结果抽屉 -->
    <a-drawer
      v-model:visible="complianceDrawerVisible"
      title="数仓建模规范检查明细"
      :width="440"
      :footer="false"
    >
      <div class="dw-compliance-summary">
        <div class="dw-compliance-score" :class="scoreClass(compliance.score)">{{ compliance.score }}</div>
        <div>
          <div style="font-weight: 600; font-size: 14px">{{ compliance.passed ? '规范校验通过' : '存在阻断级规范错误' }}</div>
          <div style="font-size: 12px; color: var(--dmp-text-secondary); margin-top: 2px">
            共检测到 {{ compliance.issueCount }} 条规范提示（ERROR 项会阻断物化发布）
          </div>
        </div>
      </div>
      <div v-if="!compliance.issues.length" style="padding: 24px 0; text-align: center; color: var(--dmp-text-secondary)">
        全部命名、主键、中文名与安全分级规范均已达标。
      </div>
      <div v-else class="dw-issue-list">
        <div v-for="(item, idx) in compliance.issues" :key="idx" class="dw-issue-item">
          <a-tag size="small" :color="item.severity === 'ERROR' ? 'red' : item.severity === 'WARN' ? 'orangered' : 'gray'">
            {{ item.severity }}
          </a-tag>
          <div class="dw-issue-body">
            <div class="dw-issue-target">{{ item.target }} · {{ item.ruleCode }}</div>
            <div class="dw-issue-msg">{{ item.message }}</div>
          </div>
        </div>
      </div>
    </a-drawer>

    <!-- 新建物理表弹窗 -->
    <a-modal
      v-model:visible="createModalVisible"
      title="新建数仓物理模型表"
      :width="520"
      :ok-loading="creating"
      @ok="submitCreate"
    >
      <a-form :model="createForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="数仓分层" required>
              <a-select v-model="createForm.layerCode" @change="onCreateLayerChange">
                <a-option v-for="l in layers" :key="l.layer_code" :value="l.layer_code">
                  {{ l.layer_code }} · {{ l.layer_name }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="主题域" required>
              <a-select v-model="createForm.domainCode" allow-create>
                <a-option v-for="d in domains" :key="d.domain_code" :value="d.domain_code">
                  {{ d.domain_name }} ({{ d.domain_code }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="目标数据源" required>
              <a-select v-model="createForm.datasourceId">
                <a-option v-for="ds in datasources" :key="ds.id" :value="ds.id">
                  {{ ds.name }} ({{ ds.engine_type }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="Schema" required>
              <a-input v-model="createForm.schemaName" placeholder="例如 dwd" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="物理表名" required :extra="`建议前缀：${currentCreateLayerPrefix}（如 ${currentCreateLayerPrefix}${createForm.domainCode || 'trade'}_example）`">
          <a-input v-model="createForm.tableName" placeholder="如 dwd_trade_refund_detail" />
        </a-form-item>
        <a-form-item label="中文名称">
          <a-input v-model="createForm.cnName" placeholder="例如：交易退款明细事实表" />
        </a-form-item>
        <a-form-item label="业务口径说明">
          <a-textarea v-model="createForm.description" :auto-size="{ minRows: 2, maxRows: 4 }" placeholder="可选：描述表粒度与数据来源" />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 从资产目录逆向导入弹窗 -->
    <a-modal
      v-model:visible="reverseModalVisible"
      title="从资产目录逆向导入物理表"
      :width="640"
      :footer="false"
    >
      <a-input-search
        v-model="reverseKeyword"
        size="small"
        placeholder="搜索资产目录表名 / 中文名..."
        style="margin-bottom: 12px"
      />
      <a-table :data="filteredAssetTables" :loading="assetsLoading" size="small" :pagination="{ pageSize: 8 }">
        <template #columns>
          <a-table-column title="分层" data-index="layer" :width="72" />
          <a-table-column title="表名" :width="220">
            <template #cell="{ record }">
              <span style="font-family: ui-monospace, monospace; font-size: 12px">{{ record.schema_name }}.{{ record.table_name }}</span>
            </template>
          </a-table-column>
          <a-table-column title="中文名" data-index="cn_name" />
          <a-table-column title="操作" :width="90" align="right">
            <template #cell="{ record }">
              <a-button size="mini" type="primary" :loading="importingAssetId === record.id" @click="doReverseImport(record.id)">
                导入
              </a-button>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </a-modal>

    <!-- 分层与命名规范配置弹窗 -->
    <a-modal
      v-model:visible="layerModalVisible"
      title="数仓分层与命名规范配置"
      :width="720"
      :footer="false"
    >
      <a-table :data="layers" :pagination="false" size="small">
        <template #columns>
          <a-table-column title="分层" data-index="layer_code" :width="72" />
          <a-table-column title="名称" :width="120">
            <template #cell="{ record }">
              <a-input v-model="record.layer_name" size="mini" />
            </template>
          </a-table-column>
          <a-table-column title="表前缀" :width="90">
            <template #cell="{ record }">
              <a-input v-model="record.prefix" size="mini" />
            </template>
          </a-table-column>
          <a-table-column title="命名正则">
            <template #cell="{ record }">
              <a-input v-model="record.naming_regex" size="mini" />
            </template>
          </a-table-column>
          <a-table-column title="TTL(天)" :width="84">
            <template #cell="{ record }">
              <a-input-number v-model="record.default_ttl_days" size="mini" :min="1" hide-button />
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="76" align="right">
            <template #cell="{ record }">
              <a-button size="mini" type="text" @click="saveLayerSpec(record)">保存</a-button>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </a-modal>

    <!-- 物化确认弹窗 -->
    <a-modal
      v-model:visible="materializeModalVisible"
      title="物化下发到物理数仓"
      :width="540"
      :ok-loading="materializing"
      ok-text="确认执行并同步资产目录"
      @ok="confirmMaterialize"
    >
      <a-form :model="{}" layout="vertical" size="small">
        <a-form-item label="目标物理表">
          <div style="font-family: ui-monospace, monospace; font-weight: 600">
            {{ draft?.schemaName }}.{{ draft?.tableName }}（{{ currentDatasourceName }}）
          </div>
        </a-form-item>
        <a-form-item label="执行模式">
          <a-radio-group v-model="materializeMode" type="button" size="small">
            <a-radio value="CREATE">CREATE TABLE IF NOT EXISTS（建表）</a-radio>
            <a-radio value="ALTER" :disabled="!ddlInfo?.hasPhysicalDiff">ALTER TABLE（增量 Diff）</a-radio>
          </a-radio-group>
        </a-form-item>
        <a-form-item label="发布说明（写入版本快照）">
          <a-input v-model="materializeChangeLog" placeholder="如：新增支付渠道字段并同步资产目录" />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 历史版本 DDL 弹窗 -->
    <a-modal v-model:visible="versionDdlVisible" :title="`版本快照 DDL · v${activeVersionDdl?.version_no || ''}`" :width="640" :footer="false">
      <pre class="dw-code-block">{{ activeVersionDdl?.ddl_sql || '' }}</pre>
    </a-modal>

    <!-- Phase 2: DQC 规则生成结果弹窗 -->
    <a-modal
      v-model:visible="dqcResultModalVisible"
      title="基础 DQC 质量规则已生成"
      :width="620"
      ok-text="前往数据质量查看"
      cancel-text="关闭"
      @ok="() => { dqcResultModalVisible = false; emit('navigate', 'quality'); }"
    >
      <div v-if="dqcResult" class="dw-linkage-summary">
        <div class="dw-linkage-kpis">
          <div class="dw-linkage-kpi">
            <span class="dw-linkage-kpi-label">目标表</span>
            <span class="dw-linkage-kpi-val mono">{{ dqcResult.tableCode }}</span>
          </div>
          <div class="dw-linkage-kpi">
            <span class="dw-linkage-kpi-label">本次新增</span>
            <span class="dw-linkage-kpi-val is-good">{{ dqcResult.createdCount }} 条</span>
          </div>
          <div class="dw-linkage-kpi">
            <span class="dw-linkage-kpi-label">已存在跳过</span>
            <span class="dw-linkage-kpi-val">{{ dqcResult.skippedCount }} 条</span>
          </div>
        </div>
        <a-table
          v-if="dqcResult.createdRules?.length"
          :data="dqcResult.createdRules"
          :pagination="false"
          size="small"
          style="margin-top: 12px"
        >
          <template #columns>
            <a-table-column title="规则编码" data-index="ruleCode" :width="210" />
            <a-table-column title="字段" data-index="columnName" :width="110" />
            <a-table-column title="类型" data-index="ruleType" :width="100" />
            <a-table-column title="级别" :width="80">
              <template #cell="{ record }">
                <a-tag size="small" :color="record.severity === 'BLOCK' ? 'red' : 'orangered'">
                  {{ record.severity }}
                </a-tag>
              </template>
            </a-table-column>
          </template>
        </a-table>
        <div v-else class="dw-linkage-empty">
          所有主键唯一性（UNIQUE）与非空（NOT_NULL）规则均已存在，未重复创建。
        </div>
      </div>
    </a-modal>

    <!-- Phase 2: 生成 SQL 加工流水线模板弹窗 -->
    <a-modal
      v-model:visible="workflowModalVisible"
      title="生成「开发与编排」SQL 加工流水线"
      :width="680"
      :ok-loading="workflowSaving"
      ok-text="生成并保存至开发与编排"
      @ok="submitGenerateWorkflow"
    >
      <a-form :model="workflowForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="流水线编码" required>
              <a-input v-model="workflowForm.workflowCode" placeholder="例如 wf_dwd_trade_order" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="流水线名称" required>
              <a-input v-model="workflowForm.workflowName" placeholder="例如 交易订单明细加工流水线" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="调度 Cron 表达式">
              <a-input v-model="workflowForm.cronExpression" placeholder="如 0 0 2 * * ?（留空表示手动触发）" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="自动串联下游 DQC 质量门禁节点">
              <div style="display: flex; align-items: center; gap: 8px; height: 28px">
                <a-switch v-model="workflowForm.includeDqcNode" :disabled="!workflowForm.hasAssetId" />
                <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                  {{ workflowForm.hasAssetId ? 'SQL_ETL → DQC 质量门禁' : '物化后可自动挂载 DQC 节点' }}
                </span>
              </div>
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="编译生成的 SQL 加工模板（可按需调整）">
          <a-textarea
            v-model="workflowForm.customSql"
            :auto-size="{ minRows: 9, maxRows: 16 }"
            class="dw-sql-textarea"
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- Phase 2: 推送至语义模型弹窗 -->
    <a-modal
      v-model:visible="semanticModalVisible"
      title="一键推送至「语义模型」"
      :width="540"
      :ok-loading="semanticPushing"
      ok-text="推送并创建语义模型"
      @ok="submitPushSemantic"
    >
      <a-form :model="semanticForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="语义模型编码" required>
              <a-input v-model="semanticForm.modelCode" placeholder="例如 sm_dwd_trade_order" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="语义模型名称" required>
              <a-input v-model="semanticForm.modelName" placeholder="例如 交易订单语义模型" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="所属主题域">
              <a-select v-model="semanticForm.domainCode" allow-create>
                <a-option v-for="d in domains" :key="d.domain_code" :value="d.domain_code">
                  {{ d.domain_name }} ({{ d.domain_code }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="默认时间维度字段">
              <a-select v-model="semanticForm.timeColumn" allow-clear placeholder="自动识别日期字段">
                <a-option v-for="c in draft?.columns || []" :key="c.columnName" :value="c.columnName">
                  {{ c.columnName }} ({{ c.dataType }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>
        <div class="dw-linkage-hint">
          将自动以当前物化表为主表，把已配置的 <strong>N:1 / 1:1 关联表</strong> 转换为 LEFT JOIN，并为非数值度量字段初始化语义维度（后续可在「语义与指标」中补充指标定义）。
        </div>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import EmptyState from '../components/EmptyState.vue';

const props = defineProps<{ initialTable?: string }>();
const emit = defineEmits<{
  (e: 'navigate', menu: string): void;
  (e: 'trace-lineage', nodeId: string): void;
  (e: 'open-metrics', target: string): void;
}>();

const COMMON_DATA_TYPES = [
  'VARCHAR(64)',
  'VARCHAR(128)',
  'VARCHAR(255)',
  'BIGINT',
  'INT',
  'DECIMAL(18,2)',
  'DOUBLE',
  'BOOLEAN',
  'DATE',
  'TIMESTAMP',
  'TEXT',
];

interface ColumnDraft {
  columnName: string;
  cnName: string;
  dataType: string;
  isPrimaryKey: boolean;
  isNullable: boolean;
  defaultValue: string;
  securityLevel: string;
  glossaryTermId: string;
  description: string;
}

interface RelationDraft {
  targetTable: string;
  sourceColumn: string;
  targetColumn: string;
  relationType: string;
}

interface TableDraft {
  id: number;
  tableName: string;
  cnName: string;
  description: string;
  layerCode: string;
  domainCode: string;
  tableType: string;
  datasourceId: number;
  schemaName: string;
  partitionKey: string;
  refreshCycle: string;
  status: string;
  currentVersion: number;
  columns: ColumnDraft[];
  relations: RelationDraft[];
}

const layers = ref<any[]>([]);
const domains = ref<any[]>([]);
const datasources = ref<any[]>([]);
const glossaryTerms = ref<any[]>([]);
const tables = ref<any[]>([]);
const listLoading = ref(false);
const searchKeyword = ref('');
const expandedLayers = reactive<Record<string, boolean>>({
  ODS: true,
  DIM: true,
  DWD: true,
  DWS: true,
  ADS: true,
});

const selectedId = ref<number | null>(null);
const draft = ref<TableDraft | null>(null);
const isDirty = ref(false);
const activeTab = ref('schema');
const saving = ref(false);
const validating = ref(false);
const materializing = ref(false);

const compliance = ref<{ score: number; passed: boolean; issueCount: number; issues: any[] }>({
  score: 100,
  passed: true,
  issueCount: 0,
  issues: [],
});
const complianceDrawerVisible = ref(false);

const ddlDialect = ref('duckdb');
const ddlMode = ref<'CREATE' | 'ALTER'>('CREATE');
const ddlLoading = ref(false);
const ddlInfo = ref<any>(null);

const versions = ref<any[]>([]);
const versionDdlVisible = ref(false);
const activeVersionDdl = ref<any>(null);

// 新建弹窗
const createModalVisible = ref(false);
const creating = ref(false);
const createForm = reactive({
  layerCode: 'DWD',
  domainCode: 'trade',
  datasourceId: 1,
  schemaName: 'dwd',
  tableName: '',
  cnName: '',
  description: '',
});

// 逆向导入弹窗
const reverseModalVisible = ref(false);
const assetsLoading = ref(false);
const assetTables = ref<any[]>([]);
const reverseKeyword = ref('');
const importingAssetId = ref<number | null>(null);

// 分层规范弹窗
const layerModalVisible = ref(false);

// 物化弹窗
const materializeModalVisible = ref(false);
const materializeMode = ref<'CREATE' | 'ALTER'>('CREATE');
const materializeChangeLog = ref('');

const layerGroups = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase();
  const filtered = kw
    ? tables.value.filter(
        (t) =>
          String(t.table_name || '').toLowerCase().includes(kw) ||
          String(t.cn_name || '').toLowerCase().includes(kw) ||
          String(t.table_code || '').toLowerCase().includes(kw)
      )
    : tables.value;

  return layers.value.map((l) => ({
    ...l,
    tables: filtered.filter((t) => String(t.layer_code || '').toUpperCase() === String(l.layer_code || '').toUpperCase()),
  }));
});

const currentDatasourceName = computed(() => {
  if (!draft.value) return '';
  const ds = datasources.value.find((d) => Number(d.id) === Number(draft.value?.datasourceId));
  return ds ? `${ds.name} (${ds.engine_type})` : `数据源 #${draft.value.datasourceId}`;
});

const currentCreateLayerPrefix = computed(() => {
  const l = layers.value.find((x) => x.layer_code === createForm.layerCode);
  return l ? l.prefix : `${createForm.layerCode.toLowerCase()}_`;
});

const activeDdlText = computed(() => {
  if (!ddlInfo.value) return '-- 正在编译 DDL...';
  if (ddlMode.value === 'ALTER') {
    return ddlInfo.value.alterDdl?.trim() || '-- 当前设计与已物化版本一致，无增量 ALTER 变更。';
  }
  return ddlInfo.value.createDdl || '';
});

const filteredAssetTables = computed(() => {
  const kw = reverseKeyword.value.trim().toLowerCase();
  if (!kw) return assetTables.value;
  return assetTables.value.filter(
    (t) =>
      String(t.table_name || '').toLowerCase().includes(kw) ||
      String(t.cn_name || '').toLowerCase().includes(kw) ||
      String(t.schema_name || '').toLowerCase().includes(kw)
  );
});

function statusLabel(status: string) {
  const map: Record<string, string> = {
    DRAFT: '草稿',
    MODIFIED: '待发布变更',
    PUBLISHED: '已物化',
    SYNCED: '已逆向同步',
  };
  return map[String(status || 'DRAFT').toUpperCase()] || status;
}

function statusTagColor(status: string) {
  const s = String(status || '').toUpperCase();
  if (s === 'PUBLISHED') return 'green';
  if (s === 'MODIFIED') return 'orangered';
  if (s === 'SYNCED') return 'arcoblue';
  return 'gray';
}

function tableTypeLabel(t: string) {
  const map: Record<string, string> = {
    SOURCE: '贴源表',
    DIM: '维度表',
    FACT_DETAIL: '明细事实表',
    FACT_AGG: '汇总事实表',
    APP: '应用集市表',
  };
  return map[String(t || '').toUpperCase()] || t;
}

function scoreClass(score: number) {
  if (score >= 90) return 'is-good';
  if (score >= 70) return 'is-warn';
  return 'is-bad';
}

function toggleLayer(code: string) {
  expandedLayers[code] = !expandedLayers[code];
}

function markDirty() {
  isDirty.value = true;
}

function toDraft(row: any): TableDraft {
  return {
    id: Number(row.id),
    tableName: row.table_name || '',
    cnName: row.cn_name || '',
    description: row.description || '',
    layerCode: (row.layer_code || 'DWD').toUpperCase(),
    domainCode: row.domain_code || 'trade',
    tableType: (row.table_type || 'FACT_DETAIL').toUpperCase(),
    datasourceId: Number(row.datasource_id || 1),
    schemaName: row.schema_name || 'dwd',
    partitionKey: row.partition_key || '',
    refreshCycle: (row.refresh_cycle || 'DAILY').toUpperCase(),
    status: row.status || 'DRAFT',
    currentVersion: Number(row.current_version || 0),
    columns: Array.isArray(row.columns)
      ? row.columns.map((c: any) => ({
          columnName: c.columnName || '',
          cnName: c.cnName || '',
          dataType: c.dataType || 'VARCHAR(64)',
          isPrimaryKey: Boolean(c.isPrimaryKey),
          isNullable: c.isNullable !== false,
          defaultValue: c.defaultValue || '',
          securityLevel: c.securityLevel || 'L1',
          glossaryTermId: c.glossaryTermId || '',
          description: c.description || '',
        }))
      : [],
    relations: Array.isArray(row.relations)
      ? row.relations.map((r: any) => ({
          targetTable: r.targetTable || '',
          sourceColumn: r.sourceColumn || '',
          targetColumn: r.targetColumn || '',
          relationType: r.relationType || 'N:1',
        }))
      : [],
  };
}

async function loadBootstrap() {
  listLoading.value = true;
  try {
    const [layerRes, domainRes, dsRes, tableRes, glossaryRes] = await Promise.all([
      dmpApi.listModelingLayers(),
      dmpApi.listModelingDomains(),
      dmpApi.listDatasources(),
      dmpApi.listModelingTables(),
      dmpApi.listGlossaryTerms().catch(() => ({ items: [] })),
    ]);
    layers.value = layerRes.items || [];
    domains.value = domainRes.items || [];
    datasources.value = dsRes.items || [];
    tables.value = tableRes.items || [];
    glossaryTerms.value = glossaryRes.items || [];

    if (props.initialTable) {
      const matched = await applyInitialTable(props.initialTable);
      if (!matched && !selectedId.value && tables.value.length > 0) {
        await selectTable(tables.value[0].id);
      }
    } else if (!selectedId.value && tables.value.length > 0) {
      await selectTable(tables.value[0].id);
    }
  } catch (e: any) {
    Message.error(e.message || '加载数仓建模数据失败');
  } finally {
    listLoading.value = false;
  }
}

async function applyInitialTable(rawTarget?: string): Promise<boolean> {
  if (!rawTarget || !rawTarget.trim()) return false;
  let clean = rawTarget.trim();
  if (clean.startsWith('col:')) clean = clean.slice(4);
  const parts = clean.split('.');
  if (parts.length >= 3) {
    clean = `${parts[0]}.${parts[1]}`;
  }
  const lower = clean.toLowerCase();
  const shortName = lower.includes('.') ? lower.split('.').pop() || lower : lower;

  const found = tables.value.find(
    (t) =>
      String(t.table_code || '').toLowerCase() === lower ||
      String(t.table_name || '').toLowerCase() === shortName
  );
  if (found) {
    const layer = String(found.layer_code || 'DWD').toUpperCase();
    expandedLayers[layer] = true;
    await selectTable(found.id);
    return true;
  }
  reverseKeyword.value = shortName;
  Message.info(`数仓建模中暂无 ${clean} 的设计稿，可通过左上角「逆向导入」从资产目录导入`);
  return false;
}

watch(
  () => props.initialTable,
  async (val) => {
    if (val && tables.value.length > 0) {
      await applyInitialTable(val);
    }
  }
);

function traceCurrentTableLineage() {
  if (!draft.value) return;
  emit('trace-lineage', `${draft.value.schemaName}.${draft.value.tableName}`);
}

function traceColumnLineage(columnName: string) {
  if (!draft.value || !columnName) return;
  emit('trace-lineage', `col:${draft.value.schemaName}.${draft.value.tableName}.${columnName}`);
}

function openRelatedMetrics() {
  if (!draft.value) return;
  emit('open-metrics', `table:${draft.value.schemaName}.${draft.value.tableName}`);
}

async function refreshList() {
  const res = await dmpApi.listModelingTables();
  tables.value = res.items || [];
}

async function selectTable(id: number) {
  selectedId.value = id;
  try {
    const detail = await dmpApi.getModelingTable(id);
    draft.value = toDraft(detail);
    isDirty.value = false;
    ddlDialect.value = String(detail.engine_type || 'duckdb').toLowerCase();
    await runValidate(false);
    if (activeTab.value === 'ddl') await loadDdl();
    if (activeTab.value === 'versions') await loadVersions();
  } catch (e: any) {
    Message.error(e.message || '加载物理模型详情失败');
  }
}

function onLayerChanged() {
  if (!draft.value) return;
  draft.value.schemaName = draft.value.layerCode.toLowerCase();
  markDirty();
}

function addColumn() {
  if (!draft.value) return;
  draft.value.columns.push({
    columnName: '',
    cnName: '',
    dataType: 'VARCHAR(64)',
    isPrimaryKey: false,
    isNullable: true,
    defaultValue: '',
    securityLevel: 'L1',
    glossaryTermId: '',
    description: '',
  });
  markDirty();
}

function removeColumn(idx: number) {
  if (!draft.value) return;
  draft.value.columns.splice(idx, 1);
  markDirty();
}

function moveColumn(idx: number, delta: number) {
  if (!draft.value) return;
  const target = idx + delta;
  if (target < 0 || target >= draft.value.columns.length) return;
  const arr = draft.value.columns;
  const tmp = arr[idx];
  arr[idx] = arr[target];
  arr[target] = tmp;
  markDirty();
}

function onBindGlossary(col: ColumnDraft, termId: any) {
  markDirty();
  if (!termId) return;
  const term = glossaryTerms.value.find((g) => String(g.termId || g.id) === String(termId));
  if (term && !col.cnName) {
    col.cnName = term.name || term.termName || '';
  }
  if (term && !col.description && term.definition) {
    col.description = term.definition;
  }
}

function addRelation() {
  if (!draft.value) return;
  draft.value.relations.push({
    targetTable: '',
    sourceColumn: draft.value.columns[0]?.columnName || '',
    targetColumn: '',
    relationType: 'N:1',
  });
  markDirty();
}

function removeRelation(idx: number) {
  if (!draft.value) return;
  draft.value.relations.splice(idx, 1);
  markDirty();
}

async function saveCurrent(): Promise<boolean> {
  if (!draft.value) return false;
  saving.value = true;
  try {
    const saved = await dmpApi.updateModelingTable(draft.value.id, {
      tableName: draft.value.tableName,
      cnName: draft.value.cnName,
      description: draft.value.description,
      layerCode: draft.value.layerCode,
      domainCode: draft.value.domainCode,
      tableType: draft.value.tableType,
      datasourceId: draft.value.datasourceId,
      schemaName: draft.value.schemaName,
      partitionKey: draft.value.partitionKey,
      refreshCycle: draft.value.refreshCycle,
      columns: draft.value.columns,
      relations: draft.value.relations,
    });
    draft.value = toDraft(saved);
    isDirty.value = false;
    await Promise.all([refreshList(), runValidate(false)]);
    if (activeTab.value === 'ddl') await loadDdl();
    Message.success('物理表设计已保存');
    return true;
  } catch (e: any) {
    Message.error(e.message || '保存失败');
    return false;
  } finally {
    saving.value = false;
  }
}

async function runValidate(openDrawer: boolean) {
  if (!draft.value) return;
  if (openDrawer && isDirty.value) {
    const ok = await saveCurrent();
    if (!ok) return;
  }
  validating.value = true;
  try {
    const res = await dmpApi.validateModelingTable(draft.value.id);
    compliance.value = res;
    if (openDrawer) {
      complianceDrawerVisible.value = true;
    }
  } catch (e: any) {
    Message.error(e.message || '规范检查失败');
  } finally {
    validating.value = false;
  }
}

async function onTabChange(key: string | number) {
  if (key === 'ddl') await loadDdl();
  if (key === 'versions') await loadVersions();
}

async function loadDdl() {
  if (!draft.value) return;
  ddlLoading.value = true;
  try {
    ddlInfo.value = await dmpApi.previewModelingDdl(draft.value.id, ddlDialect.value);
  } catch (e: any) {
    Message.error(e.message || '编译 DDL 失败');
  } finally {
    ddlLoading.value = false;
  }
}

async function copyDdl() {
  try {
    await navigator.clipboard.writeText(activeDdlText.value);
    Message.success('DDL 已复制到剪贴板');
  } catch {
    Message.warning('当前浏览器环境不支持自动复制');
  }
}

async function loadVersions() {
  if (!draft.value) return;
  try {
    const res = await dmpApi.listModelingVersions(draft.value.id);
    versions.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载版本历史失败');
  }
}

function viewVersionDdl(record: any) {
  activeVersionDdl.value = record;
  versionDdlVisible.value = true;
}

async function openMaterializeModal() {
  if (!draft.value) return;
  if (isDirty.value) {
    const ok = await saveCurrent();
    if (!ok) return;
  }
  await loadDdl();
  materializeMode.value = ddlInfo.value?.hasPhysicalDiff ? 'ALTER' : 'CREATE';
  materializeChangeLog.value = ddlInfo.value?.diffSummary || '';
  materializeModalVisible.value = true;
}

async function confirmMaterialize() {
  if (!draft.value) return;
  materializing.value = true;
  try {
    const res = await dmpApi.materializeModelingTable(draft.value.id, {
      mode: materializeMode.value,
      changeLog: materializeChangeLog.value,
    });
    materializeModalVisible.value = false;
    Message.success(`已物化至物理库（v${res.versionNo}，耗时 ${res.durationMs}ms）并自动同步至资产目录`);
    await Promise.all([refreshList(), selectTable(draft.value.id), loadVersions()]);
  } catch (e: any) {
    Message.error(e.message || '物化下发失败');
  } finally {
    materializing.value = false;
  }
}

function openCreateModal() {
  createForm.layerCode = 'DWD';
  createForm.domainCode = domains.value[0]?.domain_code || 'trade';
  createForm.datasourceId = datasources.value[0]?.id || 1;
  createForm.schemaName = 'dwd';
  createForm.tableName = '';
  createForm.cnName = '';
  createForm.description = '';
  createModalVisible.value = true;
}

function onCreateLayerChange(code: any) {
  createForm.schemaName = String(code || 'dwd').toLowerCase();
}

async function submitCreate() {
  if (!createForm.tableName.trim()) {
    Message.warning('请填写物理表名');
    return;
  }
  creating.value = true;
  try {
    const created = await dmpApi.createModelingTable({
      ...createForm,
      columns: [
        {
          columnName: 'id',
          cnName: '主键ID',
          dataType: 'BIGINT',
          isPrimaryKey: true,
          isNullable: false,
          securityLevel: 'L1',
          description: '物理表主键',
        },
      ],
    });
    createModalVisible.value = false;
    expandedLayers[created.layer_code] = true;
    await refreshList();
    await selectTable(created.id);
    Message.success(`已创建物理表设计：${created.table_code}`);
  } catch (e: any) {
    Message.error(e.message || '新建表失败');
  } finally {
    creating.value = false;
  }
}

async function openReverseModal() {
  reverseModalVisible.value = true;
  assetsLoading.value = true;
  try {
    const res = await dmpApi.listTables();
    assetTables.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载资产目录表失败');
  } finally {
    assetsLoading.value = false;
  }
}

async function doReverseImport(tableAssetId: number) {
  importingAssetId.value = tableAssetId;
  try {
    const imported = await dmpApi.reverseImportModelingTable(tableAssetId);
    reverseModalVisible.value = false;
    expandedLayers[imported.layer_code] = true;
    await refreshList();
    await selectTable(imported.id);
    Message.success(`已逆向导入 ${imported.table_code}`);
  } catch (e: any) {
    Message.error(e.message || '逆向导入失败');
  } finally {
    importingAssetId.value = null;
  }
}

function openLayerModal() {
  layerModalVisible.value = true;
}

async function saveLayerSpec(record: any) {
  try {
    await dmpApi.updateModelingLayer(record.layer_code, {
      layerName: record.layer_name,
      prefix: record.prefix,
      namingRegex: record.naming_regex,
      defaultTtlDays: record.default_ttl_days,
      description: record.description,
    });
    Message.success(`${record.layer_code} 分层规范已更新`);
    if (draft.value) await runValidate(false);
  } catch (e: any) {
    Message.error(e.message || '更新分层规范失败');
  }
}

function confirmDeleteCurrent() {
  if (!draft.value) return;
  const target = draft.value;
  Modal.confirm({
    title: '删除物理模型设计稿',
    content: `确定删除「${target.schemaName}.${target.tableName}」的设计稿吗？（不会删除物理库中已存在的表）`,
    okButtonProps: { status: 'danger' },
    onOk: async () => {
      try {
        await dmpApi.deleteModelingTable(target.id);
        Message.success('已删除模型设计稿');
        selectedId.value = null;
        draft.value = null;
        await refreshList();
        if (tables.value.length > 0) {
          await selectTable(tables.value[0].id);
        }
      } catch (e: any) {
        Message.error(e.message || '删除失败');
      }
    },
  });
}

// ===================== Phase 2: 跨模块联动 =====================

const linkageLoading = ref(false);
const dqcResultModalVisible = ref(false);
const dqcResult = ref<any>(null);

const workflowModalVisible = ref(false);
const workflowSaving = ref(false);
const workflowForm = reactive({
  workflowCode: '',
  workflowName: '',
  cronExpression: '',
  includeDqcNode: true,
  hasAssetId: false,
  customSql: '',
});

const semanticModalVisible = ref(false);
const semanticPushing = ref(false);
const semanticForm = reactive({
  modelCode: '',
  modelName: '',
  domainCode: 'trade',
  timeColumn: '',
});

async function handleGenerateDqc() {
  if (!draft.value) return;
  if (isDirty.value) {
    const ok = await saveCurrent();
    if (!ok) return;
  }
  linkageLoading.value = true;
  try {
    const res = await dmpApi.generateModelingDqc(draft.value.id);
    dqcResult.value = res;
    dqcResultModalVisible.value = true;
  } catch (e: any) {
    Message.error(e.message || '生成 DQC 规则失败');
  } finally {
    linkageLoading.value = false;
  }
}

async function openWorkflowModal() {
  if (!draft.value) return;
  if (isDirty.value) {
    const ok = await saveCurrent();
    if (!ok) return;
  }
  linkageLoading.value = true;
  try {
    const preview = await dmpApi.generateModelingWorkflow(draft.value.id, { dryRun: true });
    workflowForm.workflowCode = preview.workflowCode || `wf_${draft.value.tableName}`;
    workflowForm.workflowName = preview.workflowName || `${draft.value.cnName || draft.value.tableName} 加工流水线`;
    workflowForm.cronExpression = preview.cronExpression || '';
    workflowForm.hasAssetId = Boolean(preview.hasAssetId);
    workflowForm.includeDqcNode = Boolean(preview.includeDqcNode);
    workflowForm.customSql = preview.sqlTemplate || '';
    workflowModalVisible.value = true;
  } catch (e: any) {
    Message.error(e.message || '预览加工流水线模板失败');
  } finally {
    linkageLoading.value = false;
  }
}

async function submitGenerateWorkflow() {
  if (!draft.value) return;
  if (!workflowForm.workflowCode.trim() || !workflowForm.workflowName.trim()) {
    Message.warning('请填写流水线编码和名称');
    return;
  }
  workflowSaving.value = true;
  try {
    const res = await dmpApi.generateModelingWorkflow(draft.value.id, {
      workflowCode: workflowForm.workflowCode.trim(),
      workflowName: workflowForm.workflowName.trim(),
      cronExpression: workflowForm.cronExpression.trim(),
      includeDqcNode: workflowForm.includeDqcNode,
      customSql: workflowForm.customSql,
      dryRun: false,
    });
    workflowModalVisible.value = false;
    Modal.confirm({
      title: 'SQL 加工流水线已生成',
      content: `已在「开发与编排」创建流水线 ${res.workflowName}（${res.workflowCode}，共 ${res.nodeCount} 个节点），是否立即前往查看？`,
      okText: '前往开发与编排',
      cancelText: '留在当前页',
      onOk: () => emit('navigate', 'workbench'),
    });
  } catch (e: any) {
    Message.error(e.message || '生成加工流水线失败');
  } finally {
    workflowSaving.value = false;
  }
}

async function openSemanticModal() {
  if (!draft.value) return;
  if (isDirty.value) {
    const ok = await saveCurrent();
    if (!ok) return;
  }
  const dateCol =
    draft.value.partitionKey ||
    draft.value.columns.find((c) => /DATE|TIME/i.test(c.dataType))?.columnName ||
    '';
  semanticForm.modelCode = `sm_${draft.value.tableName}`;
  semanticForm.modelName = draft.value.cnName || draft.value.tableName;
  semanticForm.domainCode = draft.value.domainCode || 'trade';
  semanticForm.timeColumn = dateCol;
  semanticModalVisible.value = true;
}

async function submitPushSemantic() {
  if (!draft.value) return;
  if (!semanticForm.modelCode.trim() || !semanticForm.modelName.trim()) {
    Message.warning('请填写语义模型编码和名称');
    return;
  }
  semanticPushing.value = true;
  try {
    const res = await dmpApi.pushModelingToSemantic(draft.value.id, {
      modelCode: semanticForm.modelCode.trim(),
      modelName: semanticForm.modelName.trim(),
      domainCode: semanticForm.domainCode,
      timeColumn: semanticForm.timeColumn,
    });
    semanticModalVisible.value = false;
    Modal.confirm({
      title: '已推送至语义模型',
      content: `已创建/更新语义模型「${res.modelName}」（${res.modelCode}），自动初始化 ${res.dimensionCount} 个维度、${res.joinCount} 个维表关联。是否前往配置指标？`,
      okText: '前往语义模型',
      cancelText: '留在当前页',
      onOk: () => emit('navigate', 'models'),
    });
  } catch (e: any) {
    Message.error(e.message || '推送至语义模型失败');
  } finally {
    semanticPushing.value = false;
  }
}

onMounted(() => {
  loadBootstrap();
});
</script>

<style scoped>
.dw-modeling-root {
  display: flex;
  height: calc(100vh - 76px);
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  overflow: hidden;
}
.dw-sidebar {
  width: 268px;
  flex-shrink: 0;
  border-right: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  display: flex;
  flex-direction: column;
}
.dw-sidebar-head {
  padding: 12px;
  border-bottom: 1px solid var(--dmp-border);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.dw-sidebar-actions {
  display: flex;
  gap: 6px;
}
.dw-tree-scroll {
  flex: 1;
  overflow-y: auto;
  padding: 8px 6px;
}
.dw-layer-group {
  margin-bottom: 6px;
}
.dw-layer-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  border-radius: 6px;
  cursor: pointer;
  user-select: none;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.dw-layer-header:hover {
  background: rgba(15, 23, 42, 0.04);
}
.dw-layer-arrow {
  width: 12px;
  font-size: 11px;
  opacity: 0.7;
}
.dw-layer-code {
  font-weight: 700;
  font-family: ui-monospace, monospace;
  color: var(--dmp-text);
}
.dw-layer-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dw-layer-count {
  font-size: 11px;
  padding: 0 6px;
  border-radius: 99px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  color: var(--dmp-text-muted);
}
.dw-layer-items {
  padding-left: 10px;
  margin-top: 2px;
}
.dw-table-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 10px;
  border-radius: 7px;
  cursor: pointer;
  transition: background-color 0.12s ease;
}
.dw-table-item:hover {
  background: rgba(15, 23, 42, 0.04);
}
.dw-table-item.is-active {
  background: var(--dmp-accent-soft);
}
.dw-table-item.is-active .dw-table-item-name {
  color: var(--dmp-accent);
  font-weight: 600;
}
.dw-status-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}
.dw-status-dot.st-published {
  background: #10b981;
}
.dw-status-dot.st-synced {
  background: #2563eb;
}
.dw-status-dot.st-modified {
  background: #f59e0b;
}
.dw-status-dot.st-draft {
  background: #94a3b8;
}
.dw-table-item-main {
  flex: 1;
  min-width: 0;
}
.dw-table-item-name {
  font-size: 12.5px;
  font-family: ui-monospace, monospace;
  color: var(--dmp-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dw-table-item-sub {
  font-size: 11px;
  color: var(--dmp-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dw-table-col-cnt {
  font-size: 11px;
  color: var(--dmp-text-muted);
  flex-shrink: 0;
}
.dw-layer-empty {
  font-size: 11.5px;
  color: var(--dmp-text-muted);
  padding: 6px 12px;
}

.dw-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  background: var(--dmp-bg);
}
.dw-empty-wrap {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}
.dw-topbar {
  padding: 12px 18px;
  background: var(--dmp-surface);
  border-bottom: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.dw-topbar-left {
  min-width: 0;
}
.dw-title-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.dw-table-title {
  font-size: 15px;
  font-weight: 700;
  font-family: ui-monospace, monospace;
  color: var(--dmp-text);
}
.dw-dirty-badge {
  font-size: 11.5px;
  color: #d97706;
  font-weight: 500;
}
.dw-sub-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 4px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.dw-sep {
  opacity: 0.4;
}
.dw-score-pill {
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  border-radius: 99px;
  padding: 1px 9px;
  font-size: 11.5px;
  cursor: pointer;
  transition: all 0.15s ease;
}
.dw-score-pill.is-good {
  color: #059669;
  border-color: rgba(16, 185, 129, 0.3);
  background: rgba(16, 185, 129, 0.08);
}
.dw-score-pill.is-warn {
  color: #d97706;
  border-color: rgba(245, 158, 11, 0.3);
  background: rgba(245, 158, 11, 0.08);
}
.dw-score-pill.is-bad {
  color: #dc2626;
  border-color: rgba(239, 68, 68, 0.3);
  background: rgba(239, 68, 68, 0.08);
}

.dw-tabs-wrap {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.dw-tabs-wrap :deep(.arco-tabs) {
  display: flex;
  flex-direction: column;
  height: 100%;
}
.dw-tabs-wrap :deep(.arco-tabs-nav) {
  background: var(--dmp-surface);
  padding: 0 18px;
  border-bottom: 1px solid var(--dmp-border);
}
.dw-tabs-wrap :deep(.arco-tabs-content) {
  flex: 1;
  overflow-y: auto;
  padding: 0;
}
.dw-pane-body {
  padding: 14px 18px 24px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.dw-section-card {
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  padding: 14px 16px;
}
.dw-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.dw-section-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--dmp-text);
  margin-bottom: 10px;
}
.dw-section-head .dw-section-title {
  margin-bottom: 0;
}
.dw-meta-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px 12px;
}
.dw-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.dw-field label {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.dw-field-span3 {
  grid-column: span 3;
}

.dw-col-table-wrap {
  overflow-x: auto;
}
.dw-col-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
}
.dw-col-table th {
  text-align: left;
  font-weight: 600;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  padding: 7px 6px;
  border-bottom: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.dw-col-table td {
  padding: 5px 6px;
  border-bottom: 1px solid var(--dmp-border);
  vertical-align: middle;
}
.dw-col-idx {
  font-size: 11.5px;
  color: var(--dmp-text-muted);
  font-variant-numeric: tabular-nums;
}

.dw-ddl-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin-bottom: 12px;
}
.dw-toolbar-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.dw-diff-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 12px;
  border-radius: 7px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  margin-bottom: 10px;
  font-size: 12.5px;
}
.dw-diff-summary {
  color: var(--dmp-text);
  font-weight: 500;
}
.dw-code-block {
  margin: 0;
  padding: 14px 16px;
  border-radius: 8px;
  background: #0f172a;
  color: #e2e8f0;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12.5px;
  line-height: 1.65;
  overflow-x: auto;
  white-space: pre;
}

.dw-er-canvas {
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  padding: 10px;
  overflow-x: auto;
}
.dw-er-svg {
  width: 100%;
  min-width: 680px;
  height: auto;
  display: block;
}
.dw-rel-list {
  margin-top: 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.dw-rel-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.dw-compliance-summary {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 14px;
  border-radius: 10px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  margin-bottom: 14px;
}
.dw-compliance-score {
  width: 48px;
  height: 48px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 20px;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.dw-compliance-score.is-good {
  background: rgba(16, 185, 129, 0.12);
  color: #059669;
}
.dw-compliance-score.is-warn {
  background: rgba(245, 158, 11, 0.12);
  color: #d97706;
}
.dw-compliance-score.is-bad {
  background: rgba(239, 68, 68, 0.12);
  color: #dc2626;
}
.dw-issue-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.dw-issue-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
}
.dw-issue-target {
  font-size: 12px;
  font-weight: 600;
  font-family: ui-monospace, monospace;
}
.dw-issue-msg {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}

.dw-linkage-kpis {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.dw-linkage-kpi {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.dw-linkage-kpi-label {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.dw-linkage-kpi-val {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
}
.dw-linkage-kpi-val.mono {
  font-family: ui-monospace, monospace;
  font-size: 12.5px;
}
.dw-linkage-kpi-val.is-good {
  color: #059669;
}
.dw-linkage-empty {
  margin-top: 12px;
  padding: 14px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text-secondary);
  font-size: 12.5px;
  text-align: center;
}
.dw-linkage-hint {
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  font-size: 12px;
  line-height: 1.6;
  color: var(--dmp-text-secondary);
}
.dw-sql-textarea :deep(textarea) {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
  line-height: 1.6;
}
</style>
