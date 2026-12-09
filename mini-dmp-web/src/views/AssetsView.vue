<template>
  <div>
    <!-- 顶部数仓分层分布 KPI（点击卡片直接按分层筛选） -->
    <a-row :gutter="12" style="margin-bottom: 16px">
      <a-col :span="4">
        <div class="layer-kpi" :class="{ active: !layerFilter }" @click="setLayerFilter('')">
          <div class="lk-label">全部数据资产</div>
          <div class="lk-val">{{ allTables.length }}</div>
        </div>
      </a-col>
      <a-col v-for="l in LAYER_CARDS" :key="l.code" :span="4">
        <div class="layer-kpi" :class="{ active: layerFilter === l.code }" @click="setLayerFilter(l.code)">
          <div class="lk-head">
            <span class="lk-label">{{ l.label }}</span>
            <a-tag :color="l.color" size="small" bordered>{{ l.code }}</a-tag>
          </div>
          <div class="lk-val">{{ layerCount(l.code) }}</div>
        </div>
      </a-col>
    </a-row>

    <!-- 资产目录主表卡片 -->
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px; flex-wrap: wrap; gap: 10px">
        <a-space wrap>
          <a-radio-group v-model="searchMode" type="button" size="small" @change="onSearchModeChange">
            <a-radio value="table">按表搜索</a-radio>
            <a-radio value="column">按字段反查</a-radio>
          </a-radio-group>

          <a-input-search
            v-model="keyword"
            size="small"
            :placeholder="searchMode === 'column' ? '输入字段名或注释，如 store_id / pay...' : '搜索物理表名 / 中文名 / 业务域...'"
            style="width: 245px"
            allow-clear
            @search="onSearchTrigger"
            @press-enter="onSearchTrigger"
          />

          <template v-if="searchMode === 'table'">
            <a-select v-model="domainFilter" size="small" allow-clear placeholder="全部业务域" style="width: 118px">
              <a-option v-for="dm in domainOptions" :key="dm" :value="dm">{{ dm }}</a-option>
            </a-select>
            <a-checkbox v-model="onlyStarred"><span style="font-size: 12px">仅收藏</span></a-checkbox>
            <a-checkbox v-model="onlyNeedsGov"><span style="font-size: 12px">待治理 (&lt;80%)</span></a-checkbox>
            <a-select v-model="selectedDs" size="small" style="width: 180px" placeholder="扫描数据源">
              <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">
                {{ ds.name }} ({{ ds.code }})
              </a-option>
            </a-select>
            <a-button size="small" :loading="scanning" @click="scanSelected">
              <template #icon><icon-sync /></template>
              扫描元数据
            </a-button>
            <a-button size="small" type="outline" @click="openDiffDrawer">
              变更 Diff
            </a-button>
          </template>
          <a-button v-else size="small" type="primary" :loading="colSearching" @click="runColumnSearch">
            检索字段
          </a-button>
        </a-space>

        <a-button type="primary" size="small" @click="openCreateModal">
          <template #icon><icon-plus /></template>
          新增数据资产
        </a-button>
      </div>

      <!-- 批量治理操作条（勾选多张表时出现） -->
      <div v-if="searchMode === 'table' && selectedTableIds.length" class="batch-bar">
        <span style="font-size: 12.5px; font-weight: 600; color: #165dff">
          已选 {{ selectedTableIds.length }} 张表资产
        </span>
        <a-space size="small">
          <a-select v-model="batchLayer" size="mini" placeholder="批量改分层" allow-clear style="width: 110px">
            <a-option value="ODS">ODS</a-option>
            <a-option value="DWD">DWD</a-option>
            <a-option value="DIM">DIM</a-option>
            <a-option value="DWS">DWS</a-option>
            <a-option value="ADS">ADS</a-option>
          </a-select>
          <a-input v-model="batchDomain" size="mini" placeholder="批量改业务域，如 trade" style="width: 145px" />
          <a-button size="mini" type="primary" :loading="batchSaving" @click="applyBatchUpdate">批量应用</a-button>
          <a-button size="mini" type="text" @click="selectedTableIds = []">取消选择</a-button>
        </a-space>
      </div>

      <!-- 视图 A：表资产列表（含星标置顶、治理完整度评分、多选批量治理） -->
      <a-table
        v-if="searchMode === 'table'"
        v-model:selected-keys="selectedTableIds"
        row-key="id"
        :row-selection="{ type: 'checkbox', showCheckedAll: true }"
        :data="filteredTables"
        :loading="loading"
        :pagination="{ pageSize: 12 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="收藏" :width="52" align="center">
            <template #cell="{ record }">
              <button
                type="button"
                class="star-btn"
                :class="{ on: favoriteIds.includes(record.id) }"
                :title="favoriteIds.includes(record.id) ? '取消收藏' : '星标置顶'"
                @click="toggleFavorite(record.id)"
              >
                {{ favoriteIds.includes(record.id) ? '★' : '☆' }}
              </button>
            </template>
          </a-table-column>

          <a-table-column title="物理表资产" :width="255">
            <template #cell="{ record }">
              <div class="table-link-row">
                <span class="table-link" @click="openDetailDrawer(record, 'schema')">
                  {{ record.schema_name }}.{{ record.table_name }}
                </span>
                <a-button size="mini" type="text" @click="copyText(`${record.schema_name}.${record.table_name}`, '已复制表名')">
                  复制
                </a-button>
              </div>
              <div style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                {{ record.cn_name || '暂未配置中文业务名' }}
              </div>
            </template>
          </a-table-column>

          <a-table-column title="分层" :width="82">
            <template #cell="{ record }">
              <a-tag :color="layerColor(record.layer)" bordered size="small">{{ record.layer }}</a-tag>
            </template>
          </a-table-column>

          <a-table-column title="业务域" :width="88">
            <template #cell="{ record }">
              <a-tag size="small" bordered>{{ record.domain_code || '-' }}</a-tag>
            </template>
          </a-table-column>

          <a-table-column title="治理完整度" :width="130">
            <template #cell="{ record }">
              <div class="gov-score-cell">
                <div class="gov-bar-track">
                  <div
                    class="gov-bar-fill"
                    :style="{
                      width: `${govScore(record)}%`,
                      background: govScore(record) >= 80 ? '#00b42a' : govScore(record) >= 50 ? '#ff7d00' : '#f53f3f',
                    }"
                  />
                </div>
                <span class="gov-score-txt">{{ govScore(record) }}%</span>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="DQC" :width="72">
            <template #cell="{ record }">
              <a-tag :color="dqcCountFor(record.id) ? 'green' : 'gray'" size="small" bordered>
                {{ dqcCountFor(record.id) }} 条
              </a-tag>
            </template>
          </a-table-column>

          <a-table-column title="所属数据源" data-index="datasource_code" :width="135" ellipsis tooltip />

          <a-table-column title="操作" :width="245">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="mini" type="outline" @click="openDetailDrawer(record, 'schema')">全景详情</a-button>
                <a-button size="mini" @click="openDetailDrawer(record, 'preview')">抽样</a-button>
                <a-button size="mini" @click="emit('trace-lineage', `${record.schema_name}.${record.table_name}`)">血缘</a-button>
                <a-button size="mini" @click="openEditModal(record)">编辑</a-button>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>

      <!-- 视图 B：全局按字段反查表结果 -->
      <a-table
        v-else
        :data="columnSearchResults"
        :loading="colSearching"
        :pagination="{ pageSize: 15 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="命中字段名" :width="175">
            <template #cell="{ record }">
              <code style="font-size: 12.5px; font-weight: 600; color: #165dff">{{ record.column_name }}</code>
            </template>
          </a-table-column>
          <a-table-column title="数据类型" :width="120">
            <template #cell="{ record }">
              <a-tag size="small" bordered>{{ record.data_type }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="敏感分级" :width="95">
            <template #cell="{ record }">
              <a-tag :color="secLevelColor(record.security_level)" size="small" bordered>
                {{ record.security_level || 'L1' }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="中文注释" data-index="cn_name" />
          <a-table-column title="所属物理表" :width="230">
            <template #cell="{ record }">
              <code>{{ record.schema_name }}.{{ record.table_name }}</code>
            </template>
          </a-table-column>
          <a-table-column title="分层" :width="78">
            <template #cell="{ record }">
              <a-tag :color="layerColor(record.layer)" size="small" bordered>{{ record.layer }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="120">
            <template #cell="{ record }">
              <a-button size="mini" type="outline" @click="openTableById(record.table_id)">查看表详情</a-button>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 统一表资产全景详情抽屉（字段结构与探查画像 + 实时抽样 + 表画像DDL + 关联DQC） -->
    <a-drawer
      v-model:visible="detailVisible"
      :title="`表资产全景 · ${activeTable ? `${activeTable.schema_name}.${activeTable.table_name}` : ''}`"
      :width="920"
      :footer="false"
    >
      <template v-if="activeTable">
        <div class="detail-header-strip">
          <a-space wrap>
            <a-tag :color="layerColor(activeTable.layer)" bordered>{{ activeTable.layer }}</a-tag>
            <span style="font-weight: 600; font-size: 14px">{{ activeTable.cn_name || activeTable.table_name }}</span>
            <a-tag size="small" color="arcoblue" bordered>字段数：{{ columns.length }}</a-tag>
            <a-tag v-if="tableTotalRows !== null" size="small" color="green" bordered>
              物理总行数：{{ tableTotalRows.toLocaleString() }} 行
            </a-tag>
          </a-space>
          <a-space size="mini">
            <a-button size="mini" @click="jumpToAdhocSql(activeTable)">去即席 SQL 查询</a-button>
            <a-button size="mini" type="outline" @click="emit('trace-lineage', `${activeTable.schema_name}.${activeTable.table_name}`)">
              查看血缘
            </a-button>
          </a-space>
        </div>

        <a-tabs v-model:active-key="detailTab" type="rounded" size="small" @change="onDetailTabChange">
          <!-- Tab 1: 字段结构、敏感分级与列级数据探查画像 (Data Profiling) -->
          <a-tab-pane key="schema" :title="`字段结构与数据探查 (${columns.length})`">
            <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px; flex-wrap: wrap; gap: 8px">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                支持在线编辑中文注释、实时 CLS 敏感分级，以及一键执行 DuckDB 全表列级数据画像探查
              </span>
              <a-space size="mini">
                <a-button size="mini" type="primary" :loading="profiling" @click="runDataProfiling">
                  一键列级数据探查
                </a-button>
                <a-button size="mini" type="outline" status="warning" :loading="autoClassifying" @click="autoClassifySensitiveCols">
                  智能识别敏感字段
                </a-button>
              </a-space>
            </div>
            <a-table :data="columns" :loading="colsLoading" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }" :scroll="{ x: 'max-content' }">
              <template #columns>
                <a-table-column title="字段名" :width="150">
                  <template #cell="{ record }">
                    <code style="font-size: 12px">{{ record.column_name }}</code>
                  </template>
                </a-table-column>
                <a-table-column title="数据类型" :width="105">
                  <template #cell="{ record }">
                    <a-tag size="small" bordered>{{ record.data_type }}</a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="中文业务名" :width="145">
                  <template #cell="{ record }">
                    <a-input v-model="record.cn_name" size="mini" placeholder="中文注释..." @blur="saveColCnName(record)" />
                  </template>
                </a-table-column>
                <a-table-column title="敏感分级" :width="135">
                  <template #cell="{ record }">
                    <a-select
                      :model-value="record.security_level || 'L1'"
                      size="mini"
                      style="width: 118px"
                      @change="(val: any) => changeColLevel(record, String(val))"
                    >
                      <a-option value="L1">L1 · 公开</a-option>
                      <a-option value="L2">L2 · 内部</a-option>
                      <a-option value="L3">L3 · 敏感</a-option>
                      <a-option value="L4">L4 · 机密</a-option>
                    </a-select>
                  </template>
                </a-table-column>
                <a-table-column title="空值率" :width="85">
                  <template #cell="{ record }">
                    <template v-if="profileMap[record.column_name]">
                      <a-tag
                        size="small"
                        :color="profileMap[record.column_name].nullPct > 10 ? 'red' : 'green'"
                        bordered
                      >
                        {{ profileMap[record.column_name].nullPct }}%
                      </a-tag>
                    </template>
                    <span v-else style="opacity: 0.45">-</span>
                  </template>
                </a-table-column>
                <a-table-column title="去重基数" :width="90">
                  <template #cell="{ record }">
                    <span v-if="profileMap[record.column_name]" style="font-variant-numeric: tabular-nums; font-weight: 600">
                      {{ profileMap[record.column_name].distinctCnt.toLocaleString() }}
                    </span>
                    <span v-else style="opacity: 0.45">-</span>
                  </template>
                </a-table-column>
                <a-table-column title="值域 (Min ~ Max)" :width="175" ellipsis tooltip>
                  <template #cell="{ record }">
                    <span v-if="profileMap[record.column_name]" style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                      {{ profileMap[record.column_name].minVal }} ~ {{ profileMap[record.column_name].maxVal }}
                    </span>
                    <span v-else style="opacity: 0.45">-</span>
                  </template>
                </a-table-column>
                <a-table-column title="字段血缘" :width="88" fixed="right">
                  <template #cell="{ record }">
                    <a-button size="mini" type="text" @click="jumpToColumnLineage(record.column_name)">
                      影响分析
                    </a-button>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </a-tab-pane>

          <!-- Tab 2: 实时数据抽样 -->
          <a-tab-pane key="preview" title="数据抽样 (50行)">
            <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                当前抽样返回 {{ previewRows.length }} 行{{ tableTotalRows !== null ? `（全表共 ${tableTotalRows.toLocaleString()} 行）` : '' }}
              </span>
              <a-space size="mini">
                <a-button size="mini" :loading="previewLoading" @click="loadTablePreview">刷新抽样</a-button>
                <a-button size="mini" :disabled="!previewRows.length" @click="exportPreviewCsv">导出抽样 CSV</a-button>
              </a-space>
            </div>
            <a-spin :loading="previewLoading" style="width: 100%">
              <a-table
                v-if="previewRows.length"
                :data="previewRows"
                :columns="previewCols"
                :pagination="{ pageSize: 12 }"
                size="mini"
                :scroll="{ x: 'max-content' }"
                :bordered="{ wrapper: true, cell: false }"
              />
              <a-empty v-else description="该表暂无数据或无法读取" />
            </a-spin>
          </a-tab-pane>

          <!-- Tab 3: 表画像与标准 DDL -->
          <a-tab-pane key="ddl" title="表画像与 DDL">
            <a-descriptions :column="2" size="small" bordered style="margin-bottom: 14px">
              <a-descriptions-item label="物理表名">{{ activeTable.schema_name }}.{{ activeTable.table_name }}</a-descriptions-item>
              <a-descriptions-item label="中文业务名">{{ activeTable.cn_name || '-' }}</a-descriptions-item>
              <a-descriptions-item label="数仓分层">{{ activeTable.layer }}</a-descriptions-item>
              <a-descriptions-item label="所属业务域">{{ activeTable.domain_code || '-' }}</a-descriptions-item>
              <a-descriptions-item label="治理完整度">{{ govScore(activeTable) }}%</a-descriptions-item>
              <a-descriptions-item label="分区键">{{ activeTable.partition_key || '无' }}</a-descriptions-item>
              <a-descriptions-item label="业务说明" :span="2">{{ activeTable.description || '暂无说明' }}</a-descriptions-item>
            </a-descriptions>

            <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 8px">
              <span style="font-size: 12.5px; font-weight: 600">标准建表 DDL（基于当前元数据生成）</span>
              <a-space size="mini">
                <a-button size="mini" @click="copyText(`SELECT * FROM ${activeTable.schema_name}.${activeTable.table_name} LIMIT 50`, '已复制查询 SQL')">
                  复制 SELECT
                </a-button>
                <a-button size="mini" type="outline" @click="copyText(generatedDdl, '已复制建表 DDL')">
                  复制 DDL
                </a-button>
              </a-space>
            </div>
            <div class="dmp-code-block" style="font-size: 12px">{{ generatedDdl }}</div>
          </a-tab-pane>

          <!-- Tab 4: 关联质量规则 (DQC) -->
          <a-tab-pane key="dqc" :title="`质量规则 (${activeTableDqcRules.length})`">
            <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                对该表执行全量 DQC 质量规则校验（支持阻断级 BLOCK 门禁）
              </span>
              <a-button size="mini" type="primary" :loading="runningDqc" :disabled="!activeTableDqcRules.length" @click="runDqcNow">
                一键运行质量校验
              </a-button>
            </div>
            <a-table
              v-if="activeTableDqcRules.length"
              :data="activeTableDqcRules"
              :pagination="false"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="规则编码" data-index="rule_code" :width="180" />
                <a-table-column title="目标字段" data-index="column_name" :width="110" />
                <a-table-column title="规则类型" data-index="rule_type" :width="115" />
                <a-table-column title="级别" :width="85">
                  <template #cell="{ record }">
                    <a-tag :color="record.severity === 'BLOCK' ? 'red' : 'orange'" size="small" bordered>{{ record.severity }}</a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="校验 SQL" data-index="check_expr" ellipsis tooltip />
              </template>
            </a-table>
            <a-empty v-else description="该表暂未配置 DQC 质量规则，可前往「质量与血缘」新增" />
          </a-tab-pane>

          <!-- Tab 5: 元数据变更历史 -->
          <a-tab-pane key="changes" :title="`变更历史 (${tableChanges.length})`">
            <div style="display: flex; justify-content: space-between; align-items: center; margin-bottom: 10px">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                记录每次元数据扫描捕获的表新增、字段增删及类型/可空性变更审计
              </span>
              <a-button size="mini" :loading="tableChangesLoading" @click="loadActiveTableChanges">刷新历史</a-button>
            </div>
            <a-table
              v-if="tableChanges.length"
              :data="tableChanges"
              :loading="tableChangesLoading"
              :pagination="{ pageSize: 10 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="变更类型" :width="125">
                  <template #cell="{ record }">
                    <a-tag :color="changeTypeMeta(record.change_type).color" size="small" bordered>
                      {{ changeTypeMeta(record.change_type).label }}
                    </a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="字段名" :width="145">
                  <template #cell="{ record }">
                    <code v-if="record.column_name" style="font-size: 12px">{{ record.column_name }}</code>
                    <span v-else style="opacity: 0.45">-</span>
                  </template>
                </a-table-column>
                <a-table-column title="变更前" :width="140" ellipsis tooltip>
                  <template #cell="{ record }">{{ record.before_value || '-' }}</template>
                </a-table-column>
                <a-table-column title="变更后" :width="140" ellipsis tooltip>
                  <template #cell="{ record }">{{ record.after_value || '-' }}</template>
                </a-table-column>
                <a-table-column title="检测时间" :width="165">
                  <template #cell="{ record }">{{ formatTime(record.detected_at) }}</template>
                </a-table-column>
              </template>
            </a-table>
            <a-empty v-else description="该表暂无结构变更审计记录，扫描元数据后自动生成" />
          </a-tab-pane>
        </a-tabs>
      </template>
    </a-drawer>

    <!-- 元数据变更 Diff 与审计抽屉 -->
    <a-drawer
      v-model:visible="diffDrawerVisible"
      :title="`元数据变更 Diff 与审计 · ${selectedDs}`"
      :width="820"
      :footer="false"
    >
      <a-tabs v-model:active-key="diffTab" type="rounded" size="small" @change="onDiffTabChange">
        <a-tab-pane key="live" title="实时结构漂移预检 (Dry-Run)">
          <div class="diff-toolbar">
            <span style="font-size: 12px; color: var(--dmp-text-secondary)">
              对比线上物理库与资产目录差异，不修改现有资产；确认后可一键同步落库
            </span>
            <a-space size="mini">
              <a-button size="mini" :loading="diffLoading" @click="runLiveDiff">重新预检</a-button>
              <a-button size="mini" type="primary" :loading="diffSyncing" @click="syncFromDiff">同步并落库</a-button>
            </a-space>
          </div>

          <div v-if="diffReport" class="diff-kpi-row">
            <div class="diff-kpi">
              <div class="diff-kpi-label">线上 / 目录表数</div>
              <div class="diff-kpi-val">{{ diffReport.liveTableCount }} / {{ diffReport.catalogTableCount }}</div>
            </div>
            <div class="diff-kpi">
              <div class="diff-kpi-label">新增 / 缺失表</div>
              <div class="diff-kpi-val">
                <span style="color: #00b42a">+{{ diffReport.tablesAdded }}</span>
                <span style="margin: 0 4px; opacity: 0.35">/</span>
                <span style="color: #f53f3f">-{{ diffReport.tablesDropped }}</span>
              </div>
            </div>
            <div class="diff-kpi">
              <div class="diff-kpi-label">新增 / 删除字段</div>
              <div class="diff-kpi-val">
                <span style="color: #165dff">+{{ diffReport.columnsAdded }}</span>
                <span style="margin: 0 4px; opacity: 0.35">/</span>
                <span style="color: #f53f3f">-{{ diffReport.columnsRemoved }}</span>
              </div>
            </div>
            <div class="diff-kpi">
              <div class="diff-kpi-label">类型 / 约束变更</div>
              <div class="diff-kpi-val" style="color: #ff7d00">{{ diffReport.columnsModified }}</div>
            </div>
          </div>

          <a-spin :loading="diffLoading" style="width: 100%">
            <a-table
              v-if="diffReport && diffReport.items?.length"
              :data="diffReport.items"
              :pagination="{ pageSize: 12 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="变更类型" :width="125">
                  <template #cell="{ record }">
                    <a-tag :color="changeTypeMeta(record.changeType).color" size="small" bordered>
                      {{ changeTypeMeta(record.changeType).label }}
                    </a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="物理表" :width="205" ellipsis tooltip>
                  <template #cell="{ record }"><code style="font-size: 12px">{{ record.tableFullName }}</code></template>
                </a-table-column>
                <a-table-column title="字段" :width="130">
                  <template #cell="{ record }">
                    <code v-if="record.columnName" style="font-size: 12px">{{ record.columnName }}</code>
                    <span v-else style="opacity: 0.45">-</span>
                  </template>
                </a-table-column>
                <a-table-column title="目录原值" ellipsis tooltip>
                  <template #cell="{ record }">{{ record.beforeValue || '-' }}</template>
                </a-table-column>
                <a-table-column title="线上新值" ellipsis tooltip>
                  <template #cell="{ record }">{{ record.afterValue || '-' }}</template>
                </a-table-column>
              </template>
            </a-table>
            <a-empty v-else description="当前数据源线上物理结构与资产目录完全一致，无结构漂移" />
          </a-spin>
        </a-tab-pane>

        <a-tab-pane key="history" :title="`历史变更审计 (${changeLogs.length})`">
          <div class="diff-toolbar">
            <a-space size="mini">
              <a-select v-model="changeTypeFilter" size="mini" allow-clear placeholder="全部变更类型" style="width: 150px" @change="loadChangeLogs">
                <a-option value="TABLE_ADDED">新增表</a-option>
                <a-option value="TABLE_DROPPED">缺失表</a-option>
                <a-option value="COLUMN_ADDED">新增字段</a-option>
                <a-option value="COLUMN_REMOVED">删除字段</a-option>
                <a-option value="COLUMN_TYPE_CHANGED">类型变更</a-option>
                <a-option value="COLUMN_NULLABLE_CHANGED">可空性变更</a-option>
              </a-select>
              <a-button size="mini" :loading="changeLogsLoading" @click="loadChangeLogs">刷新日志</a-button>
            </a-space>
            <span style="font-size: 12px; color: var(--dmp-text-secondary)">数据源：{{ selectedDs }}</span>
          </div>
          <a-table
            :data="changeLogs"
            :loading="changeLogsLoading"
            :pagination="{ pageSize: 12 }"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="变更类型" :width="120">
                <template #cell="{ record }">
                  <a-tag :color="changeTypeMeta(record.change_type).color" size="small" bordered>
                    {{ changeTypeMeta(record.change_type).label }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="物理表" :width="195" ellipsis tooltip>
                <template #cell="{ record }"><code style="font-size: 12px">{{ record.table_full_name }}</code></template>
              </a-table-column>
              <a-table-column title="字段" :width="125">
                <template #cell="{ record }">
                  <code v-if="record.column_name" style="font-size: 12px">{{ record.column_name }}</code>
                  <span v-else style="opacity: 0.45">-</span>
                </template>
              </a-table-column>
              <a-table-column title="变更前" :width="105" ellipsis tooltip>
                <template #cell="{ record }">{{ record.before_value || '-' }}</template>
              </a-table-column>
              <a-table-column title="变更后" :width="105" ellipsis tooltip>
                <template #cell="{ record }">{{ record.after_value || '-' }}</template>
              </a-table-column>
              <a-table-column title="检测时间" :width="155">
                <template #cell="{ record }">{{ formatTime(record.detected_at) }}</template>
              </a-table-column>
            </template>
          </a-table>
        </a-tab-pane>
      </a-tabs>
    </a-drawer>

    <!-- 手动新增数据资产弹窗 -->
    <a-modal v-model:visible="createModalVisible" title="新增数据资产（物理表登记 / 建表）" @ok="submitCreate">
      <a-form :model="createForm" layout="vertical" size="small">
        <a-form-item label="所属数据源" required>
          <a-select v-model="createForm.datasourceCode">
            <a-option v-for="ds in datasources" :key="ds.code" :value="ds.code">{{ ds.name }} ({{ ds.code }})</a-option>
          </a-select>
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="Schema" required><a-input v-model="createForm.schemaName" placeholder="ods" /></a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="物理表名" required><a-input v-model="createForm.tableName" placeholder="ods_user_info" /></a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="分层" required>
              <a-select v-model="createForm.layer">
                <a-option value="ODS">ODS</a-option>
                <a-option value="DWD">DWD</a-option>
                <a-option value="DIM">DIM</a-option>
                <a-option value="DWS">DWS</a-option>
                <a-option value="ADS">ADS</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="中文业务名"><a-input v-model="createForm.cnName" placeholder="用户信息贴源表" /></a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="业务域"><a-input v-model="createForm.domainCode" placeholder="trade" /></a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="可选建表 DDL（仅本地 DuckDB 填写后将直接建表并自动扫描字段）">
          <a-textarea v-model="createForm.createDdl" :auto-size="{ minRows: 2, maxRows: 5 }" placeholder="CREATE TABLE IF NOT EXISTS ods.ods_user_info (user_id VARCHAR, phone VARCHAR)" />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 编辑资产元数据弹窗 -->
    <a-modal v-model:visible="editModalVisible" title="编辑表资产信息" @ok="submitEdit">
      <a-form :model="editForm" layout="vertical" size="small">
        <a-form-item label="中文业务名"><a-input v-model="editForm.cnName" /></a-form-item>
        <a-form-item label="数仓分层">
          <a-select v-model="editForm.layer">
            <a-option value="ODS">ODS</a-option>
            <a-option value="DWD">DWD</a-option>
            <a-option value="DIM">DIM</a-option>
            <a-option value="DWS">DWS</a-option>
            <a-option value="ADS">ADS</a-option>
          </a-select>
        </a-form-item>
        <a-form-item label="业务域"><a-input v-model="editForm.domainCode" /></a-form-item>
        <a-form-item label="说明"><a-textarea v-model="editForm.description" /></a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

const FAV_KEY = 'mini-dmp-favorite-tables-v1';
const LAYER_CARDS = [
  { code: 'ODS', label: '贴源层', color: 'gray' },
  { code: 'DWD', label: '明细层', color: 'arcoblue' },
  { code: 'DIM', label: '维度层', color: 'cyan' },
  { code: 'DWS', label: '汇总层', color: 'purple' },
  { code: 'ADS', label: '应用层', color: 'green' },
];

const emit = defineEmits<{
  (e: 'trace-lineage', nodeId: string): void;
  (e: 'navigate', menu: string): void;
}>();

const datasources = ref<any[]>([]);
const selectedDs = ref('ds_local_duckdb');
const allTables = ref<any[]>([]);
const dqcRules = ref<any[]>([]);
const searchMode = ref<'table' | 'column'>('table');
const keyword = ref('');
const layerFilter = ref<string>('');
const domainFilter = ref<string | undefined>(undefined);
const onlyStarred = ref(false);
const onlyNeedsGov = ref(false);
const loading = ref(false);
const scanning = ref(false);

// Favorites & Batch Governance
const favoriteIds = ref<number[]>(loadFavorites());
const selectedTableIds = ref<number[]>([]);
const batchLayer = ref<string | undefined>(undefined);
const batchDomain = ref('');
const batchSaving = ref(false);

// Column Reverse Search
const colSearching = ref(false);
const columnSearchResults = ref<any[]>([]);

// Unified Detail Drawer + Data Profiling + Change History
const detailVisible = ref(false);
const detailTab = ref<'schema' | 'preview' | 'ddl' | 'dqc' | 'changes'>('schema');
const activeTable = ref<any>(null);
const columns = ref<any[]>([]);
const colsLoading = ref(false);
const autoClassifying = ref(false);
const profiling = ref(false);
const profileMap = reactive<Record<string, { nullPct: number; distinctCnt: number; minVal: string; maxVal: string }>>({});
const tableTotalRows = ref<number | null>(null);
const previewLoading = ref(false);
const previewRows = ref<any[]>([]);
const runningDqc = ref(false);
const tableChanges = ref<any[]>([]);
const tableChangesLoading = ref(false);

// Metadata Schema Diff & Audit Drawer
const diffDrawerVisible = ref(false);
const diffTab = ref<'live' | 'history'>('live');
const diffLoading = ref(false);
const diffSyncing = ref(false);
const diffReport = ref<any>(null);
const changeLogs = ref<any[]>([]);
const changeLogsLoading = ref(false);
const changeTypeFilter = ref<string | undefined>(undefined);

const createModalVisible = ref(false);
const createForm = reactive({
  datasourceCode: 'ds_local_duckdb',
  schemaName: 'ods',
  tableName: '',
  layer: 'ODS',
  domainCode: 'trade',
  cnName: '',
  createDdl: '',
});

const editModalVisible = ref(false);
const editTableId = ref<number>(0);
const editForm = reactive({ cnName: '', layer: 'ODS', domainCode: '', description: '' });

function loadFavorites(): number[] {
  try {
    const raw = localStorage.getItem(FAV_KEY);
    return raw ? JSON.parse(raw) : [];
  } catch {
    return [];
  }
}

function toggleFavorite(id: number) {
  const idx = favoriteIds.value.indexOf(id);
  if (idx >= 0) favoriteIds.value.splice(idx, 1);
  else favoriteIds.value.push(id);
  localStorage.setItem(FAV_KEY, JSON.stringify(favoriteIds.value));
}

function dqcCountFor(tableId: number) {
  return dqcRules.value.filter((r) => r.table_id === tableId).length;
}

function govScore(t: any): number {
  let score = 0;
  if (t.cn_name && String(t.cn_name).trim()) score += 35;
  if (t.description && String(t.description).trim()) score += 25;
  if (t.domain_code && String(t.domain_code).trim()) score += 20;
  if (dqcCountFor(t.id) > 0) score += 20;
  return score;
}

const domainOptions = computed(() =>
  Array.from(new Set(allTables.value.map((t) => t.domain_code).filter(Boolean)))
);

const filteredTables = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  const list = allTables.value.filter((t) => {
    if (layerFilter.value && t.layer !== layerFilter.value) return false;
    if (domainFilter.value && t.domain_code !== domainFilter.value) return false;
    if (onlyStarred.value && !favoriteIds.value.includes(t.id)) return false;
    if (onlyNeedsGov.value && govScore(t) >= 80) return false;
    if (kw) {
      const hay = `${t.schema_name}.${t.table_name} ${t.cn_name || ''} ${t.domain_code || ''} ${t.description || ''}`.toLowerCase();
      if (!hay.includes(kw)) return false;
    }
    return true;
  });
  // 星标收藏自动置顶
  return [...list].sort((a, b) => Number(favoriteIds.value.includes(b.id)) - Number(favoriteIds.value.includes(a.id)));
});

const previewCols = computed(() =>
  previewRows.value.length
    ? Object.keys(previewRows.value[0]).map((k) => ({ title: k, dataIndex: k, ellipsis: true, tooltip: true }))
    : []
);

const activeTableDqcRules = computed(() =>
  activeTable.value ? dqcRules.value.filter((r) => r.table_id === activeTable.value.id) : []
);

const generatedDdl = computed(() => {
  if (!activeTable.value) return '';
  const full = `${activeTable.value.schema_name}.${activeTable.value.table_name}`;
  if (!columns.value.length) return `-- 暂无字段元数据\nCREATE TABLE IF NOT EXISTS ${full} ();`;
  const colsSql = columns.value
    .map((c) => `  ${c.column_name} ${c.data_type || 'VARCHAR'}${c.is_nullable === false ? ' NOT NULL' : ''}${c.cn_name ? ` -- ${c.cn_name}` : ''}`)
    .join(',\n');
  return `CREATE TABLE IF NOT EXISTS ${full} (\n${colsSql}\n);`;
});

function layerCount(code: string) {
  return allTables.value.filter((t) => t.layer === code).length;
}

function layerColor(layer?: string) {
  return LAYER_CARDS.find((l) => l.code === layer)?.color || 'blue';
}

function secLevelColor(lv?: string) {
  if (lv === 'L4') return 'red';
  if (lv === 'L3') return 'orange';
  if (lv === 'L2') return 'arcoblue';
  return 'gray';
}

function setLayerFilter(code: string) {
  layerFilter.value = layerFilter.value === code ? '' : code;
}

function onSearchModeChange() {
  if (searchMode.value === 'column') {
    runColumnSearch();
  }
}

function onSearchTrigger() {
  if (searchMode.value === 'column') {
    runColumnSearch();
  }
}

async function runColumnSearch() {
  colSearching.value = true;
  try {
    const res = await dmpApi.searchMetadataColumns(keyword.value.trim());
    columnSearchResults.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '字段检索失败（若后端刚打包请先重启 8090 服务）');
  } finally {
    colSearching.value = false;
  }
}

