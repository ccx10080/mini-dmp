<template>
  <div>
    <!-- 顶部 6+1 类资产分布 KPI 卡片 -->
    <div class="catalog-type-strip">
      <div
        v-for="card in UNIFIED_TYPE_CARDS"
        :key="card.key"
        class="catalog-type-card"
        :class="{ active: unifiedFilters.assetType === card.key }"
        @click="selectUnifiedType(card.key)"
      >
        <div class="ct-head">
          <span>{{ card.label }}</span>
          <a-tag :color="card.color" size="small" bordered>{{ card.key }}</a-tag>
        </div>
        <div class="ct-val">{{ unifiedTypeCounts[card.key] ?? 0 }}</div>
      </div>
    </div>

    <!-- 热门资产榜 TOP 5（数据集市消费热度） -->
    <div v-if="hotAssets.length" class="hot-assets-strip">
      <span class="hot-assets-title">🔥 热门资产榜 TOP 5</span>
      <div class="hot-assets-list">
        <button
          v-for="(h, idx) in hotAssets"
          :key="h.urn"
          type="button"
          class="hot-asset-chip"
          @click="openUnifiedAsset(h)"
        >
          <span class="hot-rank-badge" :class="{ top: idx < 3 }">#{{ idx + 1 }}</span>
          <a-tag :color="assetTypeColor(h.assetType)" size="small" bordered>{{ h.assetTypeLabel }}</a-tag>
          <span class="hot-asset-name">{{ h.name }}</span>
          <span class="hot-asset-score">🔥 {{ h.heatScore ?? 0 }}</span>
        </button>
      </div>
    </div>

    <div class="dmp-card">
      <!-- 全域搜索 + 多维分面筛选条 -->
      <div class="unified-facet-bar">
        <a-space wrap size="small">
          <a-input-search
            v-model="unifiedFilters.keyword"
            size="small"
            placeholder="全域检索：表名 / 指标 / 模型 / API / 看板 / 标签 / 业务术语..."
            style="width: 280px"
            allow-clear
            @search="loadUnifiedCatalog"
            @press-enter="loadUnifiedCatalog"
            @clear="loadUnifiedCatalog"
          />
          <a-select
            v-model="unifiedFilters.domain"
            size="small"
            allow-clear
            placeholder="业务域"
            style="width: 125px"
            @change="loadUnifiedCatalog"
          >
            <a-option v-for="f in unifiedFacets.domains" :key="f.value" :value="f.value">
              {{ f.value }} ({{ f.count }})
            </a-option>
          </a-select>
          <a-select
            v-model="unifiedFilters.certification"
            size="small"
            allow-clear
            placeholder="认证等级"
            style="width: 125px"
            @change="loadUnifiedCatalog"
          >
            <a-option v-for="f in unifiedFacets.certifications" :key="f.value" :value="f.value">
              {{ certLabel(f.value) }} ({{ f.count }})
            </a-option>
          </a-select>
          <a-select
            v-model="unifiedFilters.tag"
            size="small"
            allow-clear
            placeholder="资产标签"
            style="width: 125px"
            @change="loadUnifiedCatalog"
          >
            <a-option v-for="f in unifiedFacets.tags" :key="f.value" :value="f.value">
              #{{ f.value }} ({{ f.count }})
            </a-option>
          </a-select>
          <a-select
            v-model="unifiedFilters.status"
            size="small"
            allow-clear
            placeholder="资产状态"
            style="width: 118px"
            @change="loadUnifiedCatalog"
          >
            <a-option v-for="f in unifiedFacets.statuses" :key="f.value" :value="f.value">
              {{ f.value }} ({{ f.count }})
            </a-option>
          </a-select>
          <a-select
            v-model="unifiedFilters.owner"
            size="small"
            allow-clear
            placeholder="责任人"
            style="width: 118px"
            @change="loadUnifiedCatalog"
          >
            <a-option v-for="f in unifiedFacets.owners" :key="f.value" :value="f.value">
              {{ f.value }} ({{ f.count }})
            </a-option>
          </a-select>
          <a-select
            v-if="unifiedFilters.assetType === 'ALL' || unifiedFilters.assetType === 'TABLE'"
            v-model="unifiedFilters.layer"
            size="small"
            allow-clear
            placeholder="数仓分层"
            style="width: 112px"
            @change="loadUnifiedCatalog"
          >
            <a-option v-for="f in unifiedFacets.layers" :key="f.value" :value="f.value">
              {{ f.value }} ({{ f.count }})
            </a-option>
          </a-select>
          <a-select
            v-model="unifiedFilters.sortBy"
            size="small"
            style="width: 122px"
            @change="loadUnifiedCatalog"
          >
            <a-option value="DEFAULT">默认排序</a-option>
            <a-option value="HOT">按热度排行</a-option>
            <a-option value="FAVORITES">按收藏数</a-option>
          </a-select>
          <a-checkbox v-model="unifiedFilters.onlyFavorites" @change="loadUnifiedCatalog">
            <span style="font-size: 12px">仅收藏 ({{ marketplaceSummary.myFavorites }})</span>
          </a-checkbox>
          <a-button size="small" @click="resetUnifiedFilters">重置</a-button>
        </a-space>
        <a-space size="small">
          <a-button size="small" :loading="unifiedLoading" @click="loadUnifiedCatalog">刷新</a-button>
          <a-button size="small" type="outline" @click="emit('switch-tab', 'cockpit')">
            治理驾驶舱
            <a-tag v-if="zombieCount" color="red" size="small" style="margin-left: 4px">
              {{ zombieCount }}
            </a-tag>
          </a-button>
          <a-button size="small" type="outline" @click="emit('switch-tab', 'requests')">
            权限申请单
            <a-tag v-if="marketplaceSummary.pendingRequests" color="orangered" size="small" style="margin-left: 4px">
              {{ marketplaceSummary.pendingRequests }}
            </a-tag>
          </a-button>
          <a-button size="small" type="outline" @click="emit('switch-tab', 'glossary')">术语表</a-button>
          <a-button size="small" type="outline" @click="emit('switch-tab', 'tables')">物理表 →</a-button>
        </a-space>
      </div>

      <a-table
        :data="unifiedItems"
        :loading="unifiedLoading"
        :pagination="{ pageSize: 12 }"
        size="small"
        row-key="urn"
        :scroll="{ x: 1320 }"
        :bordered="{ wrapper: true, cell: false }"
      >
        <template #columns>
          <a-table-column title="收藏" :width="52" align="center">
            <template #cell="{ record }">
              <button
                type="button"
                class="star-btn"
                :class="{ on: record.favorited }"
                :title="record.favorited ? '取消服务端收藏' : '加入收藏'"
                @click="toggleUnifiedFavorite(record)"
              >
                {{ record.favorited ? '★' : '☆' }}
              </button>
            </template>
          </a-table-column>
          <a-table-column title="资产类型" :width="98">
            <template #cell="{ record }">
              <a-tag :color="assetTypeColor(record.assetType)" size="small" bordered>
                {{ record.assetTypeLabel }}
              </a-tag>
            </template>
          </a-table-column>
          <a-table-column title="资产名称与认证" :width="275">
            <template #cell="{ record }">
              <div class="table-link-row">
                <a-space size="mini" style="min-width: 0">
                  <a-tag
                    v-if="record.certification && record.certification !== 'NONE'"
                    :color="certColor(record.certification)"
                    size="small"
                  >
                    {{ certLabel(record.certification) }}
                  </a-tag>
                  <span class="table-link" @click="openUnifiedAsset(record)">
                    {{ record.name }}
                  </span>
                </a-space>
                <a-button size="mini" type="text" @click="copyText(record.code, '已复制资产标识')">
                  复制
                </a-button>
              </div>
              <div class="unified-asset-sub">{{ record.subTitle }}</div>
            </template>
          </a-table-column>
          <a-table-column title="标签与绑定术语" :width="205">
            <template #cell="{ record }">
              <a-space wrap :size="4">
                <a-tag
                  v-for="t in (record.tags || []).slice(0, 3)"
                  :key="t"
                  size="small"
                  color="arcoblue"
                  bordered
                  style="cursor: pointer"
                  @click="unifiedFilters.tag = t; loadUnifiedCatalog()"
                >
                  #{{ t }}
                </a-tag>
                <a-tag
                  v-for="g in (record.glossaryTerms || []).slice(0, 2)"
                  :key="g.termId"
                  size="small"
                  color="purple"
                  bordered
                  style="cursor: pointer"
                  @click="emit('switch-tab', 'glossary')"
                >
                  词:{{ g.termName }}
                </a-tag>
                <span
                  v-if="!(record.tags?.length) && !(record.glossaryTerms?.length)"
                  style="font-size: 11.5px; color: var(--dmp-text-secondary); opacity: 0.6"
                >
                  未打标
                </span>
              </a-space>
            </template>
          </a-table-column>
          <a-table-column title="热度 / 互动" :width="148">
            <template #cell="{ record }">
              <div style="font-weight: 600; font-size: 12.5px; font-variant-numeric: tabular-nums">
                🔥 {{ record.heatScore ?? 0 }}
              </div>
              <div class="unified-asset-sub" style="font-variant-numeric: tabular-nums">
                👁 {{ record.viewCount ?? 0 }} · ★ {{ record.favoriteCount ?? 0 }} · 💬 {{ record.commentCount ?? 0 }}
              </div>
            </template>
          </a-table-column>
          <a-table-column title="业务域 / 分层" :width="125">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-tag size="small" bordered>{{ record.domain }}</a-tag>
                <a-tag v-if="record.layer" :color="layerColor(record.layer)" size="small" bordered>
                  {{ record.layer }}
                </a-tag>
              </a-space>
            </template>
          </a-table-column>
          <a-table-column title="责任人 / 管家" :width="118">
            <template #cell="{ record }">
              <div>{{ record.owner }}</div>
              <div v-if="record.steward" class="unified-asset-sub">
                管家: {{ record.steward }}
              </div>
              <div v-else-if="record.bizOwner && record.bizOwner !== record.owner" class="unified-asset-sub">
                业务: {{ record.bizOwner }}
              </div>
            </template>
          </a-table-column>
          <a-table-column title="操作" :width="295">
            <template #cell="{ record }">
              <a-space size="mini">
                <a-button size="mini" type="outline" @click="openUnifiedAsset(record)">
                  {{ record.assetType === 'TABLE' ? '表全景' : '详情/讨论' }}
                </a-button>
                <a-button size="mini" @click="openAccessModal(record)">申请权限</a-button>
                <a-button size="mini" @click="openGovModal(record)">认证/打标</a-button>
                <a-button
                  v-if="record.assetType === 'TABLE'"
                  size="mini"
                  @click="emit('trace-lineage', record.code)"
                >
                  血缘
                </a-button>
                <a-button
                  v-else
                  size="mini"
                  type="primary"
                  @click="emit('navigate', record.targetMenu)"
                >
                  进入
                </a-button>
              </a-space>
            </template>
          </a-table-column>
        </template>
      </a-table>
    </div>

    <!-- 全域资产详情、跨类型关联与评论讨论抽屉 -->
    <a-drawer
      v-model:visible="unifiedDetailVisible"
      :title="activeUnifiedAsset ? `${activeUnifiedAsset.assetTypeLabel}详情 · ${activeUnifiedAsset.name}` : '资产详情'"
      :width="'min(720px, 95vw)'"
      :footer="false"
    >
      <template v-if="activeUnifiedAsset">
        <div class="detail-header-strip" style="margin-bottom: 14px">
          <a-space wrap>
            <a-tag :color="assetTypeColor(activeUnifiedAsset.assetType)" bordered>
              {{ activeUnifiedAsset.assetTypeLabel }}
            </a-tag>
            <a-tag
              v-if="activeUnifiedAsset.certification && activeUnifiedAsset.certification !== 'NONE'"
              :color="certColor(activeUnifiedAsset.certification)"
              size="small"
            >
              {{ certLabel(activeUnifiedAsset.certification) }}
            </a-tag>
            <a-tag :color="assetStatusColor(activeUnifiedAsset.status)" size="small">
              {{ activeUnifiedAsset.status }}
            </a-tag>
            <a-tag size="small" bordered>{{ activeUnifiedAsset.domain }}</a-tag>
            <a-tag size="small" color="orangered" bordered>🔥 {{ activeUnifiedAsset.heatScore ?? 0 }}</a-tag>
          </a-space>
          <a-space size="mini" wrap>
            <a-button size="mini" @click="toggleUnifiedFavorite(activeUnifiedAsset)">
              {{ activeUnifiedAsset.favorited ? '★ 已收藏' : '☆ 收藏' }}
            </a-button>
            <a-button size="mini" type="outline" status="success" @click="openAccessModal(activeUnifiedAsset)">
              申请权限
            </a-button>
            <a-button size="mini" type="outline" @click="openGovModal(activeUnifiedAsset)">认证 / 打标</a-button>
            <a-button size="mini" @click="copyText(activeUnifiedAsset.urn, '已复制资产 URN')">复制 URN</a-button>
            <a-button
              size="mini"
              type="primary"
              @click="
                unifiedDetailVisible = false;
                emit('navigate', activeUnifiedAsset.targetMenu);
              "
            >
              进入工作台
            </a-button>
          </a-space>
        </div>

        <a-descriptions :column="2" bordered size="small" style="margin-bottom: 16px">
          <a-descriptions-item label="资产名称">{{ activeUnifiedAsset.name }}</a-descriptions-item>
          <a-descriptions-item label="编码 / 路径">
            <span class="unified-urn">{{ activeUnifiedAsset.code }}</span>
          </a-descriptions-item>
          <a-descriptions-item label="技术责任人">{{ activeUnifiedAsset.owner || '-' }}</a-descriptions-item>
          <a-descriptions-item label="数据管家">{{ activeUnifiedAsset.steward || activeUnifiedAsset.bizOwner || '-' }}</a-descriptions-item>
          <a-descriptions-item label="认证等级">
            <a-tag :color="certColor(activeUnifiedAsset.certification)" size="small">
              {{ certLabel(activeUnifiedAsset.certification) }}
            </a-tag>
            <span v-if="activeUnifiedAsset.certificationNote" class="unified-asset-sub" style="margin-left: 6px">
              {{ activeUnifiedAsset.certificationNote }}
            </span>
          </a-descriptions-item>
          <a-descriptions-item label="消费热度">
            👁 {{ activeUnifiedAsset.viewCount ?? 0 }} 浏览 · ★ {{ activeUnifiedAsset.favoriteCount ?? 0 }} 收藏 · 💬 {{ activeUnifiedAsset.commentCount ?? 0 }} 评论
          </a-descriptions-item>
          <a-descriptions-item label="全局 URN" :span="2">
            <span class="unified-urn">{{ activeUnifiedAsset.urn }}</span>
          </a-descriptions-item>
          <a-descriptions-item label="多维标签" :span="2">
            <a-space v-if="activeUnifiedAsset.tags?.length" wrap :size="4">
              <a-tag v-for="t in activeUnifiedAsset.tags" :key="t" size="small" color="arcoblue" bordered>#{{ t }}</a-tag>
            </a-space>
            <span v-else style="color: var(--dmp-text-secondary)">暂未打标</span>
          </a-descriptions-item>
          <a-descriptions-item label="关联业务术语" :span="2">
            <a-space v-if="activeUnifiedAsset.glossaryTerms?.length" wrap :size="4">
              <a-tag v-for="g in activeUnifiedAsset.glossaryTerms" :key="g.termId" size="small" color="purple" bordered>
                {{ g.termName }}{{ g.columnName ? ` (${g.columnName})` : '' }}
              </a-tag>
            </a-space>
            <span v-else style="color: var(--dmp-text-secondary)">暂未绑定业务术语</span>
          </a-descriptions-item>
          <a-descriptions-item v-if="activeUnifiedAsset.meta?.formulaExpr" label="计算公式" :span="2">
            <span class="unified-urn">{{ activeUnifiedAsset.meta.formulaExpr }}</span>
          </a-descriptions-item>
          <a-descriptions-item v-if="activeUnifiedAsset.meta?.openUrl" label="开放网关地址" :span="2">
            <span class="unified-urn">
              {{ activeUnifiedAsset.meta.httpMethod }} {{ activeUnifiedAsset.meta.openUrl }}
            </span>
          </a-descriptions-item>
          <a-descriptions-item label="业务描述 / 口径" :span="2">
            {{ activeUnifiedAsset.description || '暂未填写业务描述' }}
          </a-descriptions-item>
        </a-descriptions>

        <div style="font-size: 13.5px; font-weight: 600; margin-bottom: 10px">
          跨类型关联资产 ({{ unifiedRelations.length }})
        </div>
        <a-spin :loading="unifiedRelationsLoading" style="width: 100%; margin-bottom: 18px">
          <a-empty v-if="!unifiedRelations.length" description="暂未发现上下游或同域关联资产" />
          <div v-for="rel in unifiedRelations" :key="rel.urn" class="relation-card">
            <div>
              <a-space size="mini">
                <a-tag :color="assetTypeColor(rel.assetType)" size="small" bordered>{{ rel.assetTypeLabel }}</a-tag>
                <span style="font-weight: 600">{{ rel.name }}</span>
                <a-tag size="small" color="gray">{{ rel.relationLabel }}</a-tag>
              </a-space>
              <div class="unified-asset-sub">{{ rel.subTitle }}</div>
            </div>
            <a-space size="mini">
              <a-button size="mini" type="outline" @click="openUnifiedAsset(rel)">查看</a-button>
              <a-button
                size="mini"
                @click="
                  unifiedDetailVisible = false;
                  emit('navigate', rel.targetMenu);
                "
              >
                跳转
              </a-button>
            </a-space>
          </div>
        </a-spin>

        <!-- 资产讨论与问题反馈 -->
        <div style="font-size: 13.5px; font-weight: 600; margin-bottom: 10px">
          资产讨论与问题反馈 ({{ assetComments.length }})
        </div>
        <div style="display: flex; gap: 8px; margin-bottom: 12px; flex-wrap: wrap">
          <a-select v-model="newCommentType" size="small" style="width: 118px">
            <a-option value="DISCUSSION">使用讨论</a-option>
            <a-option value="QUESTION">口径疑问</a-option>
            <a-option value="DATA_ISSUE">数据异常</a-option>
          </a-select>
          <a-input
            v-model="newCommentContent"
            size="small"
            placeholder="发表关于口径、使用经验或数据质量的反馈..."
            style="flex: 1; min-width: 200px"
            @press-enter="submitAssetComment"
          />
          <a-button size="small" type="primary" :loading="commentSubmitting" @click="submitAssetComment">
            发表
          </a-button>
        </div>
        <a-spin :loading="commentsLoading" style="width: 100%">
          <a-empty v-if="!assetComments.length" description="暂无讨论记录，欢迎发表第一条评论" />
          <div v-for="c in assetComments" :key="c.commentId" class="comment-card">
            <div class="comment-head">
              <a-space size="mini">
                <a-tag :color="commentTypeColor(c.commentType)" size="small" bordered>
                  {{ commentTypeLabel(c.commentType) }}
                </a-tag>
                <span style="font-weight: 600; font-size: 12.5px">{{ c.author }}</span>
                <span class="unified-asset-sub">{{ formatTime(c.createdAt) }}</span>
              </a-space>
              <a-popconfirm content="确认删除该条评论？" @ok="removeAssetComment(c.commentId)">
                <a-button size="mini" type="text" status="danger">删除</a-button>
              </a-popconfirm>
            </div>
            <div style="font-size: 12.5px; line-height: 1.55; margin-top: 4px">{{ c.content }}</div>
          </div>
        </a-spin>
      </template>
    </a-drawer>

    <!-- 申请数据资产权限弹窗 -->
    <a-modal
      v-model:visible="accessModalVisible"
      :title="`申请资产权限 · ${accessDraft.assetName}`"
      :ok-loading="accessSaving"
      @ok="submitAccessRequest"
    >
      <a-form :model="accessDraft" layout="vertical" size="small">
        <a-form-item label="目标资产 URN">
          <span class="unified-urn">{{ accessDraft.assetUrn }}</span>
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="8">
            <a-form-item label="申请人">
              <a-input v-model="accessDraft.applicant" placeholder="analyst_li" />
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="申请权限级别">
              <a-select v-model="accessDraft.accessLevel">
                <a-option value="QUERY">只读查询 (QUERY)</a-option>
                <a-option value="EXPORT">数据导出 (EXPORT)</a-option>
                <a-option value="API_CALL">API 调用 (API_CALL)</a-option>
                <a-option value="MANAGE">管理维护 (MANAGE)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="8">
            <a-form-item label="有效期">
              <a-select v-model="accessDraft.expireDays">
                <a-option :value="7">7 天</a-option>
                <a-option :value="30">30 天</a-option>
                <a-option :value="90">90 天</a-option>
                <a-option :value="365">365 天</a-option>
              </a-select>
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="业务用途与申请理由" required>
          <a-textarea
            v-model="accessDraft.reason"
            :auto-size="{ minRows: 3, maxRows: 5 }"
            placeholder="请说明业务使用场景、调用频率及数据安全承诺..."
          />
        </a-form-item>
      </a-form>
    </a-modal>

    <!-- 资产认证与多维标签治理弹窗 -->
    <a-modal
      v-model:visible="govModalVisible"
      :title="`资产认证与标签 · ${govDraft.assetName}`"
      :ok-loading="govSaving"
      @ok="saveGovMeta"
    >
      <a-form :model="govDraft" layout="vertical" size="small">
        <a-form-item label="资产 URN">
          <span class="unified-urn">{{ govDraft.assetUrn }}</span>
        </a-form-item>
        <a-row :gutter="12">
          <a-col :span="12">
            <a-form-item label="官方认证等级">
              <a-select v-model="govDraft.certification">
                <a-option value="NONE">未认证</a-option>
                <a-option value="OFFICIAL">官方权威 (OFFICIAL)</a-option>
                <a-option value="VERIFIED">已校验 (VERIFIED)</a-option>
                <a-option value="DEPRECATED">待下线 / 废弃 (DEPRECATED)</a-option>
              </a-select>
            </a-form-item>
          </a-col>
          <a-col :span="12">
            <a-form-item label="数据管家 (Steward)">
              <a-input v-model="govDraft.steward" placeholder="如 trade_ops / data_team" />
            </a-form-item>
          </a-col>
        </a-row>
        <a-form-item label="认证说明 / 使用建议">
          <a-input v-model="govDraft.certificationNote" placeholder="如：经财务对齐，作为经营分析唯一权威口径" />
        </a-form-item>
        <a-form-item label="多维标签（回车新增，支持多个）">
          <a-input-tag v-model="govDraft.tags" placeholder="输入标签后按回车，如：核心KPI、T+1、财务对齐" allow-clear />
        </a-form-item>
      </a-form>
    </a-modal>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { Message } from '@arco-design/web-vue';
