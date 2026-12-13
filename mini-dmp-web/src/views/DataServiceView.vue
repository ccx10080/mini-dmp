<template>
  <div class="ds-workbench">
    <!-- 顶层标签页：API 目录与治理 / 调用方应用与授权 / 监控大盘与 SLA 告警 -->
    <a-tabs v-model:active-key="activeTab" type="rounded" size="medium" class="ds-main-tabs">
      <!-- ==================== Tab 1: API 目录与治理 ==================== -->
      <a-tab-pane key="apis" title="API 目录与治理">
        <div class="dmp-card ds-toolbar">
          <a-space wrap size="small">
            <a-input-search
              v-model="filters.keyword"
              size="small"
              style="width: 210px"
              placeholder="搜索 API 名称 / 路径 / 描述"
              allow-clear
              @search="loadApis"
              @clear="loadApis"
            />
            <a-select v-model="filters.groupName" size="small" style="width: 112px" @change="loadApis">
              <a-option value="ALL">全部分组</a-option>
              <a-option v-for="g in groupOptions" :key="g" :value="g">{{ g }}</a-option>
            </a-select>
            <a-select v-model="filters.sourceMode" size="small" style="width: 112px" @change="loadApis">
              <a-option value="ALL">全部模式</a-option>
              <a-option value="SEMANTIC">语义向导</a-option>
              <a-option value="SQL">SQL 脚本</a-option>
            </a-select>
            <a-select v-model="filters.status" size="small" style="width: 102px" @change="loadApis">
              <a-option value="ALL">全部状态</a-option>
              <a-option value="PUBLISHED">已发布</a-option>
              <a-option value="DRAFT">草稿</a-option>
              <a-option value="OFFLINE">已下线</a-option>
            </a-select>
            <a-tag size="small" bordered>共 {{ apis.length }} API</a-tag>
            <a-tag size="small" color="green" bordered>已发布 {{ publishedCount }}</a-tag>
            <a-tag size="small" color="arcoblue" bordered>鉴权 {{ authApiCount }}</a-tag>
            <a-tag size="small" color="purple" bordered>应用 {{ activeAppCount }}/{{ apps.length }}</a-tag>
          </a-space>

          <a-space size="small" wrap>
            <a-dropdown trigger="click" @select="(id: any) => importFromSavedApp(String(id))">
              <a-button size="small">从自助分析导入 ▾</a-button>
              <template #content>
                <a-doption v-for="app in savedApps" :key="app.id" :value="app.id">
                  {{ app.name }} ({{ app.modelCode }})
                </a-doption>
                <a-doption v-if="!savedApps.length" disabled>暂无已保存的自助分析应用</a-doption>
              </template>
            </a-dropdown>
            <a-dropdown trigger="click">
              <a-button size="small" :loading="exportingOpenApi || loading">更多 ▾</a-button>
              <template #content>
                <a-doption @click="exportAllOpenApiJson">导出 OpenAPI 3.0</a-doption>
                <a-doption @click="loadApis">刷新列表</a-doption>
              </template>
            </a-dropdown>
            <a-dropdown trigger="click">
              <a-button type="primary" size="small">+ 新建 API ▾</a-button>
              <template #content>
                <a-doption @click="openCreateDrawer('SEMANTIC')">语义向导 API</a-doption>
                <a-doption @click="openCreateDrawer('SQL')">SQL 脚本 API</a-doption>
              </template>
            </a-dropdown>
          </a-space>
        </div>

        <div class="dmp-card ds-table-card">
          <a-table
            :data="apis"
            :loading="loading"
            :pagination="{ pageSize: 12 }"
            size="small"
            row-key="apiId"
            :scroll="{ x: 1120 }"
          >
            <template #columns>
              <a-table-column title="API 名称 / 开放路径" :width="270">
                <template #cell="{ record }">
                  <div class="api-name-cell">
                    <div class="api-name-row">
                      <span class="api-name">{{ record.apiName }}</span>
                      <a-tag size="small" color="arcoblue" bordered>v{{ record.versionNo }}</a-tag>
                      <a-tag v-if="record.config?.mockEnabled" size="small" color="magenta" bordered>Mock 开启</a-tag>
                    </div>
                    <div class="api-path-code">
                      <a-tag size="small" :color="methodColor(record.httpMethod)">{{ record.httpMethod }}</a-tag>
                      <code>/api/open{{ record.apiPath }}</code>
                    </div>
                  </div>
                </template>
              </a-table-column>

              <a-table-column title="构建模式" :width="136">
                <template #cell="{ record }">
                  <a-tag v-if="record.sourceMode === 'SEMANTIC'" size="small" color="blue" bordered>
                    语义 · {{ record.modelCode }}
                  </a-tag>
                  <a-tag v-else size="small" color="purple" bordered>
                    SQL 动态脚本
                  </a-tag>
                </template>
              </a-table-column>

              <a-table-column title="鉴权与授权" :width="165">
                <template #cell="{ record }">
                  <a-space size="mini" wrap>
                    <a-tag
                      v-if="(record.config?.authMode || 'APP_KEY') === 'APP_KEY'"
                      size="small"
                      color="arcoblue"
                      bordered
                    >
                      AppKey
                    </a-tag>
                    <a-tag v-else size="small" color="gray" bordered>公开</a-tag>
                    <a-button
                      v-if="(record.config?.authMode || 'APP_KEY') === 'APP_KEY'"
                      size="mini"
                      type="text"
                      @click="openApiGrantDrawer(record)"
                    >
                      已授权 {{ record.grantedAppCount ?? 0 }} 应用
                    </a-button>
                  </a-space>
                </template>
              </a-table-column>

              <a-table-column title="限流与缓存" :width="175">
                <template #cell="{ record }">
                  <a-space size="mini" wrap>
                    <a-tag size="small" color="orange" bordered>
                      {{ (record.config?.qpsLimit ?? 30) > 0 ? `${record.config?.qpsLimit ?? 30} QPS` : '不限 QPS' }}
                    </a-tag>
                    <a-tag
                      v-if="record.config?.cacheEnabled !== false && (record.config?.cacheTtlSec ?? 60) > 0"
                      size="small"
                      color="cyan"
                      bordered
                    >
                      TTL {{ record.config?.cacheTtlSec ?? 60 }}s
                      <template v-if="record.cachedEntries > 0"> ({{ record.cachedEntries }})</template>
                    </a-tag>
                    <a-tag v-else size="small" bordered>无缓存</a-tag>
                  </a-space>
                </template>
              </a-table-column>

              <a-table-column title="状态" :width="80">
                <template #cell="{ record }">
                  <a-tag v-if="record.status === 'PUBLISHED'" size="small" color="green">已发布</a-tag>
                  <a-tag v-else-if="record.status === 'OFFLINE'" size="small" color="orangered">已下线</a-tag>
                  <a-tag v-else size="small">草稿</a-tag>
                </template>
              </a-table-column>

              <a-table-column title="操作" :width="225" fixed="right">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="text" @click="openTestDrawer(record)">调试</a-button>
                    <a-button size="mini" type="text" @click="openEditDrawer(record)">编辑</a-button>
                    <a-button
                      v-if="record.status !== 'PUBLISHED'"
                      size="mini"
                      type="text"
                      status="success"
                      @click="toggleStatus(record, 'PUBLISHED')"
                    >
                      发布
                    </a-button>
                    <a-button
                      v-else
                      size="mini"
                      type="text"
                      status="warning"
                      @click="toggleStatus(record, 'OFFLINE')"
                    >
                      下线
                    </a-button>
                    <a-dropdown trigger="click">
                      <a-button size="mini" type="text">更多 ▾</a-button>
                      <template #content>
                        <a-doption @click="openDocDrawer(record)">接口文档</a-doption>
                        <a-doption @click="openApiGrantDrawer(record)">应用授权</a-doption>
                        <a-doption @click="openVersionDrawer(record)">版本历史</a-doption>
                        <a-doption @click="clearApiCache(record)">清理缓存</a-doption>
                        <a-doption style="color: #f53f3f" @click="confirmRemoveApi(record)">删除 API</a-doption>
                      </template>
                    </a-dropdown>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
      </a-tab-pane>

      <!-- ==================== Tab 2: 调用方应用与授权（AppKey/AppSecret） ==================== -->
      <a-tab-pane key="apps" title="调用方应用与授权（AppKey/AppSecret）">
        <div class="dmp-card ds-toolbar">
          <a-space wrap size="small">
            <a-input-search
              v-model="appKeyword"
              size="small"
              style="width: 240px"
              placeholder="搜索应用名称 / AppKey / 绑定角色"
              allow-clear
              @search="loadApps"
              @clear="loadApps"
            />
          </a-space>
          <a-space size="small">
            <a-button size="small" :loading="appsLoading" @click="loadApps">刷新</a-button>
            <a-button type="primary" size="small" @click="openCreateAppDrawer">+ 新建调用方应用</a-button>
          </a-space>
        </div>

        <div class="dmp-card ds-table-card">
          <a-table
            :data="apps"
            :loading="appsLoading"
            :pagination="{ pageSize: 10 }"
            size="small"
            row-key="appId"
            :scroll="{ x: 1120 }"
          >
            <template #columns>
              <a-table-column title="应用名称" :width="190">
                <template #cell="{ record }">
                  <div class="api-name">{{ record.appName }}</div>
                  <div class="app-desc-sub">{{ record.description || '—' }}</div>
                </template>
              </a-table-column>

              <a-table-column title="AppKey / AppSecret 凭证" :width="280">
                <template #cell="{ record }">
                  <div class="cred-row">
                    <span class="cred-label">Key:</span>
                    <code class="cred-code">{{ record.appKey }}</code>
                    <a-button size="mini" type="text" @click="copyText(record.appKey, 'AppKey')">复制</a-button>
                  </div>
                  <div class="cred-row">
                    <span class="cred-label">Sec:</span>
                    <code class="cred-code">
                      {{ revealedSecrets[record.appId] ? record.appSecret : maskSecret(record.appSecret) }}
                    </code>
                    <a-button size="mini" type="text" @click="toggleSecretReveal(record.appId)">
                      {{ revealedSecrets[record.appId] ? '隐藏' : '明文' }}
                    </a-button>
                    <a-button size="mini" type="text" @click="copyText(record.appSecret, 'AppSecret')">复制</a-button>
                    <a-popconfirm content="轮换密钥后旧 AppSecret 将立即失效，确定轮换？" @ok="rotateSecret(record)">
                      <a-button size="mini" type="text" status="warning">轮换</a-button>
                    </a-popconfirm>
                  </div>
                </template>
              </a-table-column>

              <a-table-column title="服务端 RLS 绑定" :width="145">
                <template #cell="{ record }">
                  <a-space direction="vertical" size="mini">
                    <a-tag size="small" color="arcoblue" bordered>角色: {{ record.boundRole }}</a-tag>
                    <a-tag size="small" :color="record.boundRegion ? 'purple' : 'gray'" bordered>
                      大区: {{ record.boundRegion || '全量' }}
                    </a-tag>
                  </a-space>
                </template>
              </a-table-column>

              <a-table-column title="限流与日配额" :width="165">
                <template #cell="{ record }">
                  <div class="quota-cell">
                    <span>QPS 上限：<b>{{ record.qpsLimit > 0 ? `${record.qpsLimit}/s` : '不限' }}</b></span>
                    <span>今日已用：<b>{{ record.todayUsage ?? 0 }}</b> / {{ record.dailyQuota > 0 ? record.dailyQuota : '不限' }}</span>
                  </div>
                </template>
              </a-table-column>

              <a-table-column title="IP 白名单" :width="130">
                <template #cell="{ record }">
                  <code v-if="record.ipWhitelist" class="cred-code">{{ record.ipWhitelist }}</code>
                  <span v-else class="app-desc-sub">不限来源 IP</span>
                </template>
              </a-table-column>

              <a-table-column title="授权接口" :width="105">
                <template #cell="{ record }">
                  <a-button size="mini" type="outline" @click="openAppGrantDrawer(record)">
                    {{ record.grantedApiCount ?? 0 }} 个 API
                  </a-button>
                </template>
              </a-table-column>

              <a-table-column title="状态" :width="72">
                <template #cell="{ record }">
                  <a-tag v-if="record.status === 'ACTIVE'" size="small" color="green">启用</a-tag>
                  <a-tag v-else size="small" color="red">禁用</a-tag>
                </template>
              </a-table-column>

              <a-table-column title="操作" :width="180" fixed="right">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="text" @click="openEditAppDrawer(record)">编辑</a-button>
                    <a-button
                      v-if="record.status === 'ACTIVE'"
                      size="mini"
                      type="text"
                      status="warning"
                      @click="toggleAppStatus(record, 'DISABLED')"
                    >
                      禁用
                    </a-button>
                    <a-button
                      v-else
                      size="mini"
                      type="text"
                      status="success"
                      @click="toggleAppStatus(record, 'ACTIVE')"
                    >
                      启用
                    </a-button>
                    <a-popconfirm content="确定删除该调用方应用及其所有接口授权吗？" @ok="removeApp(record.appId)">
                      <a-button size="mini" type="text" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
      </a-tab-pane>

      <!-- Tab 3：API 专属监控大盘与 SLA 告警 -->
      <a-tab-pane key="monitor" title="监控大盘与 SLA 告警">
        <div class="panel-card ds-monitor-toolbar">
          <div class="ds-toolbar">
            <a-space wrap size="small">
              <a-select
                v-model="monitorFilters.hours"
                size="small"
                style="width: 120px"
                @change="loadMonitorDashboard"
              >
                <a-option :value="1">近 1 小时</a-option>
                <a-option :value="6">近 6 小时</a-option>
                <a-option :value="24">近 24 小时</a-option>
                <a-option :value="168">近 7 天</a-option>
              </a-select>
              <a-select
                v-model="monitorFilters.apiId"
                size="small"
                style="width: 210px"
                allow-search
                @change="loadMonitorDashboard"
              >
                <a-option value="ALL">全部开放 API</a-option>
                <a-option v-for="a in apis" :key="a.apiId" :value="a.apiId">
                  {{ a.apiName }} ({{ a.apiPath }})
                </a-option>
              </a-select>
              <a-select
                v-model="monitorFilters.appId"
                size="small"
                style="width: 180px"
                allow-search
                @change="loadMonitorDashboard"
              >
                <a-option value="ALL">全部调用方应用</a-option>
                <a-option v-for="app in apps" :key="app.appId" :value="app.appId">
                  {{ app.appName }}
                </a-option>
              </a-select>
              <a-button size="small" :loading="monitorLoading" @click="loadMonitorDashboard">
                刷新大盘
              </a-button>
            </a-space>
            <a-space wrap size="small">
              <a-button size="small" type="outline" status="warning" :loading="evaluatingSla" @click="runSlaEvaluate">
                立即巡检 SLA
              </a-button>
              <a-button size="small" type="primary" @click="openSlaRuleModal()">
                + 新建 SLA 规则
              </a-button>
            </a-space>
          </div>
          <div style="margin-top: 10px; padding-top: 10px; border-top: 1px solid var(--dmp-border, #f0f2f5); display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px">
            <a-radio-group v-model="monitorSubTab" type="button" size="small">
              <a-radio value="overview">指标大盘与排行</a-radio>
              <a-radio value="sla">SLA 告警规则 ({{ slaRules.length }})</a-radio>
              <a-radio value="logs">实时调用日志 ({{ monitorLogs.length }})</a-radio>
            </a-radio-group>
          </div>
        </div>

        <template v-if="monitorSubTab === 'overview'">
        <!-- 6 张核心监控 KPI 卡片 -->
        <a-row :gutter="[12, 12]" style="margin-top: 12px">
          <a-col :xs="12" :sm="8" :lg="4">
            <div class="panel-card ds-stat-card">
              <div class="ds-stat-label">网关总调用量</div>
              <div class="ds-stat-val">{{ monitorSummary.totalCalls }}</div>
              <div class="ds-stat-sub">Mock {{ monitorSummary.mockCalls }} 次</div>
            </div>
          </a-col>
          <a-col :xs="12" :sm="8" :lg="4">
            <div class="panel-card ds-stat-card">
              <div class="ds-stat-label">调用成功率</div>
              <div class="ds-stat-val" style="color: #00b42a">{{ monitorSummary.successRatePct }}%</div>
              <div class="ds-stat-sub">成功 {{ monitorSummary.successCalls }} 次</div>
            </div>
          </a-col>
          <a-col :xs="12" :sm="8" :lg="4">
            <div class="panel-card ds-stat-card">
              <div class="ds-stat-label">异常率 (含鉴权失败)</div>
              <div
                class="ds-stat-val"
                :style="{ color: monitorSummary.errorRatePct > 5 ? '#f53f3f' : '#1d2129' }"
              >
                {{ monitorSummary.errorRatePct }}%
              </div>
              <div class="ds-stat-sub">
                鉴权拒 {{ monitorSummary.authFailedCalls }} / 报错 {{ monitorSummary.errorCalls }}
              </div>
            </div>
          </a-col>
          <a-col :xs="12" :sm="8" :lg="4">
            <div class="panel-card ds-stat-card">
              <div class="ds-stat-label">429 限流拦截</div>
              <div
                class="ds-stat-val"
                :style="{ color: monitorSummary.rateLimitedCalls > 0 ? '#ff7d00' : '#1d2129' }"
              >
                {{ monitorSummary.rateLimitedCalls }}
              </div>
              <div class="ds-stat-sub">QPS / 日配额保护</div>
            </div>
          </a-col>
          <a-col :xs="12" :sm="8" :lg="4">
            <div class="panel-card ds-stat-card">
              <div class="ds-stat-label">P95 响应耗时</div>
              <div class="ds-stat-val" style="color: #165dff">{{ monitorSummary.p95Ms }} ms</div>
              <div class="ds-stat-sub">P50 {{ monitorSummary.p50Ms }} / P99 {{ monitorSummary.p99Ms }} ms</div>
            </div>
          </a-col>
          <a-col :xs="12" :sm="8" :lg="4">
            <div class="panel-card ds-stat-card">
              <div class="ds-stat-label">缓存命中率 / SLA 告警</div>
              <div class="ds-stat-val" style="color: #722ed1">{{ monitorSummary.cacheHitRatePct }}%</div>
              <div class="ds-stat-sub">窗口内 SLA 告警 {{ monitorSummary.slaAlertCount }} 次</div>
            </div>
          </a-col>
        </a-row>

        <!-- 2 张 ECharts 趋势图 -->
        <a-row :gutter="[12, 12]" style="margin-top: 12px">
          <a-col :xs="24" :lg="12">
            <div class="panel-card ds-chart-card">
              <div class="ds-section-title">
                <span>调用量与异常 / 限流趋势</span>
                <a-tag size="small" color="arcoblue">
                  {{ monitorFilters.hours <= 1 ? '5 分钟粒度' : '按小时粒度' }}
                </a-tag>
              </div>
              <div ref="callsChartEl" class="ds-echart-box" />
            </div>
          </a-col>
          <a-col :xs="24" :lg="12">
            <div class="panel-card ds-chart-card">
              <div class="ds-section-title">
                <span>响应耗时趋势 (Avg / P95 ms)</span>
                <a-tag size="small" color="purple">平均 {{ monitorSummary.avgDurationMs }} ms</a-tag>
              </div>
              <div ref="latencyChartEl" class="ds-echart-box" />
            </div>
          </a-col>
        </a-row>

        <!-- API 性能排行 & Top 调用方排行 -->
        <a-row :gutter="[12, 12]" style="margin-top: 12px">
          <a-col :xs="24" :lg="14">
            <div class="panel-card" style="padding: 12px 14px">
              <div class="ds-section-title">
                <span>API 性能排行</span>
                <span class="ds-muted">按调用量降序，展示成功率、缓存命中与分位耗时</span>
              </div>
              <a-table
                :data="monitorApiRanking"
                :loading="monitorLoading"
                :pagination="{ pageSize: 6 }"
                size="small"
                :scroll="{ x: 640 }"
                row-key="apiPath"
              >
                <template #columns>
                  <a-table-column title="API" :width="210">
                    <template #cell="{ record }">
                      <div style="font-weight: 600">{{ record.apiName }}</div>
                      <div class="ds-mono-sub">{{ record.apiPath }}</div>
                    </template>
                  </a-table-column>
                  <a-table-column title="调用量" data-index="totalCalls" :width="80" />
                  <a-table-column title="成功率" :width="85">
                    <template #cell="{ record }">
                      <a-tag size="small" :color="record.successRatePct >= 95 ? 'green' : 'orangered'">
                        {{ record.successRatePct }}%
                      </a-tag>
                    </template>
                  </a-table-column>
                  <a-table-column title="异常 / 429" :width="95">
                    <template #cell="{ record }">
                      <span>{{ record.errorCalls }} / {{ record.rateLimitedCalls }}</span>
                    </template>
                  </a-table-column>
                  <a-table-column title="缓存命中" :width="85">
                    <template #cell="{ record }">{{ record.cacheHitRatePct }}%</template>
                  </a-table-column>
                  <a-table-column title="Avg / P95 / P99 (ms)" :width="150">
                    <template #cell="{ record }">
                      <span class="ds-mono-sub">{{ record.avgMs }} / {{ record.p95Ms }} / {{ record.p99Ms }}</span>
                    </template>
                  </a-table-column>
                </template>
              </a-table>
            </div>
          </a-col>
          <a-col :xs="24" :lg="10">
            <div class="panel-card" style="padding: 12px 14px">
              <div class="ds-section-title">
                <span>Top 调用方应用排行</span>
                <span class="ds-muted">监控高频调用方与异常来源</span>
              </div>
              <a-table
                :data="monitorAppRanking"
                :loading="monitorLoading"
                :pagination="{ pageSize: 6 }"
                size="small"
                :scroll="{ x: 420 }"
                row-key="appName"
              >
                <template #columns>
                  <a-table-column title="调用方应用" data-index="appName" :width="150" />
                  <a-table-column title="调用量" data-index="totalCalls" :width="75" />
                  <a-table-column title="异常 / 429" :width="90">
                    <template #cell="{ record }">{{ record.errorCalls }} / {{ record.rateLimitedCalls }}</template>
                  </a-table-column>
                  <a-table-column title="P95 (ms)" :width="85">
                    <template #cell="{ record }">{{ record.p95Ms }} ms</template>
                  </a-table-column>
                </template>
              </a-table>
            </div>
          </a-col>
        </a-row>
        </template>

        <template v-else-if="monitorSubTab === 'sla'">
        <!-- SLA 告警规则 & 触发历史 -->
        <a-row :gutter="[12, 12]" style="margin-top: 12px">
          <a-col :xs="24" :lg="13">
            <div class="panel-card" style="padding: 12px 14px">
              <div class="ds-section-title">
                <span>SLA 告警守护规则</span>
                <span class="ds-muted">超阈值自动落库并联动飞书/钉钉/Webhook 告警通道</span>
              </div>
              <a-table
                :data="slaRules"
                :loading="slaLoading"
                :pagination="false"
                size="small"
                :scroll="{ x: 640 }"
                row-key="ruleId"
              >
                <template #columns>
                  <a-table-column title="规则名称" :width="170">
                    <template #cell="{ record }">
                      <div style="font-weight: 600">{{ record.ruleName }}</div>
                      <div class="ds-mono-sub">
                        对象: {{ record.apiId === '*' ? '全部开放 API (*)' : getApiNameById(record.apiId) }}
                      </div>
                    </template>
                  </a-table-column>
                  <a-table-column title="窗口 / 阈值" :width="210">
                    <template #cell="{ record }">
                      <div style="font-size: 12px">
                        近 {{ record.windowMinutes }} 分钟 · P95 &gt; {{ record.maxP95Ms }}ms
                      </div>
                      <div class="ds-mono-sub">
                        异常率 &gt; {{ record.maxErrorRatePct }}% · 限流 ≥ {{ record.maxRateLimitCnt }}次
                      </div>
                    </template>
                  </a-table-column>
                  <a-table-column title="通知通道" :width="110">
                    <template #cell="{ record }">
                      <a-tag size="small" :color="record.channelCode ? 'arcoblue' : 'gray'">
                        {{ record.channelCode || '广播已启用通道' }}
                      </a-tag>
                    </template>
                  </a-table-column>
                  <a-table-column title="状态" :width="70">
                    <template #cell="{ record }">
                      <a-switch
                        size="small"
                        :model-value="record.enabled"
                        @change="(val) => toggleSlaRule(record, Boolean(val))"
                      />
                    </template>
                  </a-table-column>
                  <a-table-column title="操作" :width="105">
                    <template #cell="{ record }">
                      <a-space size="mini">
                        <a-button size="mini" type="text" @click="openSlaRuleModal(record)">编辑</a-button>
                        <a-popconfirm content="确定删除该 SLA 规则？" @ok="removeSlaRule(record.ruleId)">
                          <a-button size="mini" type="text" status="danger">删除</a-button>
                        </a-popconfirm>
                      </a-space>
                    </template>
                  </a-table-column>
                </template>
              </a-table>
            </div>
          </a-col>
          <a-col :xs="24" :lg="11">
            <div class="panel-card" style="padding: 12px 14px">
              <div class="ds-section-title">
                <span>SLA 告警触发记录</span>
                <span class="ds-muted">最近 50 条告警事件</span>
              </div>
              <a-table
                :data="slaEvents"
                :loading="slaLoading"
                :pagination="{ pageSize: 5 }"
                size="small"
                :scroll="{ x: 520 }"
                row-key="id"
              >
                <template #columns>
                  <a-table-column title="级别" :width="82">
                    <template #cell="{ record }">
                      <a-tag size="small" :color="record.severity === 'CRITICAL' ? 'red' : 'orange'">
                        {{ record.severity }}
                      </a-tag>
                    </template>
                  </a-table-column>
                  <a-table-column title="规则与摘要" :width="260">
                    <template #cell="{ record }">
                      <div style="font-weight: 600">{{ record.ruleName }}</div>
                      <div style="font-size: 12px; color: var(--dmp-text-secondary)">{{ record.summary }}</div>
                    </template>
                  </a-table-column>
                  <a-table-column title="通道状态" :width="95">
                    <template #cell="{ record }">
                      <a-tag size="small" color="gray">{{ record.notifyStatus || 'RECORDED' }}</a-tag>
                    </template>
                  </a-table-column>
                  <a-table-column title="触发时间" data-index="triggeredAt" :width="150" />
                </template>
              </a-table>
            </div>
          </a-col>
        </a-row>
        </template>

        <template v-else>
        <!-- 实时调用明细日志 -->
        <div class="panel-card" style="padding: 12px 14px; margin-top: 12px">
          <div class="ds-section-title">
            <span>开放网关实时调用日志 (/api/open/**)</span>
            <a-space size="small">
              <a-select
                v-model="logOutcomeFilter"
                size="small"
                style="width: 145px"
                @change="loadMonitorLogs"
              >
                <a-option value="ALL">全部调用结果</a-option>
                <a-option value="SUCCESS">SUCCESS (200)</a-option>
                <a-option value="AUTH_FAILED">AUTH_FAILED (403)</a-option>
                <a-option value="RATE_LIMITED">RATE_LIMITED (429)</a-option>
                <a-option value="ERROR">ERROR (4xx/5xx)</a-option>
              </a-select>
              <a-button size="small" :loading="logsLoading" @click="loadMonitorLogs">刷新日志</a-button>
            </a-space>
          </div>
          <a-table
            :data="monitorLogs"
            :loading="logsLoading"
            :pagination="{ pageSize: 10 }"
            size="small"
            :scroll="{ x: 960 }"
            row-key="id"
          >
            <template #columns>
              <a-table-column title="调用时间" data-index="calledAt" :width="165" />
              <a-table-column title="方法与路径" :width="220">
                <template #cell="{ record }">
                  <a-tag size="small" color="arcoblue" style="margin-right: 4px">{{ record.httpMethod }}</a-tag>
                  <span class="ds-mono-sub">{{ record.apiPath }}</span>
                </template>
              </a-table-column>
              <a-table-column title="调用方应用" data-index="appName" :width="135" />
              <a-table-column title="状态 / 结果" :width="145">
                <template #cell="{ record }">
                  <a-tag
                    size="small"
                    :color="
                      record.outcome === 'SUCCESS'
                        ? 'green'
                        : record.outcome === 'RATE_LIMITED'
                          ? 'orange'
                          : 'red'
                    "
                  >
                    {{ record.statusCode }} · {{ record.outcome }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="耗时 / 行数" :width="115">
                <template #cell="{ record }">
                  <span>{{ record.durationMs }}ms / {{ record.rowCount }}行</span>
                </template>
              </a-table-column>
              <a-table-column title="标记" :width="115">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-tag v-if="record.hitCache" size="small" color="purple">缓存</a-tag>
                    <a-tag v-if="record.isMock" size="small" color="gold">Mock</a-tag>
                    <span v-if="!record.hitCache && !record.isMock" class="ds-muted">直连</span>
                  </a-space>
                </template>
              </a-table-column>
              <a-table-column title="来源 IP" data-index="clientIp" :width="110" />
              <a-table-column title="错误信息" :width="220">
                <template #cell="{ record }">
                  <span v-if="record.errorMsg" style="color: #f53f3f; font-size: 12px">{{ record.errorMsg }}</span>
                  <span v-else class="ds-muted">-</span>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
        </template>
      </a-tab-pane>
    </a-tabs>

    <!-- 弹窗：新建 / 编辑 SLA 告警规则 -->
    <a-modal
      v-model:visible="slaModalVisible"
      :title="slaDraft.ruleId ? '编辑 SLA 告警规则' : '新建 SLA 告警规则'"
      :ok-loading="savingSla"
      :width="520"
      @ok="saveSlaRule"
    >
      <a-form :model="slaDraft" layout="vertical" size="small">
        <a-form-item label="规则名称" required>
          <a-input v-model="slaDraft.ruleName" placeholder="例如：核心交易 API P95 延迟与异常率守护" />
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="监控对象">
              <a-select v-model="slaDraft.apiId" allow-search>
                <a-option value="*">全部开放 API (*)</a-option>
                <a-option v-for="a in apis" :key="a.apiId" :value="a.apiId">
                  {{ a.apiName }} ({{ a.apiPath }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="统计窗口 (分钟)">
              <a-input-number v-model="slaDraft.windowMinutes" :min="1" :max="1440" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="P95 阈值 (ms)">
              <a-input-number v-model="slaDraft.maxP95Ms" :min="0" :step="100" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="异常率阈值 (%)">
              <a-input-number v-model="slaDraft.maxErrorRatePct" :min="0" :max="100" :step="1" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="429 限流次数阈值">
              <a-input-number v-model="slaDraft.maxRateLimitCnt" :min="0" :step="1" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="16">
            <a-form-item label="通知通道（可选）">
              <a-select v-model="slaDraft.channelCode" allow-clear placeholder="留空则广播至所有已启用告警通道">
                <a-option v-for="ch in alertChannels" :key="ch.channelCode" :value="ch.channelCode">
                  {{ ch.channelName }} ({{ ch.channelType }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="是否启用">
              <a-switch v-model="slaDraft.enabled" />
            </a-form-item>
          </a-col>
        </a-row>
      </a-form>
    </a-modal>

    <!-- 抽屉 1：API 向导 / SQL 脚本设计器（含网关治理配置） -->
    <a-drawer
      v-model:visible="designerVisible"
      :title="draft.apiId ? `编辑 API · ${draft.apiName}` : '新建数据服务 API'"
      :width="'min(780px, 95vw)'"
      unmount-on-close
    >
      <a-form :model="draft" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="API 名称" required>
              <a-input v-model="draft.apiName" placeholder="例如：华东大区渠道成交额查询" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="所属分组">
              <a-input v-model="draft.groupName" placeholder="交易域" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="HTTP 方法">
              <a-select v-model="draft.httpMethod">
                <a-option value="BOTH">GET + POST</a-option>
                <a-option value="GET">仅 GET</a-option>
                <a-option value="POST">仅 POST</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="独立网关路径" required>
              <a-input v-model="draft.apiPath" placeholder="/trade/region-gmv">
                <template #prepend>/api/open</template>
              </a-input>
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="构建模式">
              <a-radio-group v-model="draft.sourceMode" type="button" size="small">
                <a-radio value="SEMANTIC">语义向导模式</a-radio>
                <a-radio value="SQL">SQL 脚本模式</a-radio>
              </a-radio-group>
            </a-form-item>
          </a-col>
        </a-row>

        <!-- 语义向导配置 -->
        <template v-if="draft.sourceMode === 'SEMANTIC'">
          <div class="ds-section-box">
            <div class="ds-section-head">
              <span>语义模型向导（自动命中 DWS 预聚合与 RLS/CLS）</span>
              <a-button size="mini" type="outline" @click="autoGenerateSemanticParams">
                从模型维度生成入参
              </a-button>
            </div>
            <a-row :gutter="12">
              <a-col :span="8">
                <a-form-item label="语义模型" required>
                  <a-select v-model="draft.modelCode" placeholder="选择语义模型" @change="onModelChanged">
                    <a-option v-for="m in datasets" :key="m.model_code" :value="m.model_code">
                      {{ m.model_name }} ({{ m.model_code }})
                    </a-option>
                  </a-select>
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item label="返回指标（Metrics）">
                  <a-select v-model="draft.config.metrics" multiple allow-clear placeholder="勾选返回指标">
                    <a-option v-for="mt in activeModelMetrics" :key="mt.metric_code" :value="mt.metric_code">
                      {{ mt.metric_name }} ({{ mt.metric_code }})
                    </a-option>
                  </a-select>
                </a-form-item>
              </a-col>
              <a-col :span="8">
                <a-form-item label="分组维度（Dimensions）">
                  <a-select v-model="draft.config.dimensions" multiple allow-clear placeholder="勾选分组维度">
                    <a-option v-for="dm in activeModelDims" :key="dm.dim_code" :value="dm.dim_code">
                      {{ dm.dim_name }} ({{ dm.dim_code }})
                    </a-option>
                  </a-select>
                </a-form-item>
              </a-col>
            </a-row>
          </div>
        </template>

        <!-- 参数化 SQL 脚本配置 -->
        <template v-else>
          <div class="ds-section-box">
            <div class="ds-section-head">
              <span>参数化只读 SQL（支持 <code>:param</code> 绑定与 <code>[AND col = :param]</code> 可选条件块）</span>
              <a-button size="mini" type="outline" :loading="parsingSql" @click="parseSqlIntoParams">
                自动解析 SQL 入参
              </a-button>
            </div>
            <a-textarea
              v-model="draft.sqlTemplate"
              :auto-size="{ minRows: 6, maxRows: 12 }"
              class="sql-editor"
              placeholder="SELECT pay_date, region_name, SUM(pay_amount) AS pay_amount FROM dws.dws_trade_order_1d WHERE 1=1 [AND region_name = :region] GROUP BY pay_date, region_name"
            />
          </div>
        </template>

        <!-- 网关治理配置（第 2 项新增） -->
        <div class="ds-section-box">
          <div class="ds-section-head">
            <span>网关治理配置（鉴权策略 / 单接口 QPS 限流 / 单接口结果缓存 TTL）</span>
          </div>
          <a-row :gutter="12">
            <a-col :span="8">
              <a-form-item label="鉴权模式">
                <a-select v-model="draft.config.authMode">
                  <a-option value="APP_KEY">AppKey / HMAC 鉴权（推荐）</a-option>
                  <a-option value="PUBLIC">公开免鉴权</a-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :span="6">
              <a-form-item label="单接口 QPS 上限">
                <a-input-number v-model="draft.config.qpsLimit" :min="0" :max="10000" placeholder="0=不限" />
              </a-form-item>
            </a-col>
            <a-col :span="4">
              <a-form-item label="启用缓存">
                <a-switch v-model="draft.config.cacheEnabled" />
              </a-form-item>
            </a-col>
            <a-col :span="6">
              <a-form-item label="缓存 TTL（秒）">
                <a-input-number
                  v-model="draft.config.cacheTtlSec"
                  :min="0"
                  :max="86400"
                  :disabled="!draft.config.cacheEnabled"
                />
              </a-form-item>
            </a-col>
          </a-row>
        </div>

        <!-- Mock 响应配置（第 3 项新增） -->
        <div class="ds-section-box">
          <div class="ds-section-head">
            <span>Mock 响应配置（前端联调免数仓模式）</span>
            <a-space size="small">
              <a-switch v-model="draft.config.mockEnabled" size="small">
                <template #checked>网关直出 Mock</template>
                <template #unchecked>真实查询</template>
              </a-switch>
              <a-button size="mini" type="outline" @click="fillSampleMockJson">填充示例 JSON</a-button>
            </a-space>
          </div>
          <a-textarea
            v-model="draft.config.mockData"
            :auto-size="{ minRows: 3, maxRows: 8 }"
            class="sql-editor"
            placeholder='留空则自动按语义模型维度/指标或 SQL SELECT 列生成示例行；也可粘贴自定义 JSON 数组，例如：[{"region_name":"华东","pay_amount":128500}]'
          />
        </div>

        <!-- 入参定义表 -->
        <div class="ds-section-box">
          <div class="ds-section-head">
            <span>请求入参契约与校验规则（自动注入 pageNo / pageSize 分页参数）</span>
            <a-button size="mini" type="outline" @click="addParamRow">+ 添加入参</a-button>
          </div>
          <div v-if="!draft.config.params.length" class="ds-empty-hint">
            暂无入参，可点击右上角自动解析或手动添加
          </div>
          <div v-for="(p, idx) in draft.config.params" :key="idx" class="param-row">
            <a-input v-model="p.name" size="mini" placeholder="参数名" style="width: 118px" />
            <a-input v-model="p.label" size="mini" placeholder="中文名" style="width: 96px" />
            <a-select v-model="p.type" size="mini" style="width: 92px">
              <a-option value="STRING">STRING</a-option>
              <a-option value="NUMBER">NUMBER</a-option>
              <a-option value="DATE">DATE</a-option>
              <a-option value="BOOLEAN">BOOLEAN</a-option>
            </a-select>
            <a-checkbox v-model="p.required">必填</a-checkbox>
            <a-input v-model="p.defaultValue" size="mini" placeholder="默认值" style="width: 96px" />
            <a-input v-model="p.description" size="mini" placeholder="说明" style="flex: 1" />
            <a-button size="mini" type="text" status="danger" @click="draft.config.params.splice(idx, 1)">删</a-button>
          </div>
        </div>

        <a-row :gutter="12">
          <a-col :span="6">
            <a-form-item label="默认每页行数">
              <a-input-number v-model="draft.config.defaultPageSize" :min="1" :max="500" />
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="单次最大行数">
              <a-input-number v-model="draft.config.maxPageSize" :min="10" :max="2000" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="本次变更说明（写入版本历史）">
              <a-input v-model="draft.changeLog" placeholder="例如：开启 AppKey 鉴权与 60s 缓存" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="接口说明">
          <a-textarea v-model="draft.description" :auto-size="{ minRows: 2, maxRows: 3 }" />
        </a-form-item>
      </a-form>

      <template #footer>
        <a-space>
          <a-button @click="designerVisible = false">取消</a-button>
          <a-button type="outline" :loading="saving" @click="saveDesigner('DRAFT')">保存草稿</a-button>
          <a-button type="primary" :loading="saving" @click="saveDesigner('PUBLISHED')">保存并立即发布</a-button>
        </a-space>
      </template>
    </a-drawer>

    <!-- 抽屉 2：表单化在线沙箱调试（含 AppKey / HMAC-SHA256 签名） -->
    <a-drawer
      v-model:visible="testDrawerVisible"
      :title="testingApi ? `在线调试 · ${testingApi.apiName}` : '在线调试'"
      :width="'min(760px, 95vw)'"
      unmount-on-close
    >
      <template v-if="testingApi">
        <div class="test-endpoint-bar">
          <a-tag :color="methodColor(testingApi.httpMethod)">{{ testingApi.httpMethod }}</a-tag>
          <code>{{ openFullUrl }}</code>
          <a-tag v-if="testingApi.status === 'PUBLISHED'" color="green" size="small">已发布</a-tag>
          <a-tag v-else color="orange" size="small">{{ testingApi.status }}（草稿试调）</a-tag>
          <a-tag
            size="small"
            :color="(testingApi.config?.authMode || 'APP_KEY') === 'APP_KEY' ? 'arcoblue' : 'gray'"
            bordered
          >
            {{ (testingApi.config?.authMode || 'APP_KEY') === 'APP_KEY' ? 'AppKey 鉴权' : '公开免鉴权' }}
          </a-tag>
        </div>

        <!-- 网关调用方凭证配置 -->
        <div
          v-if="(testingApi.config?.authMode || 'APP_KEY') === 'APP_KEY'"
          class="ds-section-box"
          style="margin-top: 12px"
        >
          <div class="ds-section-head">
            <span>网关调用方凭证（调用 /api/open 时自动携带，服务端注入绑定 RLS）</span>
            <a-radio-group v-model="testAuthType" type="button" size="mini">
              <a-radio value="SECRET">AppSecret 直连</a-radio>
              <a-radio value="HMAC">HMAC-SHA256 防重放签名</a-radio>
            </a-radio-group>
          </div>
          <a-row :gutter="10" align="center">
            <a-col :span="14">
              <a-select v-model="testAppId" size="small" placeholder="选择调用方应用（AppKey）">
                <a-option v-for="app in apps" :key="app.appId" :value="app.appId">
                  {{ app.appName }} ({{ app.appKey }} · 角色 {{ app.boundRole }}{{ app.boundRegion ? `/${app.boundRegion}` : '' }})
                </a-option>
              </a-select>
            </a-col>
            <a-col :span="10">
              <span v-if="selectedTestApp" class="app-desc-sub">
                QPS 上限 {{ selectedTestApp.qpsLimit }}/s · 今日已用 {{ selectedTestApp.todayUsage }}/{{ selectedTestApp.dailyQuota }}
              </span>
            </a-col>
          </a-row>
        </div>

        <div class="ds-section-box" style="margin-top: 12px">
          <div class="ds-section-head">
            <span>入参表单与分页 / 草稿试调角色</span>
            <a-space size="mini">
              <a-select v-model="testViewerRole" size="mini" style="width: 140px">
                <a-option value="admin">草稿视角：管理员</a-option>
                <a-option value="east_manager">草稿视角：华东经理</a-option>
                <a-option value="south_manager">草稿视角：华南经理</a-option>
              </a-select>
              <a-input-number v-model="testPageNo" size="mini" :min="1" style="width: 82px">
                <template #prefix>P</template>
              </a-input-number>
              <a-input-number v-model="testPageSize" size="mini" :min="1" :max="500" style="width: 96px">
                <template #prefix>N</template>
              </a-input-number>
            </a-space>
          </div>

          <a-form :model="testParamValues" layout="vertical" size="small">
            <a-row :gutter="10">
              <a-col v-for="p in testingApi.config?.params || []" :key="p.name" :span="12">
                <a-form-item>
                  <template #label>
                    <span>{{ p.label || p.name }} ({{ p.name }}</span>
                    <span v-if="p.required" style="color: #f53f3f"> *</span>
                    <span>)</span>
                    <a-tag size="small" style="margin-left: 6px">{{ p.type || 'STRING' }}</a-tag>
                  </template>
                  <a-date-picker
                    v-if="(p.type || 'STRING').toUpperCase() === 'DATE'"
                    v-model="testParamValues[p.name]"
                    value-format="YYYY-MM-DD"
                    size="small"
                    style="width: 100%"
                    :placeholder="p.description || '选择日期 YYYY-MM-DD'"
                    allow-clear
                  />
                  <a-input-number
                    v-else-if="(p.type || 'STRING').toUpperCase() === 'NUMBER'"
                    v-model="testParamValues[p.name]"
                    size="small"
                    style="width: 100%"
                    :placeholder="p.description || '输入数值'"
                    allow-clear
                  />
                  <a-select
                    v-else-if="(p.type || 'STRING').toUpperCase() === 'BOOLEAN'"
                    v-model="testParamValues[p.name]"
                    size="small"
                    :placeholder="p.description || '选择 true / false'"
                    allow-clear
                  >
                    <a-option value="true">true</a-option>
                    <a-option value="false">false</a-option>
                  </a-select>
                  <a-input
                    v-else
                    v-model="testParamValues[p.name]"
                    size="small"
                    :placeholder="p.description || `类型 ${p.type || 'STRING'}`"
                    allow-clear
                  />
                </a-form-item>
              </a-col>
            </a-row>
          </a-form>

          <a-space wrap>
            <a-button type="outline" size="small" :loading="testRunning" @click="runApiTest('test')">
              草稿试调（免发布/不走缓存）
            </a-button>
            <a-button
              type="outline"
              status="warning"
              size="small"
              :loading="testRunning"
              @click="runApiTest('mock')"
            >
              Mock 试调（免数仓）
            </a-button>
            <a-button
              type="primary"
              size="small"
              :disabled="testingApi.status !== 'PUBLISHED'"
              :loading="testRunning"
              @click="runApiTest('open')"
            >
              真实调用 /api/open 网关
            </a-button>
          </a-space>
        </div>

        <div class="ds-section-box">
          <div class="ds-section-head">
            <span>调用代码片段（自动注入当前鉴权请求头）</span>
            <a-space size="mini">
              <a-radio-group v-model="snippetLang" type="button" size="mini">
                <a-radio value="curl">cURL</a-radio>
                <a-radio value="python">Python</a-radio>
                <a-radio value="js">JavaScript</a-radio>
              </a-radio-group>
              <a-button size="mini" @click="copyCodeSnippet">复制</a-button>
            </a-space>
          </div>
          <pre class="dmp-code-block">{{ generatedSnippet }}</pre>
        </div>

        <div v-if="testResult" class="ds-section-box">
          <div class="ds-section-head">
            <span>
              响应结果（耗时 <b>{{ testResult.meta?.durationMs ?? '-' }} ms</b> · 总计
              <b>{{ testResult.total ?? 0 }}</b> 行 · 返回 <b>{{ (testResult.rows || []).length }}</b> 行）
            </span>
            <a-space size="mini" wrap>
              <a-tag v-if="testResult.meta?.isMock" size="small" color="magenta">Mock 响应</a-tag>
              <a-tag v-if="testResult.meta?.hitCache" size="small" color="cyan">
                命中缓存 (TTL {{ testResult.meta.cacheTtlSec }}s)
              </a-tag>
              <a-tag v-if="testResult.meta?.appName" size="small" color="arcoblue" bordered>
                应用: {{ testResult.meta.appName }}
              </a-tag>
              <a-tag v-if="testResult.meta?.effectiveRole" size="small" color="green" bordered>
                RLS: {{ testResult.meta.effectiveRole }}{{ testResult.meta.effectiveRegion ? ` / ${testResult.meta.effectiveRegion}` : '' }}
              </a-tag>
              <a-tag v-if="testResult.meta?.hitPreAgg" size="small" color="purple" bordered>
                命中 DWS: {{ testResult.meta.hitPreAgg }}
              </a-tag>
              <a-radio-group v-model="testViewMode" type="button" size="mini">
                <a-radio value="table">表格视图</a-radio>
                <a-radio value="json">JSON 视图</a-radio>
              </a-radio-group>
            </a-space>
          </div>
          <a-collapse v-if="testResult.meta?.compiledSql" :bordered="false" style="margin-bottom: 8px">
            <a-collapse-item key="sql" header="查看最终编译执行 SQL">
              <pre class="dmp-code-block">{{ testResult.meta?.compiledSql }}</pre>
            </a-collapse-item>
          </a-collapse>
          <template v-if="testViewMode === 'table'">
            <a-table
              v-if="testResultColumns.length && (testResult.rows || []).length"
              :data="testResult.rows || []"
              :columns="testResultColumns"
              size="mini"
              :pagination="{ pageSize: 10 }"
              :scroll="{ x: 'max-content', y: 260 }"
            />
            <a-empty v-else description="返回 0 行数据" />
          </template>
          <pre v-else class="dmp-code-block" style="max-height: 300px; overflow: auto">{{ JSON.stringify(testResult, null, 2) }}</pre>
        </div>
      </template>
    </a-drawer>

    <!-- 抽屉 3：历史版本与一键回滚 -->
    <a-drawer
      v-model:visible="versionDrawerVisible"
      :title="versionApi ? `版本历史 · ${versionApi.apiName}` : '版本历史'"
      :width="'min(520px, 94vw)'"
      unmount-on-close
    >
      <a-timeline v-if="versionList.length">
        <a-timeline-item v-for="v in versionList" :key="v.id" :label="v.createdAt">
          <div class="ver-item">
            <div>
              <a-tag size="small" color="arcoblue">v{{ v.versionNo }}</a-tag>
              <span style="margin-left: 6px; font-weight: 500">{{ v.changeLog }}</span>
            </div>
            <a-popconfirm
              v-if="versionApi && v.versionNo !== versionApi.versionNo"
              :content="`确定回滚至历史版本 v${v.versionNo} 吗？`"
              @ok="rollbackTo(v.versionNo)"
            >
              <a-button size="mini" type="outline">回滚到此版本</a-button>
            </a-popconfirm>
            <a-tag v-else size="small" color="green">当前版本</a-tag>
          </div>
        </a-timeline-item>
      </a-timeline>
      <a-empty v-else description="暂无版本记录" />
    </a-drawer>

    <!-- 抽屉 4：新建 / 编辑调用方应用 -->
    <a-drawer
      v-model:visible="appDrawerVisible"
      :title="appDraft.appId ? `编辑应用 · ${appDraft.appName}` : '新建调用方应用'"
      :width="'min(540px, 94vw)'"
      unmount-on-close
    >
      <a-form :model="appDraft" layout="vertical" size="small">
        <a-form-item label="应用名称" required>
          <a-input v-model="appDraft.appName" placeholder="例如：华南 ERP 对账系统" />
        </a-form-item>
        <a-form-item label="AppKey（新建时留空自动生成）">
          <a-input v-model="appDraft.appKey" :disabled="Boolean(appDraft.appId)" placeholder="例如：ak_south_erp_01" />
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="服务端绑定 RLS 角色">
              <a-select v-model="appDraft.boundRole" allow-create>
                <a-option value="admin">admin（全量管理员）</a-option>
                <a-option value="east_manager">east_manager（华东经理）</a-option>
                <a-option value="south_manager">south_manager（华南经理）</a-option>
                <a-option value="analyst">analyst（分析师）</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="绑定大区（留空为全量）">
              <a-input v-model="appDraft.boundRegion" placeholder="例如：华东 / 华南" allow-clear />
            </a-form-item>
          </a-col>
        </a-row>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="应用级 QPS 上限（0=不限）">
              <a-input-number v-model="appDraft.qpsLimit" :min="0" :max="10000" />
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="每日调用配额（0=不限）">
              <a-input-number v-model="appDraft.dailyQuota" :min="0" :max="10000000" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="IP 白名单（逗号分隔，支持 10.0.0.* 通配，留空不限）">
          <a-input v-model="appDraft.ipWhitelist" placeholder="例如：127.0.0.1, 10.20.* " allow-clear />
        </a-form-item>
        <a-form-item label="应用说明">
          <a-textarea v-model="appDraft.description" :auto-size="{ minRows: 2, maxRows: 4 }" />
        </a-form-item>
      </a-form>
      <template #footer>
        <a-space>
          <a-button @click="appDrawerVisible = false">取消</a-button>
          <a-button type="primary" :loading="appSaving" @click="saveApp">保存应用</a-button>
        </a-space>
      </template>
    </a-drawer>

    <!-- 抽屉 5：API-App 双向授权矩阵 -->
    <a-drawer
      v-model:visible="grantDrawerVisible"
      :title="grantTitle"
      :width="'min(540px, 94vw)'"
      unmount-on-close
    >
      <div class="ds-section-box">
        <div class="ds-section-head">
          <span>{{ grantMode === 'api' ? '勾选允许调用该 API 的应用' : '勾选该应用允许调用的数据服务 API' }}</span>
          <a-tag size="small" color="arcoblue">已选 {{ grantSelectedIds.length }} 项</a-tag>
        </div>

        <a-checkbox-group v-model="grantSelectedIds" direction="vertical" style="width: 100%">
          <template v-if="grantMode === 'api'">
            <div v-for="app in apps" :key="app.appId" class="grant-item-row">
              <a-checkbox :value="app.appId">
                <span class="api-name">{{ app.appName }}</span>
                <code class="cred-code" style="margin-left: 6px">{{ app.appKey }}</code>
                <a-tag size="small" color="arcoblue" bordered style="margin-left: 6px">
                  {{ app.boundRole }}{{ app.boundRegion ? `/${app.boundRegion}` : '' }}
                </a-tag>
              </a-checkbox>
            </div>
          </template>
          <template v-else>
            <div v-for="api in apis" :key="api.apiId" class="grant-item-row">
              <a-checkbox :value="api.apiId">
                <span class="api-name">{{ api.apiName }}</span>
                <code class="cred-code" style="margin-left: 6px">/api/open{{ api.apiPath }}</code>
                <a-tag size="small" :color="api.status === 'PUBLISHED' ? 'green' : 'gray'" style="margin-left: 6px">
                  {{ api.status }}
                </a-tag>
              </a-checkbox>
            </div>
          </template>
        </a-checkbox-group>
      </div>

      <template #footer>
        <a-space>
          <a-button @click="grantDrawerVisible = false">取消</a-button>
          <a-button type="primary" :loading="grantSaving" @click="saveGrants">保存授权矩阵</a-button>
        </a-space>
      </template>
    </a-drawer>

    <!-- 抽屉 6：API 文档与 OpenAPI 3.0 契约 -->
    <a-drawer
      v-model:visible="docDrawerVisible"
      :title="docApi ? `接口文档与 OpenAPI 3.0 · ${docApi.apiName}` : '接口文档与 OpenAPI 3.0'"
      :width="'min(780px, 95vw)'"
      unmount-on-close
    >
      <a-spin :loading="docLoading" style="width: 100%">
        <template v-if="docApi && docPayload">
          <a-tabs v-model:active-key="docActiveTab" type="rounded" size="small">
            <a-tab-pane key="preview" title="接口文档预览">
              <div class="test-endpoint-bar" style="margin-bottom: 12px">
                <a-tag :color="methodColor(docApi.httpMethod)">{{ docApi.httpMethod }}</a-tag>
                <code>/api/open{{ docApi.apiPath }}</code>
                <a-tag size="small" color="arcoblue" bordered>v{{ docApi.versionNo }}</a-tag>
                <a-tag size="small" :color="(docApi.config?.authMode || 'APP_KEY') === 'APP_KEY' ? 'blue' : 'gray'" bordered>
                  {{ (docApi.config?.authMode || 'APP_KEY') === 'APP_KEY' ? 'AppKey / HMAC 鉴权' : '公开免鉴权' }}
                </a-tag>
                <a-tag v-if="docApi.config?.mockEnabled" size="small" color="magenta" bordered>Mock 开启</a-tag>
                <div style="margin-left: auto">
                  <a-space size="mini">
                    <a-button size="mini" type="outline" @click="copyText(docPayload.markdownDoc || '', 'Markdown 文档')">
                      复制 Markdown 文档
                    </a-button>
                    <a-button size="mini" type="primary" @click="docDrawerVisible = false; openTestDrawer(docApi)">
                      在线调试
                    </a-button>
                  </a-space>
                </div>
              </div>

              <div class="ds-section-box">
                <div class="ds-section-head">
                  <span>请求入参契约（自动支持 pageNo / pageSize 分页）</span>
                </div>
                <a-table
                  :data="docApi.config?.params || []"
                  size="mini"
                  :pagination="false"
                >
                  <template #columns>
                    <a-table-column title="参数名" data-index="name" :width="130">
                      <template #cell="{ record }"><code>{{ record.name }}</code></template>
                    </a-table-column>
                    <a-table-column title="名称" data-index="label" :width="110" />
                    <a-table-column title="类型" data-index="type" :width="90">
                      <template #cell="{ record }"><a-tag size="small">{{ record.type || 'STRING' }}</a-tag></template>
                    </a-table-column>
                    <a-table-column title="必填" :width="68">
                      <template #cell="{ record }">
                        <a-tag size="small" :color="record.required ? 'red' : 'gray'">{{ record.required ? '是' : '否' }}</a-tag>
                      </template>
                    </a-table-column>
                    <a-table-column title="默认值" data-index="defaultValue" :width="100" />
                    <a-table-column title="说明" data-index="description" />
                  </template>
                </a-table>
              </div>

              <div class="ds-section-box">
                <div class="ds-section-head">
                  <span>标准响应示例（含 Mock 样例行）</span>
                  <a-button size="mini" @click="copyText(JSON.stringify(docPayload.sampleResponse, null, 2), '响应示例 JSON')">
                    复制示例
                  </a-button>
                </div>
                <pre class="dmp-code-block" style="max-height: 240px; overflow: auto">{{ JSON.stringify(docPayload.sampleResponse, null, 2) }}</pre>
              </div>

              <a-collapse :bordered="false">
                <a-collapse-item key="md" header="查看完整 Markdown 源码">
                  <pre class="dmp-code-block" style="max-height: 260px; overflow: auto">{{ docPayload.markdownDoc }}</pre>
                </a-collapse-item>
              </a-collapse>
            </a-tab-pane>

            <a-tab-pane key="openapi" title="OpenAPI 3.0.3 JSON">
              <div class="ds-section-box">
                <div class="ds-section-head">
                  <span>OpenAPI 3.0.3 契约（可直接导入 Swagger / Postman / Apifox）</span>
                  <a-space size="mini">
                    <a-button size="mini" @click="copyText(JSON.stringify(docPayload.openApiSpec, null, 2), 'OpenAPI 3.0 JSON')">
                      复制 JSON
                    </a-button>
                    <a-button size="mini" type="primary" @click="downloadSingleOpenApiJson">
                      下载 .json
                    </a-button>
                  </a-space>
                </div>
                <pre class="dmp-code-block" style="max-height: 460px; overflow: auto">{{ JSON.stringify(docPayload.openApiSpec, null, 2) }}</pre>
              </div>
            </a-tab-pane>
          </a-tabs>
        </template>
      </a-spin>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import * as echarts from 'echarts';
import { dmpApi } from '../api/client';
import { loadDataApps, loadDataAppsRemote, type SavedDataApp } from '../utils/dataAppsStore';
import { usePersistedRef } from '../composables/usePersistedRef';

const props = defineProps<{
  initialApiAppId?: string;
}>();

defineEmits<{
  (e: 'navigate', menu: string): void;
}>();

interface ApiParamItem {
  name: string;
  label: string;
  type: 'STRING' | 'NUMBER' | 'DATE' | 'BOOLEAN';
  required: boolean;
  defaultValue: string;
  description: string;
}

const activeTab = usePersistedRef<'apis' | 'apps' | 'monitor'>('dmp-ds-tab', 'apis', ['apis', 'apps', 'monitor']);
const monitorSubTab = usePersistedRef<'overview' | 'sla' | 'logs'>('dmp-ds-monitor-sub', 'overview', ['overview', 'sla', 'logs']);
const apis = ref<any[]>([]);
const apps = ref<any[]>([]);
const datasets = ref<any[]>([]);
const savedApps = ref<SavedDataApp[]>(loadDataApps());
const loading = ref(false);
const appsLoading = ref(false);
const saving = ref(false);
const parsingSql = ref(false);
const appKeyword = ref('');
const revealedSecrets = reactive<Record<string, boolean>>({});

const filters = reactive({
  keyword: '',
  groupName: 'ALL',
  sourceMode: 'ALL',
  status: 'ALL',
});

const publishedCount = computed(() => apis.value.filter((a) => a.status === 'PUBLISHED').length);
const authApiCount = computed(
  () => apis.value.filter((a) => (a.config?.authMode || 'APP_KEY') === 'APP_KEY').length
);
const activeAppCount = computed(() => apps.value.filter((a) => a.status === 'ACTIVE').length);
const groupOptions = computed(() => {
  const s = new Set<string>(['交易域', '默认分组']);
  apis.value.forEach((a) => a.groupName && s.add(a.groupName));
  return Array.from(s);
});

const designerVisible = ref(false);
const draft = reactive<any>({
  apiId: '',
  apiCode: '',
  apiName: '',
  groupName: '交易域',
  apiPath: '',
  httpMethod: 'BOTH',
  sourceMode: 'SEMANTIC',
  modelCode: '',
  sqlTemplate: '',
  description: '',
  changeLog: '',
  config: {
    metrics: [] as string[],
    dimensions: [] as string[],
    defaultPageSize: 20,
    maxPageSize: 500,
    authMode: 'APP_KEY',
    qpsLimit: 30,
    cacheEnabled: true,
    cacheTtlSec: 60,
    mockEnabled: false,
    mockData: '',
    params: [] as ApiParamItem[],
  },
});

const activeModel = computed(() => datasets.value.find((m) => m.model_code === draft.modelCode));
const activeModelMetrics = computed(() => activeModel.value?.metrics || []);
const activeModelDims = computed(() => activeModel.value?.dimensions || []);

const testDrawerVisible = ref(false);
const testingApi = ref<any>(null);
const testParamValues = reactive<Record<string, any>>({});
const testViewerRole = ref('admin');
const testPageNo = ref(1);
const testPageSize = ref(20);
const testAppId = ref('');
const testAuthType = ref<'SECRET' | 'HMAC'>('SECRET');
const testRunning = ref(false);
const testResult = ref<any>(null);
const testViewMode = ref<'table' | 'json'>('table');
const snippetLang = ref<'curl' | 'python' | 'js'>('curl');

const exportingOpenApi = ref(false);
const docDrawerVisible = ref(false);
const docLoading = ref(false);
const docApi = ref<any>(null);
const docPayload = ref<{ openApiSpec: any; markdownDoc: string; sampleResponse: any } | null>(null);
const docActiveTab = ref<'preview' | 'openapi'>('preview');

const selectedTestApp = computed(() => apps.value.find((a) => a.appId === testAppId.value) || null);

const versionDrawerVisible = ref(false);
const versionApi = ref<any>(null);
const versionList = ref<any[]>([]);

const appDrawerVisible = ref(false);
const appSaving = ref(false);
const appDraft = reactive<any>({
  appId: '',
  appName: '',
  appKey: '',
  boundRole: 'analyst',
  boundRegion: '',
  qpsLimit: 20,
  dailyQuota: 50000,
  ipWhitelist: '',
  status: 'ACTIVE',
  description: '',
});

const grantDrawerVisible = ref(false);
const grantSaving = ref(false);
const grantMode = ref<'api' | 'app'>('api');
const grantTargetId = ref('');
const grantTitle = ref('');
const grantSelectedIds = ref<string[]>([]);

function methodColor(m: string) {
  if (m === 'GET') return 'green';
  if (m === 'POST') return 'blue';
  return 'arcoblue';
}

function maskSecret(s: string) {
  if (!s) return '';
  if (s.length <= 10) return '••••••••';
  return `${s.slice(0, 6)}••••••••${s.slice(-4)}`;
}

function toggleSecretReveal(appId: string) {
  revealedSecrets[appId] = !revealedSecrets[appId];
}

async function copyText(val: string, label: string) {
  await navigator.clipboard.writeText(val);
  Message.success(`已复制 ${label}`);
}

async function computeHmacSha256Hex(secret: string, method: string, apiPath: string, timestamp: string): Promise<string> {
  const canonical = `${method.toUpperCase()}\n${apiPath}\n${timestamp}`;
  const enc = new TextEncoder();
  const key = await crypto.subtle.importKey(
    'raw',
    enc.encode(secret),
    { name: 'HMAC', hash: 'SHA-256' },
    false,
    ['sign']
  );
  const sig = await crypto.subtle.sign('HMAC', key, enc.encode(canonical));
  return Array.from(new Uint8Array(sig))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

async function loadApis() {
  loading.value = true;
  try {
    const res = await dmpApi.listDataServiceApis(filters);
    apis.value = res.items || [];
  } catch (e: any) {
    Message.error(e?.message || '加载数据服务列表失败');
  } finally {
    loading.value = false;
  }
}

async function loadApps() {
  appsLoading.value = true;
  try {
    const res = await dmpApi.listDataServiceApps(appKeyword.value || undefined);
    apps.value = res.items || [];
    if (!testAppId.value && apps.value.length) {
      testAppId.value = apps.value[0].appId;
    }
  } catch (e: any) {
    Message.error(e?.message || '加载调用方应用失败');
  } finally {
    appsLoading.value = false;
  }
}

function resetDraft(mode: 'SEMANTIC' | 'SQL') {
  draft.apiId = '';
  draft.apiCode = '';
  draft.apiName = '';
  draft.groupName = '交易域';
  draft.apiPath = mode === 'SEMANTIC' ? '/trade/custom-metric' : '/trade/custom-sql';
  draft.httpMethod = 'BOTH';
  draft.sourceMode = mode;
  draft.modelCode = datasets.value[0]?.model_code || 'sm_trade_order';
  draft.sqlTemplate =
    mode === 'SQL'
      ? 'SELECT pay_date, region_name, SUM(pay_amount) AS pay_amount\nFROM dws.dws_trade_order_1d\nWHERE 1 = 1\n  [AND region_name = :region]\nGROUP BY pay_date, region_name\nORDER BY pay_date DESC'
      : '';
  draft.description = '';
  draft.changeLog = '';
  draft.config = {
    metrics: [],
    dimensions: [],
    defaultPageSize: 20,
    maxPageSize: 500,
    authMode: 'APP_KEY',
    qpsLimit: 30,
    cacheEnabled: true,
    cacheTtlSec: 60,
    mockEnabled: false,
    mockData: '',
    params: [],
  };
}

function openCreateDrawer(mode: 'SEMANTIC' | 'SQL') {
  resetDraft(mode);
  if (mode === 'SEMANTIC' && activeModel.value) {
    draft.config.metrics = activeModelMetrics.value.slice(0, 2).map((m: any) => m.metric_code);
    draft.config.dimensions = activeModelDims.value.slice(0, 1).map((d: any) => d.dim_code);
  }
  designerVisible.value = true;
}

function openEditDrawer(record: any) {
  draft.apiId = record.apiId;
  draft.apiCode = record.apiCode || '';
  draft.apiName = record.apiName;
  draft.groupName = record.groupName || '交易域';
  draft.apiPath = record.apiPath;
  draft.httpMethod = record.httpMethod || 'BOTH';
  draft.sourceMode = record.sourceMode || 'SEMANTIC';
  draft.modelCode = record.modelCode || '';
  draft.sqlTemplate = record.sqlTemplate || '';
  draft.description = record.description || '';
  draft.changeLog = '';
  draft.config = {
    metrics: [...(record.config?.metrics || [])],
    dimensions: [...(record.config?.dimensions || [])],
    defaultPageSize: record.config?.defaultPageSize || 20,
    maxPageSize: record.config?.maxPageSize || 500,
    authMode: record.config?.authMode || 'APP_KEY',
    qpsLimit: record.config?.qpsLimit ?? 30,
    cacheEnabled: record.config?.cacheEnabled !== false,
    cacheTtlSec: record.config?.cacheTtlSec ?? 60,
    mockEnabled: Boolean(record.config?.mockEnabled),
    mockData: record.config?.mockData || '',
    params: (record.config?.params || []).map((p: any) => ({
      name: p.name || '',
      label: p.label || p.name || '',
      type: p.type || 'STRING',
      required: Boolean(p.required),
      defaultValue: p.defaultValue ?? '',
      description: p.description || '',
    })),
  };
  designerVisible.value = true;
}

function importFromSavedApp(appId: string) {
  const app = savedApps.value.find((a) => a.id === appId);
  if (!app) return;
  resetDraft('SEMANTIC');
  draft.apiName = `${app.name} API`;
  draft.apiPath = `/app/${app.id.replace(/^app_/, '').replace(/[^a-zA-Z0-9_-]/g, '-')}`;
  draft.modelCode = app.modelCode;
  draft.description = app.description || `由自助分析应用「${app.name}」一键生成`;
  draft.config.metrics = [...(app.metrics || [])];
  draft.config.dimensions = [...(app.rowDims || []), ...(app.colDims || [])];
  draft.config.params = [
    { name: 'startDate', label: '开始日期', type: 'DATE', required: false, defaultValue: app.startDate || '', description: 'YYYY-MM-DD' },
    { name: 'endDate', label: '结束日期', type: 'DATE', required: false, defaultValue: app.endDate || '', description: 'YYYY-MM-DD' },
    ...draft.config.dimensions
      .filter((d: string) => d !== 'pay_date')
      .map((d: string) => ({ name: d, label: d, type: 'STRING' as const, required: false, defaultValue: '', description: `按 ${d} 过滤` })),
  ];
  activeTab.value = 'apis';
  designerVisible.value = true;
  Message.info(`已从「${app.name}」导入 API 配置，可直接保存并发布`);
}

function onModelChanged() {
  draft.config.metrics = [];
  draft.config.dimensions = [];
}

function autoGenerateSemanticParams() {
  const next: ApiParamItem[] = [
    { name: 'startDate', label: '开始日期', type: 'DATE', required: false, defaultValue: '', description: 'YYYY-MM-DD' },
    { name: 'endDate', label: '结束日期', type: 'DATE', required: false, defaultValue: '', description: 'YYYY-MM-DD' },
  ];
  for (const d of activeModelDims.value) {
    if (d.is_time_dim) continue;
    next.push({
      name: d.dim_code,
      label: d.dim_name || d.dim_code,
      type: 'STRING',
      required: false,
      defaultValue: '',
      description: `按 ${d.dim_name || d.dim_code} 精确过滤`,
    });
  }
  draft.config.params = next;
  Message.success(`已从模型维度生成 ${next.length} 个入参`);
}

async function parseSqlIntoParams() {
  if (!draft.sqlTemplate?.trim()) {
    Message.warning('请先填写 SQL 脚本');
    return;
  }
  parsingSql.value = true;
  try {
    const res = await dmpApi.parseDataServiceSqlParams(draft.sqlTemplate);
    draft.config.params = res.params || [];
    Message.success(`已解析出 ${draft.config.params.length} 个 SQL 入参`);
  } catch (e: any) {
    Message.error(e?.message || '解析 SQL 参数失败');
  } finally {
    parsingSql.value = false;
  }
}

function addParamRow() {
  draft.config.params.push({
    name: '',
    label: '',
    type: 'STRING',
    required: false,
    defaultValue: '',
    description: '',
  });
}

async function saveDesigner(targetStatus: 'DRAFT' | 'PUBLISHED') {
  if (!draft.apiName.trim() || !draft.apiPath.trim()) {
    Message.warning('请填写 API 名称与开放路径');
    return;
  }
  saving.value = true;
  try {
    await dmpApi.saveDataServiceApi({
      apiId: draft.apiId || undefined,
      apiCode: draft.apiCode || undefined,
      apiName: draft.apiName.trim(),
      groupName: draft.groupName.trim() || '默认分组',
      apiPath: draft.apiPath.trim(),
      httpMethod: draft.httpMethod,
      sourceMode: draft.sourceMode,
      modelCode: draft.modelCode,
      sqlTemplate: draft.sqlTemplate,
      description: draft.description,
      changeLog: draft.changeLog,
      status: targetStatus,
      config: {
        ...draft.config,
        params: draft.config.params.filter((p: ApiParamItem) => p.name.trim()),
      },
    });
    Message.success(targetStatus === 'PUBLISHED' ? '已保存并发布上线' : '已保存草稿');
    designerVisible.value = false;
    await loadApis();
  } catch (e: any) {
    Message.error(e?.message || '保存 API 失败');
  } finally {
    saving.value = false;
  }
}

async function toggleStatus(record: any, nextStatus: 'PUBLISHED' | 'OFFLINE') {
  try {
    await dmpApi.changeDataServiceApiStatus(record.apiId, nextStatus);
    Message.success(nextStatus === 'PUBLISHED' ? `已发布 /api/open${record.apiPath}` : 'API 已下线');
    await loadApis();
  } catch (e: any) {
    Message.error(e?.message || '状态切换失败');
  }
}

async function clearApiCache(record: any) {
  try {
    const res = await dmpApi.clearDataServiceApiCache(record.apiId);
    Message.success(`已清理 ${res.evicted ?? 0} 条缓存`);
    await loadApis();
  } catch (e: any) {
    Message.error(e?.message || '清理缓存失败');
  }
}

async function removeApi(apiId: string) {
  try {
    await dmpApi.deleteDataServiceApi(apiId);
    Message.success('已删除 API');
    await Promise.all([loadApis(), loadApps()]);
  } catch (e: any) {
    Message.error(e?.message || '删除失败');
  }
}

function confirmRemoveApi(record: any) {
  Modal.warning({
    title: '确认删除 API',
    content: `确定删除「${record.apiName}」及关联授权与版本记录吗？`,
    hideCancel: false,
    onOk: () => removeApi(record.apiId),
  });
}

// ==================== 调用方应用与授权矩阵 ====================

function openCreateAppDrawer() {
  appDraft.appId = '';
  appDraft.appName = '';
  appDraft.appKey = '';
  appDraft.boundRole = 'analyst';
  appDraft.boundRegion = '';
  appDraft.qpsLimit = 20;
  appDraft.dailyQuota = 50000;
  appDraft.ipWhitelist = '';
  appDraft.status = 'ACTIVE';
  appDraft.description = '';
  appDrawerVisible.value = true;
}

function openEditAppDrawer(record: any) {
  appDraft.appId = record.appId;
  appDraft.appName = record.appName;
  appDraft.appKey = record.appKey;
  appDraft.boundRole = record.boundRole || 'analyst';
  appDraft.boundRegion = record.boundRegion || '';
  appDraft.qpsLimit = record.qpsLimit ?? 20;
  appDraft.dailyQuota = record.dailyQuota ?? 50000;
  appDraft.ipWhitelist = record.ipWhitelist || '';
  appDraft.status = record.status || 'ACTIVE';
  appDraft.description = record.description || '';
  appDrawerVisible.value = true;
}

async function saveApp() {
  if (!appDraft.appName.trim()) {
    Message.warning('请填写应用名称');
    return;
  }
  appSaving.value = true;
  try {
    await dmpApi.saveDataServiceApp({
      appId: appDraft.appId || undefined,
      appName: appDraft.appName.trim(),
      appKey: appDraft.appKey?.trim() || undefined,
      boundRole: appDraft.boundRole,
      boundRegion: appDraft.boundRegion?.trim() || '',
      qpsLimit: appDraft.qpsLimit,
      dailyQuota: appDraft.dailyQuota,
      ipWhitelist: appDraft.ipWhitelist?.trim() || '',
      status: appDraft.status,
      description: appDraft.description,
    });
    Message.success(appDraft.appId ? '应用已更新' : '应用已创建并生成 AppKey/AppSecret');
    appDrawerVisible.value = false;
    await loadApps();
  } catch (e: any) {
    Message.error(e?.message || '保存应用失败');
  } finally {
    appSaving.value = false;
  }
}

async function rotateSecret(record: any) {
  try {
    await dmpApi.rotateDataServiceAppSecret(record.appId);
    revealedSecrets[record.appId] = true;
    Message.success(`已为「${record.appName}」轮换新 AppSecret`);
    await loadApps();
  } catch (e: any) {
    Message.error(e?.message || '轮换密钥失败');
  }
}

async function toggleAppStatus(record: any, nextStatus: 'ACTIVE' | 'DISABLED') {
  try {
    await dmpApi.changeDataServiceAppStatus(record.appId, nextStatus);
    Message.success(nextStatus === 'ACTIVE' ? '应用已启用' : '应用已禁用');
    await loadApps();
  } catch (e: any) {
    Message.error(e?.message || '状态更新失败');
  }
}

async function removeApp(appId: string) {
  try {
    await dmpApi.deleteDataServiceApp(appId);
    Message.success('已删除调用方应用');
    await Promise.all([loadApps(), loadApis()]);
  } catch (e: any) {
    Message.error(e?.message || '删除应用失败');
  }
}

async function openApiGrantDrawer(api: any) {
  grantMode.value = 'api';
  grantTargetId.value = api.apiId;
  grantTitle.value = `接口授权矩阵 · ${api.apiName}`;
  grantDrawerVisible.value = true;
  try {
    const res = await dmpApi.listDataServiceGrants({ apiId: api.apiId });
    grantSelectedIds.value = (res.items || []).map((g: any) => g.appId);
  } catch (e: any) {
    Message.error(e?.message || '加载授权失败');
  }
}

async function openAppGrantDrawer(app: any) {
  grantMode.value = 'app';
  grantTargetId.value = app.appId;
  grantTitle.value = `应用授权矩阵 · ${app.appName}`;
  grantDrawerVisible.value = true;
  try {
    const res = await dmpApi.listDataServiceGrants({ appId: app.appId });
    grantSelectedIds.value = (res.items || []).map((g: any) => g.apiId);
  } catch (e: any) {
    Message.error(e?.message || '加载授权失败');
  }
}

async function saveGrants() {
  grantSaving.value = true;
  try {
    if (grantMode.value === 'api') {
      await dmpApi.saveDataServiceGrants({ apiId: grantTargetId.value, appIds: grantSelectedIds.value });
    } else {
      await dmpApi.saveDataServiceGrants({ appId: grantTargetId.value, apiIds: grantSelectedIds.value });
    }
    Message.success('授权矩阵已更新');
    grantDrawerVisible.value = false;
    await Promise.all([loadApis(), loadApps()]);
  } catch (e: any) {
    Message.error(e?.message || '保存授权失败');
  } finally {
    grantSaving.value = false;
  }
}

// ==================== 在线沙箱调试 & 多语言签名代码 ====================

async function openTestDrawer(record: any) {
  testingApi.value = record;
  testResult.value = null;
  testViewMode.value = 'table';
  testPageNo.value = 1;
  testPageSize.value = record.config?.defaultPageSize || 20;
  Object.keys(testParamValues).forEach((k) => delete testParamValues[k]);
  for (const p of record.config?.params || []) {
    const t = String(p.type || 'STRING').toUpperCase();
    const raw = p.defaultValue != null ? String(p.defaultValue).trim() : '';
    if (t === 'NUMBER') {
      testParamValues[p.name] = raw !== '' && Number.isFinite(Number(raw)) ? Number(raw) : undefined;
    } else if (t === 'BOOLEAN') {
      testParamValues[p.name] = raw === 'true' || raw === 'false' ? raw : undefined;
    } else {
      testParamValues[p.name] = raw;
    }
  }
  // 优先选中已授权给该 API 的应用
  try {
    const gRes = await dmpApi.listDataServiceGrants({ apiId: record.apiId });
    const grantedAppId = gRes.items?.[0]?.appId;
    if (grantedAppId) {
      testAppId.value = grantedAppId;
    } else if (!testAppId.value && apps.value.length) {
      testAppId.value = apps.value[0].appId;
    }
  } catch {
    if (!testAppId.value && apps.value.length) testAppId.value = apps.value[0].appId;
  }
  testDrawerVisible.value = true;
}

const openFullUrl = computed(() => {
  if (!testingApi.value) return '';
  return `${window.location.origin}/api/open${testingApi.value.apiPath}`;
});

function buildCurrentCallPayload() {
  const payload: Record<string, any> = {
    pageNo: testPageNo.value,
    pageSize: testPageSize.value,
  };
  for (const [k, v] of Object.entries(testParamValues)) {
    if (v !== undefined && v !== null && String(v).trim() !== '') {
      payload[k] = String(v).trim();
    }
  }
  return payload;
}

const generatedSnippet = computed(() => {
  if (!testingApi.value) return '';
  const payload = buildCurrentCallPayload();
  const isGetOnly = testingApi.value.httpMethod === 'GET';
  const method = isGetOnly ? 'GET' : 'POST';
  const url = openFullUrl.value;
  const needAuth = (testingApi.value.config?.authMode || 'APP_KEY') === 'APP_KEY';
  const ak = selectedTestApp.value?.appKey || '<YOUR_APP_KEY>';
  const sk = selectedTestApp.value?.appSecret || '<YOUR_APP_SECRET>';

  if (snippetLang.value === 'python') {
    if (needAuth && testAuthType.value === 'HMAC') {
      return `import hmac, hashlib, time, requests\n\nts = str(int(time.time()))\ncanonical = f"${method}\\n${testingApi.value.apiPath}\\n{ts}"\nsig = hmac.new("${sk}".encode(), canonical.encode(), hashlib.sha256).hexdigest()\nheaders = {\n    "X-App-Key": "${ak}",\n    "X-Timestamp": ts,\n    "X-App-Signature": sig,\n}\nresp = requests.${method.toLowerCase()}(\n    "${url}",\n    headers=headers,\n    ${isGetOnly ? 'params' : 'json'}=${JSON.stringify(payload, null, 2)}\n)\nprint(resp.json()["data"])`;
    }
    const headerBlock = needAuth
      ? `headers = {"X-App-Key": "${ak}", "X-App-Secret": "${sk}"}\n`
      : '';
    return `import requests\n\n${headerBlock}resp = requests.${method.toLowerCase()}(\n    "${url}",${needAuth ? '\n    headers=headers,' : ''}\n    ${isGetOnly ? 'params' : 'json'}=${JSON.stringify(payload, null, 2)}\n)\nprint(resp.json()["data"])`;
  }

  if (snippetLang.value === 'js') {
    const authHeaders = needAuth
      ? testAuthType.value === 'HMAC'
        ? `    "X-App-Key": "${ak}",\n    "X-Timestamp": String(Math.floor(Date.now() / 1000)),\n    "X-App-Signature": "<HMAC_SHA256_HEX>",\n`
        : `    "X-App-Key": "${ak}",\n    "X-App-Secret": "${sk}",\n`
      : '';
    return `const resp = await fetch("${url}", {\n  method: "${method}",\n  headers: {\n    "Content-Type": "application/json",\n${authHeaders}  },\n${isGetOnly ? '' : `  body: JSON.stringify(${JSON.stringify(payload, null, 2)}),\n`}});\nconst { data } = await resp.json();\nconsole.log(data.rows);`;
  }

  const curlAuth = needAuth
    ? testAuthType.value === 'HMAC'
      ? ` \\\n  -H "X-App-Key: ${ak}" \\\n  -H "X-Timestamp: $(date +%s)" \\\n  -H "X-App-Signature: <HMAC_SHA256_HEX>"`
      : ` \\\n  -H "X-App-Key: ${ak}" \\\n  -H "X-App-Secret: ${sk}"`
    : '';
  if (isGetOnly) {
    const qs = new URLSearchParams(payload as Record<string, string>).toString();
    return `curl "${url}${qs ? `?${qs}` : ''}"${curlAuth}`;
  }
  return `curl -X POST "${url}" \\\n  -H "Content-Type: application/json"${curlAuth} \\\n  -d '${JSON.stringify(payload)}'`;
});

async function copyCodeSnippet() {
  await navigator.clipboard.writeText(generatedSnippet.value);
  Message.success('已复制调用代码');
}

const testResultColumns = computed(() => {
  const rows = testResult.value?.rows;
  if (!Array.isArray(rows) || !rows.length) return [];
  const first = rows[0];
  if (!first || typeof first !== 'object') return [];
  return Object.keys(first).map((k) => ({
    title: k,
    dataIndex: k,
    ellipsis: true,
    tooltip: true,
    width: 140,
  }));
});

function fillSampleMockJson() {
  const sampleRow: Record<string, any> = {};
  if (draft.sourceMode === 'SEMANTIC') {
    for (const d of draft.config.dimensions || []) {
      sampleRow[d] = d.includes('date') ? '2026-03-01' : `${d}_示例`;
    }
    for (const m of draft.config.metrics || []) {
      sampleRow[m] = 128500;
    }
  }
  if (!Object.keys(sampleRow).length) {
    sampleRow.pay_date = '2026-03-01';
    sampleRow.region_name = '华东';
    sampleRow.pay_amount = 128500;
  }
  draft.config.mockData = JSON.stringify([sampleRow], null, 2);
  Message.success('已填充示例 Mock JSON');
}

function downloadJsonFile(data: any, fileName: string) {
  const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json;charset=utf-8' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  a.click();
  URL.revokeObjectURL(url);
}

async function exportAllOpenApiJson() {
  exportingOpenApi.value = true;
  try {
    const spec = await dmpApi.getDataServiceOpenApiSpec({ includeDraft: true });
    downloadJsonFile(spec, 'mini-dmp-openapi-3.0.json');
    Message.success('已导出 OpenAPI 3.0.3 规范文件');
  } catch (e: any) {
    Message.error(e?.message || '导出 OpenAPI 规范失败');
  } finally {
    exportingOpenApi.value = false;
  }
}

async function openDocDrawer(record: any) {
  docApi.value = record;
  docPayload.value = null;
  docActiveTab.value = 'preview';
  docDrawerVisible.value = true;
  docLoading.value = true;
  try {
    docPayload.value = await dmpApi.getDataServiceApiDoc(record.apiId);
  } catch (e: any) {
    Message.error(e?.message || '加载接口文档失败');
  } finally {
    docLoading.value = false;
  }
}

function downloadSingleOpenApiJson() {
  if (!docPayload.value?.openApiSpec || !docApi.value) return;
  const slug = String(docApi.value.apiCode || docApi.value.apiId || 'api').replace(/[^a-zA-Z0-9_-]/g, '_');
  downloadJsonFile(docPayload.value.openApiSpec, `${slug}-openapi-3.0.json`);
  Message.success('已下载 OpenAPI 3.0 JSON');
}

async function runApiTest(mode: 'test' | 'open' | 'mock') {
  if (!testingApi.value) return;
  testRunning.value = true;
  try {
    const payload = buildCurrentCallPayload();
    if (mode === 'mock') {
      testResult.value = await dmpApi.mockDataServiceApi(testingApi.value.apiId, {
        pageNo: testPageNo.value,
        pageSize: testPageSize.value,
      });
      Message.success('Mock 试调成功（免数仓响应）');
      return;
    }
    if (mode === 'test') {
      testResult.value = await dmpApi.testDataServiceApi(testingApi.value.apiId, {
        params: payload,
        viewerRole: testViewerRole.value,
      });
    } else {
      const m = testingApi.value.httpMethod === 'GET' ? 'GET' : 'POST';
      const headers: Record<string, string> = {};
      const needAuth = (testingApi.value.config?.authMode || 'APP_KEY') === 'APP_KEY';
      if (needAuth) {
        if (!selectedTestApp.value) {
          Message.warning('请先选择一个调用方应用');
          testRunning.value = false;
          return;
        }
        headers['X-App-Key'] = selectedTestApp.value.appKey;
        if (testAuthType.value === 'HMAC') {
          const ts = String(Math.floor(Date.now() / 1000));
          headers['X-Timestamp'] = ts;
          headers['X-App-Signature'] = await computeHmacSha256Hex(
            selectedTestApp.value.appSecret,
            m,
            testingApi.value.apiPath,
            ts
          );
        } else {
          headers['X-App-Secret'] = selectedTestApp.value.appSecret;
        }
      } else {
        headers['X-User-Role'] = testViewerRole.value;
      }
      testResult.value = await dmpApi.callOpenDataApi(testingApi.value.apiPath, m, payload, headers);
      // 刷新缓存计数与今日用量
      await Promise.all([loadApis(), loadApps()]);
    }
    if (testResult.value?.meta?.isMock) {
      Message.success('调用成功（网关 Mock 响应）');
    } else if (testResult.value?.meta?.hitCache) {
      Message.success('调用成功（命中接口缓存）');
    } else {
      Message.success('调用成功');
    }
  } catch (e: any) {
    Message.error(e?.message || '调用失败');
  } finally {
    testRunning.value = false;
  }
}

async function openVersionDrawer(record: any) {
  versionApi.value = record;
  versionDrawerVisible.value = true;
  try {
    const res = await dmpApi.listDataServiceApiVersions(record.apiId);
    versionList.value = res.items || [];
  } catch (e: any) {
    Message.error(e?.message || '加载版本历史失败');
  }
}

async function rollbackTo(versionNo: number) {
  if (!versionApi.value) return;
  try {
    await dmpApi.rollbackDataServiceApi(versionApi.value.apiId, versionNo);
    Message.success(`已回滚至版本 v${versionNo}`);
    versionDrawerVisible.value = false;
    await loadApis();
  } catch (e: any) {
    Message.error(e?.message || '回滚失败');
  }
}

// ==================== API 专属监控大盘与 SLA 告警 ====================
const monitorLoading = ref(false);
const logsLoading = ref(false);
const slaLoading = ref(false);
const evaluatingSla = ref(false);
const savingSla = ref(false);
const slaModalVisible = ref(false);
const logOutcomeFilter = ref('ALL');
const alertChannels = ref<any[]>([]);

const monitorFilters = reactive({
  hours: 24,
  apiId: 'ALL',
  appId: 'ALL',
});

const monitorSummary = reactive({
  totalCalls: 0,
  successCalls: 0,
  rateLimitedCalls: 0,
  authFailedCalls: 0,
  errorCalls: 0,
  mockCalls: 0,
  successRatePct: 100,
  errorRatePct: 0,
  cacheHitRatePct: 0,
  avgDurationMs: 0,
  p50Ms: 0,
  p95Ms: 0,
  p99Ms: 0,
  slaAlertCount: 0,
});

const monitorTrend = ref<any[]>([]);
const monitorApiRanking = ref<any[]>([]);
const monitorAppRanking = ref<any[]>([]);
const monitorLogs = ref<any[]>([]);
const slaRules = ref<any[]>([]);
const slaEvents = ref<any[]>([]);

const slaDraft = reactive({
  ruleId: '',
  ruleName: '',
  apiId: '*',
  windowMinutes: 60,
  maxP95Ms: 1000,
  maxErrorRatePct: 5,
  maxRateLimitCnt: 10,
  channelCode: '',
  enabled: true,
});

const callsChartEl = ref<HTMLElement | null>(null);
const latencyChartEl = ref<HTMLElement | null>(null);
let callsChartInst: echarts.ECharts | null = null;
let latencyChartInst: echarts.ECharts | null = null;

function getApiNameById(apiId: string): string {
  const found = apis.value.find((a) => a.apiId === apiId);
  return found ? `${found.apiName} (${found.apiPath})` : apiId;
}

async function loadMonitorDashboard() {
  monitorLoading.value = true;
  try {
    const res = await dmpApi.getDataServiceMonitorOverview({
      hours: monitorFilters.hours,
      apiId: monitorFilters.apiId !== 'ALL' ? monitorFilters.apiId : undefined,
      appId: monitorFilters.appId !== 'ALL' ? monitorFilters.appId : undefined,
    });
    const s = res?.summary || {};
    monitorSummary.totalCalls = s.totalCalls ?? 0;
    monitorSummary.successCalls = s.successCalls ?? 0;
    monitorSummary.rateLimitedCalls = s.rateLimitedCalls ?? 0;
    monitorSummary.authFailedCalls = s.authFailedCalls ?? 0;
    monitorSummary.errorCalls = s.errorCalls ?? 0;
    monitorSummary.mockCalls = s.mockCalls ?? 0;
    monitorSummary.successRatePct = s.successRatePct ?? 100;
    monitorSummary.errorRatePct = s.errorRatePct ?? 0;
    monitorSummary.cacheHitRatePct = s.cacheHitRatePct ?? 0;
    monitorSummary.avgDurationMs = s.avgDurationMs ?? 0;
    monitorSummary.p50Ms = s.p50Ms ?? 0;
    monitorSummary.p95Ms = s.p95Ms ?? 0;
    monitorSummary.p99Ms = s.p99Ms ?? 0;
    monitorSummary.slaAlertCount = s.slaAlertCount ?? 0;

    monitorTrend.value = res?.trend || [];
    monitorApiRanking.value = res?.apiRanking || [];
    monitorAppRanking.value = res?.appRanking || [];
    if (logOutcomeFilter.value === 'ALL' && Array.isArray(res?.recentLogs)) {
      monitorLogs.value = res.recentLogs;
    } else {
      await loadMonitorLogs();
    }
    await nextTick();
    renderMonitorCharts();
  } catch (e: any) {
    Message.error(e?.message || '加载监控大盘失败');
  } finally {
    monitorLoading.value = false;
  }
}

async function loadMonitorLogs() {
  logsLoading.value = true;
  try {
    const res = await dmpApi.listDataServiceMonitorLogs({
      apiId: monitorFilters.apiId !== 'ALL' ? monitorFilters.apiId : undefined,
      appId: monitorFilters.appId !== 'ALL' ? monitorFilters.appId : undefined,
      outcome: logOutcomeFilter.value !== 'ALL' ? logOutcomeFilter.value : undefined,
      limit: 80,
    });
    monitorLogs.value = res?.items || [];
  } catch (e: any) {
    Message.error(e?.message || '加载调用日志失败');
  } finally {
    logsLoading.value = false;
  }
}

async function loadSlaData() {
  slaLoading.value = true;
  try {
    const [rRes, eRes, cRes] = await Promise.all([
      dmpApi.listDataServiceSlaRules(),
      dmpApi.listDataServiceSlaEvents(50),
      dmpApi.listAlertChannels().catch(() => ({ items: [] })),
    ]);
    slaRules.value = rRes?.items || [];
    slaEvents.value = eRes?.items || [];
    alertChannels.value = cRes?.items || [];
  } catch (e: any) {
    Message.error(e?.message || '加载 SLA 规则与告警事件失败');
  } finally {
    slaLoading.value = false;
  }
}

async function runSlaEvaluate() {
  evaluatingSla.value = true;
  try {
    const res = await dmpApi.evaluateDataServiceSla();
    if ((res?.triggeredCount ?? 0) > 0) {
      Message.warning(`巡检完成：检查 ${res.checkedRules} 条规则，触发 ${res.triggeredCount} 条 SLA 告警`);
    } else {
      Message.success(`巡检完成：检查 ${res?.checkedRules ?? 0} 条规则，全部 SLA 指标健康`);
    }
    await Promise.all([loadSlaData(), loadMonitorDashboard()]);
  } catch (e: any) {
    Message.error(e?.message || 'SLA 巡检失败');
  } finally {
    evaluatingSla.value = false;
  }
}

function openSlaRuleModal(rule?: any) {
  if (rule) {
    slaDraft.ruleId = rule.ruleId || '';
    slaDraft.ruleName = rule.ruleName || '';
    slaDraft.apiId = rule.apiId || '*';
    slaDraft.windowMinutes = rule.windowMinutes ?? 60;
    slaDraft.maxP95Ms = rule.maxP95Ms ?? 1000;
    slaDraft.maxErrorRatePct = rule.maxErrorRatePct ?? 5;
    slaDraft.maxRateLimitCnt = rule.maxRateLimitCnt ?? 10;
    slaDraft.channelCode = rule.channelCode || '';
    slaDraft.enabled = rule.enabled !== false;
  } else {
    slaDraft.ruleId = '';
    slaDraft.ruleName = '';
    slaDraft.apiId = '*';
    slaDraft.windowMinutes = 60;
    slaDraft.maxP95Ms = 1000;
    slaDraft.maxErrorRatePct = 5;
    slaDraft.maxRateLimitCnt = 10;
    slaDraft.channelCode = '';
    slaDraft.enabled = true;
  }
  slaModalVisible.value = true;
}

async function saveSlaRule() {
  if (!slaDraft.ruleName.trim()) {
    Message.warning('请填写规则名称');
    return;
  }
  savingSla.value = true;
  try {
    await dmpApi.saveDataServiceSlaRule({ ...slaDraft });
    Message.success('SLA 告警规则已保存');
    slaModalVisible.value = false;
    await loadSlaData();
  } catch (e: any) {
    Message.error(e?.message || '保存 SLA 规则失败');
  } finally {
    savingSla.value = false;
  }
}

async function toggleSlaRule(rule: any, enabled: boolean) {
  try {
    await dmpApi.saveDataServiceSlaRule({ ...rule, enabled });
    rule.enabled = enabled;
    Message.success(enabled ? '已启用 SLA 规则' : '已停用 SLA 规则');
  } catch (e: any) {
    Message.error(e?.message || '更新规则状态失败');
  }
}

async function removeSlaRule(ruleId: string) {
  try {
    await dmpApi.deleteDataServiceSlaRule(ruleId);
    Message.success('SLA 规则已删除');
    await loadSlaData();
  } catch (e: any) {
    Message.error(e?.message || '删除 SLA 规则失败');
  }
}

function renderMonitorCharts() {
  const buckets = monitorTrend.value.map((d) => d.bucket);
  if (callsChartEl.value) {
    if (callsChartInst && callsChartInst.getDom() !== callsChartEl.value) {
      callsChartInst.dispose();
      callsChartInst = null;
    }
    if (!callsChartInst) {
      callsChartInst = echarts.init(callsChartEl.value);
    }
    callsChartInst.setOption({
      tooltip: { trigger: 'axis' },
      legend: { bottom: 0, textStyle: { fontSize: 11 } },
      grid: { top: 18, left: 42, right: 16, bottom: 34 },
      xAxis: {
        type: 'category',
        data: buckets.length ? buckets : ['暂无调用'],
        axisLabel: { fontSize: 11 },
      },
      yAxis: { type: 'value', minInterval: 1, axisLabel: { fontSize: 11 } },
      series: [
        {
          name: '成功',
          type: 'bar',
          stack: 'calls',
          barMaxWidth: 26,
          itemStyle: { color: '#00b42a' },
          data: buckets.length ? monitorTrend.value.map((d) => d.success) : [0],
        },
        {
          name: '异常/鉴权拒',
          type: 'bar',
          stack: 'calls',
          barMaxWidth: 26,
          itemStyle: { color: '#f53f3f' },
          data: buckets.length ? monitorTrend.value.map((d) => d.errors) : [0],
        },
        {
          name: '429 限流',
          type: 'bar',
          stack: 'calls',
          barMaxWidth: 26,
          itemStyle: { color: '#ff7d00' },
          data: buckets.length ? monitorTrend.value.map((d) => d.rateLimited) : [0],
        },
      ],
    });
    callsChartInst.resize();
  }

  if (latencyChartEl.value) {
    if (latencyChartInst && latencyChartInst.getDom() !== latencyChartEl.value) {
      latencyChartInst.dispose();
      latencyChartInst = null;
    }
    if (!latencyChartInst) {
      latencyChartInst = echarts.init(latencyChartEl.value);
    }
    latencyChartInst.setOption({
      tooltip: { trigger: 'axis' },
      legend: { bottom: 0, textStyle: { fontSize: 11 } },
      grid: { top: 18, left: 48, right: 16, bottom: 34 },
      xAxis: {
        type: 'category',
        data: buckets.length ? buckets : ['暂无调用'],
        axisLabel: { fontSize: 11 },
      },
      yAxis: { type: 'value', name: 'ms', axisLabel: { fontSize: 11 } },
      series: [
        {
          name: '平均耗时',
          type: 'line',
          smooth: true,
          itemStyle: { color: '#165dff' },
          data: buckets.length ? monitorTrend.value.map((d) => d.avgMs) : [0],
        },
        {
          name: 'P95 耗时',
          type: 'line',
          smooth: true,
          itemStyle: { color: '#722ed1' },
          areaStyle: { color: 'rgba(114, 46, 209, 0.08)' },
          data: buckets.length ? monitorTrend.value.map((d) => d.p95Ms) : [0],
        },
      ],
    });
    latencyChartInst.resize();
  }
}

function handleWindowResize() {
  callsChartInst?.resize();
  latencyChartInst?.resize();
}

watch(activeTab, async (tab) => {
  if (tab === 'monitor') {
    await Promise.all([loadMonitorDashboard(), loadSlaData()]);
    await nextTick();
    renderMonitorCharts();
  }
});

watch(monitorSubTab, async (sub) => {
  if (activeTab.value === 'monitor' && sub === 'overview') {
    await nextTick();
    renderMonitorCharts();
  }
});

watch(
  () => props.initialApiAppId,
  (appId) => {
    if (appId) importFromSavedApp(appId);
  }
);

onMounted(async () => {
  window.addEventListener('resize', handleWindowResize);
  const [dsRes, sApps] = await Promise.all([
    dmpApi.listDatasets().catch(() => ({ items: [] })),
    loadDataAppsRemote(dmpApi).catch(() => loadDataApps()),
  ]);
  datasets.value = dsRes.items || [];
  savedApps.value = sApps;
  await Promise.all([loadApis(), loadApps()]);
  if (props.initialApiAppId) {
    importFromSavedApp(props.initialApiAppId);
  }
});

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleWindowResize);
  callsChartInst?.dispose();
  latencyChartInst?.dispose();
  callsChartInst = null;
  latencyChartInst = null;
});
</script>

<style scoped>
.ds-workbench {
  display: flex;
  flex-direction: column;
}
.ds-stat-card {
  padding: 12px 16px;
}
.ds-stat-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.ds-stat-val {
  font-size: 22px;
  font-weight: 700;
  margin-top: 4px;
  font-variant-numeric: tabular-nums;
}
.ds-stat-val.is-green {
  color: #00b42a;
}
.ds-stat-val.is-blue {
  color: #165dff;
}
.ds-stat-val.is-purple {
  color: #722ed1;
}
.ds-main-tabs :deep(.arco-tabs-nav) {
  margin-bottom: 12px;
}
.ds-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 12px 16px;
  margin-bottom: 14px;
}
.ds-table-card {
  padding: 12px 14px;
}
.api-name-cell {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.api-name-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
.api-name {
  font-weight: 600;
  color: var(--dmp-text);
}
.api-path-code {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.app-desc-sub {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}
.cred-row {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  line-height: 1.5;
}
.cred-label {
  color: var(--dmp-text-secondary);
  width: 28px;
  flex-shrink: 0;
}
.cred-code {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 11.5px;
  background: var(--dmp-surface-subtle, #f2f3f5);
  padding: 1px 5px;
  border-radius: 4px;
}
.quota-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 12px;
}
.grant-item-row {
  padding: 8px 6px;
  border-bottom: 1px solid var(--dmp-border, #e5e6eb);
}
.grant-item-row:last-child {
  border-bottom: none;
}
.ds-section-box {
  border: 1px solid var(--dmp-border, #e5e6eb);
  border-radius: 8px;
  padding: 12px;
  margin-bottom: 14px;
  background: var(--dmp-surface-subtle, #f7f8fa);
}
.ds-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
  font-size: 12.5px;
  font-weight: 600;
}
.ds-empty-hint {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  padding: 8px 0;
}
.param-row {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 6px;
  flex-wrap: wrap;
}
.sql-editor :deep(textarea) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 12.5px;
}
.test-endpoint-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding: 8px 12px;
  border-radius: 8px;
  background: var(--dmp-surface-subtle, #f7f8fa);
  border: 1px solid var(--dmp-border, #e5e6eb);
  font-size: 12.5px;
}
.ver-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.ds-monitor-toolbar {
  padding: 12px 14px;
}
.ds-stat-sub {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
  margin-top: 2px;
}
.ds-chart-card {
  padding: 12px 14px;
}
.ds-section-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 13.5px;
  font-weight: 600;
  margin-bottom: 10px;
  flex-wrap: wrap;
}
.ds-echart-box {
  width: 100%;
  height: 230px;
}
.ds-mono-sub {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.ds-muted {
  font-size: 12px;
  font-weight: 400;
  color: var(--dmp-text-secondary);
}
</style>