function openTableById(tableId: number) {
  const found = allTables.value.find((t) => t.id === tableId);
  if (found) openDetailDrawer(found, 'schema');
}

async function applyBatchUpdate() {
  if (!batchLayer.value && !batchDomain.value.trim()) {
    Message.warning('请至少选择要批量修改的分层或填写业务域');
    return;
  }
  batchSaving.value = true;
  try {
    const payload: any = {};
    if (batchLayer.value) payload.layer = batchLayer.value;
    if (batchDomain.value.trim()) payload.domainCode = batchDomain.value.trim();
    await Promise.all(selectedTableIds.value.map((id) => dmpApi.updateTableAsset(id, payload)));
    Message.success(`已批量更新 ${selectedTableIds.value.length} 张表资产`);
    selectedTableIds.value = [];
    batchLayer.value = undefined;
    batchDomain.value = '';
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    batchSaving.value = false;
  }
}

async function copyText(text: string, msg: string) {
  await navigator.clipboard.writeText(text);
  Message.success(msg);
}

async function jumpToAdhocSql(record: any) {
  const sql = `SELECT * FROM ${record.schema_name}.${record.table_name} LIMIT 50`;
  try {
    await navigator.clipboard.writeText(sql);
  } catch {
    // ignore
  }
  detailVisible.value = false;
  Message.info(`已复制查询语句并跳转即席查询：${sql}`);
  emit('navigate', 'adhoc');
}

