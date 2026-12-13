<template>
  <div
    ref="workspaceRef"
    class="dashboard-workspace"
    :class="[
      {
        'is-fullscreen-mode': isFullscreen,
        'is-standalone-h5': isStandaloneShare,
      },
      pageMode === 'detail' || isStandaloneShare ? `theme-${currentTheme}` : '',
    ]"
  >
    <!-- 独立 H5 / 分享页精简顶栏（非 embed 模式显示） -->
    <div v-if="isStandaloneShare && !props.embed" class="dmp-card h5-share-header">
      <div class="h5-share-left">
        <MiniDmpLogo :size="24" />
        <div class="h5-share-meta">
          <div class="h5-share-title">{{ currentDashboard?.name || '数据看板' }}</div>
          <div class="h5-share-sub">
            <span v-if="currentDashboard?.versionNo">v{{ currentDashboard.versionNo }}</span>
            <span v-if="lastRefreshedAt"> · 更新于 {{ lastRefreshedAt }}</span>
          </div>
        </div>
      </div>
      <a-space size="mini" class="h5-share-actions">
        <a-select
          v-if="currentDashboard"
          :model-value="currentTheme"
          size="mini"
          style="width: 92px"
          @update:model-value="onThemeChange"
        >
          <a-option value="business">浅色商务</a-option>
          <a-option value="dark-screen">深空大屏</a-option>
          <a-option value="minimal">极简白</a-option>
        </a-select>
        <a-dropdown v-if="currentDashboard" trigger="click" @select="(v: any) => handleExport(v)">
          <a-button size="mini" :loading="exporting">导出 ▾</a-button>
          <template #content>
            <a-doption value="png">导出高清 PNG 长图</a-doption>
            <a-doption value="pdf">导出 PDF 汇报稿</a-doption>
          </template>
        </a-dropdown>
        <a-button size="mini" :loading="refreshingAll" @click="refreshAllWidgets">刷新</a-button>
        <a-button size="mini" type="text" @click="emit('exit-standalone')">控制台</a-button>
      </a-space>
    </div>

    <!-- ==================== 数据看板列表目录页（控制台默认入口） ==================== -->
    <template v-if="pageMode === 'list' && !isStandaloneShare">
      <div class="dmp-card dash-list-header">
        <div class="dash-list-header-left">
          <span class="dash-list-title">数据看板</span>
          <span class="dash-list-stats">
            共 {{ dashboards.length }} 张 · 已发布 {{ publishedDashCount }} · 草稿 {{ draftDashCount }}
          </span>
        </div>
        <a-space size="small" wrap>
          <a-input-search
            v-model="listKeyword"
            size="small"
            allow-clear
            placeholder="搜索看板名称、目录或说明..."
            style="width: 230px"
          />
          <a-select v-model="listStatusFilter" size="small" style="width: 108px">
            <a-option value="ALL">全部状态</a-option>
            <a-option value="PUBLISHED">已发布</a-option>
            <a-option value="DRAFT">草稿</a-option>
          </a-select>
          <a-radio-group v-model="listViewMode" type="button" size="small">
            <a-radio value="card">卡片</a-radio>
            <a-radio value="table">列表</a-radio>
          </a-radio-group>
          <a-button size="small" type="primary" @click="openCreateModal">+ 新建数据看板</a-button>
        </a-space>
      </div>

      <!-- 目录筛选 Pill 条 -->
      <div v-if="dashboardsByFolder.length > 0" class="dash-folder-bar">
        <button
          type="button"
          class="dash-folder-pill"
          :class="{ active: listFolderFilter === 'ALL' }"
          @click="listFolderFilter = 'ALL'"
        >
          全部目录 <span>{{ dashboards.length }}</span>
        </button>
        <button
          v-for="grp in dashboardsByFolder"
          :key="grp.folder"
          type="button"
          class="dash-folder-pill"
          :class="{ active: listFolderFilter === grp.folder }"
          @click="listFolderFilter = grp.folder"
        >
          {{ grp.folder }} <span>{{ grp.items.length }}</span>
        </button>
      </div>

      <a-spin :loading="loadingList" style="width: 100%">
        <div v-if="!filteredDashboards.length" class="dmp-card empty-canvas">
          <a-empty description="暂无符合条件的数据看板">
            <a-button type="primary" size="small" @click="openCreateModal">新建数据看板</a-button>
          </a-empty>
        </div>

        <!-- 卡片视图 -->
        <div v-else-if="listViewMode === 'card'" class="dash-list-grid">
          <div
            v-for="d in filteredDashboards"
            :key="d.id"
            class="dmp-card dash-item-card"
            @click="openDashboardFromList(d, false)"
          >
            <div class="dash-card-head">
              <div class="dash-card-title-row">
                <span class="dash-card-name" :title="d.name">{{ d.name }}</span>
                <a-tag v-if="d.builtin" size="small" bordered>内置</a-tag>
              </div>
              <a-tag v-if="d.status === 'PUBLISHED'" size="small" color="green" bordered>
                已发布 v{{ d.versionNo || 1 }}
              </a-tag>
              <a-tag v-else size="small" bordered>草稿</a-tag>
            </div>
            <div class="dash-card-desc">{{ d.description || '支持 12 列自由编排、全局筛选、跨图联动与 H5 分享' }}</div>
            <div class="dash-card-meta">
              <span class="dash-meta-chip">{{ d.folder || '经营分析' }}</span>
              <span class="dash-meta-chip">{{ d.widgets?.length || 0 }} 个组件</span>
              <span class="dash-meta-chip">{{ themeLabel(d.theme) }}</span>
              <span v-if="d.updatedAt" class="dash-meta-time">{{ formatDashTime(d.updatedAt) }}</span>
            </div>
            <div class="dash-card-actions" @click.stop>
              <a-space size="mini">
                <a-button size="mini" type="primary" @click="openDashboardFromList(d, false)">查看</a-button>
                <a-button size="mini" @click="openDashboardFromList(d, true)">编辑</a-button>
                <a-button size="mini" @click="cloneDashboardFromList(d)">克隆</a-button>
                <a-button size="mini" @click="shareDashboardFromList(d)">分享</a-button>
                <a-button size="mini" @click="openSubscribeFromList(d)">订阅</a-button>
                <a-popconfirm
                  v-if="!d.builtin"
                  content="确定删除该数据看板吗？"
                  @ok="deleteDashboardFromList(d)"
                >
                  <a-button size="mini" type="text" status="danger">删除</a-button>
                </a-popconfirm>
              </a-space>
            </div>
          </div>
        </div>

        <!-- 列表视图 -->
        <div v-else class="dmp-card dash-list-table-card">
          <a-table
            :data="filteredDashboards"
            :pagination="false"
            size="small"
            :bordered="{ wrapper: false, cell: false }"
          >
            <template #columns>
              <a-table-column title="看板名称" :width="240">
                <template #cell="{ record }">
                  <a class="dash-table-link" @click="openDashboardFromList(record, false)">{{ record.name }}</a>
                  <a-tag v-if="record.builtin" size="small" bordered style="margin-left: 6px">内置</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="所属目录" :width="120">
                <template #cell="{ record }">
                  <span class="dash-table-muted">{{ record.folder || '经营分析' }}</span>
                </template>
              </a-table-column>
              <a-table-column title="状态 / 版本" :width="130">
                <template #cell="{ record }">
                  <a-tag v-if="record.status === 'PUBLISHED'" size="small" color="green" bordered>
                    已发布 v{{ record.versionNo || 1 }}
                  </a-tag>
                  <a-tag v-else size="small" bordered>草稿</a-tag>
                </template>
              </a-table-column>
              <a-table-column title="组件数" :width="85">
                <template #cell="{ record }">{{ record.widgets?.length || 0 }}</template>
              </a-table-column>
              <a-table-column title="主题风格" :width="100">
                <template #cell="{ record }">
                  <span class="dash-table-muted">{{ themeLabel(record.theme) }}</span>
                </template>
              </a-table-column>
              <a-table-column title="更新时间" :width="140">
                <template #cell="{ record }">
                  <span class="dash-table-muted">{{ formatDashTime(record.updatedAt) }}</span>
                </template>
              </a-table-column>
              <a-table-column title="操作" :width="260" align="right">
                <template #cell="{ record }">
                  <a-space size="mini">
                    <a-button size="mini" type="text" @click="openDashboardFromList(record, false)">查看</a-button>
                    <a-button size="mini" type="text" @click="openDashboardFromList(record, true)">编辑</a-button>
                    <a-button size="mini" type="text" @click="cloneDashboardFromList(record)">克隆</a-button>
                    <a-button size="mini" type="text" @click="shareDashboardFromList(record)">分享</a-button>
                    <a-button size="mini" type="text" @click="openSubscribeFromList(record)">订阅</a-button>
                    <a-popconfirm
                      v-if="!record.builtin"
                      content="确定删除该数据看板吗？"
                      @ok="deleteDashboardFromList(record)"
                    >
                      <a-button size="mini" type="text" status="danger">删除</a-button>
                    </a-popconfirm>
                  </a-space>
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
      </a-spin>
    </template>

    <!-- ==================== 数据看板画布页（阅读态 / 编辑态 / 独立分享态） ==================== -->
    <template v-else>
    <!-- 顶部看板工具栏（控制台模式：阅读态 / 编辑态双套专属顶栏） -->
    <div v-if="!isStandaloneShare" class="dmp-card dash-toolbar">
      <!-- 模式 A：编辑态专属顶栏 -->
      <template v-if="editMode && !publicShortCode && !isFullscreen">
        <div class="dash-toolbar-left">
          <a-button size="small" @click="toggleEditMode">← 退出编辑</a-button>
          <strong class="public-title">{{ currentDashboard?.name }}</strong>
          <span v-if="dirty" class="dirty-badge">未保存更改</span>
          <a-button
            size="small"
            :type="paletteCollapsed ? 'secondary' : 'outline'"
            @click="paletteCollapsed = !paletteCollapsed"
          >
            {{ paletteCollapsed ? '展开组件库' : '收起组件库' }}
          </a-button>
        </div>

        <a-radio-group
          v-if="currentDashboard && windowWidth >= 768"
          v-model="viewportMode"
          type="button"
          size="small"
          title="切换 PC / 平板 / 手机响应式编排预览"
        >
          <a-radio value="auto">PC</a-radio>
          <a-radio value="tablet">平板</a-radio>
          <a-radio value="mobile">手机</a-radio>
        </a-radio-group>

        <a-space size="small" wrap>
          <a-select
            v-if="currentDashboard"
            :model-value="currentTheme"
            size="small"
            style="width: 108px"
            @update:model-value="onThemeChange"
          >
            <a-option value="business">浅色商务</a-option>
            <a-option value="dark-screen">深空大屏</a-option>
            <a-option value="minimal">极简白</a-option>
          </a-select>
          <a-button
            v-if="currentDashboard"
            size="small"
            type="primary"
            status="success"
            :loading="saving"
            @click="saveCurrentDashboard"
          >
            保存看板
          </a-button>
          <a-dropdown
            v-if="currentDashboard"
            trigger="click"
            @select="(v: any) => handleShareAction(v)"
          >
            <a-button size="small" type="outline">发布并分享 ▾</a-button>
            <template #content>
              <a-doption value="copy">复制独立 H5 分享链接</a-doption>
              <a-doption value="open">新窗口预览独立 H5 分享页</a-doption>
              <a-doption value="embed">复制免顶栏嵌入链接 (?embed=1)</a-doption>
            </template>
          </a-dropdown>
        </a-space>
      </template>

      <!-- 模式 B：阅读态 / 全屏大屏顶栏（严格 ≤ 5 组动作） -->
      <template v-else>
        <div class="dash-toolbar-left">
          <a-button v-if="!publicShortCode && !isFullscreen" size="small" @click="backToDashboardList">← 返回列表</a-button>
          <a-select
            v-if="!publicShortCode && !isFullscreen"
            :model-value="activeDashboardId"
            size="small"
            style="width: 248px"
            placeholder="选择数据看板"
            @update:model-value="selectDashboard"
          >
            <a-optgroup v-for="grp in dashboardsByFolder" :key="grp.folder" :label="grp.folder">
              <a-option v-for="d in grp.items" :key="d.id" :value="d.id">
                {{ d.name }}
              </a-option>
            </a-optgroup>
          </a-select>
          <div v-else class="public-title">
            <strong>{{ currentDashboard?.name }}</strong>
          </div>

          <a-tag v-if="currentDashboard?.status === 'PUBLISHED'" size="small" color="green" bordered>已发布</a-tag>
          <a-tag v-else size="small" bordered>草稿</a-tag>
          <a-tag v-if="currentDashboard?.versionNo" size="small" color="arcoblue" bordered>
            v{{ currentDashboard.versionNo }}
          </a-tag>
          <a-tag v-if="viewerRole !== 'admin'" size="small" color="purple" bordered>
            视角：{{ viewerRole }}
          </a-tag>
          <span v-if="isFullscreen && lastRefreshedAt" class="fullscreen-clock">
            最近刷新：{{ lastRefreshedAt }}
          </span>
          <span v-if="dirty && !isFullscreen" class="dirty-badge">未保存更改</span>
        </div>

        <a-space size="small" wrap>
          <a-button size="small" :loading="refreshingAll" @click="refreshAllWidgets">刷新</a-button>

          <a-button
            size="small"
            :type="isFullscreen ? 'primary' : 'outline'"
            @click="toggleFullscreen"
          >
            {{ isFullscreen ? '退出大屏 (ESC)' : '全屏大屏' }}
          </a-button>

          <a-button
            v-if="currentDashboard && !publicShortCode && !isFullscreen"
            size="small"
            type="primary"
            @click="toggleEditMode"
          >
            编辑布局
          </a-button>

          <a-dropdown
            v-if="currentDashboard && !publicShortCode && !isFullscreen"
            trigger="click"
            @select="(v: any) => handleShareAction(v)"
          >
            <a-button size="small" type="outline">
              {{ currentDashboard.status === 'PUBLISHED' ? '分享 ▾' : '发布并分享 ▾' }}
            </a-button>
            <template #content>
              <a-doption value="copy">复制独立 H5 分享链接</a-doption>
              <a-doption value="open">新窗口预览独立 H5 分享页</a-doption>
              <a-doption value="embed">复制免顶栏嵌入链接 (?embed=1)</a-doption>
            </template>
          </a-dropdown>

          <!-- 视图设置与低频管理操作收归单一「更多」浮层 -->
          <a-popover v-if="currentDashboard" trigger="click" position="br">
            <a-button size="small">更多 ▾</a-button>
            <template #content>
              <div class="dash-more-popover">
                <div class="dash-more-section">
                  <div class="dash-more-title">视图与刷新设置</div>
                  <div class="dash-more-row">
                    <span>主题风格</span>
                    <a-select :model-value="currentTheme" size="mini" style="width: 120px" @update:model-value="onThemeChange">
                      <a-option value="business">浅色商务</a-option>
                      <a-option value="dark-screen">深空大屏</a-option>
                      <a-option value="minimal">极简白</a-option>
                    </a-select>
                  </div>
                  <div class="dash-more-row">
                    <span>自动刷新</span>
                    <a-select v-model="autoRefreshSec" size="mini" style="width: 120px" @change="setupAutoRefreshTimer">
                      <a-option :value="0">关闭</a-option>
                      <a-option :value="15">每 15 秒</a-option>
                      <a-option :value="30">每 30 秒</a-option>
                      <a-option :value="60">每 60 秒</a-option>
                      <a-option :value="300">每 5 分钟</a-option>
                    </a-select>
                  </div>
                  <div v-if="!publicShortCode" class="dash-more-row">
                    <span>RLS 权限视角</span>
                    <a-select :model-value="viewerRole" size="mini" style="width: 120px" @update:model-value="onViewerRoleChange">
                      <a-option value="admin">管理员(全量)</a-option>
                      <a-option value="east_manager">华东经理</a-option>
                      <a-option value="south_manager">华南经理</a-option>
                      <a-option value="analyst">数据分析师</a-option>
                      <a-option value="viewer">只读访客</a-option>
                    </a-select>
                  </div>
                  <div v-if="windowWidth >= 768 && !isFullscreen" class="dash-more-row">
                    <span>端侧预览</span>
                    <a-radio-group v-model="viewportMode" type="button" size="mini">
                      <a-radio value="auto">PC</a-radio>
                      <a-radio value="tablet">平板</a-radio>
                      <a-radio value="mobile">手机</a-radio>
                    </a-radio-group>
                  </div>
                </div>

                <a-divider style="margin: 8px 0" />

                <div class="dash-more-actions">
                  <a-button size="mini" long :loading="exporting" @click="handleExport('png')">导出高清 PNG 长图</a-button>
                  <a-button size="mini" long :loading="exporting" @click="handleExport('pdf')">导出 PDF 汇报稿</a-button>
                  <template v-if="!publicShortCode && !isFullscreen">
                    <a-button size="mini" long @click="subscriptionVisible = true">订阅推送与访问控制</a-button>
                    <a-button size="mini" long @click="openCreateModal">+ 新建数据看板</a-button>
                    <a-button size="mini" long @click="cloneCurrent">克隆当前看板</a-button>
                    <a-button v-if="dirty" size="mini" long type="primary" status="success" :loading="saving" @click="saveCurrentDashboard">保存当前更改</a-button>
                    <a-popconfirm
                      v-if="!currentDashboard.builtin"
                      content="确定删除当前看板吗？"
                      @ok="deleteCurrent"
                    >
                      <a-button size="mini" long status="danger" type="outline">删除看板</a-button>
                    </a-popconfirm>
                  </template>
                </div>
              </div>
            </template>
          </a-popover>
        </a-space>
      </template>
    </div>

    <div
      ref="exportAreaRef"
      class="dash-export-area"
      :class="{
        'is-mobile-sim': viewportMode === 'mobile',
        'is-tablet-sim': viewportMode === 'tablet',
        'is-native-mobile': isMobileView && viewportMode === 'auto',
      }"
    >
    <div v-if="viewportMode === 'mobile'" class="mobile-sim-statusbar">
      <span>9:41</span>
      <span class="mobile-sim-notch" />
      <span>手机端预览 · 390px</span>
    </div>
    <!-- Phase 2：顶部全局筛选栏 + 跨图联动指示器 -->
    <GlobalFilterBar
      v-if="currentDashboard"
      :bus="bus"
      :filters="currentDashboard.globalFilters"
      :edit-mode="editMode && !publicShortCode && !isFullscreen"
      :is-fullscreen="isFullscreen"
      :is-mobile="isMobileView"
      @change="refreshAllWidgets"
      @update-filters="onUpdateGlobalFilters"
    />

    <!-- 条件预警汇总横幅（命中阈值规则时自动浮现，支持点击定位） -->
    <AlertSummaryBar
      v-if="currentDashboard && dashboardAlerts.length"
      :alerts="dashboardAlerts"
      @locate="locateAlertWidget"
    />

    <!-- 公开分享访问受限或短链失效提示 -->
    <div v-if="publicLoadError" class="dmp-card empty-canvas">
      <a-result status="403" title="无法访问该分享看板" :subtitle="publicLoadError">
        <template #extra>
          <a-button v-if="!props.embed" type="primary" size="small" @click="emit('exit-standalone')">
            返回控制台
          </a-button>
        </template>
      </a-result>
    </div>

    <!-- 12 列自由画布 + 编辑态左侧可折叠组件物料面板 -->
    <div v-else class="dash-canvas-layout">
      <div
        v-if="editMode && !paletteCollapsed && currentDashboard && !publicShortCode && !isFullscreen"
        class="dmp-card dash-side-palette"
      >
        <div class="side-palette-head">
          <span>添加组件</span>
          <a-button size="mini" type="text" @click="paletteCollapsed = true">收起</a-button>
        </div>
        <a-tabs v-model:active-key="paletteTab" size="mini" type="rounded">
          <a-tab-pane key="widgets" title="基础组件">
            <div class="side-palette-list">
              <a-button
                v-for="p in registeredPlugins"
                :key="p.type"
                size="small"
                long
                type="outline"
                @click="addWidgetByType(p.type)"
              >
                + {{ p.name }}
              </a-button>
            </div>
          </a-tab-pane>
          <a-tab-pane key="adhoc" title="自助分析">
            <div class="side-palette-list">
              <a-button
                v-for="app in savedApps"
                :key="app.id"
                size="small"
                long
                @click="addSavedAppWidget(app)"
              >
                + {{ app.name }}
              </a-button>
              <a-button size="mini" type="text" long @click="emit('navigate', 'adhoc')">
                去自助分析新建 →
              </a-button>
            </div>
          </a-tab-pane>
          <a-tab-pane key="reports" title="电子表格">
            <div class="side-palette-list">
              <a-button
                v-for="rpt in quickEmbedReports"
                :key="rpt.reportId"
                size="small"
                long
                @click="addChineseReportWidget(rpt)"
              >
                + {{ rpt.name }}
              </a-button>
              <a-button size="mini" type="text" long @click="emit('navigate', 'reports')">
                去电子表格新建 →
              </a-button>
            </div>
          </a-tab-pane>
        </a-tabs>
        <div class="palette-tip">
          拖拽标题栏调整 12 列位置，右下角手柄缩放宽高；预览态点击元素可跨图联动。
        </div>
      </div>

      <a-spin :loading="loadingList" class="dash-canvas-main">
        <DashboardCanvas
          v-if="currentDashboard && currentDashboard.widgets.length"
          :widgets="currentDashboard.widgets"
          :layout="currentDashboard.layout"
          :widget-data-map="widgetDataMap"
          :edit-mode="editMode && !publicShortCode && !isFullscreen"
          :selected-widget-id="selectedWidgetId"
          :viewport-mode="viewportMode"
          @select="(id) => (selectedWidgetId = id)"
          @refresh="refreshSingleWidget"
          @configure="openInspector"
          @duplicate="duplicateWidget"
          @rename="renameWidget"
          @remove="removeWidget"
          @expand="openZoomModal"
          @open-adhoc="(app) => emit('open-adhoc', app)"
          @open-api="(appId) => emit('open-api', appId)"
          @update-pos="onUpdateWidgetPos"
          @move-mobile="onMoveMobileWidget"
          @toggle-mobile-hidden="onToggleMobileHidden"
        />
        <div v-else-if="currentDashboard" class="dmp-card empty-canvas">
          <a-empty description="当前看板暂无组件，点击「编辑布局」从左侧组件库添加组件">
            <a-button v-if="!isStandaloneShare" type="primary" size="small" @click="editMode = true">开始编排组件</a-button>
          </a-empty>
        </div>
      </a-spin>
    </div>

    <div v-if="isStandaloneShare && !props.embed && currentDashboard" class="h5-share-footer">
      mini-dmp 实时数据看板 · 支持双指手势缩放、卡片放大与点击联动
    </div>
    </div>
    </template>

    <!-- 卡片全屏手势缩放查看弹窗 -->
    <WidgetZoomModal
      :visible="zoomModalVisible"
      :widget="zoomingWidget"
      :data-state="zoomingWidget ? widgetDataMap[zoomingWidget.id] || emptyWidgetState : emptyWidgetState"
      @close="zoomModalVisible = false"
      @refresh="refreshSingleWidget"
    />

    <!-- 组件属性配置抽屉（同时支持画布组件与 Tab 容器子组件） -->
    <WidgetInspectorDrawer
      :visible="inspectorVisible"
      :widget="inspectingWidget"
      :saved-apps="savedApps"
      :reports="reportList"
      :is-child-widget="Boolean(inspectingChildTarget)"
      @close="closeInspector"
      @save="onSaveWidgetConfig"
    />

    <!-- 看板底层明细穿透抽屉（融合全局筛选 + 叠加联动 + 下钻切片 + 角色视角） -->
    <DashboardDrillthroughDrawer
      :visible="drillthroughVisible"
      :request="drillthroughRequest"
      :bus="bus"
      :viewer-role="viewerRole"
      @close="drillthroughVisible = false"
    />

    <!-- 看板定时订阅推送与角色访问控制抽屉 -->
    <DashboardSubscriptionDrawer
      :visible="subscriptionVisible"
      :dashboard="currentDashboard"
      :alerts="dashboardAlerts"
      @close="subscriptionVisible = false"
      @update-access-policy="onUpdateAccessPolicy"
    />

    <!-- 新建看板弹窗 -->
    <a-modal
      v-model:visible="createModalVisible"
      title="新建数据看板"
      :width="440"
      @ok="confirmCreateDashboard"
    >
      <a-form :model="newDashForm" layout="vertical" size="small">
        <a-form-item label="看板名称" required>
          <a-input v-model="newDashForm.name" placeholder="例如：华东大区经营周报" />
        </a-form-item>
        <a-form-item label="所属目录">
          <a-input v-model="newDashForm.folder" placeholder="经营分析" />
        </a-form-item>
        <a-form-item label="看板说明">
          <a-textarea v-model="newDashForm.description" :auto-size="{ minRows: 2, maxRows: 4 }" />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import { loadDataApps, loadDataAppsRemote, type SavedDataApp } from '../utils/dataAppsStore';
