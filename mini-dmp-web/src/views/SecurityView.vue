<template>
  <div class="security-page">
    <div class="dmp-card">
      <a-tabs v-model:active-key="activeTab" type="rounded">
        <!-- Tab 1: 第一步 · 敏感数据发现与 L1-L4 分级 -->
        <a-tab-pane key="discovery" title="1. 敏感发现与分级">
          <SecurityDiscoveryPanel
            :table-options="tableOptions"
            :role-preset-options="rolePresetOptions"
            @cls-changed="loadAll"
          />
        </a-tab-pane>

        <!-- Tab 2: 第二步 · 访问与脱敏策略（合并 RLS + CLS，策略演练沙箱随点随测） -->
        <a-tab-pane key="policies" title="2. 访问与脱敏策略">
          <div class="sec-policy-header">
            <a-space size="small" wrap>
              <a-radio-group v-model="policySubTab" type="button" size="small">
                <a-radio value="rls">行级权限 RLS ({{ enabledRlsCount }}/{{ rlsPolicies.length }})</a-radio>
                <a-radio value="cls">列级脱敏 CLS ({{ enabledClsCount }}/{{ clsPolicies.length }})</a-radio>
              </a-radio-group>
              <a-tag size="small" color="arcoblue" bordered>覆盖 {{ rlsModelCount }} 个模型</a-tag>
              <a-tag size="small" color="purple" bordered>{{ uniqueRoles.length }} 个受控角色</a-tag>
              <a-tag size="small" color="orangered" bordered>高敏 L3/L4 规则 {{ highSensitivityCount }} 条</a-tag>
              <a-tag size="small" color="green" bordered>{{ maskingStrategies.length }} 套脱敏算法</a-tag>
            </a-space>

            <a-space size="small">
              <a-button size="small" type="outline" status="warning" @click="sandboxDrawerVisible = true">
                策略演练沙箱
              </a-button>
              <a-button
                v-if="policySubTab === 'rls'"
                type="primary"
                size="small"
                @click="openRlsModal()"
              >
                <template #icon><icon-plus /></template>
                新增 RLS 策略
              </a-button>
              <a-button
                v-else
                type="primary"
                size="small"
                @click="openClsModal()"
              >
                <template #icon><icon-plus /></template>
                新增 CLS 策略
              </a-button>
            </a-space>
          </div>

          <!-- 子视图 2A: 行级权限策略 (RLS) -->
          <template v-if="policySubTab === 'rls'">
            <div class="sec-toolbar">
              <a-space wrap size="small">
                <a-select
                  v-model="rlsFilterModel"
                  size="small"
                  allow-clear
                  style="width: 210px"
                  placeholder="按数据模型筛选"
                >
                  <a-option v-for="m in modelOptions" :key="m.model_code" :value="m.model_code">
                    {{ m.model_name || m.model_code }}
                  </a-option>
                </a-select>
                <a-input
                  v-model="rlsKeyword"
                  size="small"
                  allow-clear
                  style="width: 200px"
                  placeholder="搜索策略名 / 角色 / 谓词"
                />
                <a-button size="small" :loading="loading" @click="loadAll">刷新</a-button>
              </a-space>
            </div>

            <a-table
              :data="filteredRls"
              :loading="loading"
              :pagination="{ pageSize: 8 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="启用" :width="68" align="center">
                  <template #cell="{ record }">
                    <a-switch
                      size="small"
                      :model-value="record.enabled !== false"
                      @change="(v) => handleToggleRls(record.id, Boolean(v))"
                    />
                  </template>
                </a-table-column>
                <a-table-column title="策略名称" data-index="policy_name" :width="180">
                  <template #cell="{ record }">
                    <div class="sec-mono" style="font-weight: 600">{{ record.policy_name }}</div>
                    <div v-if="record.description" class="sec-kpi-sub">{{ record.description }}</div>
                  </template>
                </a-table-column>
                <a-table-column title="数据模型" data-index="model_code" :width="150">
                  <template #cell="{ record }">
                    <a-tag size="small" color="cyan">{{ record.model_code }}</a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="适用角色" data-index="role_code" :width="140">
                  <template #cell="{ record }">
                    <a-tag color="arcoblue" bordered size="small">{{ record.role_code }}</a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="动态过滤谓词 (WHERE 注入)">
                  <template #cell="{ record }">
                    <code class="sec-expr">{{ record.filter_expr }}</code>
                  </template>
                </a-table-column>
                <a-table-column title="优先级" data-index="priority" :width="72" align="center" />
                <a-table-column title="操作" :width="190" fixed="right">
                  <template #cell="{ record }">
                    <a-space size="mini">
                      <a-button size="mini" type="outline" @click="jumpToSandbox(record.role_code, record.model_code)">
                        演练
                      </a-button>
                      <a-button size="mini" @click="openRlsModal(record)">编辑</a-button>
                      <a-popconfirm content="确认删除该行级权限策略？" @ok="removeRls(record.id)">
                        <a-button size="mini" status="danger">删除</a-button>
                      </a-popconfirm>
                    </a-space>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </template>

          <!-- 子视图 2B: 列级脱敏策略 (CLS) -->
          <template v-else>
            <div class="sec-toolbar">
              <a-space wrap size="small">
                <a-select
                  v-model="clsFilterLevel"
                  size="small"
                  allow-clear
                  style="width: 150px"
                  placeholder="按敏感分级筛选"
                >
                  <a-option value="L1">L1（公开）</a-option>
                  <a-option value="L2">L2（内部）</a-option>
                  <a-option value="L3">L3（敏感）</a-option>
                  <a-option value="L4">L4（机密）</a-option>
                  <a-option value="COLUMN">指定物理列</a-option>
                </a-select>
                <a-input
                  v-model="clsKeyword"
                  size="small"
                  allow-clear
                  style="width: 200px"
                  placeholder="搜索策略名 / 角色 / 脱敏方式"
                />
                <a-button size="small" :loading="loading" @click="loadAll">刷新</a-button>
              </a-space>
            </div>

            <a-table
              :data="filteredCls"
              :loading="loading"
              :pagination="{ pageSize: 8 }"
              size="small"
              :bordered="{ wrapper: true, cell: false }"
            >
              <template #columns>
                <a-table-column title="启用" :width="68" align="center">
                  <template #cell="{ record }">
                    <a-switch
                      size="small"
                      :model-value="record.enabled !== false"
                      @change="(v) => handleToggleCls(record.id, Boolean(v))"
                    />
                  </template>
                </a-table-column>
                <a-table-column title="策略名称" data-index="policy_name" :width="180">
                  <template #cell="{ record }">
                    <div class="sec-mono" style="font-weight: 600">{{ record.policy_name }}</div>
                    <div v-if="record.description" class="sec-kpi-sub">{{ record.description }}</div>
                  </template>
                </a-table-column>
                <a-table-column title="作用范围" :width="175">
                  <template #cell="{ record }">
                    <a-tag v-if="record.target_level" :color="levelColor(record.target_level)" bordered size="small">
                      {{ record.target_level }} 敏感级
                    </a-tag>
                    <a-tag v-else color="gray" bordered size="small">
                      {{ record.bound_column_name ? `${record.bound_table_name || ''}.${record.bound_column_name}` : `列 ID #${record.column_id}` }}
                    </a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="适用角色" data-index="role_code" :width="135">
                  <template #cell="{ record }">
                    <a-tag color="purple" bordered size="small">{{ record.role_code }}</a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="脱敏算法" data-index="mask_strategy" :width="145">
                  <template #cell="{ record }">
                    <a-tag color="orange" size="small">{{ record.mask_strategy }}</a-tag>
                  </template>
                </a-table-column>
                <a-table-column title="脱敏效果示意 / 自定义表达式">
                  <template #cell="{ record }">
                    <span v-if="record.mask_strategy === 'CUSTOM'" class="sec-mono">{{ record.mask_expr }}</span>
                    <span v-else class="sec-preview-text">{{ strategySample(record.mask_strategy) }}</span>
                  </template>
                </a-table-column>
                <a-table-column title="优先级" :width="72" align="center">
                  <template #cell="{ record }">{{ record.priority ?? 100 }}</template>
                </a-table-column>
                <a-table-column title="操作" :width="190" fixed="right">
                  <template #cell="{ record }">
                    <a-space size="mini">
                      <a-button size="mini" type="outline" @click="jumpToSandbox(record.role_code)">
                        演练
                      </a-button>
                      <a-button size="mini" @click="openClsModal(record)">编辑</a-button>
                      <a-popconfirm content="确认删除该列级脱敏策略？" @ok="removeCls(record.id)">
                        <a-button size="mini" status="danger">删除</a-button>
                      </a-popconfirm>
                    </a-space>
                  </template>
                </a-table-column>
              </template>
            </a-table>
          </template>
        </a-tab-pane>

        <!-- Tab 3: 第三步 · 权限审批与 TTL 临时授权合流 -->
        <a-tab-pane key="grants" title="3. 权限审批与临时授权">
          <div class="sec-policy-header">
            <a-radio-group v-model="grantSubTab" type="button" size="small">
              <a-radio value="requests">资产权限申请审批</a-radio>
              <a-radio value="ttl">临时授权令牌 (TTL)</a-radio>
            </a-radio-group>
            <span class="sec-kpi-sub">审批通过后自动签发 TTL 临时豁免令牌，PDP 网关实时生效</span>
          </div>

          <AccessRequestsTab v-show="grantSubTab === 'requests'" @refresh-all="loadAll" />
          <SecurityTempGrantPanel
            v-show="grantSubTab === 'ttl'"
            :table-options="tableOptions"
            :model-options="modelOptions"
            :role-preset-options="rolePresetOptions"
          />
        </a-tab-pane>

        <!-- Tab 4: 第四步 · 敏感访问审计与零宽数字水印溯源 -->
        <a-tab-pane key="audit-watermark" title="4. 安全审计与水印溯源">
          <SecurityAuditWatermarkPanel />
        </a-tab-pane>
      </a-tabs>
    </div>

    <!-- 双模策略生效演练沙箱抽屉（随时呼出验证 RLS/CLS 下推与即席 SQL 出口脱敏） -->
    <a-drawer
      v-model:visible="sandboxDrawerVisible"
      title="双模策略生效演练沙箱（SQL 下推 + 即席 SQL 出口脱敏）"
      :width="'min(980px, 95vw)'"
      :footer="false"
    >
      <div class="sec-sandbox-bar">
        <div style="margin-bottom: 10px">
          <a-radio-group v-model="sandboxMode" type="button" size="small">
            <a-radio value="SEMANTIC">模式一：语义层 SQL 编译期下推（RLS + CLS）</a-radio>
            <a-radio value="ADHOC_SQL">模式二：即席 SQL 结果集后置脱敏（PEP 出口拦截）</a-radio>
          </a-radio-group>
        </div>

        <a-space v-if="sandboxMode === 'SEMANTIC'" wrap size="small">
          <span class="sec-label">模型</span>
          <a-select v-model="sandboxForm.modelCode" size="small" style="width: 190px">
            <a-option v-for="m in modelOptions" :key="m.model_code" :value="m.model_code">
              {{ m.model_name || m.model_code }}
            </a-option>
          </a-select>

          <span class="sec-label">模拟角色（支持逗号多角色）</span>
          <a-select
            v-model="sandboxForm.roleCode"
            size="small"
            allow-create
            allow-search
            style="width: 210px"
            placeholder="如 analyst,regional_manager"
          >
            <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
          </a-select>

          <span class="sec-label">区域属性 (X-User-Region)</span>
          <a-select
            v-model="sandboxForm.region"
            size="small"
            allow-create
            allow-clear
            style="width: 130px"
            placeholder="如 华东"
          >
            <a-option value="华东">华东</a-option>
            <a-option value="华北">华北</a-option>
            <a-option value="华南">华南</a-option>
            <a-option value="西南">西南</a-option>
          </a-select>

          <a-button type="primary" size="small" :loading="simulating" @click="runSandbox">
            对比演练（无限制 vs 模拟角色）
          </a-button>
        </a-space>

        <div v-else class="sec-sql-sim-form">
          <a-space wrap size="small" style="margin-bottom: 8px">
            <span class="sec-label">数据源</span>
            <a-select v-model="sqlSimForm.datasourceCode" size="small" style="width: 190px">
              <a-option v-for="ds in datasourceOptions" :key="ds.code" :value="ds.code">
                {{ ds.name || ds.code }} ({{ ds.engine_type || ds.engineType }})
              </a-option>
            </a-select>

            <span class="sec-label">模拟角色（支持逗号多角色）</span>
            <a-select
              v-model="sqlSimForm.roleCode"
              size="small"
              allow-create
              allow-search
              style="width: 220px"
              placeholder="如 analyst,guest"
            >
              <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
            </a-select>

            <a-button type="primary" size="small" :loading="simulating" @click="runSqlSandbox">
              执行即席 SQL 后置脱敏对比
            </a-button>
          </a-space>
          <a-textarea
            v-model="sqlSimForm.sql"
            :auto-size="{ minRows: 2, maxRows: 4 }"
            placeholder="输入只读 SELECT 语句，例如 SELECT * FROM dwd.dim_store LIMIT 10"
          />
        </div>
      </div>

      <div v-if="sandboxMode === 'SEMANTIC' && sandboxResult" class="sec-sandbox-res">
        <a-row :gutter="14">
          <a-col :span="12">
            <div class="sec-sim-card">
              <div class="sec-sim-head">
                <span>基线查询（无安全限制）</span>
                <a-tag color="gray" size="small">返回 {{ sandboxResult.baselineRows.length }} 行</a-tag>
              </div>
              <a-table
                :data="sandboxResult.baselineRows"
                :pagination="false"
                size="mini"
                :bordered="{ wrapper: true, cell: false }"
                :scroll="{ x: '100%' }"
              >
                <template #columns>
                  <a-table-column
                    v-for="col in sandboxResult.columns"
                    :key="'b_' + col"
                    :title="col"
                    :data-index="col"
                  />
                </template>
              </a-table>
              <div v-if="sandboxResult.baselineSql" class="sec-sql-box">
                <div class="sec-sql-title">基线 SQL</div>
                <pre>{{ sandboxResult.baselineSql }}</pre>
              </div>
            </div>
          </a-col>

          <a-col :span="12">
            <div class="sec-sim-card is-controlled">
              <div class="sec-sim-head">
                <span>
                  受控角色：<strong class="is-blue">{{ sandboxForm.roleCode }}</strong>
                  <span v-if="sandboxForm.region" class="sec-kpi-sub">（region={{ sandboxForm.region }}）</span>
                </span>
                <a-tag
                  :color="sandboxResult.controlledRows.length < sandboxResult.baselineRows.length ? 'green' : 'arcoblue'"
                  size="small"
                >
                  返回 {{ sandboxResult.controlledRows.length }} 行
                </a-tag>
              </div>
              <a-table
                :data="sandboxResult.controlledRows"
                :pagination="false"
                size="mini"
                :bordered="{ wrapper: true, cell: false }"
                :scroll="{ x: '100%' }"
              >
                <template #columns>
                  <a-table-column
                    v-for="col in sandboxResult.columns"
                    :key="'c_' + col"
                    :title="col"
                    :data-index="col"
                  />
                </template>
              </a-table>
              <div v-if="sandboxResult.controlledSql" class="sec-sql-box">
                <div class="sec-sql-title">安全改写后 SQL（已注入 RLS / CLS）</div>
                <pre>{{ sandboxResult.controlledSql }}</pre>
              </div>
            </div>
          </a-col>
        </a-row>
      </div>

      <div v-else-if="sandboxMode === 'ADHOC_SQL' && sqlSimResult" class="sec-sandbox-res">
        <div class="sec-policy-hits">
          <span class="sec-label">命中脱敏列：</span>
          <a-tag v-if="!sqlSimResult.maskedColumns.length" color="gray" size="small">未命中任何 CLS 策略</a-tag>
          <a-space v-else wrap size="mini">
            <a-tag
              v-for="(desc, col) in sqlSimResult.appliedPolicies"
              :key="col"
              color="orangered"
              bordered
              size="small"
            >
              {{ col }} → {{ desc }}
            </a-tag>
          </a-space>
        </div>

        <a-row :gutter="14">
          <a-col :span="12">
            <div class="sec-sim-card">
              <div class="sec-sim-head">
                <span>原始明文结果（无角色头）</span>
                <a-tag color="gray" size="small">{{ sqlSimResult.baselineRows.length }} 行</a-tag>
              </div>
              <a-table
                :data="sqlSimResult.baselineRows"
                :pagination="false"
                size="mini"
                :bordered="{ wrapper: true, cell: false }"
                :scroll="{ x: '100%' }"
              >
                <template #columns>
                  <a-table-column
                    v-for="col in sqlSimResult.columns"
                    :key="'sb_' + col"
                    :title="col"
                    :data-index="col"
                  />
                </template>
              </a-table>
            </div>
          </a-col>
          <a-col :span="12">
            <div class="sec-sim-card is-controlled">
              <div class="sec-sim-head">
                <span>PEP 后置脱敏结果（角色：{{ sqlSimResult.roles.join(', ') || '无' }}）</span>
                <a-tag color="green" size="small">脱敏 {{ sqlSimResult.maskedColumns.length }} 列</a-tag>
              </div>
              <a-table
                :data="sqlSimResult.controlledRows"
                :pagination="false"
                size="mini"
                :bordered="{ wrapper: true, cell: false }"
                :scroll="{ x: '100%' }"
              >
                <template #columns>
                  <a-table-column
                    v-for="col in sqlSimResult.columns"
                    :key="'sc_' + col"
                    :title="col"
                    :data-index="col"
                  />
                </template>
              </a-table>
            </div>
          </a-col>
        </a-row>
      </div>

      <div v-else class="sec-empty">
        选择演练模式与模拟角色（支持逗号分隔多角色冲突裁决）后点击运行，即可实时验证 SQL 下推与结果集后置脱敏效果。
      </div>
    </a-drawer>

    <!-- 新增/编辑 RLS 策略弹窗 -->
    <a-modal
      v-model:visible="rlsModal"
      :title="editingRlsId ? '编辑行级权限策略（RLS）' : '新增行级权限策略（RLS）'"
      :width="560"
      :ok-loading="saving"
      @ok="submitRls"
    >
      <a-form :model="rlsForm" layout="vertical" size="small">
        <div v-if="!editingRlsId" class="sec-tpl-bar">
          <span class="sec-kpi-sub">常用谓词模板：</span>
          <a-space size="mini" wrap>
            <a-button size="mini" @click="applyRlsTpl('REGION')">按用户区域动态隔离</a-button>
            <a-button size="mini" @click="applyRlsTpl('EAST')">仅限华东大区</a-button>
            <a-button size="mini" @click="applyRlsTpl('CHANNEL')">仅限 APP 渠道</a-button>
          </a-space>
        </div>

        <a-row :gutter="12">
          <a-col :span="14">
            <a-form-item label="策略名称" required>
              <a-input v-model="rlsForm.policyName" placeholder="如 rls_regional_mgr_region" />
            </a-form-item>
          </a-col>
          <a-col :span="10">
            <a-form-item label="优先级（越小越先）">
              <a-input-number v-model="rlsForm.priority" :min="1" :max="999" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="数据模型" required>
              <a-select v-model="rlsForm.modelCode" allow-create allow-search>
                <a-option v-for="m in modelOptions" :key="m.model_code" :value="m.model_code">
                  {{ m.model_name || m.model_code }} ({{ m.model_code }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="适用角色" required>
              <a-select v-model="rlsForm.roleCode" allow-create allow-search placeholder="选择或输入角色">
                <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="动态过滤谓词（支持 {{user.region}} 等上下文占位符）" required>
          <a-textarea
            v-model="rlsForm.filterExpr"
            :auto-size="{ minRows: 2, maxRows: 4 }"
            placeholder="d_store.region_name = '{{user.region}}'"
          />
        </a-form-item>

        <a-form-item label="策略说明">
          <a-input v-model="rlsForm.description" placeholder="可选：备注该策略的业务归属或合规依据" />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 新增/编辑 CLS 策略弹窗 -->
    <a-modal
      v-model:visible="clsModal"
      :title="editingClsId ? '编辑列级脱敏策略（CLS）' : '新增列级脱敏策略（CLS）'"
      :width="620"
      :ok-loading="saving"
      @ok="submitCls"
    >
      <a-form :model="clsForm" layout="vertical" size="small">
        <a-row :gutter="12">
          <a-col :span="10">
            <a-form-item label="策略名称" required>
              <a-input v-model="clsForm.policyName" placeholder="如 cls_analyst_l3_mask" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="适用角色" required>
              <a-select v-model="clsForm.roleCode" allow-create allow-search placeholder="选择或输入角色">
                <a-option v-for="r in rolePresetOptions" :key="r" :value="r">{{ r }}</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="6">
            <a-form-item label="优先级">
              <a-input-number v-model="clsForm.priority" :min="1" :max="999" style="width: 100%" />
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="策略绑定方式">
          <a-radio-group v-model="clsBindMode" type="button" size="small">
            <a-radio value="LEVEL">按字段敏感分级（全局生效）</a-radio>
            <a-radio value="COLUMN">按指定物理列（最高优先级）</a-radio>
          </a-radio-group>
        </a-form-item>

        <a-form-item v-if="clsBindMode === 'LEVEL'" label="目标敏感分级" required>
          <a-select v-model="clsForm.targetLevel">
            <a-option value="L1">L1（公开）</a-option>
            <a-option value="L2">L2（内部）</a-option>
            <a-option value="L3">L3（敏感）</a-option>
            <a-option value="L4">L4（机密）</a-option>
          </a-select>
        </a-form-item>

        <a-row v-else :gutter="12">
          <a-col :span="12">
            <a-form-item label="选择资产表" required>
              <a-select v-model="clsSelectedTableId" placeholder="先选择表" @change="loadTableColumns">
                <a-option v-for="t in tableOptions" :key="t.id" :value="t.id">
                  [{{ t.layer }}] {{ t.fullName }}
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="选择物理列" required>
              <a-select v-model="clsForm.columnId" placeholder="选择列">
                <a-option v-for="c in tableColumnOptions" :key="c.id" :value="c.id">
                  {{ c.column_name }} ({{ c.security_level || 'L1' }})
                </a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>

        <a-form-item label="脱敏算法（双模 SPI 注册表）" required>
          <a-select v-model="clsForm.maskStrategy">
            <a-option v-for="s in maskingStrategies" :key="s.code" :value="s.code">
              {{ s.code }}（{{ s.displayName }} · 严格度 {{ s.strictness }}）
            </a-option>
          </a-select>
        </a-form-item>

        <a-form-item v-if="clsForm.maskStrategy === 'CUSTOM'" label="自定义脱敏 SQL（用 {{col}} 代表原列）" required>
          <a-input v-model="clsForm.maskExpr" placeholder="CONCAT(LEFT({{col}}, 2), '****')" />
        </a-form-item>

        <a-form-item label="策略说明">
          <a-input v-model="clsForm.description" placeholder="可选：备注该脱敏策略的业务场景" />
        </a-form-item>

        <div class="sec-mask-preview-box">
          <span class="sec-kpi-sub">脱敏效果实时示意：</span>
          <span class="sec-mono">{{ strategySample(clsForm.maskStrategy) }}</span>
        </div>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../api/client';
import SecurityDiscoveryPanel from '../components/SecurityDiscoveryPanel.vue';
import SecurityTempGrantPanel from '../components/SecurityTempGrantPanel.vue';
import SecurityAuditWatermarkPanel from '../components/SecurityAuditWatermarkPanel.vue';
import AccessRequestsTab from '../components/assets/AccessRequestsTab.vue';

interface StrategyMeta {
  code: string;
  displayName: string;
  samplePreview: string;
  strictness: number;
}

const DEFAULT_STRATEGIES: StrategyMeta[] = [
  { code: 'MASK_ALL', displayName: '首字保留掩码', samplePreview: '上海静安旗舰店 → 上***', strictness: 70 },
  { code: 'MASK_PHONE', displayName: '手机号中间 4 位掩码', samplePreview: '13812345678 → 138****5678', strictness: 60 },
  { code: 'MASK_IDCARD', displayName: '身份证中间 10 位掩码', samplePreview: '310101199001011234 → 3101**********1234', strictness: 75 },
  { code: 'MASK_EMAIL', displayName: '电子邮箱前缀掩码', samplePreview: 'alice.wang@corp.com → al***@corp.com', strictness: 55 },
  { code: 'MASK_BANKCARD', displayName: '银行卡号中间掩码', samplePreview: '6222021234567890123 → 6222***********0123', strictness: 75 },
  { code: 'HASH_SHA256', displayName: 'SHA-256 不可逆哈希', samplePreview: 'user_001 → 9f86d081884c7d65...', strictness: 85 },
  { code: 'NUMERIC_NOISE', displayName: '数值百位泛化脱敏', samplePreview: '12845.67 → 12800', strictness: 50 },
  { code: 'NULLIFY', displayName: '置空屏蔽 (NULL)', samplePreview: '任意明文 → NULL', strictness: 100 },
  { code: 'CUSTOM', displayName: '自定义脱敏表达式', samplePreview: '按自定义 SQL 表达式动态改写', strictness: 80 },
  { code: 'NONE', displayName: '白名单放行（不脱敏）', samplePreview: '原样明文返回', strictness: 0 },
];

const props = defineProps<{ initialTab?: string }>();

const VALID_TABS = ['discovery', 'policies', 'grants', 'audit-watermark'];
const activeTab = ref(
  props.initialTab && VALID_TABS.includes(props.initialTab) ? props.initialTab : 'policies'
);
const policySubTab = ref<'rls' | 'cls'>('rls');
const grantSubTab = ref<'requests' | 'ttl'>('requests');
const sandboxDrawerVisible = ref(false);

watch(
  () => props.initialTab,
  (val) => {
    if (val && VALID_TABS.includes(val)) {
      activeTab.value = val;
      if (val === 'grants') grantSubTab.value = 'requests';
    }
  }
);
const loading = ref(false);
const saving = ref(false);
const simulating = ref(false);

const rlsPolicies = ref<any[]>([]);
const clsPolicies = ref<any[]>([]);
const maskingStrategies = ref<StrategyMeta[]>(DEFAULT_STRATEGIES);
const modelOptions = ref<any[]>([]);
const datasourceOptions = ref<any[]>([]);
const tableOptions = ref<Array<{ id: number; layer: string; fullName: string }>>([]);
const tableColumnOptions = ref<any[]>([]);

const rlsFilterModel = ref<string | undefined>(undefined);
const rlsKeyword = ref('');
const clsFilterLevel = ref<string | undefined>(undefined);
const clsKeyword = ref('');

const rlsModal = ref(false);
const editingRlsId = ref<number | null>(null);
const rlsForm = reactive({
  policyName: '',
  modelCode: 'sm_trade_order',
  roleCode: 'regional_manager',
  filterExpr: "d_store.region_name = '{{user.region}}'",
  priority: 50,
  description: '',
  enabled: true,
});

const clsModal = ref(false);
const editingClsId = ref<number | null>(null);
const clsBindMode = ref<'LEVEL' | 'COLUMN'>('LEVEL');
const clsSelectedTableId = ref<number | undefined>(undefined);
const clsForm = reactive({
  policyName: '',
  targetLevel: 'L3',
  columnId: undefined as number | undefined,
  roleCode: 'guest',
  maskStrategy: 'MASK_ALL',
  maskExpr: '',
  priority: 100,
  description: '',
  enabled: true,
});

const sandboxMode = ref<'SEMANTIC' | 'ADHOC_SQL'>('SEMANTIC');
const sandboxForm = reactive({
  modelCode: 'sm_trade_order',
  roleCode: 'regional_manager',
  region: '华东',
});
const sandboxResult = ref<{
  columns: string[];
  baselineRows: any[];
  controlledRows: any[];
  baselineSql: string;
  controlledSql: string;
} | null>(null);

const sqlSimForm = reactive({
  datasourceCode: 'local_duckdb',
  roleCode: 'guest',
  sql: 'SELECT * FROM dwd.dim_store LIMIT 10',
});
const sqlSimResult = ref<{
  roles: string[];
  columns: string[];
  baselineRows: any[];
  controlledRows: any[];
  maskedColumns: string[];
  appliedPolicies: Record<string, string>;
} | null>(null);

const enabledRlsCount = computed(() => rlsPolicies.value.filter((p) => p.enabled !== false).length);
const enabledClsCount = computed(() => clsPolicies.value.filter((p) => p.enabled !== false).length);
const rlsModelCount = computed(() => new Set(rlsPolicies.value.map((p) => p.model_code)).size);
const uniqueRoles = computed(() => {
  const s = new Set<string>();
  rlsPolicies.value.forEach((p) => p.role_code && s.add(p.role_code));
  clsPolicies.value.forEach((p) => p.role_code && s.add(p.role_code));
  return Array.from(s);
});
const highSensitivityCount = computed(() =>
  clsPolicies.value.filter((p) => p.target_level === 'L3' || p.target_level === 'L4').length
);

const rolePresetOptions = computed(() => {
  const defaults = ['regional_manager', 'analyst', 'guest', 'finance_auditor', 'admin'];
  return Array.from(new Set([...uniqueRoles.value, ...defaults]));
});

const filteredRls = computed(() => {
  const kw = rlsKeyword.value.trim().toLowerCase();
  return rlsPolicies.value.filter((p) => {
    if (rlsFilterModel.value && p.model_code !== rlsFilterModel.value) return false;
    if (!kw) return true;
    return (
      String(p.policy_name || '').toLowerCase().includes(kw) ||
      String(p.role_code || '').toLowerCase().includes(kw) ||
      String(p.filter_expr || '').toLowerCase().includes(kw)
    );
  });
});

const filteredCls = computed(() => {
  const kw = clsKeyword.value.trim().toLowerCase();
  return clsPolicies.value.filter((p) => {
    if (clsFilterLevel.value) {
      if (clsFilterLevel.value === 'COLUMN' && p.target_level) return false;
      if (clsFilterLevel.value !== 'COLUMN' && p.target_level !== clsFilterLevel.value) return false;
    }
    if (!kw) return true;
    return (
      String(p.policy_name || '').toLowerCase().includes(kw) ||
      String(p.role_code || '').toLowerCase().includes(kw) ||
      String(p.mask_strategy || '').toLowerCase().includes(kw)
    );
  });
});

function levelColor(lv: string) {
  if (lv === 'L4') return 'red';
  if (lv === 'L3') return 'orangered';
  if (lv === 'L2') return 'gold';
  return 'green';
}

function strategySample(strategy: string) {
  const code = (strategy || '').toUpperCase();
  const found = maskingStrategies.value.find((s) => s.code === code);
  return found ? found.samplePreview : '-';
}

function applyRlsTpl(type: 'REGION' | 'EAST' | 'CHANNEL') {
  const suffix = Date.now() % 1000;
  if (type === 'REGION') {
    rlsForm.policyName = `rls_region_dyn_${suffix}`;
    rlsForm.roleCode = 'regional_manager';
    rlsForm.filterExpr = "d_store.region_name = '{{user.region}}'";
  } else if (type === 'EAST') {
    rlsForm.policyName = `rls_east_only_${suffix}`;
    rlsForm.roleCode = 'east_analyst';
    rlsForm.filterExpr = "d_store.region_name = '华东'";
  } else {
    rlsForm.policyName = `rls_app_channel_${suffix}`;
    rlsForm.roleCode = 'app_ops';
    rlsForm.filterExpr = "f.channel_code = 'APP'";
  }
}

function openRlsModal(record?: any) {
  if (record) {
    editingRlsId.value = record.id;
    Object.assign(rlsForm, {
      policyName: record.policy_name || '',
      modelCode: record.model_code || 'sm_trade_order',
      roleCode: record.role_code || '',
      filterExpr: record.filter_expr || '',
      priority: record.priority ?? 100,
      description: record.description || '',
      enabled: record.enabled !== false,
    });
  } else {
    editingRlsId.value = null;
    Object.assign(rlsForm, {
      policyName: `rls_policy_${Date.now() % 1000}`,
      modelCode: modelOptions.value[0]?.model_code || 'sm_trade_order',
      roleCode: 'regional_manager',
      filterExpr: "d_store.region_name = '{{user.region}}'",
      priority: 50,
      description: '',
      enabled: true,
    });
  }
  rlsModal.value = true;
}

function openClsModal(record?: any) {
  clsSelectedTableId.value = undefined;
  tableColumnOptions.value = [];
  if (record) {
    editingClsId.value = record.id;
    clsBindMode.value = record.column_id ? 'COLUMN' : 'LEVEL';
    Object.assign(clsForm, {
      policyName: record.policy_name || '',
      targetLevel: record.target_level || 'L3',
      columnId: record.column_id || undefined,
      roleCode: record.role_code || '',
      maskStrategy: record.mask_strategy || 'MASK_ALL',
      maskExpr: record.mask_expr || '',
      priority: record.priority ?? 100,
      description: record.description || '',
      enabled: record.enabled !== false,
    });
  } else {
    editingClsId.value = null;
    clsBindMode.value = 'LEVEL';
    Object.assign(clsForm, {
      policyName: `cls_policy_${Date.now() % 1000}`,
      targetLevel: 'L3',
      columnId: undefined,
      roleCode: 'guest',
      maskStrategy: 'MASK_ALL',
      maskExpr: '',
      priority: 100,
      description: '',
      enabled: true,
    });
  }
  clsModal.value = true;
}

async function loadTableColumns() {
  clsForm.columnId = undefined;
  if (!clsSelectedTableId.value) {
    tableColumnOptions.value = [];
    return;
  }
  try {
    const res = await dmpApi.listColumns(clsSelectedTableId.value);
    tableColumnOptions.value = res.items || [];
  } catch {
    tableColumnOptions.value = [];
  }
}

async function loadAll() {
  loading.value = true;
  try {
    const [rls, cls, strategiesRes, models, tables, datasources] = await Promise.all([
      dmpApi.listRlsPolicies(),
      dmpApi.listClsPolicies(),
      dmpApi.listMaskingStrategies().catch(() => ({ items: DEFAULT_STRATEGIES })),
      dmpApi.listDataModels(),
      dmpApi.listTables(),
      dmpApi.listDatasources().catch(() => ({ items: [] })),
    ]);
    rlsPolicies.value = rls.items || [];
    clsPolicies.value = cls.items || [];
    if (strategiesRes.items?.length) {
      maskingStrategies.value = strategiesRes.items;
    }
    modelOptions.value = models.items || [];
    datasourceOptions.value = datasources.items || [];
    tableOptions.value = (tables.items || []).map((t: any) => ({
      id: t.id,
      layer: t.layer || 'ODS',
      fullName: `${t.schema_name}.${t.table_name}`,
    }));
    if (modelOptions.value.length && !modelOptions.value.some((m) => m.model_code === sandboxForm.modelCode)) {
      sandboxForm.modelCode = modelOptions.value[0].model_code;
    }
    if (datasourceOptions.value.length && !datasourceOptions.value.some((d) => d.code === sqlSimForm.datasourceCode)) {
      sqlSimForm.datasourceCode = datasourceOptions.value[0].code;
    }
  } catch (e: any) {
    Message.error(e.message || '加载安全策略失败');
  } finally {
    loading.value = false;
  }
}

async function submitRls() {
  if (!rlsForm.policyName.trim() || !rlsForm.roleCode.trim() || !rlsForm.filterExpr.trim()) {
    Message.warning('请完整填写策略名称、角色与过滤谓词');
    return;
  }
  saving.value = true;
  try {
    if (editingRlsId.value) {
      await dmpApi.updateRlsPolicy(editingRlsId.value, { ...rlsForm });
      Message.success('RLS 策略已更新');
    } else {
      await dmpApi.createRlsPolicy({ ...rlsForm });
      Message.success('RLS 策略已保存');
    }
    rlsModal.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '保存失败');
  } finally {
    saving.value = false;
  }
}

async function handleToggleRls(id: number, enabled: boolean) {
  try {
    await dmpApi.toggleRlsPolicy(id, enabled);
    Message.success(enabled ? '已启用该 RLS 策略' : '已停用该 RLS 策略');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '切换状态失败');
  }
}