async function loadAll() {
  loading.value = true;
  try {
    const [dsRes, tbRes, dqcRes] = await Promise.all([
      dmpApi.listDatasources(),
      dmpApi.listTables(),
      dmpApi.listDqcRules(),
    ]);
    datasources.value = dsRes.items || [];
    allTables.value = tbRes.items || [];
    dqcRules.value = dqcRes.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载资产目录失败');
  } finally {
    loading.value = false;
  }
}

function changeTypeMeta(type?: string) {
  switch (type) {
    case 'TABLE_ADDED':
      return { label: '新增表', color: 'green' };
    case 'TABLE_DROPPED':
      return { label: '缺失表', color: 'red' };
    case 'COLUMN_ADDED':
      return { label: '新增字段', color: 'arcoblue' };
    case 'COLUMN_REMOVED':
      return { label: '删除字段', color: 'red' };
    case 'COLUMN_TYPE_CHANGED':
      return { label: '类型变更', color: 'orange' };
    case 'COLUMN_NULLABLE_CHANGED':
      return { label: '可空性变更', color: 'gold' };
    default:
      return { label: type || '变更', color: 'gray' };
  }
}

function formatTime(val?: string) {
  if (!val) return '-';
  return String(val).replace('T', ' ').slice(0, 19);
}