import MiniDmpLogo from '../components/MiniDmpLogo.vue';
import DashboardCanvas, { type CanvasViewportMode } from '../components/dashboard/canvas/DashboardCanvas.vue';
import WidgetZoomModal from '../components/dashboard/canvas/WidgetZoomModal.vue';
import GlobalFilterBar from '../components/dashboard/canvas/GlobalFilterBar.vue';
import AlertSummaryBar from '../components/dashboard/canvas/AlertSummaryBar.vue';
import WidgetInspectorDrawer from '../components/dashboard/inspector/WidgetInspectorDrawer.vue';
import DashboardDrillthroughDrawer from '../components/dashboard/inspector/DashboardDrillthroughDrawer.vue';
import DashboardSubscriptionDrawer from '../components/dashboard/inspector/DashboardSubscriptionDrawer.vue';
import { widgetRegistry } from '../components/dashboard/core/registry';
import { createDashboardBus } from '../components/dashboard/core/useDashboardBus';
import { provideDashboardContainer } from '../components/dashboard/core/useDashboardContainer';
import { exportDashboardAsPdf, exportDashboardAsPng } from '../components/dashboard/core/useDashboardExport';
import { fetchWidgetData } from '../components/dashboard/core/useDashboardData';
import { evaluateDashboardAlerts } from '../components/dashboard/core/useWidgetAlerts';
import type {
  AlertEvaluationResult,
  DashboardAccessPolicy,
  DashboardDrillthroughRequest,
  DashboardSchema,
  DashboardTheme,
  DashboardWidgetInstance,
  GlobalFilterDef,
  ReportSummaryItem,
  TabContainerItem,
  WidgetDataState,
  WidgetPosition,
} from '../components/dashboard/core/types';
import { registerBuiltinDashboardWidgets } from '../components/dashboard/widgets';

