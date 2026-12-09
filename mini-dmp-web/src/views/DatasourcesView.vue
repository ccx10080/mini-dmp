<template>
  <div>
    <!-- 顶部健康概览条 -->
    <a-row :gutter="14" style="margin-bottom: 16px">
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">已纳管数据源</div>
            <div class="dmp-kpi-value">{{ items.length }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(22, 93, 255, 0.1); color: #165dff">
            <icon-storage />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">连接健康</div>
            <div class="dmp-kpi-value" style="color: #00b42a">{{ healthyCount }}</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(0, 180, 42, 0.1); color: #00b42a">
            <icon-check-circle />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">异常 / 待检测</div>
            <div class="dmp-kpi-value" :style="{ color: failedCount > 0 ? '#f53f3f' : 'var(--dmp-text)' }">
              {{ failedCount }} / {{ items.length - healthyCount - failedCount }}
            </div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(255, 125, 0, 0.1); color: #ff7d00">
            <icon-exclamation-circle />
          </div>
        </div>
      </a-col>
      <a-col :span="6">
        <div class="dmp-kpi-card">
          <div>
            <div class="dmp-kpi-label">覆盖引擎类型</div>
            <div class="dmp-kpi-value">{{ engineTypeCount }} 种</div>
          </div>
          <div class="dmp-kpi-icon" style="background: rgba(114, 46, 209, 0.1); color: #722ed1">
            <icon-apps />
          </div>
        </div>
      </a-col>
    </a-row>

    <!-- 主列表卡片 -->
    <div class="dmp-card">
      <div class="dmp-page-header" style="margin-bottom: 14px; flex-wrap: wrap; gap: 10px">
        <a-space wrap>
          <a-input-search
            v-model="keyword"
            size="small"
            placeholder="搜索编码、名称、连接地址..."
            style="width: 220px"
            allow-clear
          />
          <a-select v-model="categoryFilter" size="small" placeholder="全部分类" allow-clear style="width: 136px">
            <a-option value="rdbms">关系型数据库</a-option>
            <a-option value="olap">分析型数仓</a-option>
            <a-option value="infra">缓存 / MQ / S3</a-option>
          </a-select>
          <a-select v-model="engineFilter" size="small" placeholder="全部引擎" allow-clear style="width: 135px">
            <a-option v-for="e in ENGINE_PRESETS" :key="e.value" :value="e.value">{{ e.label }}</a-option>
          </a-select>
          <a-select v-model="envFilter" size="small" placeholder="全部环境" allow-clear style="width: 108px">
            <a-option value="prod">PROD</a-option>
            <a-option value="test">TEST</a-option>
            <a-option value="dev">DEV</a-option>
          </a-select>
          <a-button size="small" :loading="probingAll" @click="probeAll">一键全部探活</a-button>
          <a-button size="small" @click="openPoolDrawer">连接池监控</a-button>
          <a-button size="small" @click="openDriverDrawer">驱动插件</a-button>
          <a-button size="small" @click="loadList">刷新</a-button>
        </a-space>
        <a-button type="primary" size="small" @click="openModal()">
          <template #icon><icon-plus /></template>
          新增数据源
        </a-button>
      </div>

      <a-table
        :data="filteredItems"
        :loading="loading"
        :pagination="{ pageSize: 10 }"
        size="small"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="数据源" :width="215">
            <template #cell="{ record }">
              <div style="display: flex; align-items: center; gap: 6px">
                <span
                  style="font-weight: 600"
                  :style="{ color: record.status === 'disabled' ? 'var(--dmp-text-muted)' : 'var(--dmp-text)' }"
                >
                  {{ record.name }}
                </span>
                <a-tag v-if="record.status === 'disabled'" color="gray" size="small">已停用</a-tag>
              </div>
              <div style="font-size: 11.5px; color: var(--dmp-text-secondary)">
                <code>{{ record.code }}</code>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="引擎类型" :width="130">
            <template #cell="{ record }">
              <a-tag :color="engineColor(record.engine_type)" bordered size="small">
                {{ engineLabel(record.engine_type) }}
              </a-tag>
            </template>
          </a-table-column>

          <a-table-column title="连接地址 / Endpoint" :ellipsis="true" :tooltip="true">
            <template #cell="{ record }">
              <div class="url-cell">
                <code class="url-code">{{ record.connection_cfg?.jdbcUrl || '-' }}</code>
                <a-tooltip content="复制连接地址">
                  <a-button size="mini" type="text" @click="copyUrl(record.connection_cfg?.jdbcUrl)">复制</a-button>
                </a-tooltip>
              </div>
            </template>
          </a-table-column>

          <a-table-column title="连通状态" :width="145">
            <template #cell="{ record }">
              <a-tag v-if="record.status === 'disabled'" color="gray" size="small" bordered>已停用 · 暂停巡检</a-tag>
              <a-tag v-else-if="healthMap[record.code]?.testing" color="arcoblue" size="small" bordered>探活中...</a-tag>
              <a-tag v-else-if="healthMap[record.code]?.status === 'ok'" color="green" size="small" bordered>
                连通 · {{ healthMap[record.code].latencyMs }}ms
              </a-tag>
              <a-tooltip v-else-if="healthMap[record.code]?.status === 'fail'" :content="healthMap[record.code].message">
                <a-tag color="red" size="small" bordered>连接异常</a-tag>
              </a-tooltip>
              <a-tag v-else color="gray" size="small" bordered>未检测</a-tag>
            </template>
          </a-table-column>

          <a-table-column title="环境 / 读写权限" :width="150">
            <template #cell="{ record }">
              <a-space size="mini" wrap>
                <a-tag :color="envColor(record.env)" size="small" bordered>
                  {{ String(record.env || 'prod').toUpperCase() }}
                </a-tag>
                <a-tag :color="record.access_mode === 'READ_ONLY' ? 'orange' : 'cyan'" size="small" bordered>
                  {{ record.access_mode === 'READ_ONLY' ? '只读源库' : '读写' }}
                </a-tag>
              </a-space>
            </template>
          </a-table-column>

          <a-table-column title="操作" :width="240">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button
                  size="mini"
                  :disabled="record.status === 'disabled'"
                  :loading="healthMap[record.code]?.testing"
                  @click="testConn(record.code)"
                >
                  探活
                </a-button>
                <a-button
                  v-if="!isInfraEngine(record.engine_type)"
                  size="mini"
                  type="outline"
                  @click="openBrowserDrawer(record)"
                >
                  库表
                </a-button>
                <a-button
                  v-else
                  size="mini"
                  type="outline"
                  @click="openInfraBrowser(record)"
                >
                  结构浏览
                </a-button>
                <a-button size="mini" @click="openSqlDrawer(record)">
                  {{ isInfraEngine(record.engine_type) ? '诊断' : 'SQL' }}
                </a-button>
                <a-dropdown trigger="click">
                  <a-button size="mini">更多 ▾</a-button>
                  <template #content>
                    <a-doption @click="openModal(record)">编辑配置</a-doption>
                    <a-doption @click="cloneDatasource(record)">克隆数据源</a-doption>
                    <a-doption @click="openHealthHistory(record)">巡检历史</a-doption>
                    <a-doption @click="openRefsModal(record)">下游引用</a-doption>
                    <a-doption v-if="!isInfraEngine(record.engine_type)" @click="evictPoolByCode(record.code)">
                      重置连接池
                    </a-doption>
                    <a-doption
                      v-if="record.code !== 'ds_local_duckdb'"
                      @click="toggleDsStatus(record)"
                    >
                      {{ record.status === 'disabled' ? '重新启用' : '停用（暂停巡检）' }}
                    </a-doption>
                    <a-doption
                      v-if="record.code !== 'ds_local_duckdb'"
                      style="color: #f53f3f"
                      @click="confirmRemoveDs(record)"
                    >
                      删除数据源
                    </a-doption>
                  </template>
                </a-dropdown>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 新增 / 编辑数据源弹窗（左右分栏工作台：左侧引擎目录 + 右侧分区卡片表单 + 底部吸底操作栏） -->
    <a-modal
      v-model:visible="modalVisible"
      :title="isEdit ? `编辑数据源 · ${dsForm.code}` : '新增数据源'"
      :width="880"
      :footer="false"
      :body-style="{ padding: '0' }"
    >
      <div class="ds-modal-shell">
        <!-- 左侧：引擎类型快捷切换栏 -->
        <div class="ds-modal-aside">
          <div class="ds-aside-header">选择引擎类型</div>
          <div class="ds-aside-scroll">
            <div v-for="grp in ENGINE_GROUPS" :key="grp.key" class="ds-aside-group">
              <div class="ds-aside-group-title">{{ grp.title }}</div>
              <div
                v-for="eng in grp.items"
                :key="eng.value"
                class="ds-engine-item"
                :class="{ selected: dsForm.engineType === eng.value }"
                @click="selectEngine(eng.value)"
              >
                <span class="ds-engine-dot" :style="{ background: engineDotColor(eng.value) }" />
                <div class="ds-engine-meta">
                  <div class="ds-engine-name">{{ eng.label }}</div>
                  <div class="ds-engine-hint">{{ eng.hint }}</div>
                </div>
                <span v-if="dsForm.engineType === eng.value" class="ds-engine-check">✓</span>
              </div>
            </div>
          </div>
        </div>

        <!-- 右侧：分区表单区 -->
        <div class="ds-modal-main">
          <div class="ds-modal-body">
            <a-form :model="dsForm" layout="vertical" size="small">
              <!-- 分区 1：基础信息 -->
              <div class="ds-form-section">
                <div class="ds-sec-head">
                  <span class="ds-sec-title">基础信息</span>
                  <a-tag :color="engineColor(dsForm.engineType)" size="small" bordered>{{ currentPreset.label }}</a-tag>
                </div>
                <a-row :gutter="14">
                  <a-col :span="12">
                    <a-form-item label="数据源编码" required>
                      <a-input v-model="dsForm.code" :disabled="isEdit" :placeholder="`如 ds_${dsForm.engineType}_01`" />
                    </a-form-item>
                  </a-col>
                  <a-col :span="12">
                    <a-form-item label="数据源名称" required>
                      <a-input v-model="dsForm.name" :placeholder="`如 生产 ${currentPreset.label} 集群`" />
                    </a-form-item>
                  </a-col>
                </a-row>
                <a-row :gutter="14">
                  <a-col :span="8">
                    <a-form-item label="所属环境">
                      <a-select v-model="dsForm.env">
                        <a-option value="prod">PROD · 生产环境</a-option>
                        <a-option value="test">TEST · 测试环境</a-option>
                        <a-option value="dev">DEV · 开发环境</a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                  <a-col :span="8">
                    <a-form-item label="读写角色（防误写）">
                      <a-select v-model="dsForm.accessMode">
                        <a-option value="READ_WRITE">读写（READ_WRITE）</a-option>
                        <a-option value="READ_ONLY">只读源库（READ_ONLY）</a-option>
                      </a-select>
                    </a-form-item>
                  </a-col>
                  <a-col :span="8">
                    <a-form-item label="负责人">
                      <a-input v-model="dsForm.owner" placeholder="admin" />
                    </a-form-item>
                  </a-col>
                </a-row>
              </div>

              <!-- 分区 2：连接与认证 -->
              <div class="ds-form-section">
                <div class="ds-sec-head">
                  <span class="ds-sec-title">连接与认证</span>
                  <a-radio-group v-model="connInputMode" type="button" size="mini">
                    <a-radio value="wizard" :disabled="dsForm.engineType === 'duckdb' || dsForm.engineType === 'h2'">
                      向导模式
                    </a-radio>
                    <a-radio value="raw">高级 URI</a-radio>
                  </a-radio-group>
                </div>

                <template v-if="connInputMode === 'wizard' && dsForm.engineType !== 'duckdb' && dsForm.engineType !== 'h2'">
                  <a-row v-if="dsForm.engineType === 'kafka'" :gutter="14">
                    <a-col :span="15">
                      <a-form-item label="Bootstrap Servers（逗号分隔）" required>
                        <a-input v-model="wizard.host" placeholder="127.0.0.1:9092,127.0.0.2:9092" @input="syncWizardToUrl" />
                      </a-form-item>
                    </a-col>
                    <a-col :span="9">
                      <a-form-item label="默认 Topic（可选）">
                        <a-input v-model="wizard.database" placeholder="ods_trade_events" @input="syncWizardToUrl" />
                      </a-form-item>
                    </a-col>
                  </a-row>

                  <a-row v-else-if="dsForm.engineType === 's3'" :gutter="14">
                    <a-col :span="15">
                      <a-form-item label="Endpoint 地址（如 127.0.0.1:9000）" required>
                        <a-input v-model="wizard.host" placeholder="127.0.0.1:9000" @input="syncWizardToUrl" />
                      </a-form-item>
                    </a-col>
                    <a-col :span="9">
                      <a-form-item label="Bucket 桶名称" required>
                        <a-input v-model="wizard.database" placeholder="dmp-datalake" @input="syncWizardToUrl" />
                      </a-form-item>
                    </a-col>
                  </a-row>

                  <a-row v-else :gutter="14">
                    <a-col :span="11">
                      <a-form-item label="主机地址 (Host)" required>
                        <a-input v-model="wizard.host" placeholder="127.0.0.1" @input="syncWizardToUrl" />
                      </a-form-item>
                    </a-col>
                    <a-col :span="5">
                      <a-form-item :label="dsForm.engineType === 'doris' || dsForm.engineType === 'starrocks' ? 'FE 端口' : '端口'" required>
                        <a-input v-model="wizard.port" :placeholder="currentPreset.defaultPort" @input="syncWizardToUrl" />
                      </a-form-item>
                    </a-col>
                    <a-col :span="8">
                      <a-form-item :label="wizardDbLabel" required>
                        <a-input v-model="wizard.database" :placeholder="wizardDbPlaceholder" @input="syncWizardToUrl" />
                      </a-form-item>
                    </a-col>
                  </a-row>

                  <div class="ds-url-preview">
                    <span class="ds-url-preview-label">URI 预览</span>
                    <code class="ds-url-preview-code" :title="dsForm.jdbcUrl">{{ dsForm.jdbcUrl || '-' }}</code>
                    <a-button size="mini" type="text" @click="copyUrl(dsForm.jdbcUrl)">复制</a-button>
                  </div>
                </template>

                <template v-else>
                  <a-form-item label="连接地址 (JDBC URL / Endpoint URI)" required>
                    <a-input
                      v-model="dsForm.jdbcUrl"
                      :placeholder="currentPreset.placeholder"
                      style="font-family: ui-monospace, monospace"
                    />
                  </a-form-item>
                </template>

                <a-row :gutter="14" style="margin-top: 4px">
                  <a-col :span="12">
                    <a-form-item :label="usernameLabel">
                      <a-input v-model="dsForm.username" :placeholder="usernamePlaceholder" />
                    </a-form-item>
                  </a-col>
                  <a-col :span="12">
                    <a-form-item :label="passwordLabel">
                      <a-input-password v-model="dsForm.password" :placeholder="isEdit ? '留空保持原加密密钥' : '输入密码 / Secret Key'" />
                    </a-form-item>
                  </a-col>
                </a-row>
              </div>

              <!-- 分区 3：高级连接参数 KV -->
              <div v-if="!isInfraEngine(dsForm.engineType) && dsForm.engineType !== 'duckdb'" class="ds-form-section">
                <div class="ds-sec-head">
                  <span class="ds-sec-title">高级连接参数 (KV)</span>
                  <a-space size="mini">
                    <a-tag size="small" checkable @click="addPresetParam('connectTimeout', '5000')">+ 超时5s</a-tag>
                    <a-tag size="small" checkable @click="addPresetParam('useSSL', 'false')">+ 关闭SSL</a-tag>
                    <a-button size="mini" type="outline" @click="addExtraParam">+ 自定义</a-button>
                  </a-space>
                </div>
                <div v-if="!extraParams.length" style="font-size: 12px; color: var(--dmp-text-muted)">
                  暂无额外参数，点击上方快捷标签或「+ 自定义」即可自动拼接至 JDBC URL。
                </div>
                <div v-for="(kv, idx) in extraParams" :key="idx" style="display: flex; gap: 8px; margin-bottom: 6px">
                  <a-input v-model="kv.key" size="mini" placeholder="参数名（如 connectTimeout）" style="flex: 1" @input="applyExtraParamsToUrl" />
                  <a-input v-model="kv.value" size="mini" placeholder="参数值（如 5000）" style="flex: 1" @input="applyExtraParamsToUrl" />
                  <a-button size="mini" type="text" status="danger" @click="removeExtraParam(idx)">移除</a-button>
                </div>
              </div>
            </a-form>
          </div>

          <!-- 底部吸底操作栏（测试状态内联展示） -->
          <div class="ds-modal-footer">
            <div style="display: flex; align-items: center; gap: 10px; min-width: 0">
              <a-button size="small" type="outline" :loading="preTesting" @click="testBeforeSave">
                <template #icon><icon-thunderbolt /></template>
                测试连接
              </a-button>
              <a-tag v-if="preTestResult?.success" color="green" size="small" bordered>
                ✓ 连接通过 · {{ preTestResult.latencyMs }} ms
              </a-tag>
              <a-tooltip v-else-if="preTestResult && !preTestResult.success" :content="preTestResult.message">
                <a-tag color="red" size="small" bordered style="max-width: 240px; overflow: hidden; text-overflow: ellipsis">
                  ✕ {{ preTestResult.message }}
                </a-tag>
              </a-tooltip>
            </div>
            <a-space>
              <a-button size="small" @click="modalVisible = false">取消</a-button>
              <a-button type="primary" size="small" :loading="saving" @click="submitSave">
                {{ isEdit ? '保存修改' : '确认创建' }}
              </a-button>
            </a-space>
          </div>
        </div>
      </div>
    </a-modal>

    <!-- 库表浏览器抽屉（Schema Explorer + 一键元数据扫描） -->
    <a-drawer
      v-model:visible="browserVisible"
      :title="`库表浏览与元数据扫描 · ${browserDs?.name || ''} (${browserDs?.code || ''})`"
      :width="780"
      :footer="false"
    >
      <div class="browser-toolbar">
        <a-input-search v-model="tableKeyword" size="small" placeholder="筛选物理表名..." style="width: 240px" allow-clear />
        <a-space>
          <a-button size="small" :loading="browserLoading" @click="loadBrowserTables">刷新表列表</a-button>
          <a-button type="primary" size="small" :loading="scanningMeta" @click="scanMetaIntoCatalog">
            扫描元数据入资产目录
          </a-button>
        </a-space>
      </div>

      <div class="browser-split">
        <div class="browser-left">
          <div class="browser-col-head">物理表 ({{ filteredBrowserTables.length }})</div>
          <a-spin :loading="browserLoading" style="width: 100%">
            <div class="table-list">
              <div
                v-for="tb in filteredBrowserTables"
                :key="tb"
                class="table-item"
                :class="{ active: selectedBrowserTable === tb }"
                @click="selectBrowserTable(tb)"
              >
                <span class="tb-name" :title="tb">{{ tb }}</span>
              </div>
              <a-empty v-if="!browserLoading && !filteredBrowserTables.length" description="未探测到物理表" />
            </div>
          </a-spin>
        </div>

        <div class="browser-right">
          <div class="browser-col-head" style="display: flex; justify-content: space-between; align-items: center">
            <span>字段结构 {{ selectedBrowserTable ? `· ${selectedBrowserTable}` : '' }}</span>
            <a-button
              v-if="selectedBrowserTable"
              size="mini"
              type="outline"
              @click="jumpToSqlForTable(selectedBrowserTable)"
            >
              SQL 抽样查询
            </a-button>
          </div>
          <a-table
            :data="browserColumns"
            :loading="colLoading"
            :pagination="false"
            size="small"
            :bordered="{ wrapper: true, cell: false }"
          >
            <template #columns>
              <a-table-column title="字段名">
                <template #cell="{ record }">
                  <code style="font-size: 12.5px">{{ record.column_name || record.COLUMN_NAME || record.columnName || '-' }}</code>
                </template>
              </a-table-column>
              <a-table-column title="数据类型" :width="150">
                <template #cell="{ record }">
                  <a-tag size="small" color="arcoblue" bordered>
                    {{ record.data_type || record.DATA_TYPE || record.dataType || record.typeName || '-' }}
                  </a-tag>
                </template>
              </a-table-column>
              <a-table-column title="可空" :width="70">
                <template #cell="{ record }">
                  {{ record.is_nullable ?? record.IS_NULLABLE ?? (record.nullable === false ? 'NO' : 'YES') }}
                </template>
              </a-table-column>
            </template>
          </a-table>
        </div>
      </div>
    </a-drawer>

    <!-- 非 SQL 结构浏览器抽屉（ES / Kafka / Redis / S3 对称浏览体验） -->
    <a-drawer
      v-model:visible="infraBrowserVisible"
      :title="infraBrowserTitle"
      :width="860"
      :footer="false"
    >
      <div class="browser-toolbar">
        <a-space size="small">
          <a-input-search
            v-model="infraFilter"
            size="small"
            :placeholder="infraFilterPlaceholder"
            style="width: 280px"
            allow-clear
            @search="onInfraFilterSearch"
            @press-enter="onInfraFilterSearch"
          />
          <a-button size="small" :loading="infraListLoading" @click="loadInfraItems">
            {{ infraEngineType === 'redis' || infraEngineType === 's3' ? '按条件检索' : '刷新列表' }}
          </a-button>
        </a-space>
        <a-button size="small" type="outline" @click="jumpToInfraDiag">
          进入诊断台
        </a-button>
      </div>

      <div class="browser-split">
        <div class="browser-left" style="width: 270px">
          <div class="browser-col-head">
            {{ infraLeftTitle }} ({{ filteredInfraItems.length }})
          </div>
          <a-spin :loading="infraListLoading" style="width: 100%">
            <div class="table-list">
              <div
                v-for="item in filteredInfraItems"
                :key="infraItemKey(item)"
                class="table-item"
                :class="{ active: selectedInfraKey === infraItemKey(item) }"
                @click="selectInfraItem(item)"
              >
                <div style="display: flex; align-items: center; justify-content: space-between; gap: 6px">
                  <span class="tb-name" :title="infraItemKey(item)">{{ infraItemKey(item) }}</span>
                  <a-tag v-if="infraEngineType === 'es'" :color="item.health === 'green' ? 'green' : item.health === 'yellow' ? 'orange' : 'red'" size="small">
                    {{ item.docs_count ?? 0 }}
                  </a-tag>
                  <a-tag v-else-if="infraEngineType === 'kafka'" color="arcoblue" size="small">
                    {{ item.partitions ?? 0 }}P
                  </a-tag>
                  <a-tag v-else-if="infraEngineType === 'redis'" color="magenta" size="small">
                    {{ item.type || 'key' }}
                  </a-tag>
                  <a-tag v-else-if="infraEngineType === 's3'" :color="item.format === 'parquet' ? 'purple' : item.format === 'csv' ? 'green' : 'gray'" size="small">
                    {{ item.format || 'file' }}
                  </a-tag>
                </div>
                <div style="font-size: 11px; color: var(--dmp-text-muted); margin-top: 2px">
                  <template v-if="infraEngineType === 'es'">大小 {{ item.store_size || '-' }} · 主分片 {{ item.pri ?? '-' }}</template>
                  <template v-else-if="infraEngineType === 'kafka'">{{ item.internal ? '内部 Topic' : '业务 Topic' }}</template>
                  <template v-else-if="infraEngineType === 'redis'">TTL: {{ Number(item.ttl) < 0 ? '永不过期' : `${item.ttl}s` }}</template>
                  <template v-else-if="infraEngineType === 's3'">{{ item.size_human || '-' }}</template>
                </div>
              </div>
              <a-empty v-if="!infraListLoading && !filteredInfraItems.length" :description="infraEmptyHint" />
            </div>
          </a-spin>
        </div>

        <div class="browser-right" style="padding: 0 12px 12px">
          <!-- ES & Kafka: 双 Tab（结构/分区 + 抽样数据） -->
          <template v-if="infraEngineType === 'es' || infraEngineType === 'kafka'">
            <a-tabs v-model:active-key="infraRightTab" size="small" @change="onInfraTabChange">
              <a-tab-pane key="schema" :title="infraEngineType === 'es' ? 'Mapping 字段结构' : '分区与 Offset 分布'">
                <a-table
                  v-if="infraEngineType === 'es'"
                  :data="infraDetailRows"
                  :loading="infraDetailLoading"
                  :pagination="{ pageSize: 12 }"
                  size="small"
                  :bordered="{ wrapper: true, cell: false }"
                >
                  <template #columns>
                    <a-table-column title="字段路径 (Field)" data-index="field" />
                    <a-table-column title="类型 (Type)" :width="120">
                      <template #cell="{ record }">
                        <a-tag size="small" color="cyan" bordered>{{ record.type }}</a-tag>
                      </template>
                    </a-table-column>
                    <a-table-column title="属性 / 子字段" data-index="extra" ellipsis tooltip />
                  </template>
                </a-table>
                <a-table
                  v-else
                  :data="infraDetailRows"
                  :loading="infraDetailLoading"
                  :pagination="false"
                  size="small"
                  :bordered="{ wrapper: true, cell: false }"
                >
                  <template #columns>
                    <a-table-column title="分区" data-index="partition" :width="65" />
                    <a-table-column title="Leader" data-index="leader" :width="145" />
                    <a-table-column title="副本/ISR" :width="85">
                      <template #cell="{ record }">{{ record.replicas }} / {{ record.isr }}</template>
                    </a-table-column>
                    <a-table-column title="Earliest" data-index="earliest_offset" :width="95" />
                    <a-table-column title="Latest" data-index="latest_offset" :width="95" />
                    <a-table-column title="估算消息数" data-index="message_count" :width="105" />
                  </template>
                </a-table>
              </a-tab-pane>
              <a-tab-pane key="sample" :title="infraEngineType === 'es' ? '文档抽样 (20条)' : '最新消息抽样 (20条)'">
                <div style="margin-bottom: 8px; display: flex; justify-content: space-between; align-items: center">
                  <span style="font-size: 12px; color: var(--dmp-text-secondary)">
                    {{ selectedInfraKey ? `当前对象：${selectedInfraKey}` : '请先在左侧选择对象' }}
                  </span>
                  <a-button size="mini" :loading="infraSampleLoading" :disabled="!selectedInfraKey" @click="loadInfraSample">
                    重新抽样
                  </a-button>
                </div>
                <a-table
                  :data="infraSampleRows"
                  :columns="infraSampleCols"
                  :loading="infraSampleLoading"
                  :pagination="{ pageSize: 8 }"
                  size="small"
                  :bordered="{ wrapper: true, cell: false }"
                  :scroll="{ x: 'max-content' }"
                />
              </a-tab-pane>
            </a-tabs>
          </template>

          <!-- Redis: Key 详情与值预览 -->
          <template v-else-if="infraEngineType === 'redis'">
            <div class="browser-col-head" style="margin: 0 -12px 10px; display: flex; justify-content: space-between; align-items: center">
              <span>Key 值预览 {{ selectedInfraKey ? `· ${selectedInfraKey}` : '' }}</span>
              <a-space v-if="selectedInfraItem" size="mini">
                <a-tag size="small" color="magenta" bordered>{{ selectedInfraItem.type }}</a-tag>
                <a-tag size="small" color="gray" bordered>
                  TTL: {{ Number(selectedInfraItem.ttl) < 0 ? '永不过期' : `${selectedInfraItem.ttl}s` }}
                </a-tag>
              </a-space>
            </div>
            <a-table
              :data="infraDetailRows"
              :loading="infraDetailLoading"
              :pagination="{ pageSize: 12 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="字段 / 索引 / 分值" data-index="field" :width="180" />
                <a-table-column title="值内容 (Value)" data-index="value" ellipsis tooltip />
              </template>
            </a-table>
          </template>

          <!-- S3 / MinIO / OSS: 对象元信息 + Parquet/CSV 数据预览 -->
          <template v-else-if="infraEngineType === 's3'">
            <div class="browser-col-head" style="margin: 0 -12px 10px; display: flex; justify-content: space-between; align-items: center">
              <span>对象文件预览 {{ selectedInfraKey ? `· ${selectedInfraKey}` : '' }}</span>
              <a-button v-if="selectedInfraItem?.s3_path" size="mini" type="text" @click="copyUrl(selectedInfraItem.s3_path)">
                复制 S3 路径
              </a-button>
            </div>
            <div v-if="selectedInfraItem" style="margin-bottom: 10px; font-size: 12px; color: var(--dmp-text-secondary); display: flex; gap: 14px; flex-wrap: wrap">
              <span>路径：<code>{{ selectedInfraItem.s3_path }}</code></span>
              <span>大小：{{ selectedInfraItem.size_human }}</span>
              <span>更新时间：{{ selectedInfraItem.last_modified }}</span>
            </div>
            <a-alert v-if="selectedInfraItem && !['parquet', 'csv'].includes(selectedInfraItem.format)" type="info" style="margin-bottom: 10px">
              当前文件格式为 <code>{{ selectedInfraItem.format }}</code>，结构化数据预览目前支持 Parquet 与 CSV 文件。
            </a-alert>
            <a-table
              v-else
              :data="infraSampleRows"
              :columns="infraSampleCols"
              :loading="infraSampleLoading"
              :pagination="{ pageSize: 10 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
              :scroll="{ x: 'max-content' }"
            />
          </template>
        </div>
      </div>
    </a-drawer>

    <!-- 只读 SQL / 命令诊断抽屉 -->
    <a-drawer
      v-model:visible="sqlDrawerVisible"
      :title="`${isInfraEngine(activeEngine) ? '连接与命令诊断' : '只读 SQL 调试'} · ${activeCode}`"
      :width="720"
      :footer="false"
    >
      <a-space direction="vertical" fill size="medium">
        <div style="display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap">
          <a-space size="mini" wrap>
            <template v-if="activeEngine === 'redis'">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">只读命令：</span>
              <a-tag v-for="cmd in ['PING', 'DBSIZE', 'INFO', 'KEYS *']" :key="cmd" size="small" color="arcoblue" style="cursor: pointer" @click="debugSql = cmd">{{ cmd }}</a-tag>
            </template>
            <template v-else-if="activeEngine === 'kafka'">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">Kafka 快捷诊断：</span>
              <a-tag size="small" color="arcoblue" style="cursor: pointer" @click="debugSql = 'INSPECT_BROKERS'">节点探活</a-tag>
              <a-tag size="small" color="purple" style="cursor: pointer" @click="debugSql = 'LIST_TOPICS'">拉取 Topic</a-tag>
              <a-tag size="small" color="green" style="cursor: pointer" @click="debugSql = 'SAMPLE ods_events 20'">抽样消息</a-tag>
            </template>
            <template v-else-if="activeEngine === 's3'">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">S3 / Parquet 诊断：</span>
              <a-tag size="small" color="arcoblue" style="cursor: pointer" @click="debugSql = 'INSPECT_BUCKET'">端点探活</a-tag>
              <a-tag size="small" color="purple" style="cursor: pointer" @click="debugSql = 'PREVIEW_PARQUET s3://dmp-datalake/orders.parquet 20'">预览 Parquet</a-tag>
              <a-tag size="small" color="green" style="cursor: pointer" @click="debugSql = 'PREVIEW_CSV s3://dmp-datalake/orders.csv 20'">预览 CSV</a-tag>
            </template>
            <template v-else-if="activeEngine === 'elasticsearch' || activeEngine === 'es'">
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">Elasticsearch 快捷诊断：</span>
              <a-tag size="small" color="arcoblue" style="cursor: pointer" @click="debugSql = 'CLUSTER_HEALTH'">集群健康</a-tag>
              <a-tag size="small" color="purple" style="cursor: pointer" @click="debugSql = 'LIST_INDICES'">索引列表</a-tag>
              <a-tag size="small" color="green" style="cursor: pointer" @click="debugSql = 'SEARCH logs_index 20'">抽样文档</a-tag>
              <a-tag size="small" color="orange" style="cursor: pointer" @click="debugSql = 'COUNT logs_index'">文档总数</a-tag>
            </template>
            <template v-else>
              <span style="font-size: 12px; color: var(--dmp-text-secondary)">快捷表：</span>
              <a-tag
                v-for="tb in sqlQuickTables.slice(0, 5)"
                :key="tb"
                size="small"
                color="arcoblue"
                style="cursor: pointer"
                @click="debugSql = `SELECT * FROM ${tb} LIMIT 50`"
              >
                {{ tb }}
              </a-tag>
            </template>
          </a-space>
          <a-space>
            <a-button v-if="debugRows.length" size="small" @click="exportDebugCsv">导出 CSV</a-button>
            <a-button type="primary" size="small" :loading="querying" @click="runDebugSql">
              <template #icon><icon-play-arrow /></template>
              {{ isInfraEngine(activeEngine) ? '执行诊断' : '执行 SELECT' }}
            </a-button>
          </a-space>
        </div>
        <a-textarea
          v-model="debugSql"
          :auto-size="{ minRows: 3, maxRows: 8 }"
          :placeholder="activeEngine === 'redis' ? '输入只读 Redis 命令，如 PING / DBSIZE / KEYS * / GET mykey' : '输入只读 SELECT / SHOW 语句...'"
          style="font-family: ui-monospace, SFMono-Regular, Menlo, monospace"
        />
        <div v-if="debugRows.length" style="font-size: 12px; color: var(--dmp-text-secondary)">
          共返回 {{ debugRows.length }} 条记录
        </div>
        <a-table
          v-if="debugRows.length"
          :data="debugRows"
          :columns="debugCols"
          :pagination="{ pageSize: 10 }"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
          :scroll="{ x: 'max-content' }"
        />
      </a-space>
    </a-drawer>

    <!-- 下游引用关系弹窗 -->
    <a-modal v-model:visible="refsModalVisible" :title="`下游引用关系 · ${refsTargetCode}`" :width="620" :footer="false">
      <a-alert v-if="refsItems.length" type="warning" style="margin-bottom: 12px">
        该数据源被 {{ refsItems.length }} 个任务引用，删除操作将被自动阻断，需先解绑以下任务。
      </a-alert>
      <a-alert v-else type="success" style="margin-bottom: 12px">
        当前无下游同步、CDC、Kafka 流或对账规则引用，可安全删除。
      </a-alert>
      <a-table :data="refsItems" :loading="refsLoading" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="所属模块" data-index="module" :width="110" />
          <a-table-column title="任务编码" data-index="refCode" />
          <a-table-column title="任务名称" data-index="refName" />
          <a-table-column title="角色" data-index="role" :width="90" />
        </template>
      </a-table>
    </a-modal>

    <!-- 健康巡检历史抽屉 -->
    <a-drawer v-model:visible="healthDrawerVisible" :title="`健康巡检历史 · ${healthTargetCode}`" :width="680" :footer="false">
      <div style="margin-bottom: 10px; display: flex; justify-content: space-between; align-items: center">
        <span style="font-size: 12px; color: var(--dmp-text-secondary)">
          后台每 5 分钟自动巡检，连续失败 2 次将自动触发飞书/钉钉断连告警
        </span>
        <a-button size="mini" type="primary" :loading="healthMap[healthTargetCode]?.testing" @click="probeInHistoryDrawer">立即巡检一次</a-button>
      </div>
      <a-table :data="healthHistory" :loading="healthHistoryLoading" :pagination="{ pageSize: 15 }" size="small" :bordered="{ wrapper: true, cell: false }">
        <template #columns>
          <a-table-column title="状态" :width="85">
            <template #cell="{ record }">
              <a-tag :color="record.status === 'UP' ? 'green' : 'red'" size="small" bordered>{{ record.status }}</a-tag>
            </template>
          </a-table-column>
          <a-table-column title="耗时(ms)" data-index="latency_ms" :width="95" />
          <a-table-column title="结果说明" data-index="message" ellipsis tooltip />
          <a-table-column title="巡检时间" data-index="checked_at" :width="175" />
        </template>
      </a-table>
    </a-drawer>

    <!-- 动态 JDBC 驱动插件抽屉 -->
    <a-drawer v-model:visible="driverDrawerVisible" title="动态 JDBC 驱动插件管理" :width="680" :footer="false">
      <a-space direction="vertical" fill size="medium">
        <a-alert type="info">
          上传 Oracle (`ojdbc11.jar`)、ClickHouse (`clickhouse-jdbc.jar`)、Hive 等驱动 JAR 到 <code>{{ driverInfo.driversDir || './drivers' }}</code> 后，后端自动通过 <code>DriverShim</code> 热注册，无需重启。
        </a-alert>
        <div style="display: flex; justify-content: space-between; align-items: center">
          <input ref="driverFileInput" type="file" accept=".jar" style="display: none" @change="onDriverFileChange" />
          <a-button type="primary" size="small" :loading="uploadingDriver" @click="triggerDriverUpload">
            上传 JDBC 驱动 (.jar)
          </a-button>
          <a-button size="small" :loading="driversLoading" @click="loadDrivers">刷新列表</a-button>
        </div>

        <div style="font-size: 12.5px; font-weight: 600">外置插件 JAR（{{ driverInfo.pluginJars.length }}）</div>
        <a-table :data="driverInfo.pluginJars" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
          <template #columns>
            <a-table-column title="文件名" data-index="fileName" />
            <a-table-column title="大小(KB)" data-index="sizeKb" :width="95" />
            <a-table-column title="已注册驱动类">
              <template #cell="{ record }">{{ (record.driverClasses || []).join(', ') || '-' }}</template>
            </a-table-column>
          </template>
        </a-table>

        <div style="font-size: 12.5px; font-weight: 600">当前 JVM 已激活驱动（{{ driverInfo.activeDrivers.length }}）</div>
        <a-table :data="driverInfo.activeDrivers" :pagination="false" size="small" :bordered="{ wrapper: true, cell: false }">
          <template #columns>
            <a-table-column title="驱动类" data-index="driverClass" />
            <a-table-column title="版本" data-index="version" :width="80" />
            <a-table-column title="来源" :width="110">
              <template #cell="{ record }">
                <a-tag :color="record.source === 'PLUGIN_JAR' ? 'purple' : 'arcoblue'" size="small" bordered>{{ record.source }}</a-tag>
              </template>
            </a-table-column>
          </template>
        </a-table>
      </a-space>
    </a-drawer>

    <!-- 外部 JDBC 连接池运行时监控抽屉 -->
    <a-drawer v-model:visible="poolDrawerVisible" title="外部 JDBC 连接池监控 (HikariCP)" :width="760" :footer="false">
      <a-space direction="vertical" fill size="medium">
        <a-row :gutter="12">
          <a-col :span="6">
            <div class="pool-mini-kpi">
              <div class="pool-mini-label">已缓存连接池</div>
              <div class="pool-mini-val">{{ poolStats.poolCount }} / {{ poolStats.maxPools }}</div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="pool-mini-kpi">
              <div class="pool-mini-label">活跃连接</div>
              <div class="pool-mini-val" style="color: #165dff">{{ poolStats.totalActive }}</div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="pool-mini-kpi">
              <div class="pool-mini-label">空闲连接</div>
              <div class="pool-mini-val" style="color: #00b42a">{{ poolStats.totalIdle }}</div>
            </div>
          </a-col>
          <a-col :span="6">
            <div class="pool-mini-kpi">
              <div class="pool-mini-label">等待线程</div>
              <div class="pool-mini-val" :style="{ color: poolStats.totalAwaiting > 0 ? '#f53f3f' : 'var(--dmp-text)' }">
                {{ poolStats.totalAwaiting }}
              </div>
            </div>
          </a-col>
        </a-row>

        <div style="display: flex; justify-content: space-between; align-items: center">
          <span style="font-size: 12px; color: var(--dmp-text-secondary)">
            修改数据源凭证或停用数据源时会自动驱逐旧池；也可在此按池精准重置。
          </span>
          <a-space size="mini">
            <a-button size="small" :loading="poolLoading" @click="loadPoolStats">刷新指标</a-button>
            <a-popconfirm content="确认清空全部外部 JDBC 连接池缓存？下次查询将按需重建。" @ok="evictAllPools">
              <a-button size="small" status="danger" :disabled="!poolStats.items.length">清空全部连接池</a-button>
            </a-popconfirm>
          </a-space>
        </div>

        <a-table
          :data="poolStats.items"
          :loading="poolLoading"
          :pagination="false"
          size="small"
          :bordered="{ wrapper: true, cell: false }"
        >
          <template #columns>
            <a-table-column title="池名称" data-index="poolName" :width="135" />
            <a-table-column title="JDBC URL" data-index="jdbcUrl" ellipsis tooltip />
            <a-table-column title="活跃 / 总计 / 上限" :width="140">
              <template #cell="{ record }">
                <a-tag :color="record.activeConnections > 0 ? 'arcoblue' : 'green'" size="small" bordered>
                  {{ record.activeConnections }} / {{ record.totalConnections }} / {{ record.maxPoolSize }}
                </a-tag>
              </template>
            </a-table-column>
            <a-table-column title="等待" data-index="threadsAwaiting" :width="65" />
            <a-table-column title="创建时间" data-index="createdAt" :width="155" />
            <a-table-column title="操作" :width="75">
              <template #cell="{ record }">
                <a-button size="mini" status="warning" @click="evictPoolByName(record.poolName)">重置</a-button>
              </template>
            </a-table-column>
          </template>
        </a-table>
        <a-empty v-if="!poolLoading && !poolStats.items.length" description="当前无已建立的外部 JDBC 连接池（首次查询或探活外部库时按需创建）" />
      </a-space>
    </a-drawer>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { Message, Modal } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';

interface EnginePreset {
  value: string;
  label: string;
  hint: string;
  category: 'rdbms' | 'olap' | 'infra';
  defaultPort: string;
  placeholder: string;
}

const ENGINE_PRESETS: EnginePreset[] = [
  // 关系型数据库
  { value: 'postgres', label: 'PostgreSQL', hint: '5432 · 关系型', category: 'rdbms', defaultPort: '5432', placeholder: 'jdbc:postgresql://127.0.0.1:5432/app' },
  { value: 'mysql', label: 'MySQL', hint: '3306 · 关系型', category: 'rdbms', defaultPort: '3306', placeholder: 'jdbc:mysql://127.0.0.1:3306/app?useSSL=false&serverTimezone=Asia/Shanghai' },
  { value: 'oracle', label: 'Oracle', hint: '1521 · 11g~21c', category: 'rdbms', defaultPort: '1521', placeholder: 'jdbc:oracle:thin:@//127.0.0.1:1521/ORCLPDB1' },
  { value: 'h2', label: 'H2', hint: '嵌入式关系库', category: 'rdbms', defaultPort: '', placeholder: 'jdbc:h2:file:./data/demo_db' },
  // 分析型数仓 (OLAP)
  { value: 'doris', label: 'Apache Doris', hint: '9030 · MPP 数仓', category: 'olap', defaultPort: '9030', placeholder: 'jdbc:mysql://127.0.0.1:9030/demo?useSSL=false&serverTimezone=Asia/Shanghai' },
  { value: 'starrocks', label: 'StarRocks', hint: '9030 · 极速 OLAP', category: 'olap', defaultPort: '9030', placeholder: 'jdbc:mysql://127.0.0.1:9030/demo?useSSL=false&serverTimezone=Asia/Shanghai' },
  { value: 'clickhouse', label: 'ClickHouse', hint: '8123 · 列式分析', category: 'olap', defaultPort: '8123', placeholder: 'jdbc:clickhouse://127.0.0.1:8123/default' },
  { value: 'duckdb', label: 'DuckDB', hint: '嵌入式 OLAP', category: 'olap', defaultPort: '', placeholder: 'jdbc:duckdb:./data/dmp_dw.duckdb' },
  { value: 'hive', label: 'Hive / Spark', hint: '10000 · 离线数仓', category: 'olap', defaultPort: '10000', placeholder: 'jdbc:hive2://127.0.0.1:10000/default' },
  // 缓存 / 消息队列 / 对象存储
  { value: 'redis', label: 'Redis', hint: '6379 · KV 缓存', category: 'infra', defaultPort: '6379', placeholder: 'redis://127.0.0.1:6379/0' },
  { value: 'kafka', label: 'Apache Kafka', hint: '9092 · 消息队列', category: 'infra', defaultPort: '9092', placeholder: 'kafka://127.0.0.1:9092/ods_events' },
  { value: 'elasticsearch', label: 'Elasticsearch', hint: '9200 · 全文检索', category: 'infra', defaultPort: '9200', placeholder: 'es://127.0.0.1:9200/logs_index' },
  { value: 's3', label: '对象存储 S3', hint: 'S3 / MinIO / OSS', category: 'infra', defaultPort: '9000', placeholder: 's3://127.0.0.1:9000/dmp-datalake' },
];

const ENGINE_GROUPS = [
  { key: 'rdbms', title: '关系型数据库', items: ENGINE_PRESETS.filter((e) => e.category === 'rdbms') },
  { key: 'olap', title: '分析型数仓 (OLAP / Lakehouse)', items: ENGINE_PRESETS.filter((e) => e.category === 'olap') },
  { key: 'infra', title: '缓存 / MQ / 搜索 / 对象存储', items: ENGINE_PRESETS.filter((e) => e.category === 'infra') },
];

const items = ref<any[]>([]);
const keyword = ref('');
const categoryFilter = ref<string | undefined>(undefined);
const engineFilter = ref<string | undefined>(undefined);
const envFilter = ref<string | undefined>(undefined);
const loading = ref(false);
const probingAll = ref(false);
const healthMap = reactive<Record<string, { testing?: boolean; status?: 'ok' | 'fail'; latencyMs?: number; message?: string }>>({});

const modalVisible = ref(false);
const isEdit = ref(false);
const saving = ref(false);
const preTesting = ref(false);
const preTestResult = ref<{ success: boolean; latencyMs?: number; message?: string } | null>(null);
const connInputMode = ref<'wizard' | 'raw'>('wizard');
const wizard = reactive({ host: '127.0.0.1', port: '9030', database: 'demo' });
const extraParams = ref<Array<{ key: string; value: string }>>([]);

const dsForm = reactive({
  code: '',
  name: '',
  engineType: 'doris',
  jdbcUrl: '',
  username: '',
  password: '',
  env: 'prod',
  owner: 'admin',
  accessMode: 'READ_WRITE',
});

const refsModalVisible = ref(false);
const refsTargetCode = ref('');
const refsItems = ref<any[]>([]);
const refsLoading = ref(false);

const healthDrawerVisible = ref(false);
const healthTargetCode = ref('');
const healthHistory = ref<any[]>([]);
const healthHistoryLoading = ref(false);

const driverDrawerVisible = ref(false);
const driversLoading = ref(false);
const uploadingDriver = ref(false);
const driverFileInput = ref<HTMLInputElement | null>(null);
const driverInfo = reactive<{ driversDir: string; pluginJars: any[]; activeDrivers: any[] }>({
  driversDir: './drivers',
  pluginJars: [],
  activeDrivers: [],
});

const browserVisible = ref(false);
const browserDs = ref<any>(null);
const browserTables = ref<string[]>([]);
const tableKeyword = ref('');
const browserLoading = ref(false);
const scanningMeta = ref(false);
const selectedBrowserTable = ref('');
const browserColumns = ref<any[]>([]);
const colLoading = ref(false);

const sqlDrawerVisible = ref(false);
const activeCode = ref('');
const activeEngine = ref('');
const debugSql = ref('SELECT * FROM dws.dws_trade_order_1d LIMIT 20');
const debugRows = ref<any[]>([]);
const sqlQuickTables = ref<string[]>([]);
const querying = ref(false);

const currentPreset = computed(
  () => ENGINE_PRESETS.find((e) => e.value === dsForm.engineType) || ENGINE_PRESETS[0]
);

const wizardDbLabel = computed(() => {
  if (dsForm.engineType === 'oracle') return '服务名 / SID';
  if (dsForm.engineType === 'redis') return '逻辑库编号 (DB)';
  if (dsForm.engineType === 'elasticsearch') return '默认索引 (Index)';
  return '数据库名';
});

const wizardDbPlaceholder = computed(() => {
  if (dsForm.engineType === 'oracle') return 'ORCLPDB1';
  if (dsForm.engineType === 'redis') return '0';
  if (dsForm.engineType === 'elasticsearch') return 'logs_index';
  if (dsForm.engineType === 'clickhouse' || dsForm.engineType === 'hive') return 'default';
  return 'demo';
});

const usernameLabel = computed(() => {
  if (dsForm.engineType === 's3') return 'Access Key ID';
  if (dsForm.engineType === 'kafka') return 'SASL 用户名（可选）';
  if (dsForm.engineType === 'elasticsearch') return 'ES 用户名 / ApiKey（可选）';
  if (dsForm.engineType === 'redis') return 'ACL 用户名（可选）';
  return '用户名';
});

const usernamePlaceholder = computed(() => {
  if (dsForm.engineType === 's3') return 'AKIA... 或 MinIO Access Key';
  if (dsForm.engineType === 'elasticsearch') return 'elastic（使用 API Key 时填 ApiKey）';
  if (dsForm.engineType === 'doris' || dsForm.engineType === 'starrocks') return 'root';
  return '数据库登录账号';
});

const passwordLabel = computed(() => {
  if (dsForm.engineType === 's3') return isEdit.value ? 'Secret Access Key（留空不变）' : 'Secret Access Key（AES-GCM 加密）';
  if (dsForm.engineType === 'redis') return isEdit.value ? 'AUTH 密码（留空不变）' : 'AUTH 密码（可选，加密存储）';
  return isEdit.value ? '密码（留空保持原加密密码）' : '密码（AES-GCM 加密存储）';
});

function isInfraEngine(type?: string) {
  return ['redis', 'kafka', 's3', 'minio', 'oss', 'elasticsearch', 'es'].includes(String(type || '').toLowerCase());
}

function getEngineCategory(type?: string) {
  const t = String(type || '').toLowerCase();
  return ENGINE_PRESETS.find((e) => e.value === t)?.category || (isInfraEngine(t) ? 'infra' : 'rdbms');
}

const filteredItems = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return items.value.filter((i) => {
    if (categoryFilter.value && getEngineCategory(i.engine_type) !== categoryFilter.value) return false;
    if (engineFilter.value && String(i.engine_type).toLowerCase() !== engineFilter.value) return false;
    if (envFilter.value && String(i.env || 'prod').toLowerCase() !== envFilter.value) return false;
    if (kw) {
      const hay = `${i.code} ${i.name} ${i.engine_type} ${i.connection_cfg?.jdbcUrl || ''}`.toLowerCase();
      if (!hay.includes(kw)) return false;
    }
    return true;
  });
});

