<template>
  <div v-if="alerts.length" class="dmp-card alert-summary-bar" :class="`has-${topSeverity}`">
    <div class="alert-bar-left">
      <span class="alert-pulse-dot" :class="`is-${topSeverity}`" />
      <span class="alert-bar-title">条件预警监控</span>
      <a-space size="mini">
        <a-tag v-if="criticalCount > 0" size="small" color="red" bordered>
          严重 {{ criticalCount }}
        </a-tag>
        <a-tag v-if="warningCount > 0" size="small" color="orangered" bordered>
          预警 {{ warningCount }}
        </a-tag>
        <a-tag v-if="successCount > 0" size="small" color="green" bordered>
          达标 {{ successCount }}
        </a-tag>
      </a-space>
    </div>

    <div class="alert-bar-items">
      <button
        v-for="item in visibleAlerts"
        :key="`${item.widgetId}_${item.rule.id}`"
        type="button"
        class="alert-chip"
        :class="`is-${item.rule.severity}`"
        :title="`点击定位至「${item.widgetTitle}」：${item.summary}`"
        @click="emit('locate', item)"
      >
        <span class="alert-chip-dot" />
        <span class="alert-chip-title">{{ item.widgetTitle }}</span>
        <span class="alert-chip-desc">{{ item.rule.label || item.summary }}</span>
      </button>

      <a-button
        v-if="alerts.length > 4"
        size="mini"
        type="text"
        @click="expanded = !expanded"
      >
        {{ expanded ? '收起' : `展开全部 (${alerts.length})` }}
      </a-button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import type { AlertEvaluationResult, AlertSeverity } from '../core/types';

const props = defineProps<{
  alerts: AlertEvaluationResult[];
}>();

const emit = defineEmits<{
  (e: 'locate', item: AlertEvaluationResult): void;
}>();

const expanded = ref(false);

const criticalCount = computed(
  () => props.alerts.filter((a) => a.rule.severity === 'critical').length
);
const warningCount = computed(
  () => props.alerts.filter((a) => a.rule.severity === 'warning').length
);
const successCount = computed(
  () => props.alerts.filter((a) => a.rule.severity === 'success').length
);

const topSeverity = computed<AlertSeverity>(() => {
  if (criticalCount.value > 0) return 'critical';
  if (warningCount.value > 0) return 'warning';
  return 'success';
});

const visibleAlerts = computed(() =>
  expanded.value ? props.alerts : props.alerts.slice(0, 4)
);
</script>

<style scoped>
.alert-summary-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 8px 14px;
  flex-wrap: wrap;
  border-left: 3px solid #f53f3f;
}
.alert-summary-bar.has-critical {
  border-left-color: #f53f3f;
  background: linear-gradient(90deg, rgba(245, 63, 63, 0.06) 0%, var(--dmp-surface, #fff) 45%);
}
.alert-summary-bar.has-warning {
  border-left-color: #ff7d00;
  background: linear-gradient(90deg, rgba(255, 125, 0, 0.06) 0%, var(--dmp-surface, #fff) 45%);
}
.alert-summary-bar.has-success {
  border-left-color: #00b42a;
  background: linear-gradient(90deg, rgba(0, 180, 42, 0.06) 0%, var(--dmp-surface, #fff) 45%);
}
.alert-bar-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.alert-bar-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--dmp-text, #1d2129);
}
.alert-pulse-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}
.alert-pulse-dot.is-critical {
  background: #f53f3f;
  box-shadow: 0 0 0 0 rgba(245, 63, 63, 0.55);
  animation: alertPulse 1.8s infinite;
}
.alert-pulse-dot.is-warning {
  background: #ff7d00;
  box-shadow: 0 0 0 0 rgba(255, 125, 0, 0.5);
  animation: alertPulse 2.2s infinite;
}
.alert-pulse-dot.is-success {
  background: #00b42a;
}
@keyframes alertPulse {
  0% {
    box-shadow: 0 0 0 0 rgba(245, 63, 63, 0.55);
  }
  70% {
    box-shadow: 0 0 0 7px rgba(245, 63, 63, 0);
  }
  100% {
    box-shadow: 0 0 0 0 rgba(245, 63, 63, 0);
  }
}
.alert-bar-items {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  flex: 1;
  min-width: 0;
}
.alert-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  max-width: 280px;
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  cursor: pointer;
  border: 1px solid transparent;
  background: var(--dmp-surface-subtle, #f7f8fa);
  color: var(--dmp-text, #1d2129);
  transition: all 0.14s ease;
}
.alert-chip.is-critical {
  border-color: rgba(245, 63, 63, 0.35);
  background: rgba(245, 63, 63, 0.08);
  color: #cb2634;
}
.alert-chip.is-warning {
  border-color: rgba(255, 125, 0, 0.35);
  background: rgba(255, 125, 0, 0.08);
  color: #d25f00;
}
.alert-chip.is-success {
  border-color: rgba(0, 180, 42, 0.35);
  background: rgba(0, 180, 42, 0.08);
  color: #009a29;
}
.alert-chip:hover {
  transform: translateY(-1px);
  filter: brightness(0.97);
}
.alert-chip-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  flex-shrink: 0;
}
.alert-chip-title {
  font-weight: 600;
  flex-shrink: 0;
}
.alert-chip-desc {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  opacity: 0.88;
}
</style>