function jumpToColumnLineage(columnName: string) {
  if (!activeTable.value || !columnName) return;
  const colId = `${activeTable.value.schema_name}.${activeTable.value.table_name}.${columnName}`;
  detailVisible.value = false;
  emit('trace-lineage', `col:${colId}`);
}

async function openDiffDrawer() {
  diffDrawerVisible.value = true;
  diffTab.value = 'live';
  await Promise.all([runLiveDiff(), loadChangeLogs()]);
}

async function runLiveDiff() {
  if (!selectedDs.value) return;
  diffLoading.value = true;
  try {
    diffReport.value = await dmpApi.previewMetadataDiff(selectedDs.value);
  } catch (e: any) {
    Message.error(`预检结构漂移失败：${e.message}`);
  } finally {
    diffLoading.value = false;
  }
}

async function loadChangeLogs() {
  changeLogsLoading.value = true;
  try {
    const res = await dmpApi.listMetadataChanges({
      datasourceCode: selectedDs.value,
      changeType: changeTypeFilter.value,
      limit: 120,
    });
    changeLogs.value = res.items || [];
  } catch (e: any) {
    Message.error(`加载变更历史失败：${e.message}`);
  } finally {
    changeLogsLoading.value = false;
  }
}

function onDiffTabChange(key: string | number) {
  if (key === 'history') {
    loadChangeLogs();
  }
}

