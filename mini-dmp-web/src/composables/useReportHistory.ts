import { computed, ref } from 'vue';
import type { ReportSpec } from '../types/reportSpec';

const MAX_HISTORY = 50;

/**
 * M2 Command-Stack Undo/Redo 管理器：
 * 维护 ReportSpec 的不可变 JSON 快照栈，支持撤销、重做与最大步数裁剪。
 */
export function useReportHistory() {
  const undoStack = ref<string[]>([]);
  const redoStack = ref<string[]>([]);
  const lastSerialized = ref<string>('');

  const canUndo = computed(() => undoStack.value.length > 0);
  const canRedo = computed(() => redoStack.value.length > 0);
  const undoCount = computed(() => undoStack.value.length);
  const redoCount = computed(() => redoStack.value.length);

  function reset(spec: ReportSpec | null) {
    undoStack.value = [];
    redoStack.value = [];
    lastSerialized.value = spec ? JSON.stringify(spec) : '';
  }

  /**
   * 在对 spec 执行变更前或变更后调用：记录上一次稳定状态入栈。
   */
  function recordChange(currentSpec: ReportSpec | null) {
    if (!currentSpec) return;
    const now = JSON.stringify(currentSpec);
    if (now === lastSerialized.value) return;
    if (lastSerialized.value) {
      undoStack.value.push(lastSerialized.value);
      if (undoStack.value.length > MAX_HISTORY) {
        undoStack.value.shift();
      }
    }
    lastSerialized.value = now;
    redoStack.value = [];
  }

  function undo(currentSpec: ReportSpec | null): ReportSpec | null {
    if (!canUndo.value) return null;
    const prev = undoStack.value.pop()!;
    if (currentSpec) {
      redoStack.value.push(JSON.stringify(currentSpec));
    }
    lastSerialized.value = prev;
    return JSON.parse(prev) as ReportSpec;
  }

  function redo(currentSpec: ReportSpec | null): ReportSpec | null {
    if (!canRedo.value) return null;
    const next = redoStack.value.pop()!;
    if (currentSpec) {
      undoStack.value.push(JSON.stringify(currentSpec));
    }
    lastSerialized.value = next;
    return JSON.parse(next) as ReportSpec;
  }

  return {
    canUndo,
    canRedo,
    undoCount,
    redoCount,
    reset,
    recordChange,
    undo,
    redo,
  };
}