registerBuiltinDashboardWidgets();

const props = withDefaults(
  defineProps<{
    standalone?: boolean;
    shareCode?: string;
    embed?: boolean;
  }>(),
  {
    standalone: false,
    shareCode: '',
    embed: false,
  }
);

const emit = defineEmits<{
  (e: 'navigate', menu: string): void;
  (e: 'open-adhoc', app: SavedDataApp): void;
  (e: 'open-api', appId: string): void;
  (e: 'exit-standalone'): void;
}>();

const workspaceRef = ref<HTMLDivElement | null>(null);
const exportAreaRef = ref<HTMLDivElement | null>(null);
const exporting = ref(false);
const registeredPlugins = computed(() => widgetRegistry.list());
const pageMode = ref<'list' | 'detail'>(props.standalone || props.shareCode ? 'detail' : 'list');
const listKeyword = ref('');
const listStatusFilter = ref<'ALL' | 'PUBLISHED' | 'DRAFT'>('ALL');
const listFolderFilter = ref('ALL');
const listViewMode = ref<'card' | 'table'>('card');
const dashboards = ref<DashboardSchema[]>([]);
const activeDashboardId = ref<string>('');
const paletteCollapsed = ref(false);
const paletteTab = ref<'widgets' | 'adhoc' | 'reports'>('widgets');

