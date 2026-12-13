<template>
  <div class="nga-wrap" @mouseup="onMouseUp" @click="closeCtxMenu">
    <table class="nga-table">
      <thead>
        <tr>
          <th class="nga-corner-th">#</th>
          <th
            v-for="c in sheet.cols"
            :key="c"
            class="nga-col-th"
            :style="{ width: colWidthPx(c - 1) }"
          >
            <span class="nga-col-label">{{ colIndexToLetter(c - 1) }}</span>
            <span
              class="nga-col-resizer"
              title="拖拽调整列宽"
              @mousedown.stop.prevent="startColResize(c - 1, $event)"
            />
          </th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="r in sheet.rows" :key="r">
          <td class="nga-row-th">{{ r }}</td>
          <template v-for="c in sheet.cols" :key="c">
            <td
              v-if="!cellOf(r - 1, c - 1).hidden"
              :rowspan="cellOf(r - 1, c - 1).rowSpan || 1"
              :colspan="cellOf(r - 1, c - 1).colSpan || 1"
              :class="[
                'nga-td',
                isInSelection(r - 1, c - 1) ? 'is-selected' : '',
                isLeftParentHighlight(r - 1, c - 1) ? 'is-left-parent' : '',
                isTopParentHighlight(r - 1, c - 1) ? 'is-top-parent' : '',
                isDropOver(r - 1, c - 1) ? 'is-drop-over' : '',
                cellOf(r - 1, c - 1).style?.diagonal ? 'is-diagonal' : '',
              ]"
              :style="{
                width: colWidthPx(c - 1),
                fontWeight: cellOf(r - 1, c - 1).style?.bold ? 600 : 400,
                textAlign: cellOf(r - 1, c - 1).style?.align || 'left',
                background: cellOf(r - 1, c - 1).style?.bg || '#fff',
                color: cellOf(r - 1, c - 1).style?.color || '#1d2129',
              }"
              @mousedown="onCellMouseDown(r - 1, c - 1, $event)"
              @mouseenter="onCellMouseEnter(r - 1, c - 1)"
              @dblclick="$emit('focus-formula')"
              @contextmenu.prevent="openCtxMenu(r - 1, c - 1, $event)"
              @dragover.prevent="onCellDragOver(r - 1, c - 1, $event)"
              @dragleave="onCellDragLeave(r - 1, c - 1)"
              @drop.prevent="onCellDrop(r - 1, c - 1, $event)"
            >
              <span
                v-if="cellOf(r - 1, c - 1).expand === 'DOWN'"
                class="nga-badge is-down"
                title="纵向扩展"
              >↓</span>
              <span
                v-else-if="cellOf(r - 1, c - 1).expand === 'RIGHT'"
                class="nga-badge is-right"
                title="横向扩展"
              >→</span>

              <span
                v-if="cellOf(r - 1, c - 1).leftParent?.mode === 'NONE'"
                class="nga-parent-tag is-none"
                title="显式无左父格（独立分片）"
              >独立</span>
              <span
                v-else-if="cellOf(r - 1, c - 1).leftParent?.mode === 'COORD' && cellOf(r - 1, c - 1).leftParent?.ref"
                class="nga-parent-tag is-coord"
                :title="`显式左父格: ${cellOf(r - 1, c - 1).leftParent?.ref}`"
              >↖{{ cellOf(r - 1, c - 1).leftParent?.ref }}</span>

              <span v-if="isLeftParentHighlight(r - 1, c - 1)" class="nga-hl-tag is-lp">左父格</span>
              <span v-if="isTopParentHighlight(r - 1, c - 1)" class="nga-hl-tag is-tp">上父格</span>

              <span class="nga-val">{{ cellOf(r - 1, c - 1).value }}</span>
            </td>
          </template>
        </tr>
      </tbody>
    </table>

    <!-- 右键上下文菜单 -->
    <div
      v-if="ctxMenu.visible"
      class="nga-ctx-menu"
      :style="{ left: ctxMenu.x + 'px', top: ctxMenu.y + 'px' }"
      @click.stop
    >
      <div class="nga-ctx-item" @click="runCtx('insertRowAbove')">上方插入行</div>
      <div class="nga-ctx-item" @click="runCtx('insertRowBelow')">下方插入行</div>
      <div class="nga-ctx-item is-danger" @click="runCtx('deleteRow')">删除当前行</div>
      <div class="nga-ctx-divider" />
      <div class="nga-ctx-item" @click="runCtx('insertColLeft')">左侧插入列</div>
      <div class="nga-ctx-item" @click="runCtx('insertColRight')">右侧插入列</div>
      <div class="nga-ctx-item is-danger" @click="runCtx('deleteCol')">删除当前列</div>
      <div class="nga-ctx-divider" />
      <div class="nga-ctx-item" @click="runCtx('merge')">合并选中单元格</div>
      <div class="nga-ctx-item" @click="runCtx('split')">拆分单元格</div>
      <div class="nga-ctx-item" @click="runCtx('clear')">清空单元格内容</div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue';