async function removeRls(id: number) {
  try {
    await dmpApi.deleteRlsPolicy(id);
    Message.success('已删除 RLS 策略');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

async function submitCls() {
  if (!clsForm.policyName.trim() || !clsForm.roleCode.trim()) {
    Message.warning('请填写策略名称与适用角色');
    return;
  }
  if (clsBindMode.value === 'COLUMN' && !clsForm.columnId) {
    Message.warning('请选择要脱敏的物理列');
    return;
  }
  saving.value = true;
  try {
    const payload: any = {
      policyName: clsForm.policyName,
      roleCode: clsForm.roleCode,
      maskStrategy: clsForm.maskStrategy,
      maskExpr: clsForm.maskStrategy === 'CUSTOM' ? clsForm.maskExpr : null,
      targetLevel: clsBindMode.value === 'LEVEL' ? clsForm.targetLevel : null,
      columnId: clsBindMode.value === 'COLUMN' ? clsForm.columnId : null,
      priority: clsForm.priority,
      description: clsForm.description,
      enabled: clsForm.enabled,
    };
    if (editingClsId.value) {
      await dmpApi.updateClsPolicy(editingClsId.value, payload);
      Message.success('CLS 脱敏策略已更新');
    } else {
      await dmpApi.createClsPolicy(payload);
      Message.success('CLS 脱敏策略已保存');
    }
    clsModal.value = false;
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '保存失败');
  } finally {
    saving.value = false;
  }
}

async function handleToggleCls(id: number, enabled: boolean) {
  try {
    await dmpApi.toggleClsPolicy(id, enabled);
    Message.success(enabled ? '已启用该 CLS 策略' : '已停用该 CLS 策略');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '切换状态失败');
  }
}