const publishedDashCount = computed(() => dashboards.value.filter((d) => d.status === 'PUBLISHED').length);
const draftDashCount = computed(() => dashboards.value.filter((d) => d.status !== 'PUBLISHED').length);
const filteredDashboards = computed(() => {
  const kw = listKeyword.value.trim().toLowerCase();
  return dashboards.value.filter((d) => {
    const folder = d.folder?.trim() || '经营分析';
    if (listFolderFilter.value !== 'ALL' && folder !== listFolderFilter.value) return false;
    if (listStatusFilter.value === 'PUBLISHED' && d.status !== 'PUBLISHED') return false;
    if (listStatusFilter.value === 'DRAFT' && d.status === 'PUBLISHED') return false;
    if (!kw) return true;
    return (
      (d.name || '').toLowerCase().includes(kw) ||
      folder.toLowerCase().includes(kw) ||
      (d.description || '').toLowerCase().includes(kw)
    );
  });
});

function themeLabel(theme?: DashboardTheme): string {
  if (theme === 'dark-screen') return '深空大屏';
  if (theme === 'minimal') return '极简白';
  return '浅色商务';
}

function formatDashTime(val?: string): string {
  if (!val) return '-';
  return String(val).slice(0, 16).replace('T', ' ');
}

async function openDashboardFromList(dash: DashboardSchema, startEdit: boolean) {
  activeDashboardId.value = dash.id;
  editMode.value = startEdit;
  dirty.value = false;
  selectedWidgetId.value = '';
  widgetLoadedVersion.clear();
  bus.clearCrossFilter();
  pageMode.value = 'detail';
  await refreshAllWidgets();
}

function backToDashboardList() {
  editMode.value = false;
  selectedWidgetId.value = '';
  pageMode.value = 'list';
}

async function cloneDashboardFromList(dash: DashboardSchema) {
  try {
    const cloned = await dmpApi.cloneDashboard(dash.id);
    dashboards.value.unshift(cloned);
    Message.success(`已克隆为「${cloned.name}」`);
  } catch (e: any) {
    Message.error(e?.message || '克隆失败');
  }
}

async function shareDashboardFromList(dash: DashboardSchema) {
  activeDashboardId.value = dash.id;
  dirty.value = false;
  await handleShareAction('copy');
}

function openSubscribeFromList(dash: DashboardSchema) {
  activeDashboardId.value = dash.id;
  subscriptionVisible.value = true;
}

async function deleteDashboardFromList(dash: DashboardSchema) {
  try {
    await dmpApi.deleteDashboard(dash.id);
    dashboards.value = dashboards.value.filter((d) => d.id !== dash.id);
    if (activeDashboardId.value === dash.id) {
      activeDashboardId.value = dashboards.value[0]?.id || '';
    }
    Message.success(`已删除看板「${dash.name}」`);
  } catch (e: any) {
    Message.error(e?.message || '删除失败');
  }
}

const dashboardsByFolder = computed(() => {
  const map = new Map<string, DashboardSchema[]>();
  for (const d of dashboards.value) {
    const folder = d.folder?.trim() || '经营分析';
    if (!map.has(folder)) map.set(folder, []);
    map.get(folder)!.push(d);
  }
  return Array.from(map.entries()).map(([folder, items]) => ({ folder, items }));
});
const savedApps = ref<SavedDataApp[]>(loadDataApps());
const reportList = ref<ReportSummaryItem[]>([]);
const publishedReports = computed(() => reportList.value.filter((r) => r.status === 'PUBLISHED'));
const quickEmbedReports = computed(() => {
  const pubs = publishedReports.value;
  return (pubs.length ? pubs : reportList.value).slice(0, 6);
});

const loadingList = ref(false);
const refreshingAll = ref(false);
const saving = ref(false);
const editMode = ref(false);
const dirty = ref(false);
const selectedWidgetId = ref<string>('');
const publicShortCode = ref<string>('');
const publicLoadError = ref<string>('');
const isFullscreen = ref(false);
const autoRefreshSec = ref<number>(0);
const lastRefreshedAt = ref<string>('');
const zoomModalVisible = ref(false);
const zoomingWidget = ref<DashboardWidgetInstance | null>(null);
const emptyWidgetState: WidgetDataState = { loading: false, rows: [], meta: null };
const isStandaloneShare = computed(() => Boolean(props.standalone || publicShortCode.value));

function openZoomModal(widget: DashboardWidgetInstance) {
  zoomingWidget.value = widget;
  zoomModalVisible.value = true;
}

const widgetDataMap = reactive<Record<string, WidgetDataState>>({});
const activeTabMap = reactive<Record<string, string>>({});
const filterVersion = ref(0);
const widgetLoadedVersion = new Map<string, number>();

const inspectorVisible = ref(false);
const inspectingWidgetId = ref<string>('');
const inspectingChildTarget = ref<{ containerId: string; tabId: string } | null>(null);

const drillthroughVisible = ref(false);
const drillthroughRequest = ref<DashboardDrillthroughRequest | null>(null);
const subscriptionVisible = ref(false);
const viewerRole = ref<string>('admin');
const viewportMode = ref<CanvasViewportMode>('auto');
const windowWidth = ref<number>(typeof window !== 'undefined' ? window.innerWidth : 1280);
const isMobileView = computed(
  () => viewportMode.value === 'mobile' || (viewportMode.value === 'auto' && windowWidth.value < 768)
);

function onWindowResize() {
  windowWidth.value = window.innerWidth;
}