import { colIndexToLetter } from '../../utils/chineseReportEngine';
import type { CellSpec, DroppedFieldPayload, SheetSpec } from '../../types/reportSpec';

const props = defineProps<{
  sheet: SheetSpec;
  selStart: { r: number; c: number };
  selEnd: { r: number; c: number };
}>();

const emit = defineEmits<{
  (e: 'update:selStart', v: { r: number; c: number }): void;
  (e: 'update:selEnd', v: { r: number; c: number }): void;
  (e: 'select-change'): void;
  (e: 'focus-formula'): void;
  (e: 'mutated'): void;
  (e: 'merge'): void;
  (e: 'split'): void;
  (e: 'drop-field', payload: { r: number; c: number; field: DroppedFieldPayload }): void;
}>();

const isDragging = ref(false);
const dragOverCell = ref<{ r: number; c: number } | null>(null);
const ctxMenu = ref({ visible: false, x: 0, y: 0, r: 0, c: 0 });

// 列宽拖拽状态
let resizingCol: number | null = null;
let resizeStartX = 0;
let resizeStartW = 115;

function cellOf(r: number, c: number): CellSpec {
  const key = `${r},${c}`;
  if (!props.sheet.cells[key]) {
    props.sheet.cells[key] = { value: '', rowSpan: 1, colSpan: 1, expand: 'NONE', style: { align: 'left' } };
  }
  return props.sheet.cells[key];
}

function colWidthPx(c: number): string {
  const w = props.sheet.colWidths?.[String(c)];
  return `${w && w >= 50 ? w : 118}px`;
}

function parseCoord(refStr?: string): { r: number; c: number } | null {
  if (!refStr) return null;
  const m = /^\$?([A-Za-z]+)\$?(\d+)$/.exec(refStr.trim());
  if (!m) return null;
  const letters = m[1].toUpperCase();
  let col = 0;
  for (let i = 0; i < letters.length; i++) {
    col = col * 26 + (letters.charCodeAt(i) - 64);
  }
  return { r: parseInt(m[2], 10) - 1, c: col - 1 };
}

const activeCell = computed(() => cellOf(props.selStart.r, props.selStart.c));
const activeLeftParentCoord = computed(() =>
  activeCell.value.leftParent?.mode === 'COORD' ? parseCoord(activeCell.value.leftParent.ref) : null
);
const activeTopParentCoord = computed(() =>
  activeCell.value.topParent?.mode === 'COORD' ? parseCoord(activeCell.value.topParent.ref) : null
);

function isLeftParentHighlight(r: number, c: number): boolean {
  return !!activeLeftParentCoord.value && activeLeftParentCoord.value.r === r && activeLeftParentCoord.value.c === c;
}

function isTopParentHighlight(r: number, c: number): boolean {
  return !!activeTopParentCoord.value && activeTopParentCoord.value.r === r && activeTopParentCoord.value.c === c;
}

function isInSelection(r: number, c: number): boolean {
  const r1 = Math.min(props.selStart.r, props.selEnd.r);
  const r2 = Math.max(props.selStart.r, props.selEnd.r);
  const c1 = Math.min(props.selStart.c, props.selEnd.c);
  const c2 = Math.max(props.selStart.c, props.selEnd.c);
  return r >= r1 && r <= r2 && c >= c1 && c <= c2;
}

