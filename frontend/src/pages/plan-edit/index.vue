<script setup lang="ts">
import { computed, nextTick, ref } from 'vue'
import { onLoad, onShow } from '@dcloudio/uni-app'
import { createPlan, deletePlan, getPlan, updatePlan } from '@/api/plan'
import type { PlanSavePayload } from '@/api/plan'
import { useTrainingStore } from '@/stores/training'
import type { Session } from '@/utils/session'
import { applySessionPlan, sessionRows, type PlanRow as Row, type SetTarget } from '@/utils/session-plan'
import { usePickStore } from '@/stores/pick'
import { muscleLabel } from '@/utils/format'
import { formatSetTargets, targetModeOf } from '@/utils/plan-target'
import { CIRCUIT_LABELS, circuitLabel, circuitRenumbering } from '@/utils/circuit'
import { ensureLogin } from '@/utils/guard'
import FtButton from '@/components/FtButton.vue'
import FtEmpty from '@/components/FtEmpty.vue'
import FtIcon from '@/components/FtIcon.vue'
import FtPageHeader from '@/components/FtPageHeader.vue'
import FtSheet from '@/components/FtSheet.vue'
import { ask, TRASH_HINT } from '@/utils/confirm'

// ── 计划编辑/新建（晴窗，ADR 0041）──

const training = useTrainingStore()
const sessionMode = ref(false)
let editingSession: Session | null = null
let replacing: number | null = null

const MAX_SETS = 20
const ACTION_PREVIEW_COUNT = 3
/** 单组层数上限（2026-10-19 拍定，与后端 `PlanSaveDTO.SetDTO.floors` 同一口径）。 */
const MAX_FLOORS = 51102

const pick = usePickStore()

const editId = ref<number | null>(null)
const name = ref('')
const rows = ref<Row[]>([])
const expanded = ref(false)
const lastAddedId = ref<number | null>(null)
const visibleRows = computed(() => expanded.value ? rows.value : rows.value.slice(0, ACTION_PREVIEW_COUNT))
const lastAdded = computed(() => rows.value.find((row) => row.exerciseId === lastAddedId.value))

const isEdit = computed(() => editId.value != null)

onLoad((query) => {
  const q = (query || {}) as Record<string, string | undefined>
  if (q.session === '1') {
    sessionMode.value = true
    editingSession = training.editing
    training.editing = null
    if (!editingSession) {
      uni.redirectTo({ url: '/pages/session/index' })
      return
    }
    name.value = editingSession.title
    rows.value = sessionRows(editingSession)
    expanded.value = true
    return
  }
  const id = Number(q.id)
  if (id) {
    editId.value = id
    loadDetail(id)
  }
})

async function loadDetail(id: number) {
  try {
    const detail = await getPlan(id)
    name.value = detail.name
    rows.value = detail.exercises.map((e) => ({
      exerciseId: e.exerciseId,
      name: e.name,
      muscle: e.muscle,
      metric: e.metric ?? null,
      sets: toSets(e.sets, e.targetSets, e.targetReps, e.targetWeight),
      circuitNo: e.circuitNo ?? null
    }))
  } catch {
    // unwrap 已提示
  }
}

/** 后端一律返回 sets；老数据（只有组数）在这里兜一次，免得打开计划看不到目标。 */
function toSets(
  sets: { reps?: number | null; weight?: number | null; floors?: number | null }[] | null | undefined,
  targetSets?: number | null,
  targetReps?: number | null,
  targetWeight?: number | null
): SetTarget[] {
  if (sets && sets.length > 0) {
    return sets.map((s) => ({
      reps: s.reps ?? null,
      weight: s.weight ?? null,
      floors: s.floors ?? null
    }))
  }
  if (targetSets != null && targetSets > 0) {
    return Array.from({ length: targetSets }, () => ({
      reps: targetReps ?? null,
      weight: targetWeight ?? null,
      floors: null
    }))
  }
  return []
}