function openDrillthrough(req: DashboardDrillthroughRequest) {
  drillthroughRequest.value = req;
  drillthroughVisible.value = true;
}

function getRuntimeContextWithRole() {
  return {
    ...bus.getRuntimeContext(),
    viewerRole: viewerRole.value,
  };
}

async function onViewerRoleChange(val: any) {
  const nextRole = String(val || 'admin');
  viewerRole.value = nextRole;
  const allowed = currentDashboard.value?.accessPolicy?.allowedRoles || [];
  if (allowed.length && !allowed.includes(nextRole) && nextRole !== 'admin') {
    Message.warning(`提示：角色「${nextRole}」不在当前看板白名单内，已按权限视角刷新演示`);
  } else {
    Message.info(`已切换权限视角：${nextRole}`);
  }
  await refreshAllWidgets();
}

function onUpdateAccessPolicy(policy: DashboardAccessPolicy) {
  if (!currentDashboard.value) return;
  currentDashboard.value.accessPolicy = policy;
  dirty.value = true;
}

const createModalVisible = ref(false);
const newDashForm = reactive({ name: '', folder: '经营分析', description: '' });

let abortController: AbortController | null = null;
let autoRefreshTimer: number | null = null;

// 创建看板级筛选与跨图联动总线（通过 provide 透传给全部子插件）
const bus = createDashboardBus(() => {
  refreshAllWidgets();
});

const currentDashboard = computed<DashboardSchema | null>(() => {
  return dashboards.value.find((d) => d.id === activeDashboardId.value) || dashboards.value[0] || null;
});

const dashboardAlerts = computed<AlertEvaluationResult[]>(() => {
  if (!currentDashboard.value) return [];
  return evaluateDashboardAlerts(currentDashboard.value.widgets, widgetDataMap);
});

function locateAlertWidget(item: AlertEvaluationResult) {
  if (item.containerId && item.tabId) {
    activeTabMap[item.containerId] = item.tabId;
  }
  const targetId = item.containerId || item.widgetId;
  selectedWidgetId.value = targetId;
  requestAnimationFrame(() => {
    const el = document.querySelector(`[data-widget-id="${targetId}"]`);
    el?.scrollIntoView({ behavior: 'smooth', block: 'center' });
  });
}

const inspectingWidget = computed<DashboardWidgetInstance | null>(() => {
  const dash = currentDashboard.value;
  if (!dash) return null;
  if (inspectingChildTarget.value) {
    const { containerId, tabId } = inspectingChildTarget.value;
    const container = dash.widgets.find((w) => w.id === containerId);
    const tabs = (container?.props?.tabs || []) as TabContainerItem[];
    return tabs.find((t) => t.id === tabId)?.widget || null;
  }
  if (!inspectingWidgetId.value) return null;
  return dash.widgets.find((w) => w.id === inspectingWidgetId.value) || null;
});

function getActiveChildWidget(widget: DashboardWidgetInstance): DashboardWidgetInstance | null {
  if (widget.type !== 'tab-container') return null;
  const tabs = Array.isArray(widget.props?.tabs) ? (widget.props.tabs as TabContainerItem[]) : [];
  if (!tabs.length) return null;
  const activeId = activeTabMap[widget.id] || widget.props?.defaultActiveTabId || tabs[0].id;
  const tab = tabs.find((t) => t.id === activeId) || tabs[0];
  return tab?.widget || null;
}

async function ensureChildLoaded(child: DashboardWidgetInstance, force = false) {
  if (!force && widgetLoadedVersion.get(child.id) === filterVersion.value && widgetDataMap[child.id]) {
    return;
  }
  widgetDataMap[child.id] = {
    ...(widgetDataMap[child.id] || { rows: [], meta: null }),
    loading: child.dataSource?.kind !== 'STATIC',
    error: undefined,
  };
  widgetDataMap[child.id] = await fetchWidgetData(
    child,
    savedApps.value,
    undefined,
    undefined,
    getRuntimeContextWithRole()
  );
  widgetLoadedVersion.set(child.id, filterVersion.value);
  lastRefreshedAt.value = formatClockNow();
}

function configureChild(containerId: string, tabId: string, _child: DashboardWidgetInstance) {
  inspectingChildTarget.value = { containerId, tabId };
  inspectingWidgetId.value = '';
  selectedWidgetId.value = containerId;
  inspectorVisible.value = true;
}

const currentTheme = computed<DashboardTheme>(() => currentDashboard.value?.theme || 'business');

function onThemeChange(val: any) {
  const next = (val === 'dark-screen' || val === 'minimal' ? val : 'business') as DashboardTheme;
  if (!currentDashboard.value) return;
  currentDashboard.value.theme = next;
  if (!publicShortCode.value) {
    dirty.value = true;
  }
}

function buildFilterSummary(): string {
  const gf = bus.globalFilters;
  const parts: string[] = [];
  if (gf.startDate && gf.endDate) parts.push(`日期：${gf.startDate} ~ ${gf.endDate}`);
  else if (gf.datePreset) parts.push(`时间预设：${gf.datePreset}`);
  for (const [dim, vals] of Object.entries(gf.dims)) {
    if (vals?.length) parts.push(`${dim}=${vals.join(',')}`);
  }
  if (bus.crossFilters.value.length) {
    const cfText = bus.crossFilters.value
      .map((c) => `${c.dimLabel || c.dim}=${c.value}`)
      .join(' & ');
    parts.push(`联动：${cfText}`);
  }
  return parts.length ? parts.join(' | ') : '全量默认口径';
}

async function handleExport(fmt: 'png' | 'pdf') {
  const dash = currentDashboard.value;
  const el = exportAreaRef.value;
  if (!dash || !el) return;
  const prevEdit = editMode.value;
  if (prevEdit) editMode.value = false;
  exporting.value = true;
  try {
    await new Promise((r) => setTimeout(r, 120));
    const opts = {
      title: dash.name,
      subtitle: dash.versionNo ? `v${dash.versionNo}` : '',
      theme: currentTheme.value,
      filterSummary: buildFilterSummary(),
    };
    if (fmt === 'png') {
      await exportDashboardAsPng(el, opts);
      Message.success('已导出高清 PNG 长图');
    } else {
      await exportDashboardAsPdf(el, opts);
    }
  } catch (e: any) {
    Message.error(e?.message || '导出失败');
  } finally {
    exporting.value = false;
    if (prevEdit) editMode.value = true;
  }
}

// 注入容器级协作上下文，供 TabContainerWidget 等容器插件懒加载和配置子组件
provideDashboardContainer({
  editMode: computed(() => editMode.value && !publicShortCode.value && !isFullscreen.value),
  theme: currentTheme,
  viewerRole,
  widgetDataMap,
  savedApps,
  reportList,
  activeTabMap,
  ensureChildLoaded,
  configureChild,
  markDirty: () => {
    dirty.value = true;
  },
  openAdhoc: (app) => emit('open-adhoc', app),
  openApi: (appId) => emit('open-api', appId),
  openDrillthrough,
});

function formatClockNow(): string {
  const d = new Date();
  return [d.getHours(), d.getMinutes(), d.getSeconds()]
    .map((n) => String(n).padStart(2, '0'))
    .join(':');
}