import { dmpApi } from '../../api/client';
import {
  UNIFIED_TYPE_CARDS,
  assetStatusColor,
  assetTypeColor,
  certColor,
  certLabel,
  commentTypeColor,
  commentTypeLabel,
  copyText,
  formatTime,
  layerColor,
} from '../../composables/useAssetCatalogMeta';

defineProps<{
  zombieCount: number;
}>();

const emit = defineEmits<{
  (e: 'open-table', tableId: number): void;
  (e: 'switch-tab', tab: 'unified' | 'tables' | 'glossary' | 'requests' | 'cockpit'): void;
  (e: 'catalog-loaded', payload: { items: any[]; pendingRequests: number; favoritedUrns?: string[] }): void;
  (e: 'favorite-toggled', payload: { urn: string; favorited: boolean }): void;
  (e: 'refresh-all'): void;
  (e: 'trace-lineage', nodeId: string): void;
  (e: 'navigate', menu: string): void;
}>();

const unifiedLoading = ref(false);
const unifiedItems = ref<any[]>([]);
const hotAssets = ref<any[]>([]);
const marketplaceSummary = ref({
  myFavorites: 0,
  pendingRequests: 0,
  totalComments: 0,
  totalViews: 0,
});
const unifiedTypeCounts = ref<Record<string, number>>({
  ALL: 0,
  TABLE: 0,
  METRIC: 0,
  MODEL: 0,
  API: 0,
  DASHBOARD: 0,
  REPORT: 0,
});
const unifiedFacets = ref<{
  domains: Array<{ value: string; count: number }>;
  owners: Array<{ value: string; count: number }>;
  statuses: Array<{ value: string; count: number }>;
  layers: Array<{ value: string; count: number }>;
  certifications: Array<{ value: string; count: number }>;
  tags: Array<{ value: string; count: number }>;
}>({
  domains: [],
  owners: [],
  statuses: [],
  layers: [],
  certifications: [],
  tags: [],
});