function onCellMouseDown(r: number, c: number, e: MouseEvent) {
  if (e.button === 2) {
    if (!isInSelection(r, c)) {
      emit('update:selStart', { r, c });
      emit('update:selEnd', { r, c });
      emit('select-change');
    }
    return;
  }
  closeCtxMenu();
  emit('update:selStart', { r, c });
  emit('update:selEnd', { r, c });
  isDragging.value = true;
  emit('select-change');
}

function onCellMouseEnter(r: number, c: number) {
  if (!isDragging.value) return;
  emit('update:selEnd', { r, c });
}

function onMouseUp() {
  isDragging.value = false;
}

function isDropOver(r: number, c: number): boolean {
  return !!dragOverCell.value && dragOverCell.value.r === r && dragOverCell.value.c === c;
}

function onCellDragOver(r: number, c: number, e: DragEvent) {
  if (e.dataTransfer) {
    e.dataTransfer.dropEffect = 'copy';
  }
  dragOverCell.value = { r, c };
}

function onCellDragLeave(r: number, c: number) {
  if (dragOverCell.value && dragOverCell.value.r === r && dragOverCell.value.c === c) {
    dragOverCell.value = null;
  }
}

function onCellDrop(r: number, c: number, e: DragEvent) {
  dragOverCell.value = null;
  const rawJson = e.dataTransfer?.getData('application/x-minidmp-field');
  if (!rawJson) return;
  try {
    const field = JSON.parse(rawJson) as DroppedFieldPayload;
    if (!field?.dsId || !field?.field) return;
    emit('update:selStart', { r, c });
    emit('update:selEnd', { r, c });
    emit('drop-field', { r, c, field });
  } catch {
    // ignore malformed drag payload
  }
}

// 列宽拖拽
function startColResize(colIdx: number, e: MouseEvent) {
  resizingCol = colIdx;
  resizeStartX = e.clientX;
  resizeStartW = props.sheet.colWidths?.[String(colIdx)] || 118;
  window.addEventListener('mousemove', onColResizeMove);
  window.addEventListener('mouseup', onColResizeUp);
}

function onColResizeMove(e: MouseEvent) {
  if (resizingCol === null) return;
  const nextW = Math.max(60, Math.min(480, Math.round(resizeStartW + (e.clientX - resizeStartX))));
  if (!props.sheet.colWidths) props.sheet.colWidths = {};
  props.sheet.colWidths[String(resizingCol)] = nextW;
}

function onColResizeUp() {
  if (resizingCol !== null) {
    resizingCol = null;
    emit('mutated');
  }
  window.removeEventListener('mousemove', onColResizeMove);
  window.removeEventListener('mouseup', onColResizeUp);
}

onUnmounted(() => {
  window.removeEventListener('mousemove', onColResizeMove);
  window.removeEventListener('mouseup', onColResizeUp);
});

// 右键菜单
function openCtxMenu(r: number, c: number, e: MouseEvent) {
  ctxMenu.value = { visible: true, x: e.clientX, y: e.clientY, r, c };
}

function closeCtxMenu() {
  if (ctxMenu.value.visible) ctxMenu.value.visible = false;
}

function shiftParentCoord(refStr: string | undefined, rowAt: number, rowDelta: number, colAt: number, colDelta: number): string | undefined {
  const coord = parseCoord(refStr);
  if (!coord) return refStr;
  let nr = coord.r;
  let nc = coord.c;
  if (rowDelta !== 0 && nr >= rowAt) nr = Math.max(0, nr + rowDelta);
  if (colDelta !== 0 && nc >= colAt) nc = Math.max(0, nc + colDelta);
  return `${colIndexToLetter(nc)}${nr + 1}`;
}

function insertRowAt(atRow: number) {
  const nextCells: Record<string, CellSpec> = {};
  for (const [key, cell] of Object.entries(props.sheet.cells)) {
    const [rStr, cStr] = key.split(',');
    const r = Number(rStr);
    const c = Number(cStr);
    if (cell.leftParent?.mode === 'COORD') {
      cell.leftParent.ref = shiftParentCoord(cell.leftParent.ref, atRow, 1, -1, 0);
    }
    if (cell.topParent?.mode === 'COORD') {
      cell.topParent.ref = shiftParentCoord(cell.topParent.ref, atRow, 1, -1, 0);
    }
    const targetR = r >= atRow ? r + 1 : r;
    nextCells[`${targetR},${c}`] = cell;
  }
  props.sheet.cells = nextCells;
  props.sheet.rows += 1;
  emit('mutated');
}