const healthyCount = computed(() => items.value.filter((i) => healthMap[i.code]?.status === 'ok').length);
const failedCount = computed(() => items.value.filter((i) => healthMap[i.code]?.status === 'fail').length);
const engineTypeCount = computed(() => new Set(items.value.map((i) => i.engine_type)).size);

const filteredBrowserTables = computed(() => {
  const kw = tableKeyword.value.trim().toLowerCase();
  return kw ? browserTables.value.filter((t) => t.toLowerCase().includes(kw)) : browserTables.value;
});

const debugCols = computed(() =>
  debugRows.value.length ? Object.keys(debugRows.value[0]).map((k) => ({ title: k, dataIndex: k })) : []
);

function engineColor(type: string) {
  return ({
    duckdb: 'orangered',
    doris: 'geekblue',
    starrocks: 'blue',
    clickhouse: 'gold',
    hive: 'lime',
    postgres: 'arcoblue',
    mysql: 'cyan',
    oracle: 'red',
    h2: 'purple',
    redis: 'magenta',
    kafka: 'gray',
    elasticsearch: 'cyan',
    es: 'cyan',
    s3: 'green',
    minio: 'green',
    oss: 'green',
  } as Record<string, string>)[String(type).toLowerCase()] || 'blue';
}

function engineLabel(type: string) {
  return ENGINE_PRESETS.find((e) => e.value === String(type).toLowerCase())?.label || type;
}