const unifiedFilters = reactive({
  keyword: '',
  assetType: 'ALL',
  domain: undefined as string | undefined,
  layer: undefined as string | undefined,
  status: undefined as string | undefined,
  owner: undefined as string | undefined,
  certification: undefined as string | undefined,
  tag: undefined as string | undefined,
  onlyFavorites: false,
  sortBy: 'DEFAULT' as 'DEFAULT' | 'HOT' | 'FAVORITES',
});

const unifiedDetailVisible = ref(false);
const activeUnifiedAsset = ref<any | null>(null);
const unifiedRelationsLoading = ref(false);
const unifiedRelations = ref<any[]>([]);

const assetComments = ref<any[]>([]);
const commentsLoading = ref(false);
const newCommentType = ref<'DISCUSSION' | 'QUESTION' | 'DATA_ISSUE'>('DISCUSSION');
const newCommentContent = ref('');
const commentSubmitting = ref(false);

const accessModalVisible = ref(false);
const accessSaving = ref(false);
const accessDraft = reactive({
  assetUrn: '',
  assetName: '',
  assetType: 'TABLE',
  applicant: 'analyst_li',
  accessLevel: 'QUERY',
  expireDays: 30,
  reason: '',
});

const govModalVisible = ref(false);
const govSaving = ref(false);
const govDraft = reactive({
  assetUrn: '',
  assetName: '',
  certification: 'NONE',
  certificationNote: '',
  tags: [] as string[],
  steward: '',
});