function deleteRowAt(atRow: number) {
  if (props.sheet.rows <= 1) return;
  const nextCells: Record<string, CellSpec> = {};
  for (const [key, cell] of Object.entries(props.sheet.cells)) {
    const [rStr, cStr] = key.split(',');
    const r = Number(rStr);
    const c = Number(cStr);
    if (r === atRow) continue;
    if (cell.leftParent?.mode === 'COORD') {
      cell.leftParent.ref = shiftParentCoord(cell.leftParent.ref, atRow + 1, -1, -1, 0);
    }
    if (cell.topParent?.mode === 'COORD') {
      cell.topParent.ref = shiftParentCoord(cell.topParent.ref, atRow + 1, -1, -1, 0);
    }
    const targetR = r > atRow ? r - 1 : r;
    nextCells[`${targetR},${c}`] = cell;
  }
  props.sheet.cells = nextCells;
  props.sheet.rows = Math.max(1, props.sheet.rows - 1);
  const clampedR = Math.min(props.selStart.r, props.sheet.rows - 1);
  emit('update:selStart', { r: clampedR, c: props.selStart.c });
  emit('update:selEnd', { r: clampedR, c: props.selStart.c });
  emit('select-change');
  emit('mutated');
}

function insertColAt(atCol: number) {
  const nextCells: Record<string, CellSpec> = {};
  for (const [key, cell] of Object.entries(props.sheet.cells)) {
    const [rStr, cStr] = key.split(',');
    const r = Number(rStr);
    const c = Number(cStr);
    if (cell.leftParent?.mode === 'COORD') {
      cell.leftParent.ref = shiftParentCoord(cell.leftParent.ref, -1, 0, atCol, 1);
    }
    if (cell.topParent?.mode === 'COORD') {
      cell.topParent.ref = shiftParentCoord(cell.topParent.ref, -1, 0, atCol, 1);
    }
    const targetC = c >= atCol ? c + 1 : c;
    nextCells[`${r},${targetC}`] = cell;
  }
  if (props.sheet.colWidths) {
    const nextW: Record<string, number> = {};
    for (const [k, w] of Object.entries(props.sheet.colWidths)) {
      const c = Number(k);
      nextW[String(c >= atCol ? c + 1 : c)] = w;
    }
    props.sheet.colWidths = nextW;
  }
  props.sheet.cells = nextCells;
  props.sheet.cols += 1;
  emit('mutated');
}

function deleteColAt(atCol: number) {
  if (props.sheet.cols <= 1) return;
  const nextCells: Record<string, CellSpec> = {};
  for (const [key, cell] of Object.entries(props.sheet.cells)) {
    const [rStr, cStr] = key.split(',');
    const r = Number(rStr);
    const c = Number(cStr);
    if (c === atCol) continue;
    if (cell.leftParent?.mode === 'COORD') {
      cell.leftParent.ref = shiftParentCoord(cell.leftParent.ref, -1, 0, atCol + 1, -1);
    }
    if (cell.topParent?.mode === 'COORD') {
      cell.topParent.ref = shiftParentCoord(cell.topParent.ref, -1, 0, atCol + 1, -1);
    }
    const targetC = c > atCol ? c - 1 : c;
    nextCells[`${r},${targetC}`] = cell;
  }
  if (props.sheet.colWidths) {
    const nextW: Record<string, number> = {};
    for (const [k, w] of Object.entries(props.sheet.colWidths)) {
      const c = Number(k);
      if (c === atCol) continue;
      nextW[String(c > atCol ? c - 1 : c)] = w;
    }
    props.sheet.colWidths = nextW;
  }
  props.sheet.cells = nextCells;
  props.sheet.cols = Math.max(1, props.sheet.cols - 1);
  const clampedC = Math.min(props.selStart.c, props.sheet.cols - 1);
  emit('update:selStart', { r: props.selStart.r, c: clampedC });
  emit('update:selEnd', { r: props.selStart.r, c: clampedC });
  emit('select-change');
  emit('mutated');
}