// 从动作库（点选模式）返回：取走选中动作并入编排；重复则提示
onShow(() => {
  if (!ensureLogin()) return
  const index = replacing
  replacing = null
  const p = pick.take()
  if (!p) return
  if (rows.value.some((r) => r.exerciseId === p.id)) {
    uni.showToast({ title: '该动作已在计划中', icon: 'none' })
    return
  }
  const row: Row = {
    exerciseId: p.id,
    name: p.name,
    muscle: p.muscle,
    metric: p.metric ?? null,
    sets: sessionMode.value ? [{ reps: null, weight: null, floors: null }] : [],
    circuitNo: null
  }
  if (index != null) {
    if (!isCardio(row)) row.circuitNo = rows.value[index].circuitNo
    rows.value.splice(index, 1, row)
    lastAddedId.value = null
  } else {
    rows.value.push(row)
    lastAddedId.value = p.id
  }
})

async function locateAddedExercise() {
  if (!lastAdded.value) return
  const exerciseId = lastAdded.value.exerciseId
  expanded.value = true
  await nextTick()
  uni.pageScrollTo({ selector: `#plan-exercise-${exerciseId}`, duration: 200 })
}

const totalSets = computed(() => rows.value.reduce((sum, r) => sum + r.sets.length + (r.completed ?? 0), 0))

/** 有氧动作（按层数录或纯有氧肌群）：不参与循环组（ADR 0028）。 */
function isCardio(r: Row): boolean {
  return r.metric === 'floors' || r.muscle === 'cardio'
}

/**
 * 计划行摘要（ADR 0027／0031）：折叠规则抽在 `utils/plan-target` 里，与会话页、预览弹层共用同一份念法。
 */
function targetText(r: Row): string {
  const target = formatSetTargets(r.sets, targetModeOf(r.metric, r.muscle))
  if (!r.completed) return target
  return r.sets.length ? target.replace('目标', '剩余') : '已完成'
}

// ── 行操作：调整目标 / 上移 / 下移 / 移除（拖拽排序留后续迭代）──
function onRowTap(i: number) {
  const itemList = ['调整目标组次']
  if (i > 0) itemList.push('上移')
  if (i < rows.value.length - 1) itemList.push('下移')
  if (sessionMode.value && !rows.value[i].completed) itemList.push('替换动作')
  if (!rows.value[i].completed) itemList.push('从计划中移除')
  else if (rows.value[i].sets.length) itemList.push('只保留已完成组')
  uni.showActionSheet({
    itemList,
    success: ({ tapIndex }) => {
      const action = itemList[tapIndex]
      if (action === '调整目标组次') openTargetEditor(i)
      else if (action === '上移') move(i, i - 1)
      else if (action === '下移') move(i, i + 1)
      else if (action === '替换动作') {
        replacing = i
        addExercise()
      } else if (action === '只保留已完成组') {
        rows.value[i].sets = []
        rows.value[i].targetsChanged = true
      } else if (action === '从计划中移除') rows.value.splice(i, 1)
    }
  })
}

function move(from: number, to: number) {
  const item = rows.value.splice(from, 1)[0]
  rows.value.splice(to, 0, item)
}

// ── 目标组次弹层（逐组编辑，ADR 0027／0031）──
interface SheetRow {
  reps: string
  weight: string
  /** 层数：仅爬楼行使用，其余口径一直是空串。 */
  floors: string
}

const targetSheet = ref<{ show: boolean; index: number; count: string; rows: SheetRow[] }>({
  show: false,
  index: -1,
  count: '',
  rows: []
})

function openTargetEditor(i: number) {
  const r = rows.value[i]
  const mode = targetModeOf(r.metric, r.muscle)
  targetSheet.value = {
    show: true,
    index: i,
    count: r.sets.length > 0 ? String(r.sets.length) : '',
    // 纯有氧（非 floors）只记组数，不铺逐组行；爬楼铺「层数」行；力量铺「次数／重量」行
    rows:
      mode === 'cardio'
        ? []
        : r.sets.map((s) => ({
            reps: s.reps != null ? String(s.reps) : '',
            weight: s.weight != null ? String(s.weight) : '',
            floors: s.floors != null ? String(s.floors) : ''
          }))
  }
}