function isUnfiltered(): boolean {
  return (
    !unifiedFilters.keyword.trim() &&
    unifiedFilters.assetType === 'ALL' &&
    !unifiedFilters.domain &&
    !unifiedFilters.layer &&
    !unifiedFilters.status &&
    !unifiedFilters.owner &&
    !unifiedFilters.certification &&
    !unifiedFilters.tag &&
    !unifiedFilters.onlyFavorites
  );
}

async function loadUnifiedCatalog() {
  unifiedLoading.value = true;
  try {
    const res = await dmpApi.searchUnifiedCatalog({
      keyword: unifiedFilters.keyword.trim() || undefined,
      assetType: unifiedFilters.assetType,
      domain: unifiedFilters.domain || undefined,
      layer: unifiedFilters.layer || undefined,
      status: unifiedFilters.status || undefined,
      owner: unifiedFilters.owner || undefined,
      certification: unifiedFilters.certification || undefined,
      tag: unifiedFilters.tag || undefined,
      onlyFavorites: unifiedFilters.onlyFavorites || undefined,
      sortBy: unifiedFilters.sortBy,
    });
    unifiedItems.value = res?.items || [];
    hotAssets.value = res?.hotAssets || [];
    if (res?.marketplaceSummary) {
      marketplaceSummary.value = res.marketplaceSummary;
    }
    unifiedTypeCounts.value = res?.typeCounts || unifiedTypeCounts.value;
    unifiedFacets.value = {
      domains: res?.facets?.domains || [],
      owners: res?.facets?.owners || [],
      statuses: res?.facets?.statuses || [],
      layers: res?.facets?.layers || [],
      certifications: res?.facets?.certifications || [],
      tags: res?.facets?.tags || [],
    };
    if (activeUnifiedAsset.value) {
      const fresh = unifiedItems.value.find((i) => i.urn === activeUnifiedAsset.value.urn);
      if (fresh) activeUnifiedAsset.value = fresh;
    }

    const favoritedUrns = isUnfiltered()
      ? unifiedItems.value.filter((i) => i.favorited).map((i) => String(i.urn))
      : undefined;
    emit('catalog-loaded', {
      items: unifiedItems.value,
      pendingRequests: Number(marketplaceSummary.value.pendingRequests || 0),
      favoritedUrns,
    });
  } catch (e: any) {
    Message.error(e?.message || '加载全域统一资产目录失败');
  } finally {
    unifiedLoading.value = false;
  }
}

