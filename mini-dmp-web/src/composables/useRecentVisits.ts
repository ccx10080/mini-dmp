import { ref } from 'vue';

const STORAGE_KEY = 'mini-dmp-recent-visits';
const MAX_ITEMS = 6;

function loadInitial(): string[] {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string').slice(0, MAX_ITEMS) : [];
  } catch {
    return [];
  }
}

const recentVisits = ref<string[]>(loadInitial());

export function useRecentVisits() {
  function recordVisit(menuKey: string) {
    if (!menuKey || menuKey === 'overview') return;
    const next = [menuKey, ...recentVisits.value.filter((k) => k !== menuKey)].slice(0, MAX_ITEMS);
    recentVisits.value = next;
    try {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
    } catch {
      // ignore storage quota errors
    }
  }

  function clearVisits() {
    recentVisits.value = [];
    try {
      localStorage.removeItem(STORAGE_KEY);
    } catch {
      // ignore
    }
  }

  return {
    recentVisits,
    recordVisit,
    clearVisits,
  };
}