/** 当前正在编辑的动作按哪种口径（决定提示语与逐组行的字段）。 */
const editingMode = computed(() => {
  const i = targetSheet.value.index
  return i >= 0 && rows.value[i] ? targetModeOf(rows.value[i].metric, rows.value[i].muscle) : 'strength'
})

/** 纯有氧（只记组数、没有逐组行）。 */
const editingIsCardio = computed(() => editingMode.value === 'cardio')
/** 爬楼：逐组行只有一个「层数」栏。 */
const editingIsFloors = computed(() => editingMode.value === 'floors')

/**
 * 组数输入：改数字即增删行；新行默认沿用上一行的值。
 * 事件形态在 H5 与 App 端不同（uni-app 给 `detail.value`，原生 input 给 `target.value`），两处都取。
 */
function onCountInput(e: any) {
  const raw: string = e?.detail?.value ?? e?.target?.value ?? ''
  targetSheet.value.count = raw
  // 纯有氧只记组数：不铺逐组行（没有可填的栏）
  if (editingIsCardio.value) return
  const n = raw.trim() === '' ? 0 : Math.min(MAX_SETS, Math.max(0, Math.floor(Number(raw) || 0)))
  const list = targetSheet.value.rows
  if (n > list.length) {
    const last = list[list.length - 1] ?? { reps: '', weight: '', floors: '' }
    while (list.length < n) list.push({ ...last })
  } else if (n < list.length) {
    list.splice(n)
  }
}

/** 整组填充：把第 1 组的值刷到所有组（「4 组里 3 组一样」的常用情况）。 */
function fillAllSets() {
  const list = targetSheet.value.rows
  if (list.length === 0) return
  const first = list[0]
  list.forEach((r) => {
    r.reps = first.reps
    r.weight = first.weight
    r.floors = first.floors
  })
}

function confirmTarget() {
  const t = targetSheet.value
  if (t.index < 0) return
  const row = rows.value[t.index]
  const mode = targetModeOf(row.metric, row.muscle)

  if (sessionMode.value && !t.count.trim()) {
    uni.showToast({ title: '请填写组数', icon: 'none' })
    return
  }
  if (t.count.trim() === '') {
    row.sets = []
    targetSheet.value.show = false
    return
  }
  const n = Number(t.count)
  if (!Number.isInteger(n) || n < 1 || n > MAX_SETS) {
    uni.showToast({ title: `组数 1–${MAX_SETS}`, icon: 'none' })
    return
  }

  // 纯有氧（口径不是 floors）：只记组数，组内数值一律留空
  if (mode === 'cardio') {
    row.targetsChanged = true
    row.sets = Array.from({ length: n }, () => ({ reps: null, weight: null, floors: null }))
    targetSheet.value.show = false
    return
  }

  // 爬楼：只校验层数；每组可留空（全空＝只记组数），不做「至少填一项」那套要求
  if (mode === 'floors') {
    const parsed: SetTarget[] = []
    for (const s of t.rows) {
      const floors = s.floors.trim() === '' ? null : Number(s.floors)
      if (floors != null && (!Number.isInteger(floors) || floors < 1 || floors > MAX_FLOORS)) {
        uni.showToast({ title: `每组层数 1–${MAX_FLOORS}`, icon: 'none' })
        return
      }
      parsed.push({ reps: null, weight: null, floors })
    }
    row.targetsChanged = true
    row.sets = parsed
    targetSheet.value.show = false
    return
  }

  const parsed: SetTarget[] = []
  for (const s of t.rows) {
    const reps = s.reps.trim() === '' ? null : Number(s.reps)
    const weight = s.weight.trim() === '' ? null : Number(s.weight)
    if (reps != null && (!Number.isInteger(reps) || reps < 1 || reps > 100)) {
      uni.showToast({ title: '每组次数 1–100', icon: 'none' })
      return
    }
    if (weight != null && (!Number.isFinite(weight) || weight < 0 || weight > 999.99)) {
      uni.showToast({ title: '每组重量 0–999.9 kg', icon: 'none' })
      return
    }
    parsed.push({ reps, weight, floors: null })
  }
  // 填了组数却一个值都没有 = 把「不设目标」表达成了 N 个空行，没有意义
  if (!sessionMode.value && parsed.every((s) => s.reps == null && s.weight == null)) {
    uni.showToast({ title: '每组的次数或重量至少填一项', icon: 'none' })
    return
  }
  row.targetsChanged = true
  row.sets = parsed
  targetSheet.value.show = false
}