function selectUnifiedType(typeKey: string) {
  unifiedFilters.assetType = typeKey;
  if (typeKey !== 'ALL' && typeKey !== 'TABLE') {
    unifiedFilters.layer = undefined;
  }
  loadUnifiedCatalog();
}

function resetUnifiedFilters() {
  unifiedFilters.keyword = '';
  unifiedFilters.assetType = 'ALL';
  unifiedFilters.domain = undefined;
  unifiedFilters.layer = undefined;
  unifiedFilters.status = undefined;
  unifiedFilters.owner = undefined;
  unifiedFilters.certification = undefined;
  unifiedFilters.tag = undefined;
  unifiedFilters.onlyFavorites = false;
  unifiedFilters.sortBy = 'DEFAULT';
  loadUnifiedCatalog();
}

async function toggleUnifiedFavorite(item: any) {
  try {
    const res = await dmpApi.toggleAssetFavorite(item.urn);
    item.favorited = res.favorited;
    item.favoriteCount = res.favoriteCount;
    Message.success(res.favorited ? '已加入服务端收藏' : '已取消收藏');
    emit('favorite-toggled', { urn: item.urn, favorited: Boolean(res.favorited) });
    await loadUnifiedCatalog();
  } catch (e: any) {
    Message.error(e?.message || '更新收藏状态失败');
  }
}