async function syncFromDiff() {
  if (!selectedDs.value) return;
  diffSyncing.value = true;
  try {
    const res = await dmpApi.scanMetadata(selectedDs.value);
    const totalCh = res?.diffSummary?.totalChanges ?? 0;
    Message.success(`同步落库完成：${res.syncedTables} 张表，${res.syncedColumns} 个字段（记录 ${totalCh} 条变更）`);
    await Promise.all([loadAll(), runLiveDiff(), loadChangeLogs()]);
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    diffSyncing.value = false;
  }
}

async function loadActiveTableChanges() {
  if (!activeTable.value) return;
  tableChangesLoading.value = true;
  try {
    const res = await dmpApi.listMetadataChanges({ tableId: activeTable.value.id, limit: 80 });
    tableChanges.value = res.items || [];
  } catch (e: any) {
    Message.error(`加载表变更历史失败：${e.message}`);
  } finally {
    tableChangesLoading.value = false;
  }
}

async function scanSelected() {
  scanning.value = true;
  try {
    const res = await dmpApi.scanMetadata(selectedDs.value);
    const diff = res?.diffSummary;
    const diffHint = diff && diff.totalChanges > 0
      ? `（捕获 ${diff.totalChanges} 处变更：+${diff.tablesAdded}/-${diff.tablesDropped} 表，+${diff.columnsAdded}/-${diff.columnsRemoved}/~${diff.columnsModified} 字段）`
      : '（无结构漂移）';
    Message.success(`扫描 [${selectedDs.value}] 完成：${res.syncedTables} 张表，${res.syncedColumns} 个字段${diffHint}`);
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    scanning.value = false;
  }
}