// ── 高级设置：循环组（ADR 0028）──
const circuitSheet = ref({ show: false })
const openCircuitRow = ref<number | null>(null)

function openCircuit() {
  if (rows.value.length === 0) {
    uni.showToast({ title: '先添加动作', icon: 'none' })
    return
  }
  openCircuitRow.value = null
  circuitSheet.value.show = true
}

const circuitCount = computed(() => rows.value.filter((r) => r.circuitNo != null).length)
const circuitChanges = computed(() => circuitRenumbering(rows.value))

function renumberCircuits() {
  for (const { index, circuitNo } of circuitChanges.value) {
    rows.value[index].circuitNo = circuitNo
  }
  uni.showToast({ title: '循环组已从 A 重新编号', icon: 'none' })
}

function toggleCircuitRow(row: Row) {
  openCircuitRow.value = openCircuitRow.value === row.exerciseId ? null : row.exerciseId
}

function setCircuitNo(row: Row, no: number | null) {
  row.circuitNo = no
  openCircuitRow.value = null
}

function addExercise() {
  uni.navigateTo({ url: '/pages/library/index?picking=1' })
}

// ── 保存 / 删除 ──
const saving = ref(false)

async function save() {
  const planName = name.value.trim()
  if (!planName) {
    uni.showToast({ title: '先给计划起个名字', icon: 'none' })
    return
  }
  if (rows.value.length === 0) {
    uni.showToast({ title: '至少添加一个动作', icon: 'none' })
    return
  }
  if (sessionMode.value) {
    if (!editingSession || !applySessionPlan(editingSession, planName, rows.value)) {
      uni.showToast({ title: '请保留已完成的组', icon: 'none' })
      return
    }
    saving.value = true
    uni.navigateBack()
    return
  }
  const payload: PlanSavePayload = {
    name: planName,
    exercises: rows.value.map((r) => ({
      exerciseId: r.exerciseId,
      sets: r.sets.map((s) => ({ reps: s.reps, weight: s.weight, floors: s.floors })),
      circuitNo: r.circuitNo
    }))
  }
  saving.value = true
  try {
    if (isEdit.value) {
      await updatePlan(editId.value as number, payload)
    } else {
      await createPlan(payload)
    }
    uni.showToast({ title: '已保存', icon: 'none' })
    setTimeout(() => uni.navigateBack(), 400)
  } catch {
    // unwrap 已提示；留在本页可重试
  } finally {
    saving.value = false
  }
}

function removePlan() {
  if (!isEdit.value) return
  void ask({
    title: '删除计划',
    content: `周表里引用它的安排也会一并移除。${TRASH_HINT}`,
    confirmText: '删除',
    danger: true
  }).then(async (confirm) => {
    if (!confirm) return
    try {
      await deletePlan(editId.value as number)
      uni.showToast({ title: '已删除', icon: 'none' })
      setTimeout(() => uni.navigateBack(), 400)
    } catch {
      // unwrap 已提示
    }
  })
}
</script>