async function removeCls(id: number) {
  try {
    await dmpApi.deleteClsPolicy(id);
    Message.success('已删除 CLS 策略');
    await loadAll();
  } catch (e: any) {
    Message.error(e.message || '删除失败');
  }
}

function jumpToSandbox(roleCode: string, modelCode?: string) {
  sandboxMode.value = 'SEMANTIC';
  sandboxForm.roleCode = roleCode;
  if (modelCode) sandboxForm.modelCode = modelCode;
  sandboxDrawerVisible.value = true;
  runSandbox();
}

async function runSandbox() {
  simulating.value = true;
  try {
    const metricRes = await dmpApi.listMetrics(sandboxForm.modelCode);
    const metrics = (metricRes.items || []).slice(0, 1).map((m: any) => m.metric_code);
    if (!metrics.length) {
      Message.warning('该数据模型下暂无已发布指标，无法执行演练');
      return;
    }
    const model = modelOptions.value.find((m) => m.model_code === sandboxForm.modelCode);
    const dims: string[] = (model?.dimensions || []).slice(0, 2).map((d: any) => d.dim_code || d.code).filter(Boolean);
    const body = {
      modelCode: sandboxForm.modelCode,
      metrics,
      dimensions: dims.length ? dims : ['region_name', 'store_name'],
      limit: 10,
      bypassCache: true,
    };
    const roleHeaders: Record<string, string> = {};
    if (sandboxForm.roleCode) roleHeaders['X-User-Role'] = encodeURIComponent(sandboxForm.roleCode);
    if (sandboxForm.region) roleHeaders['X-User-Region'] = encodeURIComponent(sandboxForm.region);

    const [baseRes, ctrlRes] = await Promise.all([
      dmpApi.queryMetrics(body),
      dmpApi.queryMetrics(body, roleHeaders),
    ]);
    const baseRows = baseRes.rows || [];
    const ctrlRows = ctrlRes.rows || [];
    const colSet = new Set<string>();
    if (baseRows.length) Object.keys(baseRows[0]).forEach((k) => colSet.add(k));
    if (ctrlRows.length) Object.keys(ctrlRows[0]).forEach((k) => colSet.add(k));

    sandboxResult.value = {
      columns: Array.from(colSet),
      baselineRows: baseRows,
      controlledRows: ctrlRows,
      baselineSql: baseRes.meta?.compiledSql || baseRes.meta?.sql || '',
      controlledSql: ctrlRes.meta?.compiledSql || ctrlRes.meta?.sql || '',
    };
  } catch (e: any) {
    Message.error(e.message || '策略演练失败');
  } finally {
    simulating.value = false;
  }
}