async function openUnifiedAsset(item: any) {
  dmpApi
    .recordAssetView(item.urn)
    .then((res) => {
      if (res) {
        item.viewCount = res.viewCount;
        item.heatScore = res.heatScore;
      }
    })
    .catch(() => {});

  if (item.assetType === 'TABLE') {
    const tid = Number(item.refId || item.meta?.tableId);
    if (tid) {
      emit('open-table', tid);
      return;
    }
  }
  activeUnifiedAsset.value = item;
  unifiedDetailVisible.value = true;
  unifiedRelations.value = [];
  unifiedRelationsLoading.value = true;
  loadAssetComments(item.urn);
  try {
    const res = await dmpApi.getUnifiedAssetRelations(item.urn);
    unifiedRelations.value = res?.related || [];
  } catch {
    unifiedRelations.value = [];
  } finally {
    unifiedRelationsLoading.value = false;
  }
}

async function loadAssetComments(urn: string) {
  commentsLoading.value = true;
  try {
    const res = await dmpApi.listAssetComments(urn);
    assetComments.value = res?.items || [];
  } catch {
    assetComments.value = [];
  } finally {
    commentsLoading.value = false;
  }
}

async function submitAssetComment() {
  if (!activeUnifiedAsset.value) return;
  if (!newCommentContent.value.trim()) {
    Message.warning('请输入评论内容');
    return;
  }
  commentSubmitting.value = true;
  try {
    await dmpApi.addAssetComment({
      assetUrn: activeUnifiedAsset.value.urn,
      author: 'admin',
      commentType: newCommentType.value,
      content: newCommentContent.value.trim(),
    });
    newCommentContent.value = '';
    Message.success('评论已发布');
    await Promise.all([loadAssetComments(activeUnifiedAsset.value.urn), loadUnifiedCatalog()]);
  } catch (e: any) {
    Message.error(e?.message || '发表评论失败');
  } finally {
    commentSubmitting.value = false;
  }
}