async function openDetailDrawer(record: any, tab: 'schema' | 'preview' | 'ddl' | 'dqc' | 'changes' = 'schema') {
  activeTable.value = record;
  detailTab.value = tab;
  columns.value = [];
  previewRows.value = [];
  tableChanges.value = [];
  tableTotalRows.value = null;
  Object.keys(profileMap).forEach((k) => delete profileMap[k]);
  detailVisible.value = true;
  loadActiveTableChanges();

  colsLoading.value = true;
  try {
    columns.value = (await dmpApi.listColumns(record.id)).items || [];
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    colsLoading.value = false;
  }

  const full = `${record.schema_name}.${record.table_name}`;
  dmpApi
    .queryDatasource(record.datasource_code || 'ds_local_duckdb', `SELECT COUNT(*) AS cnt FROM ${full}`)
    .then((res) => {
      const cnt = res.rows?.[0]?.cnt ?? res.rows?.[0]?.CNT;
      if (cnt !== undefined) tableTotalRows.value = Number(cnt);
    })
    .catch(() => {
      tableTotalRows.value = null;
    });

  if (tab === 'preview') {
    await loadTablePreview();
  }
}

async function runDataProfiling() {
  if (!activeTable.value || !columns.value.length) return;
  profiling.value = true;
  try {
    const full = `${activeTable.value.schema_name}.${activeTable.value.table_name}`;
    const targetCols = columns.value.slice(0, 20);
    const exprs = ['COUNT(*) AS _total'];
    targetCols.forEach((c, idx) => {
      const q = `"${String(c.column_name).replace(/"/g, '""')}"`;
      exprs.push(`SUM(CASE WHEN ${q} IS NULL THEN 1 ELSE 0 END) AS null_${idx}`);
      exprs.push(`COUNT(DISTINCT ${q}) AS dist_${idx}`);
      exprs.push(`MIN(CAST(${q} AS VARCHAR)) AS min_${idx}`);
      exprs.push(`MAX(CAST(${q} AS VARCHAR)) AS max_${idx}`);
    });
    const sql = `SELECT ${exprs.join(', ')} FROM ${full}`;
    const res = await dmpApi.queryDatasource(activeTable.value.datasource_code || 'ds_local_duckdb', sql);
    const row = res.rows?.[0];
    if (row) {
      const total = Math.max(Number(row._total ?? 0), 1);
      tableTotalRows.value = Number(row._total ?? 0);
      targetCols.forEach((c, idx) => {
        const nullCnt = Number(row[`null_${idx}`] ?? 0);
        profileMap[c.column_name] = {
          nullPct: Math.round((nullCnt * 1000) / total) / 10,
          distinctCnt: Number(row[`dist_${idx}`] ?? 0),
          minVal: row[`min_${idx}`] == null ? 'NULL' : String(row[`min_${idx}`]),
          maxVal: row[`max_${idx}`] == null ? 'NULL' : String(row[`max_${idx}`]),
        };
      });
      Message.success(`已完成 ${targetCols.length} 个字段的全表数据探查画像`);
    }
  } catch (e: any) {
    Message.error(`数据探查失败：${e.message}`);
  } finally {
    profiling.value = false;
  }
}