async function runSqlSandbox() {
  if (!sqlSimForm.sql.trim()) {
    Message.warning('请输入要演练的只读 SELECT SQL');
    return;
  }
  simulating.value = true;
  try {
    const res = await dmpApi.simulateSqlSecurity({
      datasourceCode: sqlSimForm.datasourceCode,
      sql: sqlSimForm.sql,
      roleCode: sqlSimForm.roleCode,
      maxRows: 15,
    });
    sqlSimResult.value = {
      roles: res.roles || [],
      columns: res.columns || [],
      baselineRows: res.baselineRows || [],
      controlledRows: res.controlledRows || [],
      maskedColumns: res.maskedColumns || [],
      appliedPolicies: res.appliedPolicies || {},
    };
  } catch (e: any) {
    Message.error(e.message || '即席 SQL 后置脱敏演练失败');
  } finally {
    simulating.value = false;
  }
}

onMounted(loadAll);
</script>

<style scoped>
.sec-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.sec-kpi-card {
  padding: 12px 16px;
  border-radius: 10px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface);
}
.sec-kpi-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.sec-kpi-val {
  font-size: 22px;
  font-weight: 700;
  margin: 4px 0 2px;
  color: var(--dmp-text);
}
.sec-kpi-total {
  font-size: 13px;
  font-weight: 500;
  color: var(--dmp-text-secondary);
}
.sec-kpi-sub {
  font-size: 11px;
  color: var(--dmp-text-secondary);
}
.is-blue { color: #165dff; }
.is-orange { color: #ff7d00; }
.is-purple { color: #722ed1; }
.is-green { color: #00b42a; }

.sec-policy-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-bg);
  margin: 8px 0 12px;
}
.sec-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  margin: 8px 0 12px;
}
.sec-mono {
  font-family: ui-monospace, monospace;
  font-size: 12px;
}
.sec-expr {
  font-family: ui-monospace, monospace;
  font-size: 12px;
  padding: 2px 6px;
  border-radius: 4px;
  background: var(--dmp-bg);
  color: #165dff;
}
.sec-preview-text {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.sec-tpl-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px dashed var(--dmp-border);
}
.sec-mask-preview-box {
  padding: 8px 12px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
  display: flex;
  align-items: center;
  gap: 8px;
}
.sec-sandbox-bar {
  margin: 8px 0 14px;
  padding: 12px 14px;
  border-radius: 10px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}
.sec-sql-sim-form {
  display: flex;
  flex-direction: column;
}
.sec-policy-hits {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-bottom: 10px;
  padding: 8px 12px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}
.sec-label {
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.sec-sim-card {
  border: 1px solid var(--dmp-border);
  border-radius: 10px;
  padding: 12px;
  background: var(--dmp-surface);
}
.sec-sim-card.is-controlled {
  border-color: rgba(22, 93, 255, 0.4);
}
.sec-sim-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
  font-size: 13px;
  font-weight: 600;
}
.sec-sql-box {
  margin-top: 10px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--dmp-bg);
  border: 1px solid var(--dmp-border);
}
.sec-sql-title {
  font-size: 11px;
  color: var(--dmp-text-secondary);
  margin-bottom: 4px;
}
.sec-sql-box pre {
  margin: 0;
  font-family: ui-monospace, monospace;
  font-size: 11.5px;
  white-space: pre-wrap;
  word-break: break-all;
  color: var(--dmp-text);
}
.sec-empty {
  padding: 40px 0;
  text-align: center;
  color: var(--dmp-text-secondary);
  font-size: 13px;
}
</style>