function envColor(env?: string) {
  const e = String(env || 'prod').toLowerCase();
  if (e === 'dev') return 'green';
  if (e === 'test') return 'orange';
  return 'red';
}

function syncWizardToUrl() {
  const host = wizard.host.trim() || '127.0.0.1';
  const port = wizard.port.trim() || currentPreset.value.defaultPort;
  const db = wizard.database.trim();
  const eng = dsForm.engineType;
  if (eng === 'postgres') {
    dsForm.jdbcUrl = `jdbc:postgresql://${host}:${port}/${db || 'app'}`;
  } else if (eng === 'mysql' || eng === 'doris' || eng === 'starrocks') {
    dsForm.jdbcUrl = `jdbc:mysql://${host}:${port}/${db || 'demo'}?useSSL=false&serverTimezone=Asia/Shanghai`;
  } else if (eng === 'oracle') {
    dsForm.jdbcUrl = `jdbc:oracle:thin:@//${host}:${port}/${db || 'ORCLPDB1'}`;
  } else if (eng === 'clickhouse') {
    dsForm.jdbcUrl = `jdbc:clickhouse://${host}:${port}/${db || 'default'}`;
  } else if (eng === 'hive') {
    dsForm.jdbcUrl = `jdbc:hive2://${host}:${port}/${db || 'default'}`;
  } else if (eng === 'redis') {
    dsForm.jdbcUrl = `redis://${host}:${port}/${db || '0'}`;
  } else if (eng === 'kafka') {
    const cleanHost = host.includes(':') ? host : `${host}:9092`;
    dsForm.jdbcUrl = db ? `kafka://${cleanHost}/${db}` : `kafka://${cleanHost}`;
  } else if (eng === 'elasticsearch') {
    dsForm.jdbcUrl = db ? `es://${host}:${port}/${db}` : `es://${host}:${port}`;
  } else if (eng === 's3') {
    const cleanEp = host.replace(/^https?:\/\//i, '').replace(/\/+$/, '');
    dsForm.jdbcUrl = `s3://${cleanEp}/${db || 'dmp-datalake'}`;
  }
}

function selectEngine(eng: string) {
  dsForm.engineType = eng;
  preTestResult.value = null;
  const preset = ENGINE_PRESETS.find((e) => e.value === eng);
  if (eng === 'duckdb' || eng === 'h2') {
    connInputMode.value = 'raw';
    if (!isEdit.value) dsForm.jdbcUrl = preset?.placeholder || '';
    return;
  }
  if (eng === 'kafka') {
    wizard.host = '127.0.0.1:9092';
    wizard.database = 'ods_events';
  } else if (eng === 's3') {
    wizard.host = '127.0.0.1:9000';
    wizard.database = 'dmp-datalake';
  } else {
    wizard.host = '127.0.0.1';
    wizard.port = preset?.defaultPort || '';
    wizard.database = eng === 'redis' ? '0' : eng === 'elasticsearch' ? 'logs_index' : eng === 'oracle' ? 'ORCLPDB1' : eng === 'clickhouse' || eng === 'hive' ? 'default' : 'demo';
  }
  if (connInputMode.value === 'wizard') {
    syncWizardToUrl();
  } else if (!isEdit.value) {
    dsForm.jdbcUrl = preset?.placeholder || '';
  }
}

async function copyUrl(url?: string) {
  if (!url) return;
  await navigator.clipboard.writeText(url);
  Message.success('已复制连接地址');
}

async function loadList() {
  loading.value = true;
  try {
    items.value = (await dmpApi.listDatasources()).items;
    for (const item of items.value) {
      if (item.last_health_status && !healthMap[item.code]?.testing) {
        healthMap[item.code] = {
          testing: false,
          status: item.last_health_status === 'UP' ? 'ok' : 'fail',
          latencyMs: Number(item.last_latency_ms || 0),
          message: item.last_health_status === 'UP' ? 'OK' : `连续失败 ${item.consecutive_failures || 1} 次`,
        };
      }
    }
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    loading.value = false;
  }
}

function openModal(record?: any) {
  preTestResult.value = null;
  if (record) {
    isEdit.value = true;
    connInputMode.value = 'raw';
    dsForm.code = record.code;
    dsForm.name = record.name;
    dsForm.engineType = record.engine_type;
    dsForm.jdbcUrl = record.connection_cfg?.jdbcUrl || '';
    dsForm.username = record.connection_cfg?.username || '';
    dsForm.password = '';
    dsForm.env = record.env || 'prod';
    dsForm.owner = record.owner || 'admin';
    dsForm.accessMode = record.access_mode || 'READ_WRITE';
    parseExtraParamsFromUrl(dsForm.jdbcUrl);
  } else {
    isEdit.value = false;
    connInputMode.value = 'wizard';
    extraParams.value = [];
    Object.assign(dsForm, {
      code: '',
      name: '',
      engineType: 'doris',
      jdbcUrl: '',
      username: '',
      password: '',
      env: 'prod',
      owner: 'admin',
      accessMode: 'READ_WRITE',
    });
    selectEngine('doris');
  }
  modalVisible.value = true;
}

function cloneDatasource(record: any) {
  preTestResult.value = null;
  isEdit.value = false;
  connInputMode.value = 'raw';
  dsForm.code = `${record.code}_copy`;
  dsForm.name = `${record.name} (副本)`;
  dsForm.engineType = record.engine_type;
  dsForm.jdbcUrl = record.connection_cfg?.jdbcUrl || '';
  dsForm.username = record.connection_cfg?.username || '';
  dsForm.password = '';
  dsForm.env = String(record.env || 'prod').toLowerCase() === 'prod' ? 'dev' : (record.env || 'dev');
  dsForm.owner = record.owner || 'admin';
  dsForm.accessMode = record.access_mode || 'READ_WRITE';
  parseExtraParamsFromUrl(dsForm.jdbcUrl);
  modalVisible.value = true;
  Message.info('已克隆配置，请补充密码并确认编码后保存');
}

function parseExtraParamsFromUrl(url: string) {
  const qIdx = (url || '').indexOf('?');
  if (qIdx < 0) {
    extraParams.value = [];
    return;
  }
  const qs = url.slice(qIdx + 1);
  extraParams.value = qs
    .split('&')
    .filter(Boolean)
    .map((pair) => {
      const eq = pair.indexOf('=');
      return eq >= 0
        ? { key: decodeURIComponent(pair.slice(0, eq)), value: decodeURIComponent(pair.slice(eq + 1)) }
        : { key: decodeURIComponent(pair), value: '' };
    });
}

function applyExtraParamsToUrl() {
  const base = (dsForm.jdbcUrl || '').split('?')[0];
  const pairs = extraParams.value
    .filter((kv) => kv.key.trim())
    .map((kv) => `${encodeURIComponent(kv.key.trim())}=${encodeURIComponent(kv.value.trim())}`);
  dsForm.jdbcUrl = pairs.length ? `${base}?${pairs.join('&')}` : base;
}

function addExtraParam() {
  extraParams.value.push({ key: 'connectTimeout', value: '5000' });
  applyExtraParamsToUrl();
}

function addPresetParam(key: string, value: string) {
  const existing = extraParams.value.find((kv) => kv.key === key);
  if (existing) existing.value = value;
  else extraParams.value.push({ key, value });
  applyExtraParamsToUrl();
}

function engineDotColor(type: string) {
  return ({
    duckdb: '#ff7d00',
    doris: '#165dff',
    starrocks: '#3491fa',
    clickhouse: '#f7ba1e',
    hive: '#9fdb1d',
    postgres: '#336791',
    mysql: '#0fc6c2',
    oracle: '#f53f3f',
    h2: '#722ed1',
    redis: '#d91ad9',
    kafka: '#4e5969',
    elasticsearch: '#00bfb3',
    es: '#00bfb3',
    s3: '#00b42a',
  } as Record<string, string>)[String(type).toLowerCase()] || '#165dff';
}

function removeExtraParam(idx: number) {
  extraParams.value.splice(idx, 1);
  applyExtraParamsToUrl();
}

async function openRefsModal(record: any) {
  refsTargetCode.value = record.code;
  refsItems.value = [];
  refsModalVisible.value = true;
  refsLoading.value = true;
  try {
    const res = await dmpApi.getDatasourceReferences(record.code);
    refsItems.value = res.items || [];
  } catch (e: any) {
    Message.error(e.message || '加载引用关系失败');
  } finally {
    refsLoading.value = false;
  }
}

async function testBeforeSave() {
  if (!dsForm.jdbcUrl.trim()) {
    Message.warning('请先填写连接地址或主机信息');
    return;
  }
  preTesting.value = true;
  preTestResult.value = null;
  try {
    const payload = {
      ...dsForm,
      code: dsForm.code.trim() || 'temp_probe',
      name: dsForm.name.trim() || '临时探活',
    };
    const res = await dmpApi.testDatasourceConfig(payload);
    preTestResult.value = res;
  } catch (e: any) {
    preTestResult.value = { success: false, message: e.message };
  } finally {
    preTesting.value = false;
  }
}

async function submitSave() {
  if (!dsForm.code.trim() || !dsForm.name.trim() || !dsForm.jdbcUrl.trim()) {
    Message.warning('请填写数据源编码、名称和连接地址');
    return;
  }
  saving.value = true;
  try {
    if (isEdit.value) {
      await dmpApi.updateDatasource(dsForm.code, dsForm);
      Message.success(`数据源 ${dsForm.code} 已更新`);
    } else {
      await dmpApi.createDatasource(dsForm);
      Message.success('数据源已新增');
    }
    modalVisible.value = false;
    await loadList();
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    saving.value = false;
  }
}

async function testConn(code: string, silent = false) {
  healthMap[code] = { testing: true };
  try {
    const res = await dmpApi.testDatasource(code);
    if (res.success) {
      healthMap[code] = { testing: false, status: 'ok', latencyMs: res.latencyMs };
      if (!silent) Message.success(`${code} 连接成功 (${res.latencyMs}ms)`);
    } else {
      healthMap[code] = { testing: false, status: 'fail', message: res.message };
      if (!silent) Message.warning(`${code} 连接失败: ${res.message}`);
    }
  } catch (e: any) {
    healthMap[code] = { testing: false, status: 'fail', message: e.message };
    if (!silent) Message.error(e.message);
  }
}

async function probeAll() {
  probingAll.value = true;
  try {
    const res = await dmpApi.probeAllDatasources();
    await loadList();
    Message.info(`批量巡检完成并已持久化：连通 ${res.healthy ?? healthyCount.value} / 异常 ${res.failed ?? failedCount.value}`);
  } catch {
    await Promise.all(items.value.map((i) => testConn(i.code, true)));
    Message.info(`批量探活完成：连通 ${healthyCount.value} / 异常 ${failedCount.value}`);
  } finally {
    probingAll.value = false;
  }
}

async function openHealthHistory(record: any) {
  healthTargetCode.value = record.code;
  healthHistory.value = [];
  healthDrawerVisible.value = true;
  await reloadHealthHistory();
}

async function reloadHealthHistory() {
  if (!healthTargetCode.value) return;
  healthHistoryLoading.value = true;
  try {
    healthHistory.value = (await dmpApi.listDatasourceHealthHistory(healthTargetCode.value, 30)).items || [];
  } catch (e: any) {
    Message.error(e.message || '加载巡检历史失败');
  } finally {
    healthHistoryLoading.value = false;
  }
}

async function probeInHistoryDrawer() {
  if (!healthTargetCode.value) return;
  await testConn(healthTargetCode.value);
  await reloadHealthHistory();
}

async function openDriverDrawer() {
  driverDrawerVisible.value = true;
  await loadDrivers();
}

async function loadDrivers() {
  driversLoading.value = true;
  try {
    const res = await dmpApi.listJdbcDrivers();
    driverInfo.driversDir = res.driversDir || './drivers';
    driverInfo.pluginJars = res.pluginJars || [];
    driverInfo.activeDrivers = res.activeDrivers || [];
  } catch (e: any) {
    Message.error(e.message || '加载驱动列表失败');
  } finally {
    driversLoading.value = false;
  }
}

function triggerDriverUpload() {
  driverFileInput.value?.click();
}

async function onDriverFileChange(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  uploadingDriver.value = true;
  try {
    const res = await dmpApi.uploadJdbcDriver(file);
    Message.success(`驱动 ${res.fileName} 上传成功，已热注册 ${(res.driversLoaded || []).length} 个驱动类`);
    await loadDrivers();
  } catch (err: any) {
    Message.error(err.message || '上传驱动失败');
  } finally {
    uploadingDriver.value = false;
    input.value = '';
  }
}

async function removeDs(code: string) {
  try {
    await dmpApi.deleteDatasource(code);
    Message.success('已删除');
    await loadList();
  } catch (e: any) {
    Message.error(e.message);
  }
}

async function openBrowserDrawer(record: any) {
  browserDs.value = record;
  tableKeyword.value = '';
  selectedBrowserTable.value = '';
  browserColumns.value = [];
  browserVisible.value = true;
  await loadBrowserTables();
}

async function loadBrowserTables() {
  if (!browserDs.value) return;
  browserLoading.value = true;
  try {
    const res = await dmpApi.introspectTables(browserDs.value.code);
    browserTables.value = res.items || [];
    if (browserTables.value.length) {
      await selectBrowserTable(browserTables.value[0]);
    }
  } catch (e: any) {
    browserTables.value = [];
    Message.error(e.message || '探测物理表失败');
  } finally {
    browserLoading.value = false;
  }
}

async function selectBrowserTable(tb: string) {
  if (!browserDs.value) return;
  selectedBrowserTable.value = tb;
  colLoading.value = true;
  try {
    const res = await dmpApi.introspectColumns(browserDs.value.code, tb);
    browserColumns.value = res.items || [];
  } catch (e: any) {
    browserColumns.value = [];
    Message.error(e.message || '读取字段结构失败');
  } finally {
    colLoading.value = false;
  }
}

async function scanMetaIntoCatalog() {
  if (!browserDs.value) return;
  scanningMeta.value = true;
  try {
    const res = await dmpApi.scanMetadata(browserDs.value.code);
    Message.success(`元数据扫描完成，已同步表资产（${res?.scannedTables ?? res?.tables ?? '已入仓'}）`);
  } catch (e: any) {
    Message.error(e.message || '元数据扫描失败');
  } finally {
    scanningMeta.value = false;
  }
}

function jumpToSqlForTable(tb: string) {
  if (!browserDs.value) return;
  browserVisible.value = false;
  debugSql.value = `SELECT * FROM ${tb} LIMIT 50`;
  openSqlDrawer(browserDs.value, true);
}

async function openSqlDrawer(record: any, keepSql = false) {
  const code = typeof record === 'string' ? record : record.code;
  const eng = typeof record === 'string' ? '' : String(record.engine_type || '').toLowerCase();
  activeCode.value = code;
  activeEngine.value = eng;
  debugRows.value = [];
  if (!keepSql) {
    if (eng === 'redis') debugSql.value = 'INFO';
    else if (eng === 'kafka') debugSql.value = 'INSPECT_BROKERS';
    else if (eng === 'elasticsearch' || eng === 'es') debugSql.value = 'CLUSTER_HEALTH';
    else if (eng === 's3') debugSql.value = 'INSPECT_BUCKET';
    else if (code === 'ds_local_duckdb') debugSql.value = 'SELECT * FROM dws.dws_trade_order_1d LIMIT 20';
    else debugSql.value = 'SELECT 1';
  }
  sqlDrawerVisible.value = true;
  if (!isInfraEngine(eng)) {
    try {
      const res = await dmpApi.introspectTables(code);
      sqlQuickTables.value = res.items || [];
    } catch {
      sqlQuickTables.value = [];
    }
  } else {
    sqlQuickTables.value = [];
  }
  if (keepSql) {
    runDebugSql();
  }
}

async function runDebugSql() {
  querying.value = true;
  try {
    const res = await dmpApi.queryDatasource(activeCode.value, debugSql.value);
    debugRows.value = res.rows || [];
    Message.success(`执行成功，返回 ${res.rowCount} 条记录`);
  } catch (e: any) {
    Message.error(e.message);
  } finally {
    querying.value = false;
  }
}

function exportDebugCsv() {
  if (!debugRows.value.length) return;
  const cols = Object.keys(debugRows.value[0]);
  const lines = [
    cols.join(','),
    ...debugRows.value.map((r) => cols.map((c) => `"${String(r[c] ?? '').replace(/"/g, '""')}"`).join(',')),
  ];
  const blob = new Blob(['\uFEFF' + lines.join('\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `${activeCode.value}_debug.csv`;
  a.click();
  URL.revokeObjectURL(url);
}

const infraBrowserVisible = ref(false);
const infraBrowserDs = ref<any>(null);
const infraFilter = ref('');
const infraItems = ref<any[]>([]);
const infraListLoading = ref(false);
const selectedInfraKey = ref('');
const selectedInfraItem = ref<any>(null);
const infraRightTab = ref<'schema' | 'sample'>('schema');
const infraDetailRows = ref<any[]>([]);
const infraDetailLoading = ref(false);
const infraSampleRows = ref<any[]>([]);
const infraSampleLoading = ref(false);

const infraEngineType = computed(() => {
  const e = String(infraBrowserDs.value?.engine_type || '').toLowerCase();
  if (e === 'elasticsearch' || e === 'es') return 'es';
  if (e === 'kafka') return 'kafka';
  if (e === 'redis') return 'redis';
  return 's3';
});

const infraBrowserTitle = computed(() => {
  const map: Record<string, string> = {
    es: 'Elasticsearch 索引与 Mapping 浏览器',
    kafka: 'Kafka Topic 与分区浏览器',
    redis: 'Redis Key 与键值浏览器',
    s3: 'S3 / MinIO 对象文件浏览器',
  };
  return `${map[infraEngineType.value] || '非 SQL 结构浏览器'} · ${infraBrowserDs.value?.name || ''} (${infraBrowserDs.value?.code || ''})`;
});

const infraLeftTitle = computed(() => ({
  es: '索引列表',
  kafka: 'Topic 列表',
  redis: 'Key 列表',
  s3: '对象文件',
}[infraEngineType.value] || '对象列表'));

const infraFilterPlaceholder = computed(() => ({
  es: '筛选索引名称...',
  kafka: '筛选 Topic 名称...',
  redis: '输入 Key 匹配模式（如 user:*），回车检索',
  s3: '输入对象前缀 Prefix（如 raw/），回车检索',
}[infraEngineType.value] || '筛选...'));

const infraEmptyHint = computed(() => ({
  es: '未探测到索引（请确认 ES 节点连通）',
  kafka: '未探测到 Topic（请确认 Kafka Broker 连通）',
  redis: '未扫描到匹配的 Key',
  s3: '未列举到对象文件（需桶支持 S3 ListObjectsV2）',
}[infraEngineType.value] || '暂无数据'));

function infraItemKey(item: any): string {
  if (infraEngineType.value === 'es') return String(item.index || '');
  if (infraEngineType.value === 'kafka') return String(item.topic || '');
  if (infraEngineType.value === 'redis') return String(item.key || '');
  return String(item.key || '');
}

const filteredInfraItems = computed(() => {
  if (infraEngineType.value === 'redis' || infraEngineType.value === 's3') return infraItems.value;
  const kw = infraFilter.value.trim().toLowerCase();
  return kw ? infraItems.value.filter((it) => infraItemKey(it).toLowerCase().includes(kw)) : infraItems.value;
});

const infraSampleCols = computed(() =>
  infraSampleRows.value.length ? Object.keys(infraSampleRows.value[0]).map((k) => ({ title: k, dataIndex: k, ellipsis: true, tooltip: true })) : []
);

async function openInfraBrowser(record: any) {
  infraBrowserDs.value = record;
  infraFilter.value = String(record.engine_type).toLowerCase() === 'redis' ? '*' : '';
  infraItems.value = [];
  selectedInfraKey.value = '';
  selectedInfraItem.value = null;
  infraDetailRows.value = [];
  infraSampleRows.value = [];
  infraRightTab.value = 'schema';
  infraBrowserVisible.value = true;
  await loadInfraItems();
}

async function onInfraFilterSearch() {
  if (infraEngineType.value === 'redis' || infraEngineType.value === 's3') {
    await loadInfraItems();
  }
}

async function loadInfraItems() {
  if (!infraBrowserDs.value) return;
  infraListLoading.value = true;
  try {
    let cmd = 'LIST_INDICES';
    if (infraEngineType.value === 'kafka') cmd = 'LIST_TOPICS';
    else if (infraEngineType.value === 'redis') cmd = `SCAN_KEYS ${infraFilter.value.trim() || '*'} 80`;
    else if (infraEngineType.value === 's3') cmd = infraFilter.value.trim() ? `LIST_OBJECTS ${infraFilter.value.trim()} 100` : 'LIST_OBJECTS * 100';
    const res = await dmpApi.queryDatasource(infraBrowserDs.value.code, cmd);
    infraItems.value = res.rows || [];
    if (infraItems.value.length) {
      await selectInfraItem(infraItems.value[0]);
    } else {
      selectedInfraKey.value = '';
      selectedInfraItem.value = null;
      infraDetailRows.value = [];
      infraSampleRows.value = [];
    }
  } catch (e: any) {
    infraItems.value = [];
    Message.error(e.message || '加载结构列表失败');
  } finally {
    infraListLoading.value = false;
  }
}

async function selectInfraItem(item: any) {
  if (!infraBrowserDs.value) return;
  const key = infraItemKey(item);
  selectedInfraKey.value = key;
  selectedInfraItem.value = item;
  infraDetailRows.value = [];
  infraSampleRows.value = [];

  if (infraEngineType.value === 's3') {
    if (item.format === 'parquet' || item.format === 'csv') {
      await loadInfraSample();
    }
    return;
  }

  if (infraRightTab.value === 'sample' && (infraEngineType.value === 'es' || infraEngineType.value === 'kafka')) {
    await loadInfraSample();
    return;
  }

  infraDetailLoading.value = true;
  try {
    let cmd = '';
    if (infraEngineType.value === 'es') cmd = `INSPECT_MAPPING ${key}`;
    else if (infraEngineType.value === 'kafka') cmd = `INSPECT_TOPIC ${key}`;
    else if (infraEngineType.value === 'redis') cmd = `INSPECT_KEY ${key}`;
    const res = await dmpApi.queryDatasource(infraBrowserDs.value.code, cmd);
    infraDetailRows.value = res.rows || [];
  } catch (e: any) {
    Message.error(e.message || '读取对象结构失败');
  } finally {
    infraDetailLoading.value = false;
  }
}

async function onInfraTabChange(tabKey: string | number) {
  if (tabKey === 'sample' && selectedInfraKey.value && !infraSampleRows.value.length) {
    await loadInfraSample();
  } else if (tabKey === 'schema' && selectedInfraItem.value && !infraDetailRows.value.length) {
    await selectInfraItem(selectedInfraItem.value);
  }
}

async function loadInfraSample() {
  if (!infraBrowserDs.value || !selectedInfraKey.value) return;
  infraSampleLoading.value = true;
  try {
    let cmd = '';
    if (infraEngineType.value === 'es') cmd = `SEARCH ${selectedInfraKey.value} 20`;
    else if (infraEngineType.value === 'kafka') cmd = `SAMPLE ${selectedInfraKey.value} 20`;
    else if (infraEngineType.value === 's3') {
      const fn = selectedInfraItem.value?.format === 'parquet' ? 'PREVIEW_PARQUET' : 'PREVIEW_CSV';
      cmd = `${fn} ${selectedInfraItem.value?.s3_path || selectedInfraKey.value} 20`;
    }
    if (!cmd) return;
    const res = await dmpApi.queryDatasource(infraBrowserDs.value.code, cmd);
    infraSampleRows.value = res.rows || [];
  } catch (e: any) {
    infraSampleRows.value = [];
    Message.error(e.message || '抽样预览失败');
  } finally {
    infraSampleLoading.value = false;
  }
}

function jumpToInfraDiag() {
  if (!infraBrowserDs.value) return;
  const ds = infraBrowserDs.value;
  const key = selectedInfraKey.value;
  if (infraEngineType.value === 'es') debugSql.value = key ? `SEARCH ${key} 20` : 'CLUSTER_HEALTH';
  else if (infraEngineType.value === 'kafka') debugSql.value = key ? `SAMPLE ${key} 20` : 'LIST_TOPICS';
  else if (infraEngineType.value === 'redis') debugSql.value = key ? `INSPECT_KEY ${key}` : 'SCAN_KEYS * 50';
  else if (infraEngineType.value === 's3') {
    debugSql.value = selectedInfraItem.value?.format === 'parquet'
      ? `PREVIEW_PARQUET ${selectedInfraItem.value.s3_path} 20`
      : selectedInfraItem.value?.format === 'csv'
        ? `PREVIEW_CSV ${selectedInfraItem.value.s3_path} 20`
        : 'LIST_OBJECTS * 50';
  }
  infraBrowserVisible.value = false;
  openSqlDrawer(ds, true);
}

const poolDrawerVisible = ref(false);
const poolLoading = ref(false);
const poolStats = reactive({
  maxPools: 64,
  poolCount: 0,
  totalActive: 0,
  totalIdle: 0,
  totalConnections: 0,
  totalAwaiting: 0,
  items: [] as any[],
});

async function openPoolDrawer() {
  poolDrawerVisible.value = true;
  await loadPoolStats();
}

async function loadPoolStats() {
  poolLoading.value = true;
  try {
    const res = await dmpApi.listJdbcPools();
    Object.assign(poolStats, res);
  } catch (e: any) {
    Message.error(e.message || '加载连接池监控失败');
  } finally {
    poolLoading.value = false;
  }
}

async function evictPoolByName(poolName: string) {
  try {
    const res = await dmpApi.evictJdbcPools({ poolName });
    Message.success(`已重置连接池 ${poolName}（释放 ${res.evicted} 个）`);
    await loadPoolStats();
  } catch (e: any) {
    Message.error(e.message || '重置连接池失败');
  }
}

async function evictPoolByCode(code: string) {
  try {
    const res = await dmpApi.evictJdbcPools({ code });
    Message.success(res.evicted > 0 ? `已释放 ${code} 的 ${res.evicted} 个连接池缓存` : `${code} 当前无活跃连接池缓存`);
    if (poolDrawerVisible.value) await loadPoolStats();
  } catch (e: any) {
    Message.error(e.message || '重置连接池失败');
  }
}

async function evictAllPools() {
  try {
    const res = await dmpApi.evictJdbcPools({});
    Message.success(`已清空全部连接池（共释放 ${res.evicted} 个）`);
    await loadPoolStats();
  } catch (e: any) {
    Message.error(e.message || '清空连接池失败');
  }
}

async function toggleDsStatus(record: any) {
  const nextStatus = record.status === 'disabled' ? 'active' : 'disabled';
  try {
    await dmpApi.updateDatasourceStatus(record.code, nextStatus);
    Message.success(nextStatus === 'disabled' ? `已停用 ${record.code}（暂停定时巡检并释放连接池）` : `已重新启用 ${record.code}`);
    await loadList();
  } catch (e: any) {
    Message.error(e.message || '切换状态失败');
  }
}

function confirmRemoveDs(record: any) {
  Modal.warning({
    title: `确认删除数据源 · ${record.code}`,
    content: '若该数据源仍被下游同步、CDC、Kafka 流或对账规则引用，系统将自动阻断删除。',
    hideCancel: false,
    okText: '确认删除',
    cancelText: '取消',
    okButtonProps: { status: 'danger' },
    onOk: () => removeDs(record.code),
  });
}

onMounted(async () => {
  // 直接展示数据库持久化的巡检状态，避免每次进入页面全量阻塞探活
  await loadList();
});
</script>

<style scoped>
.url-cell {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}
.url-code {
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ds-modal-shell {
  display: flex;
  height: 590px;
  background: var(--dmp-bg);
}
.ds-modal-aside {
  width: 238px;
  flex-shrink: 0;
  background: var(--dmp-surface);
  border-right: 1px solid var(--dmp-border);
  display: flex;
  flex-direction: column;
}
.ds-aside-header {
  padding: 12px 16px;
  font-size: 12px;
  font-weight: 600;
  color: var(--dmp-text-secondary);
  border-bottom: 1px solid var(--dmp-border);
}
.ds-aside-scroll {
  flex: 1;
  overflow-y: auto;
  padding: 10px 10px 14px;
}
.ds-aside-group {
  margin-bottom: 12px;
}
.ds-aside-group-title {
  font-size: 11px;
  font-weight: 600;
  color: var(--dmp-text-muted);
  padding: 0 8px 5px;
}
.ds-engine-item {
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 7px 10px;
  border-radius: 8px;
  cursor: pointer;
  margin-bottom: 3px;
  border: 1px solid transparent;
  transition: background 0.15s ease, border-color 0.15s ease;
}
.ds-engine-item:hover {
  background: var(--dmp-surface-subtle);
}
.ds-engine-item.selected {
  background: rgba(22, 93, 255, 0.08);
  border-color: rgba(22, 93, 255, 0.35);
}
.ds-engine-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}
.ds-engine-meta {
  flex: 1;
  min-width: 0;
}
.ds-engine-name {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--dmp-text);
  line-height: 1.25;
}
.ds-engine-hint {
  font-size: 10.5px;
  color: var(--dmp-text-secondary);
  margin-top: 1px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.ds-engine-check {
  font-size: 12px;
  font-weight: 700;
  color: #165dff;
}
.ds-modal-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.ds-modal-body {
  flex: 1;
  overflow-y: auto;
  padding: 16px 18px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.ds-form-section {
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  padding: 14px 16px 6px;
  margin-bottom: 12px;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.03);
}
.ds-sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}
.ds-sec-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--dmp-text);
}
.ds-url-preview {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  margin-bottom: 12px;
  border-radius: 7px;
  background: rgba(22, 93, 255, 0.04);
  border: 1px dashed rgba(22, 93, 255, 0.28);
}
.ds-url-preview-label {
  font-size: 11px;
  font-weight: 600;
  color: #165dff;
  flex-shrink: 0;
}
.ds-url-preview-code {
  flex: 1;
  font-size: 11.5px;
  color: var(--dmp-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ds-modal-footer {
  padding: 12px 18px;
  background: var(--dmp-surface);
  border-top: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.browser-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}
.browser-split {
  display: flex;
  gap: 14px;
  min-height: 460px;
}
.browser-left {
  width: 240px;
  flex-shrink: 0;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}
.browser-right {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  overflow: hidden;
  padding: 0 0 10px;
}
.browser-col-head {
  padding: 8px 12px;
  font-size: 12.5px;
  font-weight: 600;
  background: var(--dmp-surface-subtle);
  border-bottom: 1px solid var(--dmp-border);
}
.table-list {
  max-height: 430px;
  overflow-y: auto;
  padding: 6px;
}
.table-item {
  padding: 7px 10px;
  border-radius: 6px;
  font-size: 12.5px;
  cursor: pointer;
  margin-bottom: 2px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.table-item:hover {
  background: var(--dmp-surface-subtle);
}
.table-item.active {
  background: rgba(22, 93, 255, 0.1);
  color: #165dff;
  font-weight: 600;
}
.tb-name {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.pool-mini-kpi {
  background: var(--dmp-surface-subtle);
  border: 1px solid var(--dmp-border);
  border-radius: 8px;
  padding: 10px 12px;
}
.pool-mini-label {
  font-size: 11.5px;
  color: var(--dmp-text-secondary);
}
.pool-mini-val {
  font-size: 18px;
  font-weight: 700;
  color: var(--dmp-text);
  margin-top: 2px;
}
</style>