function parsePublicCodeFromHash(): string {
  if (props.shareCode?.trim()) return props.shareCode.trim();
  const hash = window.location.hash || '';
  const [rawPath, rawQuery = ''] = hash.replace(/^#\/?/, '').split('?');
  if (rawPath.startsWith('pub/')) {
    return rawPath.slice(4).trim();
  }
  if (!rawQuery) return '';
  const params = new URLSearchParams(rawQuery);
  return (params.get('d') || '').trim();
}

watch(
  () => props.shareCode,
  (nextCode, prevCode) => {
    if (nextCode !== prevCode) {
      initWorkspace();
    }
  }
);

async function initWorkspace() {
  loadingList.value = true;
  publicLoadError.value = '';
  try {
    const [apps, rptRes] = await Promise.all([
      loadDataAppsRemote(dmpApi),
      dmpApi.listReports().catch(() => ({ items: [] })),
    ]);
    savedApps.value = apps;
    reportList.value = rptRes.items || [];

    const pubCode = parsePublicCodeFromHash();
    publicShortCode.value = pubCode;
    if (pubCode) {
      const pubDash = await dmpApi.getPublishedDashboard(pubCode);
      dashboards.value = [pubDash];
      activeDashboardId.value = pubDash.id;
      editMode.value = false;
      pageMode.value = 'detail';
      await refreshAllWidgets();
    } else {
      const res = await dmpApi.listDashboards();
      dashboards.value = res.items || [];
      if (dashboards.value.length && !activeDashboardId.value) {
        activeDashboardId.value = dashboards.value[0].id;
      }
      if (pageMode.value === 'detail' && activeDashboardId.value) {
        await refreshAllWidgets();
      }
    }
  } catch (e: any) {
    const msg = e?.message || '加载数据看板失败';
    if (parsePublicCodeFromHash()) {
      publicLoadError.value = msg;
      dashboards.value = [];
    } else {
      Message.error(msg);
    }
  } finally {
    loadingList.value = false;
  }
}

async function refreshSingleWidget(widgetId: string) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const widget = dash.widgets.find((w) => w.id === widgetId);
  if (!widget) return;
  if (widget.type === 'tab-container') {
    const activeChild = getActiveChildWidget(widget);
    if (activeChild) {
      await ensureChildLoaded(activeChild, true);
    }
    return;
  }
  widgetDataMap[widget.id] = {
    ...(widgetDataMap[widget.id] || { rows: [], meta: null }),
    loading: widget.dataSource?.kind !== 'STATIC',
    error: undefined,
  };
  widgetDataMap[widget.id] = await fetchWidgetData(
    widget,
    savedApps.value,
    undefined,
    undefined,
    getRuntimeContextWithRole()
  );
  widgetLoadedVersion.set(widget.id, filterVersion.value);
  lastRefreshedAt.value = formatClockNow();
}

async function refreshAllWidgets() {
  const dash = currentDashboard.value;
  if (!dash) return;
  abortController?.abort();
  abortController = new AbortController();
  const signal = abortController.signal;

  filterVersion.value += 1;
  const currentVer = filterVersion.value;
  refreshingAll.value = true;
  const inflightCache = new Map<string, Promise<{ rows: any[]; meta: any }>>();
  const runtimeCtx = getRuntimeContextWithRole();

  // Tab 容器仅刷新当前激活页签的子组件，非激活页签在切换时按 filterVersion 懒加载
  const targets: DashboardWidgetInstance[] = [];
  for (const w of dash.widgets) {
    if (w.type === 'tab-container') {
      const activeChild = getActiveChildWidget(w);
      if (activeChild) targets.push(activeChild);
    } else {
      targets.push(w);
    }
  }

  for (const w of targets) {
    widgetDataMap[w.id] = {
      ...(widgetDataMap[w.id] || { rows: [], meta: null }),
      loading: w.dataSource?.kind !== 'STATIC',
      error: undefined,
    };
  }

  await Promise.all(
    targets.map(async (w) => {
      widgetDataMap[w.id] = await fetchWidgetData(
        w,
        savedApps.value,
        signal,
        inflightCache,
        runtimeCtx
      );
      widgetLoadedVersion.set(w.id, currentVer);
    })
  );
  lastRefreshedAt.value = formatClockNow();
  refreshingAll.value = false;
}

function setupAutoRefreshTimer() {
  if (autoRefreshTimer !== null) {
    window.clearInterval(autoRefreshTimer);
    autoRefreshTimer = null;
  }
  if (autoRefreshSec.value > 0) {
    autoRefreshTimer = window.setInterval(() => {
      refreshAllWidgets();
    }, autoRefreshSec.value * 1000);
    Message.info(`已开启定时自动刷新：每 ${autoRefreshSec.value} 秒`);
  }
}

async function toggleFullscreen() {
  if (!isFullscreen.value) {
    editMode.value = false;
    isFullscreen.value = true;
    try {
      if (workspaceRef.value && workspaceRef.value.requestFullscreen) {
        await workspaceRef.value.requestFullscreen();
      }
    } catch {
      // 浏览器限制时降级为 CSS 视口全屏大屏态
    }
  } else {
    isFullscreen.value = false;
    try {
      if (document.fullscreenElement && document.exitFullscreen) {
        await document.exitFullscreen();
      }
    } catch {
      // ignore
    }
  }
}

function onFullscreenChange() {
  if (!document.fullscreenElement && isFullscreen.value) {
    isFullscreen.value = false;
  }
}

function onKeyDown(ev: KeyboardEvent) {
  if (ev.key === 'Escape' && isFullscreen.value) {
    isFullscreen.value = false;
  }
}

async function selectDashboard(id: any) {
  activeDashboardId.value = String(id);
  dirty.value = false;
  selectedWidgetId.value = '';
  widgetLoadedVersion.clear();
  bus.clearCrossFilter();
  await refreshAllWidgets();
}

function toggleEditMode() {
  editMode.value = !editMode.value;
  if (!editMode.value) selectedWidgetId.value = '';
}

function addWidgetByType(type: string) {
  const dash = currentDashboard.value;
  if (!dash) return;
  let overrides: Partial<DashboardWidgetInstance> | undefined;
  if (type === 'chinese-report') {
    const firstRpt = publishedReports.value[0] || reportList.value[0];
    if (firstRpt) {
      overrides = {
        title: firstRpt.name,
        dataSource: {
          kind: 'REPORT_DEF',
          refId: firstRpt.reportId,
          shortCode: firstRpt.status === 'PUBLISHED' ? firstRpt.shortCode : '',
        },
      };
    }
  }
  const instance = widgetRegistry.createInstance(type, overrides, dash.widgets);
  dash.widgets.push(instance);
  selectedWidgetId.value = instance.id;
  dirty.value = true;
  refreshSingleWidget(instance.id);
}

function addSavedAppWidget(app: SavedDataApp) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const isPivot = app.chartType === 'pivot';
  const instance = widgetRegistry.createInstance(
    'adhoc-embed',
    {
      title: app.name,
      dataSource: { kind: 'SAVED_APP', refId: app.id },
      props: {
        displayMode: isPivot ? 'pivot' : 'chart',
        chartKind: isPivot ? 'bar' : app.chartType === 'table' ? 'bar' : app.chartType,
        compactToolbar: true,
      },
    },
    dash.widgets
  );
  dash.widgets.push(instance);
  selectedWidgetId.value = instance.id;
  dirty.value = true;
  refreshSingleWidget(instance.id);
  Message.success(`已嵌入「${app.name}」到画布`);
}

function addChineseReportWidget(rpt: ReportSummaryItem) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const instance = widgetRegistry.createInstance(
    'chinese-report',
    {
      title: rpt.name,
      dataSource: {
        kind: 'REPORT_DEF',
        refId: rpt.reportId,
        shortCode: rpt.status === 'PUBLISHED' ? rpt.shortCode : '',
      },
      props: {
        sheetIndex: 0,
        pageSize: 30,
        showToolbar: true,
        showExport: true,
        compactDensity: true,
      },
    },
    dash.widgets
  );
  dash.widgets.push(instance);
  selectedWidgetId.value = instance.id;
  dirty.value = true;
  refreshSingleWidget(instance.id);
  Message.success(`已嵌入电子表格「${rpt.name}」到画布`);
}

function onUpdateWidgetPos(id: string, pos: WidgetPosition) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const target = dash.widgets.find((w) => w.id === id);
  if (target) {
    target.pos = pos;
    dirty.value = true;
  }
}

function onMoveMobileWidget(id: string, delta: -1 | 1) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const sorted = [...dash.widgets].sort((a, b) => {
    const ao = a.mobile?.order;
    const bo = b.mobile?.order;
    if (ao !== undefined && bo !== undefined && ao !== bo) return ao - bo;
    if (a.pos.y !== b.pos.y) return a.pos.y - b.pos.y;
    return a.pos.x - b.pos.x;
  });
  const idx = sorted.findIndex((w) => w.id === id);
  const nextIdx = idx + delta;
  if (idx < 0 || nextIdx < 0 || nextIdx >= sorted.length) return;
  const [item] = sorted.splice(idx, 1);
  sorted.splice(nextIdx, 0, item);
  sorted.forEach((w, i) => {
    w.mobile = { ...(w.mobile || {}), order: i + 1 };
  });
  dirty.value = true;
}

function onToggleMobileHidden(id: string) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const target = dash.widgets.find((w) => w.id === id);
  if (!target) return;
  target.mobile = { ...(target.mobile || {}), hidden: !target.mobile?.hidden };
  dirty.value = true;
}

function renameWidget(id: string, title: string) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const target = dash.widgets.find((w) => w.id === id);
  if (!target) return;
  target.title = title;
  dirty.value = true;
}

