<template>
  <div class="dmp-empty-state" :class="{ 'is-compact': compact }">
    <div class="dmp-empty-visual" aria-hidden="true">
      <svg v-if="variant === 'search'" width="44" height="44" viewBox="0 0 44 44" fill="none">
        <rect x="4" y="4" width="36" height="36" rx="10" fill="var(--dmp-surface-subtle)" stroke="var(--dmp-border)" />
        <circle cx="20.5" cy="20.5" r="6.5" stroke="var(--dmp-text-muted)" stroke-width="1.8" />
        <path d="M25.5 25.5L30 30" stroke="var(--dmp-text-muted)" stroke-width="1.8" stroke-linecap="round" />
      </svg>
      <svg v-else-if="variant === 'chart'" width="44" height="44" viewBox="0 0 44 44" fill="none">
        <rect x="4" y="4" width="36" height="36" rx="10" fill="var(--dmp-surface-subtle)" stroke="var(--dmp-border)" />
        <path d="M13 29V22M20 29V16M27 29V20M31 29H11" stroke="var(--dmp-text-muted)" stroke-width="1.8" stroke-linecap="round" />
      </svg>
      <svg v-else width="44" height="44" viewBox="0 0 44 44" fill="none">
        <rect x="4" y="4" width="36" height="36" rx="10" fill="var(--dmp-surface-subtle)" stroke="var(--dmp-border)" />
        <rect x="12" y="14" width="20" height="4" rx="1.5" fill="var(--dmp-border-strong)" />
        <rect x="12" y="21" width="14" height="3.5" rx="1.5" fill="var(--dmp-border)" />
        <rect x="12" y="27" width="18" height="3.5" rx="1.5" fill="var(--dmp-border)" />
      </svg>
    </div>
    <div class="dmp-empty-title">{{ title }}</div>
    <div v-if="description" class="dmp-empty-desc">{{ description }}</div>
    <div v-if="primaryText || secondaryText || $slots.actions" class="dmp-empty-actions">
      <slot name="actions">
        <a-button v-if="primaryText" type="primary" size="small" @click="emit('primary')">
          {{ primaryText }}
        </a-button>
        <a-button v-if="secondaryText" size="small" @click="emit('secondary')">
          {{ secondaryText }}
        </a-button>
      </slot>
    </div>
  </div>
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    title?: string;
    description?: string;
    primaryText?: string;
    secondaryText?: string;
    variant?: 'table' | 'search' | 'chart';
    compact?: boolean;
  }>(),
  {
    title: '暂无数据',
    description: '',
    primaryText: '',
    secondaryText: '',
    variant: 'table',
    compact: false,
  }
);

const emit = defineEmits<{
  (e: 'primary'): void;
  (e: 'secondary'): void;
}>();
</script>

<style scoped>
.dmp-empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 36px 20px;
}
.dmp-empty-state.is-compact {
  padding: 22px 16px;
}
.dmp-empty-visual {
  margin-bottom: 12px;
}
.dmp-empty-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--dmp-text);
  margin-bottom: 4px;
}
.dmp-empty-desc {
  font-size: 12.5px;
  color: var(--dmp-text-secondary);
  max-width: 380px;
  line-height: 1.55;
}
.dmp-empty-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 14px;
}
</style>