function onDetailTabChange(key: string | number) {
  if (key === 'preview' && !previewRows.value.length) {
    loadTablePreview();
  } else if (key === 'changes') {
    loadActiveTableChanges();
  }
}

async function loadTablePreview() {
  if (!activeTable.value) return;
  const full = `${activeTable.value.schema_name}.${activeTable.value.table_name}`;
  previewLoading.value = true;
  try {
    const res = await dmpApi.queryDatasource(
      activeTable.value.datasource_code || 'ds_local_duckdb',
      `SELECT * FROM ${full} LIMIT 50`
    );
    previewRows.value = res.rows || [];
  } catch (e: any) {
    Message.error(`抽样预览失败：${e.message}`);
  } finally {
    previewLoading.value = false;
  }
}

function exportPreviewCsv() {
  if (!previewRows.value.length || !activeTable.value) return;
  const cols = Object.keys(previewRows.value[0]);
  const lines = [
    cols.join(','),
    ...previewRows.value.map((r) => cols.map((c) => `"${String(r[c] ?? '').replace(/"/g, '""')}"`).join(',')),
  ];
  const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${activeTable.value.table_name}_sample50.csv`;
  a.click();
  URL.revokeObjectURL(url);
}

async function changeColLevel(record: any, newLevel: string) {
  try {
    await dmpApi.updateColumnMeta(record.id, { securityLevel: newLevel });
    record.security_level = newLevel;
    Message.success(`字段 ${record.column_name} 敏感分级已更新为 ${newLevel}`);
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function saveColCnName(record: any) {
  try {
    await dmpApi.updateColumnMeta(record.id, { cnName: record.cn_name || '' });
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function autoClassifySensitiveCols() {
  if (!columns.value.length) return;
  autoClassifying.value = true;
  let updated = 0;
  try {
    for (const col of columns.value) {
      const name = String(col.column_name || '').toLowerCase();
      let target = '';
      if (/id_card|passport|bank|card_no|password|secret|token/.test(name)) target = 'L4';
      else if (/phone|mobile|tel|email|address|salary|pay_amt|amount|region/.test(name)) target = 'L3';
      if (target && col.security_level !== target) {
        await dmpApi.updateColumnMeta(col.id, { securityLevel: target });
        col.security_level = target;
        updated++;
      }
    }
    Message.success(updated ? `已智能识别并更新 ${updated} 个敏感字段分级` : '未发现需要调整的新敏感字段');
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    autoClassifying.value = false;
  }
}

async function runDqcNow() {
  if (!activeTable.value) return;
  runningDqc.value = true;
  try {
    const res: any = await dmpApi.runDqcForTable(activeTable.value.id);
    Message.success(`质量校验完成：${res?.passed ?? 0} 通过 / ${res?.failed ?? 0} 失败`);
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    runningDqc.value = false;
  }
}

function openCreateModal() {
  createForm.datasourceCode = selectedDs.value;
  createForm.tableName = '';
  createForm.cnName = '';
  createForm.createDdl = '';
  createModalVisible.value = true;
}

async function submitCreate() {
  try {
    await dmpApi.createTableAsset(createForm);
    Message.success('数据资产已新增');
    createModalVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

function openEditModal(record: any) {
  editTableId.value = record.id;
  editForm.cnName = record.cn_name || '';
  editForm.layer = record.layer || 'ODS';
  editForm.domainCode = record.domain_code || '';
  editForm.description = record.description || '';
  editModalVisible.value = true;
}

async function submitEdit() {
  try {
    await dmpApi.updateTableAsset(editTableId.value, editForm);
    Message.success('资产元数据已更新');
    editModalVisible.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message);
  }
}

onMounted(loadAll);
</script>

<style scoped>
.layer-kpi {
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--dmp-surface);
  border: 1.5px solid var(--dmp-border);
  cursor: pointer;
  transition: border-color 0.15s ease, transform 0.14s ease;
}
.layer-kpi:hover {
  border-color: var(--dmp-accent);
  transform: translateY(-1px);
}
.layer-kpi.active {
  border-color: #165dff;
  background: rgba(22, 93, 255, 0.06);
}
.lk-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.lk-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.lk-val {
  font-size: 22px;
  font-weight: 700;
  margin-top: 4px;
  font-variant-numeric: tabular-nums;
}
.batch-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 14px;
  border-radius: 8px;
  background: rgba(22, 93, 255, 0.07);
  border: 1px solid rgba(22, 93, 255, 0.25);
  margin-bottom: 12px;
}
.star-btn {
  border: none;
  background: transparent;
  cursor: pointer;
  font-size: 16px;
  color: var(--dmp-text-secondary);
  opacity: 0.55;
  padding: 0;
}
.star-btn.on {
  color: #ffb400;
  opacity: 1;
}
.gov-score-cell {
  display: flex;
  align-items: center;
  gap: 6px;
}
.gov-bar-track {
  flex: 1;
  height: 7px;
  border-radius: 999px;
  background: var(--dmp-surface-subtle);
  overflow: hidden;
}
.gov-bar-fill {
  height: 100%;
  border-radius: 999px;
}
.gov-score-txt {
  font-size: 11.5px;
  font-weight: 600;
  width: 34px;
  text-align: right;
  font-variant-numeric: tabular-nums;
}
.table-link-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 4px;
}
.table-link {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12.5px;
  font-weight: 600;
  color: #165dff;
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.table-link:hover {
  text-decoration: underline;
}
.detail-header-strip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 14px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  margin-bottom: 14px;
}
.diff-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}
.diff-kpi-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 12px;
}
.diff-kpi {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
}
.diff-kpi-label {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.diff-kpi-val {
  font-size: 18px;
  font-weight: 700;
  margin-top: 3px;
  font-variant-numeric: tabular-nums;
}
</style>