async function removeAssetComment(commentId: string) {
  if (!activeUnifiedAsset.value) return;
  try {
    await dmpApi.deleteAssetComment(commentId);
    Message.success('评论已删除');
    await Promise.all([loadAssetComments(activeUnifiedAsset.value.urn), loadUnifiedCatalog()]);
  } catch (e: any) {
    Message.error(e?.message || '删除评论失败');
  }
}

function openAccessModal(item: any) {
  accessDraft.assetUrn = item.urn;
  accessDraft.assetName = item.name || item.code;
  accessDraft.assetType = item.assetType || 'TABLE';
  accessDraft.applicant = 'analyst_li';
  accessDraft.accessLevel = item.assetType === 'API' ? 'API_CALL' : 'QUERY';
  accessDraft.expireDays = 30;
  accessDraft.reason = '';
  accessModalVisible.value = true;
}

async function submitAccessRequest() {
  if (!accessDraft.reason.trim()) {
    Message.warning('请填写业务用途与申请理由');
    return;
  }
  accessSaving.value = true;
  try {
    await dmpApi.createAssetAccessRequest({ ...accessDraft });
    Message.success('权限申请单已提交，可在「权限申请单」页签跟踪审批进度');
    accessModalVisible.value = false;
    await loadUnifiedCatalog();
    emit('refresh-all');
  } catch (e: any) {
    Message.error(e?.message || '提交权限申请失败');
  } finally {
    accessSaving.value = false;
  }
}