function runCtx(action: string) {
  const { r, c } = ctxMenu.value;
  closeCtxMenu();
  if (action === 'insertRowAbove') insertRowAt(r);
  else if (action === 'insertRowBelow') insertRowAt(r + 1);
  else if (action === 'deleteRow') deleteRowAt(r);
  else if (action === 'insertColLeft') insertColAt(c);
  else if (action === 'insertColRight') insertColAt(c + 1);
  else if (action === 'deleteCol') deleteColAt(c);
  else if (action === 'merge') emit('merge');
  else if (action === 'split') emit('split');
  else if (action === 'clear') {
    cellOf(r, c).value = '';
    emit('select-change');
    emit('mutated');
  }
}
</script>

<style scoped>
.nga-wrap {
  overflow: auto;
  user-select: none;
  position: relative;
}
.nga-table {
  border-collapse: collapse;
  table-layout: fixed;
}
.nga-corner-th,
.nga-col-th,
.nga-row-th {
  background: var(--color-fill-2);
  border: 1px solid var(--color-border-2);
  text-align: center;
  font-size: 11.5px;
  color: var(--color-text-3);
  padding: 4px 6px;
  position: relative;
}
.nga-corner-th,
.nga-row-th {
  width: 36px;
}
.nga-col-resizer {
  position: absolute;
  top: 0;
  right: -3px;
  width: 6px;
  height: 100%;
  cursor: col-resize;
  z-index: 2;
}
.nga-col-resizer:hover {
  background: rgba(22, 93, 255, 0.35);
}
.nga-td {
  border: 1px solid #d9d9d9;
  padding: 6px 8px;
  height: 36px;
  position: relative;
  cursor: cell;
  font-size: 12.5px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.nga-td.is-selected {
  outline: 2px solid #165dff;
  outline-offset: -2px;
  z-index: 1;
}
.nga-td.is-drop-over {
  background: #e8f3ff !important;
  outline: 2px dashed #165dff;
  outline-offset: -2px;
  z-index: 2;
}
.nga-td.is-left-parent {
  box-shadow: inset 0 0 0 2px #165dff;
}
.nga-td.is-top-parent {
  box-shadow: inset 0 0 0 2px #00b42a;
}
.nga-td.is-diagonal {
  background-image: linear-gradient(
    to top right,
    transparent calc(50% - 1px),
    #bfbfbf 50%,
    transparent calc(50% + 1px)
  ) !important;
  height: 52px;
}
.nga-badge {
  position: absolute;
  top: 1px;
  left: 2px;
  font-size: 10px;
  font-weight: 700;
  padding: 0 3px;
  border-radius: 2px;
}
.nga-badge.is-down {
  background: #e8f3ff;
  color: #165dff;
}
.nga-badge.is-right {
  background: #f2e8ff;
  color: #722ed1;
}
.nga-parent-tag {
  position: absolute;
  top: 1px;
  right: 2px;
  font-size: 9.5px;
  padding: 0 3px;
  border-radius: 2px;
  line-height: 14px;
}
.nga-parent-tag.is-none {
  background: #f2e8ff;
  color: #722ed1;
}
.nga-parent-tag.is-coord {
  background: #fff7e6;
  color: #d46b08;
}
.nga-hl-tag {
  position: absolute;
  bottom: 1px;
  right: 2px;
  font-size: 9px;
  color: #fff;
  padding: 0 3px;
  border-radius: 2px;
  line-height: 13px;
}
.nga-hl-tag.is-lp {
  background: #165dff;
}
.nga-hl-tag.is-tp {
  background: #00b42a;
}
.nga-ctx-menu {
  position: fixed;
  z-index: 9999;
  min-width: 148px;
  background: var(--color-bg-popup, #fff);
  border: 1px solid var(--color-border-2);
  border-radius: 6px;
  box-shadow: 0 6px 20px rgba(0, 0, 0, 0.14);
  padding: 4px 0;
}
.nga-ctx-item {
  padding: 6px 14px;
  font-size: 12.5px;
  cursor: pointer;
  color: var(--color-text-1);
}
.nga-ctx-item:hover {
  background: var(--color-fill-2);
}
.nga-ctx-item.is-danger {
  color: #f53f3f;
}
.nga-ctx-divider {
  height: 1px;
  background: var(--color-border-2);
  margin: 4px 0;
}
</style>