<template>
  <view class="pe">
    <view class="pe__body">
      <FtPageHeader :title="sessionMode ? '编辑本次计划' : isEdit ? '编辑计划' : '新建计划'" back>
        <template #right>
          <view v-if="isEdit" class="pill pill--danger" role="button" @click="removePlan">删除</view>
        </template>
      </FtPageHeader>

      <!-- 名称 -->
      <view class="glass block">
        <text class="block__label">{{ sessionMode ? '本次训练名称' : '计划名称' }}</text>
        <input
          v-model="name"
          class="name-input"
          placeholder="如：胸 & 三头"
          placeholder-class="ph"
          maxlength="32"
        />
        <text v-if="sessionMode" class="block__stat">保留已完成组，修改不影响计划库。</text>
        <text class="block__stat ft-num">{{ rows.length }} 个动作 · 共 {{ totalSets }} 组</text>
      </view>

      <!-- 编排：标题行右端是高级设置（循环组）入口 -->
      <view class="glass elist">
        <view class="elist__head">
          <view class="elist__title">
            <text class="card-title">动作编排</text>
            <text class="elist__hint">按顺序执行 · 点一行调整</text>
          </view>
          <view class="adv" role="button" @click="openCircuit">
            <FtIcon name="sliders" :size="15" tone="muted" />
            <text>循环组</text>
            <text v-if="circuitCount > 0" class="adv__n ft-num">{{ circuitCount }}</text>
          </view>
        </view>

        <view class="addbtn" role="button" tabindex="0" @click="addExercise" @keydown.enter="addExercise" @keydown.space.prevent="addExercise">
          <FtIcon name="plus" :size="16" :stroke="2" />
          <text>添加动作</text>
        </view>

        <view v-if="lastAdded" class="elist__notice">
          <text role="status">已添加 {{ lastAdded.name }}</text>
          <FtButton
            size="sm"
            variant="ghost"
            tabindex="0"
            aria-label="查看并定位刚添加的动作"
            @click="locateAddedExercise"
            @keydown.enter="locateAddedExercise"
            @keydown.space.prevent="locateAddedExercise"
          >查看</FtButton>
        </view>

        <view v-if="circuitChanges.length" class="elist__notice">
          <text>只改字母，动作顺序不变</text>
          <FtButton
            size="sm"
            variant="ghost"
            tabindex="0"
            @click="renumberCircuits"
            @keydown.enter="renumberCircuits"
            @keydown.space.prevent="renumberCircuits"
          >循环组重编号</FtButton>
        </view>

        <view id="plan-exercise-list">
        <view v-for="(r, i) in visibleRows" :id="'plan-exercise-' + r.exerciseId" :key="r.exerciseId" class="erow" role="button" @click="onRowTap(i)">
          <text class="erow__idx ft-num">{{ i + 1 }}</text>
          <view class="erow__mid">
            <view class="erow__line">
              <text class="erow__name">{{ r.name }}</text>
              <text v-if="r.circuitNo != null" class="badge">循环{{ circuitLabel(r.circuitNo) }}</text>
            </view>
            <text class="erow__sub">{{ muscleLabel(r.muscle) }}<template v-if="r.completed"> · 已做 {{ r.completed }} 组</template></text>
          </view>
          <text class="erow__target ft-num">{{ targetText(r) }}</text>
        </view>

        </view>
        <FtEmpty v-if="rows.length === 0" title="还没有动作" sub="从动作库挑选计划里的动作。" />
        <FtButton
          v-if="rows.length > ACTION_PREVIEW_COUNT"
          class="elist__expand"
          variant="ghost"
          size="sm"
          block
          tabindex="0"
          :aria-expanded="expanded"
          aria-controls="plan-exercise-list"
          @click="expanded = !expanded"
          @keydown.enter="expanded = !expanded"
          @keydown.space.prevent="expanded = !expanded"
        >
          {{ expanded ? '收起动作' : `展开全部 ${rows.length} 个动作` }}
          <FtIcon :name="expanded ? 'chevron-up' : 'chevron-down'" :size="14" />
        </FtButton>
      </view>
    </view>

    <!-- 保存：贴底悬浮的主按钮，与编辑食物页同一位置 -->
    <view class="pe__bottom">
      <FtButton variant="primary" block :disabled="saving" class="pe__save" @click="save">
        {{ sessionMode ? '应用到本次训练' : isEdit ? '保存修改' : '创建计划' }}
      </FtButton>
    </view>

    <!-- 目标组次弹层（逐组，ADR 0027／0031） -->
    <Transition name="ft-sheet">
      <FtSheet
        v-if="targetSheet.show"
        guard
        :title="sessionMode ? '调整剩余组次' : '目标组次'"
        :sub="rows[targetSheet.index]?.name"
        @close="targetSheet.show = false"
      >
        <scroll-view scroll-y class="ts__scroll">
          <view class="field">
            <text class="field__label">{{ sessionMode ? '剩余组数' : '组数' }}</text>
            <input
              :value="targetSheet.count"
              type="number"
              class="field__input ft-num"
              :placeholder="sessionMode ? '必填' : '不设'"
              placeholder-class="ph"
              @input="onCountInput"
            />
          </view>

          <!-- 逐组次数／重量：行数由上面的组数决定 -->
          <view v-if="targetSheet.rows.length > 0" class="sets">
            <view class="sets__head">
              <text class="sets__title">每组目标</text>
              <view class="sets__fill" role="button" @click="fillAllSets">按第 1 组填满</view>
            </view>
            <view v-for="(s, i) in targetSheet.rows" :key="i" class="setrow">
              <text class="setrow__idx ft-num">第 {{ i + 1 }} 组</text>
              <!-- 爬楼：一层一栏（ADR 0031）；力量：次数／重量两栏 -->
              <view v-if="editingIsFloors" class="setrow__field">
                <input v-model="s.floors" type="number" class="setrow__input ft-num" placeholder="–" placeholder-class="ph" />
                <text class="setrow__unit">层</text>
              </view>
              <template v-else>
                <view class="setrow__field">
                  <input v-model="s.reps" type="number" class="setrow__input ft-num" placeholder="–" placeholder-class="ph" />
                  <text class="setrow__unit">次</text>
                </view>
                <view class="setrow__field">
                  <input v-model="s.weight" type="digit" class="setrow__input ft-num" placeholder="–" placeholder-class="ph" />
                  <text class="setrow__unit">kg</text>
                </view>
              </template>
            </view>
          </view>

          <text v-if="sessionMode" class="ts__hint">只调整未完成的组，按剩余顺序编号。每组的数值可以在训练时填写。</text>
          <text v-else-if="editingIsFloors" class="ts__hint">
            每组层数可留空（全空＝只记组数）；开始训练时按各组目标预填
          </text>
          <text v-else-if="editingIsCardio" class="ts__hint">有氧动作只记组数，不设每组次数与重量</text>
          <text v-else class="ts__hint">组数留空＝不设目标；开始训练时按各组目标预填</text>
        </scroll-view>
        <FtButton variant="primary" block class="ts__btn" @click="confirmTarget">确定</FtButton>
      </FtSheet>
    </Transition>

    <!-- 高级设置：循环组（ADR 0028） -->
    <Transition name="ft-sheet">
      <FtSheet
        v-if="circuitSheet.show"
        title="循环组"
        sub="同组动作按编排顺序轮流做，轮数取组内最多的组数。"
        @close="circuitSheet.show = false"
      >
        <scroll-view scroll-y class="ts__scroll">
          <view class="cs">
            <view v-for="r in rows" :key="r.exerciseId" class="cs__row">
              <view class="cs__main">
                <text class="cs__name">{{ r.name }}</text>
                <text v-if="isCardio(r)" class="cs__sub">有氧动作不参与循环</text>
                <FtButton
                  v-else
                  variant="ghost"
                  size="sm"
                  tabindex="0"
                  :aria-expanded="openCircuitRow === r.exerciseId"
                  :aria-controls="'circuit-options-' + r.exerciseId"
                  @click="toggleCircuitRow(r)"
                  @keydown.enter="toggleCircuitRow(r)"
                  @keydown.space.prevent="toggleCircuitRow(r)"
                >
                  {{ r.circuitNo == null ? '未分组' : `循环 ${circuitLabel(r.circuitNo)}` }}
                  <FtIcon :name="openCircuitRow === r.exerciseId ? 'chevron-up' : 'chevron-down'" :size="14" />
                </FtButton>
              </view>
              <view
                v-if="openCircuitRow === r.exerciseId"
                :id="'circuit-options-' + r.exerciseId"
                class="cs__nos"
                role="group"
                :aria-label="r.name + '的循环组号'"
              >
                <FtButton
                  v-for="(label, index) in CIRCUIT_LABELS"
                  :key="label"
                  :variant="r.circuitNo === index + 1 ? 'secondary' : 'ghost'"
                  :class="{ 'cs__no--on': r.circuitNo === index + 1 }"
                  size="sm"
                  tabindex="0"
                  :aria-pressed="r.circuitNo === index + 1"
                  @click="setCircuitNo(r, index + 1)"
                  @keydown.enter="setCircuitNo(r, index + 1)"
                  @keydown.space.prevent="setCircuitNo(r, index + 1)"
                >{{ label }}</FtButton>
                <FtButton
                  class="cs__none"
                  variant="ghost"
                  size="sm"
                  tabindex="0"
                  :aria-pressed="r.circuitNo == null"
                  @click="setCircuitNo(r, null)"
                  @keydown.enter="setCircuitNo(r, null)"
                  @keydown.space.prevent="setCircuitNo(r, null)"
                >不参与循环</FtButton>
              </view>
            </view>
          </view>
        </scroll-view>
        <FtButton variant="primary" block class="ts__btn" @click="circuitSheet.show = false">完成</FtButton>
      </FtSheet>
    </Transition>
  </view>