function duplicateWidget(id: string) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const source = dash.widgets.find((w) => w.id === id);
  if (!source) return;
  const clone: DashboardWidgetInstance = JSON.parse(JSON.stringify(source));
  clone.id = `w_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 6)}`;
  clone.title = `${source.title} (副本)`;
  clone.pos = {
    ...source.pos,
    y: (source.pos?.y || 0) + (source.pos?.h || 4),
  };
  dash.widgets.push(clone);
  selectedWidgetId.value = clone.id;
  dirty.value = true;
  refreshSingleWidget(clone.id);
  Message.success(`已复制组件「${source.title}」`);
}

function removeWidget(id: string) {
  const dash = currentDashboard.value;
  if (!dash) return;
  const removed = dash.widgets.find((w) => w.id === id);
  if (removed?.type === 'tab-container') {
    const tabs = (removed.props?.tabs || []) as TabContainerItem[];
    for (const tab of tabs) {
      if (tab.widget) {
        delete widgetDataMap[tab.widget.id];
        widgetLoadedVersion.delete(tab.widget.id);
        bus.clearCrossFiltersByWidget(tab.widget.id);
      }
    }
    delete activeTabMap[id];
  }
  dash.widgets = dash.widgets.filter((w) => w.id !== id);
  delete widgetDataMap[id];
  widgetLoadedVersion.delete(id);
  if (selectedWidgetId.value === id) selectedWidgetId.value = '';
  bus.clearCrossFiltersByWidget(id);
  dirty.value = true;
}

function openInspector(id: string) {
  inspectingChildTarget.value = null;
  inspectingWidgetId.value = id;
  selectedWidgetId.value = id;
  inspectorVisible.value = true;
}

function onUpdateGlobalFilters(nextFilters: GlobalFilterDef[]) {
  const dash = currentDashboard.value;
  if (!dash) return;
  dash.globalFilters = nextFilters;
  dirty.value = true;
}

function closeInspector() {
  inspectorVisible.value = false;
  inspectingChildTarget.value = null;
}

function onSaveWidgetConfig(updated: DashboardWidgetInstance) {
  const dash = currentDashboard.value;
  if (!dash) return;
  if (inspectingChildTarget.value) {
    const { containerId, tabId } = inspectingChildTarget.value;
    const container = dash.widgets.find((w) => w.id === containerId);
    const tabs = (container?.props?.tabs || []) as TabContainerItem[];
    const tab = tabs.find((t) => t.id === tabId);
    if (tab) {
      tab.widget = updated;
      dirty.value = true;
      ensureChildLoaded(updated, true);
    }
    inspectingChildTarget.value = null;
    return;
  }
  const idx = dash.widgets.findIndex((w) => w.id === updated.id);
  if (idx >= 0) {
    dash.widgets[idx] = updated;
    dirty.value = true;
    refreshSingleWidget(updated.id);
  }
}

async function saveCurrentDashboard() {
  const dash = currentDashboard.value;
  if (!dash) return;
  saving.value = true;
  try {
    const saved = await dmpApi.saveDashboard(dash);
    const idx = dashboards.value.findIndex((d) => d.id === saved.id);
    if (idx >= 0) dashboards.value[idx] = saved;
    else dashboards.value.unshift(saved);
    activeDashboardId.value = saved.id;
    dirty.value = false;
    Message.success(`已保存看板「${saved.name}」(v${saved.versionNo})`);
  } catch (e: any) {
    Message.error(e?.message || '保存看板失败');
  } finally {
    saving.value = false;
  }
}

async function ensurePublishedDashboard(): Promise<DashboardSchema | null> {
  const dash = currentDashboard.value;
  if (!dash) return null;
  if (dirty.value) {
    await saveCurrentDashboard();
  }
  let target = currentDashboard.value!;
  if (target.status !== 'PUBLISHED') {
    target = await dmpApi.publishDashboard(target.id, 'PUBLISHED');
    const idx = dashboards.value.findIndex((d) => d.id === target.id);
    if (idx >= 0) dashboards.value[idx] = target;
  }
  return target;
}

async function handleShareAction(action: 'copy' | 'open' | 'embed') {
  try {
    const target = await ensurePublishedDashboard();
    if (!target) return;
    const baseUrl = `${window.location.origin}${window.location.pathname}#/share/dashboard?d=${target.shortCode}`;
    if (action === 'open') {
      window.open(baseUrl, '_blank', 'noopener');
      return;
    }
    const finalUrl = action === 'embed' ? `${baseUrl}&embed=1` : baseUrl;
    await navigator.clipboard.writeText(finalUrl);
    Message.success(
      action === 'embed'
        ? `已复制免顶栏嵌入链接 (#${target.shortCode})`
        : `已发布并复制独立 H5 分享链接 (#${target.shortCode})`
    );
  } catch (e: any) {
    Message.error(e?.message || '发布分享失败');
  }
}

function openCreateModal() {
  newDashForm.name = '';
  newDashForm.folder = '经营分析';
  newDashForm.description = '';
  createModalVisible.value = true;
}

async function confirmCreateDashboard() {
  if (!newDashForm.name.trim()) {
    Message.warning('请输入看板名称');
    return;
  }
  try {
    const created = await dmpApi.saveDashboard({
      name: newDashForm.name.trim(),
      folder: newDashForm.folder.trim() || '经营分析',
      description: newDashForm.description.trim(),
      status: 'DRAFT',
      layout: { cols: 12, rowHeight: 84, gap: 14 },
      widgets: [],
    });
    dashboards.value.unshift(created);
    activeDashboardId.value = created.id;
    pageMode.value = 'detail';
    editMode.value = true;
    dirty.value = false;
    createModalVisible.value = false;
    Message.success(`已新建看板「${created.name}」`);
  } catch (e: any) {
    Message.error(e?.message || '创建看板失败');
  }
}

async function cloneCurrent() {
  const dash = currentDashboard.value;
  if (!dash) return;
  try {
    const cloned = await dmpApi.cloneDashboard(dash.id);
    dashboards.value.unshift(cloned);
    activeDashboardId.value = cloned.id;
    pageMode.value = 'detail';
    editMode.value = true;
    dirty.value = false;
    await refreshAllWidgets();
    Message.success(`已克隆为「${cloned.name}」`);
  } catch (e: any) {
    Message.error(e?.message || '克隆失败');
  }
}

async function deleteCurrent() {
  const dash = currentDashboard.value;
  if (!dash) return;
  try {
    await dmpApi.deleteDashboard(dash.id);
    dashboards.value = dashboards.value.filter((d) => d.id !== dash.id);
    activeDashboardId.value = dashboards.value[0]?.id || '';
    editMode.value = false;
    dirty.value = false;
    pageMode.value = 'list';
    Message.success('已删除看板');
  } catch (e: any) {
    Message.error(e?.message || '删除失败');
  }
}

onMounted(() => {
  initWorkspace();
  document.addEventListener('fullscreenchange', onFullscreenChange);
  window.addEventListener('keydown', onKeyDown);
  window.addEventListener('resize', onWindowResize);
});

onBeforeUnmount(() => {
  abortController?.abort();
  if (autoRefreshTimer !== null) window.clearInterval(autoRefreshTimer);
  document.removeEventListener('fullscreenchange', onFullscreenChange);
  window.removeEventListener('keydown', onKeyDown);
  window.removeEventListener('resize', onWindowResize);
});
</script>