function openGovModal(item: any) {
  govDraft.assetUrn = item.urn;
  govDraft.assetName = item.name || item.code;
  govDraft.certification = item.certification || 'NONE';
  govDraft.certificationNote = item.certificationNote || '';
  govDraft.tags = Array.isArray(item.tags) ? [...item.tags] : [];
  govDraft.steward = item.steward || item.bizOwner || '';
  govModalVisible.value = true;
}

async function saveGovMeta() {
  govSaving.value = true;
  try {
    await dmpApi.saveAssetGovernance({
      assetUrn: govDraft.assetUrn,
      certification: govDraft.certification,
      certificationNote: govDraft.certificationNote,
      tags: govDraft.tags,
      steward: govDraft.steward,
    });
    Message.success('资产认证与标签已保存');
    govModalVisible.value = false;
    await loadUnifiedCatalog();
    emit('refresh-all');
  } catch (e: any) {
    Message.error(e?.message || '保存认证与标签失败');
  } finally {
    govSaving.value = false;
  }
}

onMounted(() => {
  loadUnifiedCatalog();
});

defineExpose({ loadUnifiedCatalog, openUnifiedAsset });
</script>

<style scoped>
.catalog-type-strip {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}
@media (max-width: 1100px) {
  .catalog-type-strip {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}
@media (max-width: 640px) {
  .catalog-type-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.catalog-type-card {
  padding: 10px 12px;
  border-radius: 10px;
  background: var(--dmp-surface);
  border: 1.5px solid var(--dmp-border);
  cursor: pointer;
  transition: border-color 0.15s ease, transform 0.14s ease;
}
.catalog-type-card:hover {
  border-color: var(--dmp-accent);
  transform: translateY(-1px);
}
.catalog-type-card.active {
  border-color: #165dff;
  background: rgba(22, 93, 255, 0.06);
}
.ct-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--dmp-text-secondary);
}
.ct-val {
  font-size: 20px;
  font-weight: 700;
  margin-top: 4px;
  font-variant-numeric: tabular-nums;
}
.hot-assets-strip {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 14px;
  margin-bottom: 12px;
  border-radius: 10px;
  background: var(--dmp-surface);
  border: 1px solid var(--dmp-border);
}
.hot-assets-list {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  flex: 1;
}
.hot-asset-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  color: var(--dmp-text);
  cursor: pointer;
  font-size: 12px;
  transition: border-color 0.14s ease, transform 0.14s ease;
}
.hot-asset-chip:hover {
  border-color: #165dff;
  transform: translateY(-1px);
}
.hot-rank-badge {
  font-size: 11px;
  font-weight: 700;
  color: var(--dmp-text-secondary);
}
.hot-rank-badge.top {
  color: #f53f3f;
}
.hot-asset-name {
  font-weight: 600;
  max-width: 165px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.hot-asset-score {
  font-size: 11.5px;
  color: #ff7d00;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.comment-card {
  padding: 10px 12px;
  border-radius: 8px;
  border: 1px solid var(--dmp-border);
  background: var(--dmp-surface-subtle);
  margin-bottom: 8px;
}
.comment-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
</style>