</template>

<style lang="scss" scoped>
.pe__body {
  display: flex;
  flex-direction: column;
  gap: 24rpx;
  padding: 28rpx 40rpx calc(200rpx + env(safe-area-inset-bottom));
}

.glass {
  @include glass-card;
}

.card-title {
  @include card-title;
}

.ph {
  color: $app-ink-subtle;
  font-weight: $weight-regular;
}

/* 页头右侧的胶囊按钮；删除用危险色字，不上色块（一屏的色块留给保存） */
.pill {
  @include glass-pill;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  @include press(dim);
}

.pill--danger {
  color: $app-danger;
}

/* ── 名称 ── */
.block__label {
  display: block;
  padding-bottom: 12rpx;
  font-size: $text-sm;
  color: $app-ink-muted;
}

.name-input {
  width: 100%;
  height: 92rpx;
  box-sizing: border-box;
  padding: 0 24rpx;
  border-radius: $radius-md;
  background: $app-surface;
  font-size: $text-lg;
  font-weight: $weight-bold;
  color: $app-ink;
}

.block__stat {
  display: block;
  padding-top: 16rpx;
  font-size: $text-sm;
  color: $app-ink-muted;
}

/* ── 编排 ── */
.elist {
  padding: 28rpx 28rpx 28rpx;
}

