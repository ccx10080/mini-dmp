import { ref, watch, type Ref } from 'vue';

/**
 * 持久化页面子 Tab 或筛选状态至 sessionStorage，
 * 避免切换菜单或刷新页面时丢失当前上下文。
 */
export function usePersistedRef<T extends string>(
  storageKey: string,
  defaultValue: T,
  allowedValues?: readonly T[]
): Ref<T> {
  let initial = defaultValue;
  try {
    const saved = sessionStorage.getItem(storageKey) as T | null;
    if (saved && (!allowedValues || allowedValues.includes(saved))) {
      initial = saved;
    }
  } catch {
    // ignore storage errors
  }

  const state = ref(initial) as Ref<T>;

  watch(state, (val) => {
    try {
      sessionStorage.setItem(storageKey, val);
    } catch {
      // ignore storage errors
    }
  });

  return state;
}