<style scoped>
.dashboard-workspace {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.dashboard-workspace.is-fullscreen-mode {
  position: fixed;
  inset: 0;
  z-index: 2000;
  padding: 16px 20px;
  overflow-y: auto;
  background: var(--dmp-bg, #f2f3f5);
}
.dashboard-workspace.is-standalone-h5 {
  max-width: 1400px;
  margin: 0 auto;
  padding-top: 8px;
}
.h5-share-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 10px 14px;
  position: sticky;
  top: 0;
  z-index: 30;
  backdrop-filter: blur(10px);
}
.h5-share-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex: 1;
}
.h5-share-meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
}
.h5-share-title {
  font-size: 14.5px;
  font-weight: 700;
  color: var(--dmp-text);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.h5-share-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  font-variant-numeric: tabular-nums;
}
.h5-share-actions {
  flex-shrink: 0;
}
.h5-share-footer {
  text-align: center;
  font-size: 11px;
  color: var(--dmp-text-secondary, #86909c);
  padding: 6px 0 12px;
  opacity: 0.78;
}
.dash-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 12px 16px;
}
.dash-toolbar-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.public-title {
  font-size: 15px;
  color: var(--dmp-text);
}
.fullscreen-clock {
  font-size: 12px;
  color: var(--dmp-text-secondary);
  font-variant-numeric: tabular-nums;
}
.dirty-badge {
  font-size: 11.5px;
  color: #ff7d00;
  font-weight: 600;
}
.dash-canvas-layout {
  display: flex;
  align-items: flex-start;
  gap: 12px;
}
.dash-canvas-main {
  flex: 1;
  min-width: 0;
}
.dash-side-palette {
  width: 252px;
  flex-shrink: 0;
  padding: 10px 12px;
  border-left: 3px solid #165dff;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.side-palette-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 600;
  color: var(--dmp-text);
}
.side-palette-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 440px;
  overflow-y: auto;
}
.dash-more-popover {
  width: 228px;
}
.dash-more-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text);
  margin-bottom: 8px;
}
.dash-more-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--dmp-text-secondary);
  margin-bottom: 8px;
}
.dash-more-actions {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.palette-tip {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  opacity: 0.85;
  line-height: 1.45;
}
.empty-canvas {
  padding: 48px 16px;
  text-align: center;
}
.dash-export-area {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.dash-export-area.is-tablet-sim {
  max-width: 820px;
  width: 100%;
  margin: 0 auto;
}
.dash-export-area.is-mobile-sim {
  width: 396px;
  max-width: 100%;
  margin: 6px auto 18px;
  padding: 12px 10px 18px;
  border-radius: 28px;
  border: 6px solid #1d2129;
  background: var(--dmp-bg, #f2f3f5);
  box-shadow: 0 18px 42px rgba(15, 23, 42, 0.22);
}
.mobile-sim-statusbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 2px 10px 6px;
  font-size: 11px;
  font-weight: 600;
  color: var(--dmp-text-secondary, #4e5969);
}
.mobile-sim-notch {
  width: 72px;
  height: 14px;
  border-radius: 999px;
  background: #1d2129;
}
@media (max-width: 768px) {
  .dash-toolbar {
    padding: 10px 12px;
    gap: 8px;
  }
  .dash-toolbar-left {
    width: 100%;
  }
  .dash-toolbar-left :deep(.arco-select) {
    flex: 1;
    width: 100% !important;
  }
  .palette-label {
    min-width: auto;
    width: 100%;
  }
  .dashboard-workspace :deep(.widget-latency) {
    display: none;
  }
}

/* ===== 主题：极简白（适合打印与汇报） ===== */
.dashboard-workspace.theme-minimal {
  --dmp-bg: #ffffff;
  --dmp-surface: #ffffff;
  --dmp-surface-subtle: #f7f8fa;
  --dmp-border: #eef0f4;
  background: #ffffff;
  padding: 12px;
  border-radius: 12px;
}
.dashboard-workspace.theme-minimal :deep(.dmp-card) {
  background: #ffffff;
  border: 1px solid #eef0f4;
  box-shadow: none;
}

/* ===== 主题：深空大屏（Dark Tech Big Screen） ===== */
.dashboard-workspace.theme-dark-screen {
  --dmp-bg: #070c18;
  --dmp-surface: rgba(15, 23, 42, 0.88);
  --dmp-surface-subtle: rgba(30, 41, 59, 0.72);
  --dmp-text: #f1f5f9;
  --dmp-text-secondary: #94a3b8;
  --dmp-border: rgba(56, 189, 248, 0.22);
  background: radial-gradient(circle at 20% 0%, #172549 0%, #0b1224 55%, #070c18 100%);
  padding: 14px;
  border-radius: 12px;
  color: #f1f5f9;
}
.dashboard-workspace.theme-dark-screen.is-fullscreen-mode {
  border-radius: 0;
  padding: 16px 20px;
}
.dashboard-workspace.theme-dark-screen :deep(.dmp-card) {
  background: rgba(15, 23, 42, 0.86);
  border: 1px solid rgba(56, 189, 248, 0.22);
  box-shadow: 0 8px 24px rgba(2, 6, 23, 0.45), inset 0 1px 0 rgba(56, 189, 248, 0.14);
  color: #f1f5f9;
}
.dashboard-workspace.theme-dark-screen :deep(.dashboard-canvas.is-edit-mode) {
  background-color: rgba(15, 23, 42, 0.45);
  background-image: radial-gradient(rgba(56, 189, 248, 0.24) 1px, transparent 1px);
  border-color: rgba(56, 189, 248, 0.4);
}
.dashboard-workspace.theme-dark-screen :deep(.arco-select-view-single),
.dashboard-workspace.theme-dark-screen :deep(.arco-select-view-multiple),
.dashboard-workspace.theme-dark-screen :deep(.arco-picker),
.dashboard-workspace.theme-dark-screen :deep(.arco-input-wrapper) {
  background: rgba(30, 41, 59, 0.85);
  border-color: rgba(148, 163, 184, 0.28);
  color: #f1f5f9;
}
.dashboard-workspace.theme-dark-screen :deep(.arco-select-view-value),
.dashboard-workspace.theme-dark-screen :deep(.arco-picker-input input),
.dashboard-workspace.theme-dark-screen :deep(.arco-input) {
  color: #f1f5f9;
}
.dashboard-workspace.theme-dark-screen :deep(.arco-btn-secondary),
.dashboard-workspace.theme-dark-screen :deep(.arco-btn-outline) {
  background: rgba(30, 41, 59, 0.72);
  border-color: rgba(56, 189, 248, 0.32);
  color: #e2e8f0;
}
.dashboard-workspace.theme-dark-screen :deep(.arco-btn-text) {
  color: #93c5fd;
}
.dashboard-workspace.theme-dark-screen :deep(.tab-pill),
.dashboard-workspace.theme-dark-screen :deep(.fw-pill) {
  background: rgba(30, 41, 59, 0.78);
  border-color: rgba(148, 163, 184, 0.24);
  color: #cbd5e1;
}
.dashboard-workspace.theme-dark-screen :deep(.tab-pill.is-active),
.dashboard-workspace.theme-dark-screen :deep(.fw-pill.is-active) {
  background: rgba(56, 189, 248, 0.2);
  border-color: #38bdf8;
  color: #7dd3fc;
}
.dashboard-workspace.theme-dark-screen :deep(table) {
  color: #e2e8f0;
}
.dashboard-workspace.theme-dark-screen :deep(th) {
  background: rgba(30, 41, 59, 0.92) !important;
  color: #e2e8f0 !important;
  border-color: rgba(148, 163, 184, 0.22) !important;
}
.dashboard-workspace.theme-dark-screen :deep(td) {
  border-color: rgba(148, 163, 184, 0.16) !important;
}
/* ===== 看板列表目录页 ===== */
.dash-list-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  padding: 14px 16px;
}
.dash-list-header-left {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.dash-list-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--dmp-text);
}
.dash-list-stats {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.dash-folder-bar {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}
.dash-folder-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 11px;
  border-radius: 999px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
  color: var(--dmp-text-secondary);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.14s ease;
}
.dash-folder-pill span {
  font-size: 11px;
  opacity: 0.75;
}
.dash-folder-pill:hover {
  border-color: var(--dmp-accent, #2563eb);
  color: var(--dmp-text);
}
.dash-folder-pill.active {
  background: var(--dmp-accent-soft, rgba(37, 99, 235, 0.1));
  border-color: var(--dmp-accent, #2563eb);
  color: var(--dmp-accent, #2563eb);
  font-weight: 600;
}
.dash-list-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(310px, 1fr));
  gap: 12px;
}
.dash-item-card {
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
  cursor: pointer;
  transition: border-color 0.15s ease, box-shadow 0.15s ease, transform 0.15s ease;
}
.dash-item-card:hover {
  border-color: var(--dmp-accent, #2563eb);
  box-shadow: 0 4px 14px rgba(15, 23, 42, 0.06);
  transform: translateY(-1px);
}
.dash-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}
.dash-card-title-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.dash-card-name {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dash-card-desc {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  line-height: 1.5;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 36px;
}
.dash-card-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.dash-meta-chip {
  padding: 2px 7px;
  border-radius: 4px;
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
}
.dash-meta-time {
  margin-left: auto;
  font-variant-numeric: tabular-nums;
}
.dash-card-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  padding-top: 8px;
  border-top: 1px solid var(--dmp-border);
}
.dash-list-table-card {
  padding: 10px 12px;
}
.dash-table-link {
  color: var(--dmp-text);
  font-weight: 600;
  cursor: pointer;
}
.dash-table-link:hover {
  color: var(--dmp-accent, #2563eb);
}
.dash-table-muted {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
</style>