.elist__head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16rpx;
  padding: 0 8rpx 12rpx;
}

.elist__title {
  display: flex;
  flex-direction: column;
  gap: 4rpx;
}

.elist__hint {
  font-size: $text-sm;
  color: $app-ink-muted;
}

/* 循环组入口：浅底小胶囊；已有动作进了循环就挂个数 */
.adv {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 8rpx;
  padding: 10rpx 20rpx;
  border-radius: $radius-pill;
  background: $app-surface-2;
  font-size: $text-sm;
  color: $app-ink-2;
  @include press(dim);
}

.adv__n {
  min-width: 32rpx;
  height: 32rpx;
  line-height: 32rpx;
  padding: 0 8rpx;
  box-sizing: border-box;
  border-radius: $radius-pill;
  background: $app-ink;
  color: $app-surface;
  font-size: $text-xs;
  text-align: center;
}

.erow {
  display: flex;
  align-items: center;
  gap: 16rpx;
  padding: 24rpx 8rpx;
  border-top: 1rpx solid $app-line-soft;
  @include press(dim);
}

.erow__idx {
  width: 40rpx;
  flex-shrink: 0;
  font-size: $text-sm;
  color: $app-ink-subtle;
}

.erow__mid {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4rpx;
}

.erow__line {
  display: flex;
  align-items: center;
  gap: 12rpx;
  min-width: 0;
}

.erow__name {
  flex: 0 1 auto;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: $text-md;
  font-weight: $weight-bold;
  color: $app-ink;
}

.badge {
  @include badge;
}

.erow__sub {
  font-size: $text-sm;
  color: $app-ink-muted;
}

.erow__target {
  flex-shrink: 0;
  max-width: 280rpx;
  text-align: right;
  font-size: $text-sm;
  color: $app-ink-2;
}

.elist :deep(.ft-empty-state) {
  padding: 24rpx 8rpx 8rpx;
}

/* 添加动作：虚线框，与记录弹层／组合弹层的「添加食物」同一个 */
.addbtn {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8rpx;
  height: 88rpx;
  margin-top: 16rpx;
  border: 2rpx dashed $app-line-dash;
  border-radius: $radius-md;
  font-size: $text-base;
  color: $app-ink-muted;
  @include press(dim);
}

.addbtn,
.elist__notice {
  margin-bottom: $radius-sm;
}

.elist__notice {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: $radius-xs;
  font-size: $text-base;
  color: $app-ink-2;
}

.elist__notice :deep(.ft-button) {
  flex-shrink: 0;
}

.elist__expand {
  margin-top: $radius-xs;
}

/* ── 底部保存 ── */
.pe__bottom {
  @include hide-on-keyboard;
  position: fixed;
  left: $tabbar-side;
  right: $tabbar-side;
  bottom: calc(#{$tabbar-gap} + env(safe-area-inset-bottom));
}

.pe__bottom .pe__save {
  height: 104rpx;
  font-size: 30rpx;
}

/* ── 弹层（壳是 FtSheet，分组是白卡） ── */
.ts__scroll {
  flex: 1;
  min-height: 0;
  max-height: 58vh;
}

.pe .ts__btn {
  flex-shrink: 0;
  margin-top: 28rpx;
}

.ts__hint {
  display: block;
  padding: 20rpx 8rpx 0;
  font-size: $text-sm;
  line-height: 1.6;
  color: $app-ink-muted;
}

.field {
  display: flex;
  align-items: center;
  gap: 20rpx;
  height: 92rpx;
  padding: 0 28rpx;
  background: $app-surface;
  border-radius: $radius-lg;
}

.field__label {
  flex-shrink: 0;
  font-size: $text-base;
  color: $app-ink-muted;
}

.field__input {
  flex: 1;
  text-align: right;
  font-size: $text-lg;
  color: $app-ink;
}

/* 逐组目标 */
.sets {
  @include sheet-card;
  margin-top: 20rpx;
  padding: 8rpx 28rpx 12rpx;
}

.sets__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 16rpx 0 12rpx;
}

.sets__title {
  font-size: $text-base;
  font-weight: $weight-bold;
  color: $app-ink;
}

.sets__fill {
  padding: 8rpx 20rpx;
  border-radius: $radius-pill;
  background: $app-surface-2;
  font-size: $text-sm;
  color: $app-ink-2;
  @include press(dim);
}

.setrow {
  display: flex;
  align-items: center;
  gap: 12rpx;
  padding: 14rpx 0;
  border-top: 1rpx solid $app-line-soft;
}

.setrow__idx {
  width: 104rpx;
  flex-shrink: 0;
  font-size: $text-sm;
  color: $app-ink-muted;
}

.setrow__field {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 8rpx;
  height: 68rpx;
  padding: 0 20rpx;
  border-radius: $radius-sm;
  background: $app-surface-2;
}

.setrow__input {
  flex: 1;
  min-width: 0;
  text-align: right;
  font-size: $text-md;
  color: $app-ink;
}

.setrow__unit {
  flex-shrink: 0;
  font-size: $text-xs;
  color: $app-ink-muted;
}

/* 循环组 */
.cs {
  @include sheet-card;
  padding: 0 28rpx;
}

.cs__row {
  padding: 24rpx 0;
}

.cs__row + .cs__row {
  border-top: 1rpx solid $app-line-soft;
}

.cs__main {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: $radius-xs;
}

.cs__main :deep(.ft-button) {
  flex-shrink: 0;
}

.cs__name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: $text-md;
  font-weight: $weight-bold;
  color: $app-ink;
}

.cs__sub {
  font-size: $text-sm;
  color: $app-ink-subtle;
}

.cs__nos {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: $radius-xs;
  margin-top: $radius-xs;
}

.cs__nos :deep(.ft-button) {
  padding-inline: 0;
}

.cs__no--on {
  border-color: $app-ink-muted;
  color: $app-ink;
}

.cs__none {
  grid-column: 1 / -1;
}

</style>
