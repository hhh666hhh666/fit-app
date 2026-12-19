<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import {
  addCustomMeal,
  addMeal,
  hideTempPick,
  addMealsBatch,
  deleteMeal,
  getDay,
  getFood,
  getSnackSuggestion,
  isMainMeal,
  retimeMeals,
  listCombos,
  listMealPicks,
  updateMeal,
  listMealPhotos,
  recognizeMeal,
  type AlbumPhoto,
  type ComboItem,
  type FoodComboVO,
  type MealDraft,
  type MealDraftKey,
  type MealItem,
  type MealKey,
  type MealPick,
  type RecognitionTurn,
  type SnackSuggestion,
  type TempPick
} from '@/api/nutrition'
import { pickRecognition, deletePhoto, fetchMealPhoto, pickAndUploadPhotos } from '@/utils/photo'
import { enqueueUpload, MEAL_LABEL, mealUpload, onMealPhotosSaved } from '@/utils/upload-queue'
import PhotoViewer from '@/components/PhotoViewer.vue'
import MotionBadge from '@/components/MotionBadge.vue'
import ComboEditSheet from '@/components/ComboEditSheet.vue'
import FoodRow from '@/components/FoodRow.vue'
import RecognizeHint from '@/components/RecognizeHint.vue'
import FtIcon from '@/components/FtIcon.vue'
import { useBackClose, useBackWhile } from '@/utils/backStack'
import { ask, askInput, TRASH_HINT } from '@/utils/confirm'
import {
  amountHint,
  amountToGrams,
  byTime,
  defaultEntryTime,
  TIME_RE,
  trim2,
  portionUnit,
  type AmountMode
} from '@/utils/diet'

// ── 记录弹层：某餐的条目列表 ＋ 选食物/份量 ＋ 拍照（首页卡与「饮食」页共用；v-if 挂载）──

const props = defineProps<{ date: string; meal: MealKey }>()
const emit = defineEmits<{ (e: 'close'): void; (e: 'changed'): void }>()

// 安卓返回键 / Esc 先关这一层（里面的组合编辑、看大图开着时先关它们）
useBackClose(() => emit('close'))

// ── 本餐条目 ──
const items = ref<MealItem[]>([])
const loading = ref(true)
const saving = ref(false)

// ── 照片 ──
// 一餐可以有多张（ADR 0045）：列表只显示缩略图，点开才拉原图
const photos = ref<AlbumPhoto[]>([])
const thumbs = ref<Record<number, string>>({})
/** 全屏看图：urls 与 photos 一一对应，未加载的位置为 null。 */
const viewer = ref({ show: false, index: 0, urls: [] as (string | null)[] })

// ── 选食物 ──
/** 轻量列表条数上限（预置 1800+ 条：搜索走服务端，初始只带前 N 条）。 */
const FOOD_LIMIT = 200
const keyword = ref('')
/** 列表：食物库的食物 ＋ 吃过的临时条目，服务端按同一套规则排好（scope #48）。 */
const foods = ref<MealPick[]>([])
const snackSuggestion = ref<SnackSuggestion | null>(null)
const addedThisOpen = ref(false)

/** 选中的一行：食物（foodId）或吃过的临时条目（temp，照它的营养再记一条）。 */
interface Choice {
  name: string
  unit: 'g' | 'ml'
  kcal: number
  protein: number
  portionGrams?: number | null
  portionLabel?: string | null
  foodId?: number
  temp?: TempPick
}
const selected = ref<Choice | null>(null)
/** 份量输入框里的文字：按份时是份数，按 g 时是克数（ADR 0063）。 */
const grams = ref('')
const amountMode = ref<AmountMode>('gram')
const addHint = computed(() =>
  selected.value
    ? amountHint(grams.value, amountMode.value, selected.value.portionGrams, unitText(selected.value), selectedUnit.value)
    : ''
)

/** 这一次加进来的条目共用的时刻（ADR 0069），顶部可手动选择。 */
const entryTime = ref(defaultEntryTime(props.date, props.meal))
/** 早午晚三餐一餐一个时刻（ADR 0062）：已有条目时顶部显示、改的是整餐的时刻；加餐按条记。 */
const mainMeal = isMainMeal(props.meal)
/** 三餐已经有条目：顶部时刻＝整餐的时刻（可能被清掉了，为 null）。 */
const mealHasTime = computed(() => mainMeal && items.value.length > 0)
const mealTime = computed(() => (mealHasTime.value ? (items.value[0]?.time ?? null) : null))
const headerTime = computed(() => (mealHasTime.value ? mealTime.value : entryTime.value))
async function onTimePick(e: { detail: { value: string } }) {
  const v = e.detail.value
  if (!mealHasTime.value) {
    entryTime.value = v
    return
  }
  if (v === mealTime.value) return
  await setMealTime(v)
}
/** 三餐整餐改时刻或清除（null）。 */
async function setMealTime(time: string | null) {
  try {
    const updated = await retimeMeals({ meal: props.meal, date: props.date, time })
    applyUpdated(updated)
    if (time) entryTime.value = time
    emit('changed')
  } catch {
    // request 层已统一提示
  }
}
function clearMealTime() {
  void ask({ title: '清除这一餐的时刻？', content: '这一餐的条目都不再有时刻。', confirmText: '清除' }).then((ok) => {
    if (ok) void setMealTime(null)
  })
}
/** 服务端返回的条目替换掉本地的同 id 条目。 */
function applyUpdated(updated: MealItem[]) {
  const byId = new Map(updated.map((u) => [u.id, u]))
  items.value = items.value.map((x) => byId.get(x.id) ?? x)
}
/** 本餐条目按时刻排（没有时刻的老条目在后）。 */
const sortedItems = computed(() => [...items.value].sort(byTime))

// ── 加餐多选：长按进入，批量改时刻或清除（ADR 0062）──
const selectMode = ref(false)
const picked = ref<Set<number>>(new Set())
useBackWhile(selectMode, exitSelect)
function exitSelect() {
  selectMode.value = false
  picked.value = new Set()
}
function onItemLongPress(it: MealItem) {
  if (mainMeal || selectMode.value || editingId.value != null) return
  selectMode.value = true
  picked.value = new Set([it.id])
}
function togglePicked(id: number) {
  const s = new Set(picked.value)
  if (s.has(id)) s.delete(id)
  else s.add(id)
  picked.value = s
}
async function batchRetime(clear: boolean) {
  const ids = [...picked.value]
  if (ids.length === 0) return
  let time: string | null = null
  if (!clear) {
    const t = await askInput({ title: `这 ${ids.length} 条几点吃的（时:分）`, value: entryTime.value, placeholder: '如 15:30', confirmText: '保存' })
    if (t == null) return
    time = t.replace('：', ':')
    if (!TIME_RE.test(time)) {
      uni.showToast({ title: '时刻写成 15:30 这样', icon: 'none' })
      return
    }
  }
  try {
    applyUpdated(await retimeMeals({ meal: props.meal, ids, time }))
    exitSelect()
    uni.showToast({ title: clear ? '已清除时刻' : '已改时刻', icon: 'none' })
    emit('changed')
  } catch {
    // request 层已统一提示
  }
}

const pickKey = (p: MealPick) =>
  p.type === 'food' ? `f${p.food.id}` : `t${p.temp.name}|${p.temp.kcal}|${p.temp.protein}|${p.temp.fat}|${p.temp.carb}|${p.temp.sodium ?? ''}`

// ── 改份量（行内）：有常用份的食物可以按份改（ADR 0063）──
const editingId = ref<number | null>(null)
const editGrams = ref('')
const editMode = ref<AmountMode>('gram')
/** 正在改的这一条，来源食物现在的一份多少（没有常用份或是临时条目为 null）。 */
const editPortion = ref<{ grams: number; unit: string; name: string } | null>(null)
/** 选中的食物按什么单位算一份（ADR 0066）：份标签只存单位，没设是「份」。 */
const selectedUnit = computed(() => portionUnit(selected.value?.portionLabel))

// ── 食物组合：横滑条「整份加入」＋ 「把这一餐存为组合」 ──
const combos = ref<FoodComboVO[]>([])
/** 刚整份加入的条目 id（供「撤销」用）。 */
const lastBatch = ref<number[]>([])
const comboSheet = ref({ show: false, preset: null as ComboItem[] | null })

// ── 进场期间不改内容 ──
// 面板从底下升上来的那 220ms 里，内容一变（数据回来、两百行食物列表挂上）就得重排并重新栅格化整块面板，
// 高刷屏上看着就是「上弹不够丝滑」。所以：数据赶在第一帧之前齐了（缓存命中，全是微任务）就跟着面板一起升；
// 赶不上第一帧的，等面板停稳再换上、淡入一下。食物列表先只挂前 FOODS_EARLY 行（一屏只看得见六七行），
// 没有动画在播了再补齐（面板停稳、或淡入播完）——补那一百多行要占主线程几十毫秒，动画中途补就是一顿。
const FOODS_EARLY = 30
const entering = ref(true)
/** 内容是面板停稳后才换上的：淡入，不硬闪 */
const late = ref(false)
/** 食物列表补齐了没有 */
const allFoods = ref(false)
const shownFoods = computed(() => (allFoods.value ? foods.value : foods.value.slice(0, FOODS_EARLY)))
const panelRef = ref<unknown>(null)
/** 第一帧画过了没有：画过了，再来的数据就等面板停稳 */
let painted = false
let enterDone: () => void = () => {}
const entered = new Promise<void>((resolve) => {
  enterDone = resolve
})

function settleEnter() {
  if (!entering.value) return
  entering.value = false
  enterDone()
  // 内容已跟着面板升上来了：现在补齐；还没到的，等它淡入完再补（见 init）
  if (!loading.value) allFoods.value = true
}

/** uni 在 H5 上给 `<view ref>` 的是组件实例，元素在 $el 上 */
function panelEl(): HTMLElement | null {
  const raw = panelRef.value as { $el?: HTMLElement } | HTMLElement | null
  return ((raw as { $el?: HTMLElement } | null)?.$el ?? raw) as HTMLElement | null
}

onMounted(() => {
  requestAnimationFrame(() => {
    painted = true
  })
  const el = panelEl()
  if (!el || typeof el.getAnimations !== 'function' || el.getAnimations().length === 0) {
    // 减少动态效果时面板不动，没有「进场中」
    settleEnter()
  } else {
    el.addEventListener('animationend', (e) => {
      if (e.target === el) settleEnter()
    })
  }
  // 兜底：动画被跳过（页面在后台、省电模式）animationend 可能不来
  setTimeout(settleEnter, 400)
  void init()
})

// ⚠️ 卸载时不释放照片地址：objectURL 归 utils/photo-cache.ts 的 LRU 管（ADR 0035），
//    在这里 revoke 会让缓存里那条地址失效，下次打开又得重拉——正是要消掉的那个「重新加载一下」。

async function init() {
  loading.value = true
  if (props.meal === 'snack') void loadSnackSuggestion()
  try {
    const day = await getDay(props.date)
    const group = day.meals.find((m) => m.meal === props.meal)
    items.value = group ? group.items : []
    await Promise.all([loadPhotos(), searchFoods(), loadCombos()])
  } catch {
    // request 层已统一提示
  } finally {
    if (painted) {
      // 第一帧之后才到：等面板停稳（已停稳就不等），淡入换上
      await entered
      late.value = true
    }
    loading.value = false
    if (late.value) setTimeout(() => (allFoods.value = true), 200)
    else if (!entering.value) allFoods.value = true // 减少动态效果：一开始就没有进场
  }
}

async function loadSnackSuggestion() {
  try {
    snackSuggestion.value = await getSnackSuggestion()
  } catch {
    // 建议不可用时仍可按原流程记录。
  }
}

// 搜索防抖
let searchTimer: ReturnType<typeof setTimeout> | undefined
watch(keyword, () => {
  clearTimeout(searchTimer)
  searchTimer = setTimeout(() => void searchFoods(), 250)
})

async function searchFoods() {
  try {
    // 预置＋自有合并；lite 轻量字段 + 条数上限（搜索交给服务端）
    foods.value = await listMealPicks(keyword.value.trim() || undefined, FOOD_LIMIT)
  } catch {
    // request 层已统一提示
  }
}

// ── 照片 ──

let photoRequest = 0
async function loadPhotos() {
  const request = ++photoRequest
  const list = await listMealPhotos(props.date, props.meal)
  if (request !== photoRequest) return
  photos.value = list
  for (const p of photos.value) {
    if (thumbs.value[p.id]) continue
    void fetchMealPhoto(p.id, true).then((r) => {
      if (r.url) thumbs.value[p.id] = r.url
    })
  }
}

onMealPhotosSaved((date, meal) => {
  if (date === props.date && meal === props.meal) void loadPhotos().catch(() => { /* 请求层已提示 */ })
})

function shoot() {
  void pickAndUploadPhotos(props.date, props.meal)
}

/** 点缩略图看大图（可左右翻、可双指缩放）。 */
function viewPhoto(i: number) {
  viewer.value = { show: true, index: i, urls: photos.value.map(() => null) }
  void loadOriginal(i)
}

async function loadOriginal(i: number) {
  const p = photos.value[i]
  const current = viewer.value
  current.urls[current.index] = null
  current.index = i
  if (!p) return
  const { url } = await fetchMealPhoto(p.id, false)
  if (viewer.value === current && current.show && current.index === i) current.urls[i] = url
}

function closeViewer() {
  viewer.value = { show: false, index: 0, urls: [] }
}

/** 删除看大图时当前这张（二次确认）。 */
function removePhoto() {
  const p = photos.value[viewer.value.index]
  if (!p) return
  void ask({
    title: '删除这张照片？',
    content: `这一餐的饮食条目不受影响。${TRASH_HINT}`,
    confirmText: '删除',
    danger: true
  }).then(async (confirm) => {
    if (!confirm) return
    const ok = await deletePhoto(p.id)
    if (!ok) return
    photos.value = photos.value.filter((x) => x.id !== p.id)
    closeViewer()
    uni.showToast({ title: '已删除', icon: 'none' })
    emit('changed')
  })
}

// ── 食物组合 ──

async function loadCombos() {
  try {
    combos.value = await listCombos()
  } catch {
    // request 层已统一提示
  }
}

/** 整份加入：一次事务落多条普通条目，可立即撤销。 */
async function applyCombo(c: FoodComboVO) {
  const payload = c.items
    .filter((i) => i.foodId != null)
    .map((i) => ({ foodId: i.foodId as number, grams: i.grams }))
  if (payload.length === 0) {
    uni.showToast({ title: '这个组合里的食物都已被删', icon: 'none' })
    return
  }
  try {
    const added = await addMealsBatch({ date: props.date, meal: props.meal, items: payload, time: entryTime.value })
    items.value.push(...added)
    addedThisOpen.value = true
    lastBatch.value = added.map((a) => a.id)
    uni.showToast({ title: `已加入 ${added.length} 条`, icon: 'none' })
    emit('changed')
  } catch {
    // request 层已统一提示
  }
}

/** 撤销上一次整份加入。 */
async function undoBatch() {
  const ids = lastBatch.value
  lastBatch.value = []
  for (const id of ids) {
    try {
      await deleteMeal(id)
    } catch {
      // 单条失败不阻断其余
    }
  }
  items.value = items.value.filter((x) => !ids.includes(x.id))
  emit('changed')
}

/** 把当前这一餐的条目存成组合（食物已被删的条目跳过）。 */
function saveAsCombo() {
  const preset: ComboItem[] = []
  for (const it of items.value) {
    if (it.foodId == null) continue
    preset.push({ foodId: it.foodId, foodName: it.foodName, grams: it.grams })
  }
  if (preset.length === 0) {
    uni.showToast({ title: '这一餐没有可保存的食物', icon: 'none' })
    return
  }
  comboSheet.value = { show: true, preset }
}

async function onComboSaved() {
  comboSheet.value = { show: false, preset: null }
  await loadCombos()
}

// ── 添加 ──

function selectPick(p: MealPick) {
  if (p.type === 'food') {
    const f = p.food
    selected.value = {
      name: f.name,
      unit: f.unit === 'ml' ? 'ml' : 'g',
      kcal: f.kcal,
      protein: f.protein,
      portionGrams: f.portionGrams,
      portionLabel: f.portionLabel,
      foodId: f.id
    }
    // 默认份量：有常用份按份、1 份；否则按 g、100（ADR 0063）
    if (f.portionGrams && f.portionGrams > 0) {
      amountMode.value = 'portion'
      grams.value = '1'
    } else {
      amountMode.value = 'gram'
      grams.value = '100'
    }
  } else {
    const t = p.temp
    selected.value = { name: t.name, unit: 'g', kcal: t.kcal, protein: t.protein, temp: t }
    // 临时条目：默认上次的份量
    amountMode.value = 'gram'
    grams.value = String(t.grams)
  }
}

function selectSnackSuggestion() {
  const suggestion = snackSuggestion.value
  if (!suggestion) return
  const food = suggestion.food
  selectPick({ type: 'food', food })
  const actual = Number(suggestion.grams)
  const currentPortion = Number(food.portionGrams)
  if (currentPortion > 0 && currentPortion === Number(suggestion.portionGrams)
      && suggestion.portionUnit === selectedUnit.value) {
    const count = actual / currentPortion
    const short = trim2(count)
    amountMode.value = 'portion'
    grams.value = amountToGrams(short, 'portion', currentPortion) === actual ? short : String(count)
  } else {
    amountMode.value = 'gram'
    grams.value = trim2(actual)
  }
}

/** 「份 / g」切换：把已填的数换成另一种单位，总量不变。 */
function switchAmount(next: AmountMode, portionGrams: number | null | undefined, value: { v: string }) {
  if (!portionGrams || portionGrams <= 0) return
  const g = amountToGrams(value.v, next === 'portion' ? 'gram' : 'portion', portionGrams)
  if (g != null) value.v = next === 'portion' ? trim2(g / portionGrams) : trim2(g)
}

function setAmountMode(next: AmountMode) {
  const f = selected.value
  if (!f || amountMode.value === next) return
  const box = { v: grams.value }
  switchAmount(next, f.portionGrams, box)
  grams.value = box.v
  amountMode.value = next
}

/** 点食物行：食物库的进详情页（只看，返回还在这一层）；临时条目没有详情页，等于点「+」。 */
function openPick(p: MealPick) {
  if (pickLongPressed) return
  if (p.type === 'food') uni.navigateTo({ url: `/pages/food-detail/index?id=${p.food.id}` })
  else selectPick(p)
}

/**
 * 长按吃过的临时条目：从这个列表里移除（已经记下的那些餐不动，热量不变）。
 * 以后又记了一模一样的一条，它会重新出现。食物库的食物不在这里删，去食物库。
 */
let pickLongPressed = false
function onPickLongPress(p: MealPick) {
  if (p.type !== 'temp') return
  pickLongPressed = true
  setTimeout(() => (pickLongPressed = false), 600)
  const t = p.temp
  uni.showActionSheet({
    itemList: ['从列表移除'],
    success: async () => {
      const ok = await ask({
        title: `从列表移除「${t.name}」？`,
        content: '以前记过它的那些餐不受影响；以后又记了一样的，它会重新出现。',
        confirmText: '移除',
        danger: true
      })
      if (!ok) return
      try {
        await hideTempPick(t)
        foods.value = foods.value.filter((x) => x !== p)
        uni.showToast({ title: '已从列表移除', icon: 'none' })
      } catch {
        // request 层已统一提示
      }
    }
  })
}

function cancelSelect() {
  selected.value = null
  grams.value = ''
}

async function confirmAdd() {
  const f = selected.value
  if (!f || saving.value) return
  const g = amountToGrams(grams.value, amountMode.value, f.portionGrams)
  if (g == null) {
    uni.showToast({ title: '份量要大于 0', icon: 'none' })
    return
  }
  saving.value = true
  try {
    const t = f.temp
    const item = t
      ? await addCustomMeal({
          date: props.date,
          meal: props.meal,
          name: t.name,
          grams: g,
          kcal: t.kcal,
          protein: t.protein,
          fat: t.fat,
          carb: t.carb,
          sodium: t.sodium ?? null,
          time: entryTime.value
        })
      : await addMeal({
          date: props.date,
          meal: props.meal,
          foodId: f.foodId as number,
          grams: g,
          time: entryTime.value,
          // 按份记的冻结单位与一份多少 g（ADR 0066）
          ...(amountMode.value === 'portion' && f.portionGrams
            ? { portionUnit: selectedUnit.value, portionGrams: Number(f.portionGrams) }
            : {})
        })
    items.value.push(item)
    addedThisOpen.value = true
    cancelSelect()
    keyword.value = ''
    uni.showToast({ title: '已记录', icon: 'none' })
    emit('changed')
  } catch {
    // request 层已统一提示
  } finally {
    saving.value = false
  }
}

// ── AI 识别 → 临时食物（ADR 0052）──
// 拍一份饭菜（估算）或一张营养成分表（照表换算）→ 草稿在弹层里核对、补齐 → 记成一条临时条目，不进食物库。
// 草稿给的是每 100 ＋ 这一份的量；表单默认按「这一份」显示（知道份量时），也可切到每 100 填。
//
// 数值模型：表单里显示的数只是「视图」，真相是 anchor 口径下的不舍入数（core）。
// - 一般情况 anchor＝每 100：改份量时密度不变，「这一份」的数按比例跟着变（吃两份就是两倍）。
// - 照片没估出重量（gramsGuessed，服务端兜底 100）时 anchor＝这一份：模型给的是整份总量，
//   改份量只是在纠正重量，总量不变、每 100 跟着变。
// 显示的数一律由 core 现算、两位小数，来回切换不累积舍入误差。

type NutriKey = 'kcal' | 'protein' | 'fat' | 'carb' | 'sodium'
const NUTRI: { key: NutriKey; label: string; unit: string; required: boolean }[] = [
  { key: 'kcal', label: '热量', unit: '大卡', required: true },
  { key: 'protein', label: '蛋白质', unit: 'g', required: true },
  { key: 'fat', label: '脂肪', unit: 'g', required: true },
  { key: 'carb', label: '碳水', unit: 'g', required: true },
  { key: 'sodium', label: '钠', unit: 'mg', required: false }
]

type Basis = 'portion' | 'per100'

interface TmpFood {
  kind: MealDraft['kind']
  name: string
  unit: 'g' | 'ml'
  grams: string
  /** portion＝下面显示的数是「这一份」的；per100＝每 100（g / ml）。 */
  basis: Basis
  /** core 按哪个口径存：份量变时这个口径的数不动（见上方数值模型）。 */
  anchor: Basis
  /** anchor 口径下的不舍入真值；null＝空着。 */
  core: Record<NutriKey, number | null>
  /** 输入框里的文字（视图）。 */
  vals: Record<NutriKey, string>
  /** 份量无效时在与 anchor 不同的口径下填的数：还没法换算进 core，等份量有效再换。 */
  pending: NutriKey[]
  /** 主人亲手改过的字段：不再标「待核对」。 */
  touched: MealDraftKey[]
  uncertain: MealDraftKey[]
  missing: MealDraftKey[]
}

const recognizing = ref(false)
const tmp = ref<TmpFood | null>(null)

// ── 提示词与多轮纠正（ADR 0060）──
// 照片只留在这里（压缩后的 Blob），每一轮连同前面的对话重新发给 AI；弹层关掉、取消或记下就丢。
/** 识别前的提示词面板开着。 */
const hintOpen = ref(false)
let recogImage: Blob | null = null
let recogHint: string | null = null
/** 前面的对话：模型原样输出与主人回复交替，由模型输出开头。 */
let recogTurns: RecognitionTurn[] = []
/** AI 这一轮拿不准、想问的地方。 */
const questions = ref<string[]>([])
const recogRound = ref(1)
const reply = ref('')
/** 这一轮被 AI 改了的格子：闪一下提示。 */
const flash = ref<MealDraftKey[]>([])
let flashTimer: ReturnType<typeof setTimeout> | undefined

function resetRecognition() {
  recogImage = null
  recogHint = null
  recogTurns = []
  questions.value = []
  recogRound.value = 1
  reply.value = ''
  flash.value = []
}

const round2 = (n: number) => Math.round(n * 100) / 100

/** 解析一个份量 / 营养输入：正数（份量）或非负数（营养）才算；空或非法为 null。 */
function parseNum(raw: string, positive = false): number | null {
  const t = raw.trim()
  const n = Number(t)
  if (!t || !Number.isFinite(n)) return null
  return positive ? (n > 0 ? n : null) : n >= 0 ? n : null
}

/** 当前填的份量（正数才算）。 */
function tmpGrams(): number | null {
  return parseNum(tmp.value?.grams ?? '', true)
}

/** 把 from 口径的数换到 to 口径；g 是这一份的量。 */
function convert(v: number, from: Basis, to: Basis, g: number): number {
  if (from === to) return v
  return to === 'portion' ? (v * g) / 100 : (v * 100) / g
}

/** 份量有效时：先把 pending 的文字换算进 core，再按 core 重画与 anchor 不同口径的显示。 */
function syncTmp(t: TmpFood) {
  const g = tmpGrams()
  if (g == null) return
  for (const k of t.pending) {
    const v = parseNum(t.vals[k])
    t.core[k] = v == null ? null : convert(v, t.basis, t.anchor, g)
  }
  t.pending = []
  if (t.basis === t.anchor) return
  for (const n of NUTRI) {
    const c = t.core[n.key]
    t.vals[n.key] = c == null ? '' : String(round2(convert(c, t.anchor, t.basis, g)))
  }
}

/** uni 的 input 事件：值在 detail.value（类型声明不准，这里统一取成字符串）。 */
function inputText(e: unknown): string {
  const v = (e as { detail?: { value?: unknown } })?.detail?.value
  return v == null ? '' : String(v)
}

function touch(t: TmpFood, key: MealDraftKey) {
  if (!t.touched.includes(key)) t.touched.push(key)
}

function onTmpName(v: string) {
  const t = tmp.value
  if (!t) return
  t.name = v
  touch(t, 'name')
}

function onTmpGrams(v: string) {
  const t = tmp.value
  if (!t) return
  t.grams = v
  touch(t, 'grams')
  syncTmp(t)
}

function onTmpVal(key: NutriKey, v: string) {
  const t = tmp.value
  if (!t) return
  t.vals[key] = v
  touch(t, key)
  const g = tmpGrams()
  if (t.basis !== t.anchor && g == null) {
    if (!t.pending.includes(key)) t.pending.push(key)
    return
  }
  const n = parseNum(v)
  t.core[key] = n == null ? null : convert(n, t.basis, t.anchor, g ?? 100)
}

let recognitionScope: AbortController | undefined
function cancelRecognition() {
  recognitionScope?.abort()
  hintOpen.value = false
}
onBeforeUnmount(cancelRecognition)

async function startRecognize(hint: string | null) {
  if (recognizing.value) return
  recognizing.value = true
  recognitionScope = new AbortController()
  const { signal } = recognitionScope
  try {
    const result = await pickRecognition(MEAL_LABEL[props.meal] + '识别', signal, image => recognizeMeal(image, { hint }))
    if (!result || signal.aborted) return
    const { image, draft } = result
    resetRecognition()
    recogImage = image
    recogHint = hint
    recogTurns = [{ role: 'assistant', content: draft.output }]
    questions.value = draft.questions ?? []
    recogRound.value = draft.round ?? 1
    hintOpen.value = false
    openTmp(draft)
  } catch (e) {
    uni.showToast({ title: (e as Error)?.message || '识别失败', icon: 'none' })
  } finally {
    recognizing.value = false
  }
}

function openTmp(d: MealDraft) {
  const g = d.grams != null && d.grams > 0 ? d.grams : null
  const anchor: Basis = d.gramsGuessed && g != null ? 'portion' : 'per100'
  const basis: Basis = g != null ? 'portion' : 'per100'
  const core = {} as Record<NutriKey, number | null>
  const vals = {} as Record<NutriKey, string>
  for (const n of NUTRI) {
    const v = d[n.key]
    // 草稿一律是每 100；anchor 为这一份时 g 必然有值
    core[n.key] = v == null ? null : convert(v, 'per100', anchor, g ?? 100)
    vals[n.key] = v == null ? '' : String(round2(convert(v, 'per100', basis, g ?? 100)))
  }
  cancelSelect()
  tmp.value = {
    kind: d.kind,
    name: d.name ?? '',
    unit: d.unit === 'ml' ? 'ml' : 'g',
    grams: g != null ? String(g) : '',
    basis,
    anchor,
    core,
    vals,
    pending: [],
    touched: [],
    uncertain: d.uncertain ?? [],
    missing: d.missing ?? []
  }
}

/** 回复 AI，让它结合回复再估一次（ADR 0060）：照片和前面的对话一起重发，主人改过的格子不被覆盖。 */
async function sendReply() {
  const r = reply.value.trim()
  if (!r || recognizing.value || !recogImage) {
    if (!r) uni.showToast({ title: '先写点什么告诉 AI', icon: 'none' })
    return
  }
  recognizing.value = true
  recognitionScope = new AbortController()
  const { signal } = recognitionScope
  try {
    const draft = await enqueueUpload({ kind: 'ai', label: '重新估算' },
      recognizeMeal(recogImage, { hint: recogHint, history: recogTurns, reply: r }), { scope: signal })
    if (!draft || signal.aborted) return
    recogTurns = [...recogTurns, { role: 'user', content: r }, { role: 'assistant', content: draft.output }]
    questions.value = draft.questions ?? []
    recogRound.value = draft.round ?? recogRound.value + 1
    if (reply.value.trim() === r) reply.value = ''
    mergeDraft(draft)
  } catch (e) {
    uni.showToast({ title: (e as Error)?.message || '识别失败', icon: 'none' })
  } finally {
    recognizing.value = false
  }
}

/** 当前某一格换算成每 100 的数（核对用）。 */
function per100Of(t: TmpFood, key: NutriKey): number | null {
  syncTmp(t)
  const c = t.core[key]
  if (c == null) return null
  return convert(c, t.anchor, 'per100', tmpGrams() ?? 100)
}

const sameNum = (a: number | null | undefined, b: number | null | undefined) =>
  a == null || b == null ? a == b : Math.abs(a - b) < 0.005

/**
 * 新一轮的草稿并进表单：主人亲手改过的格子保持不动，其余换成 AI 的新数；变了的格子闪一下。
 * 照片没估出重量（gramsGuessed）而主人填了份量时，AI 给的其实是整份总量，按主人的份量换成每 100。
 */
function mergeDraft(d: MealDraft) {
  const old = tmp.value
  if (!old) {
    openTmp(d)
    return
  }
  const keep = [...old.touched]
  const oldG = parseNum(old.grams, true)
  const merged: MealDraft = { ...d }
  const changed: MealDraftKey[] = []
  if (keep.includes('name')) merged.name = old.name
  else if ((d.name ?? '') !== old.name) changed.push('name')
  const keepGrams = keep.includes('grams') && oldG != null
  if (keepGrams) {
    merged.grams = oldG
    merged.gramsGuessed = false
  } else if (!sameNum(d.grams, oldG)) changed.push('grams')
  for (const n of NUTRI) {
    const before = per100Of(old, n.key)
    if (keep.includes(n.key)) {
      merged[n.key] = before
      continue
    }
    const v = d[n.key]
    merged[n.key] = keepGrams && d.gramsGuessed && v != null ? (v * 100) / (oldG as number) : v
    if (!sameNum(before, merged[n.key])) changed.push(n.key)
  }
  // 主人亲手核对过的不再标「待核对」「待补」
  merged.uncertain = (d.uncertain ?? []).filter((k) => !keep.includes(k))
  merged.missing = (d.missing ?? []).filter((k) => !keep.includes(k))
  const basis = old.basis
  const unit = old.unit
  openTmp(merged)
  const t = tmp.value as TmpFood | null
  if (!t) return
  t.touched = keep
  t.unit = unit
  if (t.basis !== basis && tmpGrams() != null) setTmpBasis(basis)
  clearTimeout(flashTimer)
  flash.value = changed
  flashTimer = setTimeout(() => (flash.value = []), 1600)
}

/** 切换「这一份 / 每 100」：没有份量就没法换算，先让主人填份量。 */
function setTmpBasis(next: Basis) {
  const t = tmp.value
  if (!t || t.basis === next) return
  if (tmpGrams() == null) {
    uni.showToast({ title: '先填这一份有多少，才能换算', icon: 'none' })
    return
  }
  syncTmp(t)
  t.basis = next
  if (next === t.anchor) {
    for (const n of NUTRI) {
      const c = t.core[n.key]
      t.vals[n.key] = c == null ? '' : String(round2(c))
    }
  } else {
    syncTmp(t)
  }
}

/** 字段角标：没给出且还空着＝待补；拿不准且主人还没动过＝待核对。 */
function tmpTag(key: MealDraftKey): string {
  const t = tmp.value
  if (!t) return ''
  const empty = key === 'name' ? !t.name.trim() : key === 'grams' ? !t.grams.trim() : !t.vals[key as NutriKey].trim()
  if (empty && (t.missing.includes(key) || key === 'name' || key === 'grams')) return '待补'
  if (!empty && t.uncertain.includes(key) && !t.touched.includes(key)) return '待核对'
  return ''
}

function cancelTmp() {
  cancelRecognition()
  tmp.value = null
  resetRecognition()
}

async function confirmTmp() {
  const t = tmp.value
  if (!t || saving.value || recognizing.value) return
  const name = t.name.trim()
  if (!name) {
    uni.showToast({ title: '给它起个名字', icon: 'none' })
    return
  }
  const g = tmpGrams()
  if (g == null) {
    uni.showToast({ title: '填上这一份有多少', icon: 'none' })
    return
  }
  syncTmp(t)
  const per100 = {} as Record<NutriKey, number | null>
  for (const n of NUTRI) {
    const raw = t.vals[n.key].trim()
    if (!raw) {
      if (n.required) {
        uni.showToast({ title: `${n.label}还没填`, icon: 'none' })
        return
      }
      per100[n.key] = null
      continue
    }
    const c = t.core[n.key]
    if (parseNum(raw) == null || c == null) {
      uni.showToast({ title: `${n.label}数字不正确`, icon: 'none' })
      return
    }
    per100[n.key] = round2(convert(c, t.anchor, 'per100', g))
  }
  saving.value = true
  try {
    const item = await addCustomMeal({
      date: props.date,
      meal: props.meal,
      name,
      grams: g,
      kcal: per100.kcal as number,
      protein: per100.protein as number,
      fat: per100.fat as number,
      carb: per100.carb as number,
      sodium: per100.sodium,
      time: entryTime.value
    })
    items.value.push(item)
    addedThisOpen.value = true
    tmp.value = null
    resetRecognition()
    uni.showToast({ title: '已记录', icon: 'none' })
    emit('changed')
  } catch {
    // request 层已统一提示；表单留着可重试
  } finally {
    saving.value = false
  }
}

// ── 条目操作：点行 → 修改份量 / 删除 ──

function onItemTap(it: MealItem) {
  if (selectMode.value) {
    togglePicked(it.id)
    return
  }
  // 正在改这一条的份量：点的是行里的输入框，别再弹一次菜单（菜单会被键盘顶上去、正好盖住数字）
  if (editingId.value === it.id) return
  // 三餐的时刻在顶部整餐改（ADR 0062），条目菜单里没有；加餐按条改、可清除
  // 临时条目多一项「改名」（scope #48）；从食物库记的条目名字是食物的快照，不能改
  const actions = ['修改份量']
  if (!mainMeal) {
    actions.push('修改时刻')
    if (it.time) actions.push('清除时刻')
  }
  if (it.temporary) actions.push('改名')
  actions.push('删除')
  uni.showActionSheet({
    itemList: actions,
    success: ({ tapIndex }) => {
      const a = actions[tapIndex]
      if (a === '修改份量') {
        void startEdit(it)
      } else if (a === '修改时刻') {
        void retimeItem(it)
      } else if (a === '清除时刻') {
        void clearItemTime(it)
      } else if (a === '改名') {
        void renameItem(it)
      } else if (a === '删除') {
        void removeItem(it)
      }
    }
  })
}

/**
 * 键盘弹起后把正在改的那一行滚到弹层中间：WebView 因键盘缩高要一会儿，晚一点再滚。
 * uni 的 focus 事件给的 target 不是 DOM，直接取当前获焦的原生 input。
 */
function revealEdit() {
  setTimeout(() => {
    const el = document.activeElement as HTMLElement | null
    el?.scrollIntoView({ block: 'center', behavior: 'smooth' })
  }, 300)
}

/**
 * 开始改份量：条目是按份记的就按它记下时的单位和一份多少 g（ADR 0066）；
 * 否则来源食物有常用份就默认按份（份数＝克数÷一份），再否则按 g。
 */
async function startEdit(it: MealItem) {
  editPortion.value = null
  editMode.value = 'gram'
  editGrams.value = String(it.grams)
  if (it.portionUnit && it.portionGrams && Number(it.portionGrams) > 0) {
    editPortion.value = { grams: Number(it.portionGrams), unit: 'g', name: it.portionUnit }
    editMode.value = 'portion'
    editGrams.value = trim2(Number(it.grams) / Number(it.portionGrams))
  } else if (it.foodId != null) {
    try {
      const f = await getFood(it.foodId)
      if (f.portionGrams && f.portionGrams > 0) {
        editPortion.value = { grams: Number(f.portionGrams), unit: f.unit === 'ml' ? 'ml' : 'g', name: portionUnit(f.portionLabel) }
        editMode.value = 'portion'
        editGrams.value = trim2(Number(it.grams) / Number(f.portionGrams))
      }
    } catch {
      // 来源食物取不到（被删了）：照旧按克改
    }
  }
  editingId.value = it.id
}

function setEditMode(next: AmountMode) {
  if (editMode.value === next || !editPortion.value) return
  const box = { v: editGrams.value }
  switchAmount(next, editPortion.value.grams, box)
  editGrams.value = box.v
  editMode.value = next
}

const editHint = computed(() =>
  editPortion.value
    ? amountHint(editGrams.value, editMode.value, editPortion.value.grams, editPortion.value.unit, editPortion.value.name)
    : ''
)

async function confirmEdit() {
  const id = editingId.value
  if (id == null || saving.value) return
  const g = amountToGrams(editGrams.value, editMode.value, editPortion.value?.grams)
  if (g == null) {
    uni.showToast({ title: '份量要大于 0', icon: 'none' })
    return
  }
  saving.value = true
  try {
    const p = editMode.value === 'portion' ? editPortion.value : null
    const updated = await updateMeal(id, p ? { grams: g, portionUnit: p.name, portionGrams: p.grams } : { grams: g })
    const idx = items.value.findIndex((x) => x.id === id)
    // 改份量的返回里没有食物图片与生熟：沿用原来的
    if (idx >= 0) items.value[idx] = { ...items.value[idx], ...updated, imageKey: items.value[idx].imageKey, cookState: items.value[idx].cookState }
    editingId.value = null
    emit('changed')
  } catch {
    // request 层已统一提示
  } finally {
    saving.value = false
  }
}

async function retimeItem(it: MealItem) {
  const t = await askInput({ title: '几点吃的（时:分）', value: it.time ?? entryTime.value, placeholder: '如 12:30', confirmText: '保存' })
  if (t == null || t === it.time) return
  const v = t.replace('：', ':')
  if (!TIME_RE.test(v)) {
    uni.showToast({ title: '时刻写成 12:30 这样', icon: 'none' })
    return
  }
  try {
    const updated = await updateMeal(it.id, { time: v })
    const idx = items.value.findIndex((x) => x.id === it.id)
    if (idx >= 0) items.value[idx] = updated
    emit('changed')
  } catch {
    // request 层已统一提示
  }
}

async function clearItemTime(it: MealItem) {
  try {
    const updated = await updateMeal(it.id, { clearTime: true })
    applyUpdated([updated])
    emit('changed')
  } catch {
    // request 层已统一提示
  }
}

async function renameItem(it: MealItem) {
  const name = await askInput({ title: '改名', value: it.foodName, placeholder: '名称', confirmText: '保存' })
  if (name == null || name === it.foodName) return
  if (!name) {
    uni.showToast({ title: '名称不能为空', icon: 'none' })
    return
  }
  if (name.length > 64) {
    uni.showToast({ title: '名称不能超过 64 字', icon: 'none' })
    return
  }
  try {
    const updated = await updateMeal(it.id, { name })
    const idx = items.value.findIndex((x) => x.id === it.id)
    if (idx >= 0) items.value[idx] = updated
    emit('changed')
    void searchFoods() // 列表里那一种临时条目也跟着换名字
  } catch {
    // request 层已统一提示
  }
}

async function removeItem(it: MealItem) {
  const ok = await ask({
    title: '删除这条记录？',
    content: `「${it.foodName}」${it.grams}g 会从这一餐里删掉。`,
    confirmText: '删除',
    danger: true
  })
  if (!ok) return
  try {
    await deleteMeal(it.id)
    items.value = items.value.filter((x) => x.id !== it.id)
    uni.showToast({ title: '已删除', icon: 'none' })
    emit('changed')
  } catch {
    // request 层已统一提示
  }
}

const mealKcal = computed(() => Math.round(items.value.reduce((s, i) => s + Number(i.kcal || 0), 0)))

const unitText = (f: { unit?: string | null }) => (f.unit === 'ml' ? 'ml' : 'g')
</script>

<template>
  <!-- touchmove 截在弹层自己身上：冒到首页的 uni-page-wrapper 会被当成「下拉刷新」（列表滑到顶再往下拉就触发）；
       不截 touchstart，uni 的长按靠 window 上的 touchstart 模拟 -->
  <!-- 遮罩是根、面板是它的子元素（父组件的 Transition 只认单根，进出场样式在 App.vue「弹层进出」）；点遮罩＝点垫在面板底下的 __hit 层（uni 包装过的事件上 .self 永远不触发） -->
  <view class="ms-mask ft-overlay" @touchmove.stop.prevent>
    <view class="ft-overlay__hit" @click="emit('close')" />
    <view ref="panelRef" class="ms ft-overlay__panel" role="dialog" :aria-label="MEAL_LABEL[meal]" @touchmove.stop>
      <view class="ms__handle" />
      <view class="ms__head">
        <view class="ms__ico" :class="'ms__ico--' + meal">
          <FtIcon :name="meal" :size="20" />
        </view>
        <text class="ms__title">{{ MEAL_LABEL[meal] }}</text>
        <text class="ms__date ft-num">{{ date }}</text>
        <!-- 加餐：这一次加进来的条目记在哪个时刻（ADR 0059）；三餐有条目后是整餐的时刻，改了整餐一起改（ADR 0062） -->
        <picker mode="time" :value="headerTime ?? entryTime" @change="onTimePick">
          <view class="ms__time ft-num" role="button" :aria-label="mealHasTime ? '改这一餐的时刻' : '改时刻'">
            <FtIcon name="clock" :size="14" :stroke="2" />
            <text>{{ headerTime ?? '无时刻' }}</text>
          </view>
        </picker>
        <view v-if="mealHasTime && mealTime" class="ms__time-clear" role="button" aria-label="清除这一餐的时刻" @click="clearMealTime">
          <FtIcon name="close" :size="12" :stroke="2.2" />
        </view>
        <view class="ms__close" role="button" aria-label="关闭" @click="emit('close')">
          <FtIcon name="close" :size="18" :stroke="2" />
        </view>
      </view>

      <scroll-view scroll-y class="ms__body" :class="{ 'ms__body--late': late }">
        <!-- 进场中不显示「加载中」：缓存命中时它只会闪一下 -->
        <view v-if="loading && !entering" class="ms__loading">加载中…</view>

        <template v-else-if="!loading">
          <!-- 照片：一排缩略图 ＋「添加」，点开全屏可翻页、可删（ADR 0045） -->
          <view class="photo">
            <view v-if="photos.length" class="photo__grid">
              <view v-for="(p, i) in photos" :key="p.id" class="photo__cell" role="button" @click="viewPhoto(i)">
                <image v-if="thumbs[p.id]" class="photo__img" :src="thumbs[p.id]" mode="aspectFill" />
                <MotionBadge v-if="p.motion" />
              </view>
              <view class="photo__add" role="button" aria-label="再加几张照片" @click="shoot">
                <FtIcon name="plus" :size="18" :stroke="2" />
              </view>
            </view>
            <view v-else class="photo__empty" role="button" @click="shoot">
              <FtIcon name="plus" :size="18" :stroke="2" />
              <text>{{ mealUpload ? '继续添加' + MEAL_LABEL[meal] + '照片' : '拍照记录这一餐' }}</text>
            </view>
          </view>

          <!-- 组合横滑条：点一下整份加入（可撤销） -->
          <scroll-view v-if="combos.length" scroll-x class="combar">
            <view class="combar__inner">
              <view v-for="c in combos" :key="c.id" class="combar__chip" @click="applyCombo(c)">
                <text class="combar__name">{{ c.name }}</text>
                <text class="combar__sub ft-num">
                  {{ c.items.length }} 样 · {{ Math.round(c.totalKcal) }} 大卡
                </text>
              </view>
            </view>
          </scroll-view>

          <!-- 添加区 -->
          <view class="add">
            <!-- AI 识别出的临时食物（ADR 0052）：核对、补齐后记成一条临时条目，不进食物库 -->
            <view v-if="tmp" class="pick tmp">
              <view class="pick__head">
                <text class="pick__name">{{ tmp.kind === 'photo' ? '按照片估算' : '按营养成分表' }}</text>
                <text class="pick__cancel" @click="cancelTmp">取消</text>
              </view>
              <text class="tmp__hint">
                {{ tmp.kind === 'photo' ? 'AI 估算仅供参考，核对一下；估不出的留空了，补上再记。' : '按表上的数换算；表上没印的留空了，补上再记。' }}只记进这一餐，不进食物库。
              </text>
              <!-- AI 拿不准的地方 ＋ 回复它再估一次（ADR 0060）；主人改过的格子不会被覆盖 -->
              <view class="tmp__ask">
                <text class="tmp__ask-title">
                  AI 拿不准的地方<text class="tmp__round ft-num"> · 第 {{ recogRound }} 轮</text>
                </text>
                <text v-for="(q, i) in questions" :key="i" class="tmp__q">{{ q }}</text>
                <text v-if="!questions.length" class="tmp__q tmp__q--none">AI 没有要问的；哪里不对可以直接告诉它</text>
                <view class="tmp__reply">
                  <input
                    v-model="reply"
                    class="tmp__reply-input"
                    placeholder="回复 AI，如：五花肉，米饭一平碗"
                    placeholder-class="asearch__ph"
                    maxlength="500"
                    confirm-type="send"
                    @confirm="sendReply"
                  />
                  <view class="tmp__reply-btn" :class="{ 'tmp__reply-btn--busy': recognizing }" role="button" @click="sendReply">
                    发送
                  </view>
                </view>
              </view>
              <view class="tmp__fld" :class="{ 'tmp__fld--flash': flash.includes('name') }">
                <text class="tmp__label">名称<text v-if="tmpTag('name')" class="tmp__tag"> {{ tmpTag('name') }}</text></text>
                <input :value="tmp.name" class="tmp__input" @input="onTmpName(inputText($event))" placeholder="如：番茄炒蛋盖饭" placeholder-class="asearch__ph" maxlength="64" />
              </view>
              <view class="tmp__fld" :class="{ 'tmp__fld--flash': flash.includes('grams') }">
                <text class="tmp__label">这一份<text v-if="tmpTag('grams')" class="tmp__tag"> {{ tmpTag('grams') }}</text></text>
                <input :value="tmp.grams" type="digit" @input="onTmpGrams(inputText($event))" class="tmp__input ft-num" placeholder="–" placeholder-class="asearch__ph" />
                <view class="tmp__seg">
                  <text class="tmp__seg-opt" :class="{ 'tmp__seg-opt--on': tmp.unit === 'g' }" @click="tmp.unit = 'g'">g</text>
                  <text class="tmp__seg-opt" :class="{ 'tmp__seg-opt--on': tmp.unit === 'ml' }" @click="tmp.unit = 'ml'">ml</text>
                </view>
              </view>
              <view class="tmp__basis">
                <text class="tmp__label">下面的数是</text>
                <view class="tmp__seg">
                  <text class="tmp__seg-opt" :class="{ 'tmp__seg-opt--on': tmp.basis === 'portion' }" @click="setTmpBasis('portion')">这一份</text>
                  <text class="tmp__seg-opt" :class="{ 'tmp__seg-opt--on': tmp.basis === 'per100' }" @click="setTmpBasis('per100')">每 100{{ tmp.unit }}</text>
                </view>
              </view>
              <view v-for="n in NUTRI" :key="n.key" class="tmp__fld" :class="{ 'tmp__fld--flash': flash.includes(n.key) }">
                <text class="tmp__label">
                  {{ n.label }}（{{ n.unit }}）<text v-if="!n.required" class="tmp__opt">选填</text><text v-if="tmpTag(n.key)" class="tmp__tag"> {{ tmpTag(n.key) }}</text>
                </text>
                <input :value="tmp.vals[n.key]" type="digit" @input="onTmpVal(n.key, inputText($event))" class="tmp__input ft-num" placeholder="–" placeholder-class="asearch__ph" />
              </view>
              <view class="tmp__foot">
                <view class="pick__btn" :class="{ 'pick__btn--disabled': saving || recognizing }" role="button"
                  :aria-disabled="saving || recognizing" @click="confirmTmp">记进这一餐</view>
              </view>
            </view>

            <template v-else>
            <!-- 识别前先给提示词（选填，ADR 0060） -->
            <RecognizeHint
              v-if="hintOpen && !selected"
              :busy="recognizing"
              placeholder="如：这是半份；用的橄榄油；米饭只吃了一半"
              @start="startRecognize"
              @cancel="cancelRecognition"
            />
            <view v-if="!selected && !hintOpen" class="arow">
            <view class="asearch">
              <FtIcon name="search" :size="16" tone="subtle" />
              <input
                v-model="keyword"
                class="asearch__input"
                placeholder="搜索食物库"
                placeholder-class="asearch__ph"
                confirm-type="search"
              />
              <view v-if="keyword" class="asearch__clear" role="button" aria-label="清空" @click="keyword = ''">
                <FtIcon name="close" :size="14" :stroke="2" />
              </view>
            </view>
            <!-- AI 识别：拍饭菜估算，或拍营养成分表换算（ADR 0052） -->
            <view class="aibtn" :class="{ 'aibtn--busy': recognizing }" role="button" aria-label="拍照让 AI 识别" @click="hintOpen = true">
              AI 识别
            </view>
            </view>

            <!-- 选中食物 → 份量行；「添加」是这一屏唯一的橙色动作 -->
            <view v-if="selected" class="pick">
              <view class="pick__head">
                <text class="pick__name">{{ selected.name }}</text>
                <text class="pick__cancel" @click="cancelSelect">取消</text>
              </view>
              <view class="pick__sub ft-num">
                每100{{ unitText(selected) }} · {{ Math.round(selected.kcal) }} 大卡 · 蛋白
                {{ selected.protein }}g
              </view>
              <view class="pick__row">
                <view class="pick__input">
                  <input v-model="grams" type="digit" class="pick__input-field ft-num" />
                  <!-- 有常用份才能按份（ADR 0063）：份数可以填 0.5、3 这样的任意数 -->
                  <view v-if="selected.portionGrams" class="amt-seg">
                    <text class="amt-seg__opt" :class="{ 'amt-seg__opt--on': amountMode === 'portion' }" @click="setAmountMode('portion')">{{ selectedUnit }}</text>
                    <text class="amt-seg__opt" :class="{ 'amt-seg__opt--on': amountMode === 'gram' }" @click="setAmountMode('gram')">{{ unitText(selected) }}</text>
                  </view>
                  <text v-else class="pick__unit">{{ unitText(selected) }}</text>
                </view>
                <view
                  class="pick__btn"
                  :class="{ 'pick__btn--disabled': saving }"
                  role="button"
                  @click="confirmAdd"
                >
                  添加
                </view>
              </view>
              <text v-if="selected.portionGrams" class="pick__hint ft-num">
                一{{ selectedUnit }} {{ trim2(Number(selected.portionGrams)) }}{{ unitText(selected) }}<text v-if="addHint"> · {{ addHint }}</text>
              </text>
            </view>

            <!-- 食物列表：点「+」弹份量行记录，点行看详情（ADR 0063） -->
            <template v-else-if="!hintOpen">
              <view v-if="snackSuggestion && !addedThisOpen && !keyword.trim()" class="foods snack-suggestion">
                <text class="snack-suggestion__label">猜你想加</text>
                <FoodRow
                  :food="snackSuggestion.food"
                  addable
                  @tap="selectSnackSuggestion"
                  @add="selectSnackSuggestion"
                />
              </view>
              <view class="foods">
              <FoodRow
                v-for="p in shownFoods"
                :key="pickKey(p)"
                class="foods__row"
                :food="p.type === 'food' ? p.food : null"
                :temp="p.type === 'temp' ? p.temp : null"
                :keyword="keyword"
                addable
                @tap="openPick(p)"
                @add="selectPick(p)"
                @longpress="onPickLongPress(p)"
              />
              <view v-if="foods.length === 0" class="foods__empty">
                没有找到匹配的食物——可去「食物库」新增，或点「AI 识别」拍一张
              </view>
              </view>
            </template>
            </template>
          </view>

          <!-- 本餐条目 -->
          <view class="list">
            <view v-if="!selectMode" class="list__head">
              <text class="list__title">这一餐</text>
              <text class="list__sum ft-num">合计 {{ mealKcal }} 大卡</text>
            </view>
            <!-- 加餐多选（长按进入）：批量改时刻或清除（ADR 0062） -->
            <view v-else class="list__head list__head--sel">
              <text class="list__title ft-num">已选 {{ picked.size }} 条</text>
              <view class="selops">
                <text class="selops__btn" :class="{ 'is-off': picked.size === 0 }" @click="batchRetime(false)">改时刻</text>
                <text class="selops__btn" :class="{ 'is-off': picked.size === 0 }" @click="batchRetime(true)">清除时刻</text>
                <text class="selops__btn selops__btn--quiet" @click="exitSelect">取消</text>
              </view>
            </view>
            <view v-if="items.length === 0" class="list__empty">还没有记录</view>
            <text v-else-if="!mainMeal && !selectMode && items.length > 1" class="list__tip">长按一条可以多选，批量改时刻</text>
            <view
              v-for="it in sortedItems"
              :key="it.id"
              class="irow"
              @click="onItemTap(it)"
              @longpress="onItemLongPress(it)"
            >
              <view v-if="selectMode" class="check" :class="{ 'check--on': picked.has(it.id) }">
                <FtIcon v-if="picked.has(it.id)" name="check" :size="13" :stroke="2.4" tone="inverse" />
              </view>
              <template v-if="editingId === it.id">
                <text class="irow__name">{{ it.foodName }}</text>
                <view class="irow__edit">
                  <input v-model="editGrams" type="digit" :focus="true" class="irow__edit-input ft-num" @focus="revealEdit" />
                  <view v-if="editPortion" class="amt-seg" @click.stop>
                    <text class="amt-seg__opt" :class="{ 'amt-seg__opt--on': editMode === 'portion' }" @click="setEditMode('portion')">{{ editPortion.name }}</text>
                    <text class="amt-seg__opt" :class="{ 'amt-seg__opt--on': editMode === 'gram' }" @click="setEditMode('gram')">{{ editPortion.unit }}</text>
                  </view>
                  <text v-else class="irow__edit-unit">g</text>
                  <view class="irow__ok" role="button" aria-label="保存份量" @click.stop="confirmEdit">
                    <FtIcon name="check" :size="16" :stroke="2.4" />
                  </view>
                </view>
                <text v-if="editHint" class="irow__edit-hint ft-num">{{ editHint }}</text>
              </template>
              <!-- 和食物列表同一种行（ADR 0066）：缩略图 ／ 名字＋标签 ／ 份量·时刻 ／ 三大营养素，右边大卡 -->
              <FoodRow v-else class="irow__row" :entry="it" :time="mainMeal ? null : it.time" />
            </view>
          </view>

          <view v-if="items.length > 0" class="savecombo">
            <view class="savecombo__btn" role="button" @click="saveAsCombo">
              <FtIcon name="plus" :size="16" :stroke="2" />
              <text>把这一餐存为组合</text>
            </view>
          </view>

          <view class="ms__pad" />
        </template>
      </scroll-view>

      <!-- 整份加入后的撤销条 -->
      <view v-if="lastBatch.length" class="undo">
        <text class="undo__text ft-num">已加入 {{ lastBatch.length }} 条</text>
        <text class="undo__btn" @click="undoBatch">撤销</text>
      </view>

      <!-- 「存为组合」与「新建 / 编辑组合」共用同一弹层 -->
      <Transition name="ft-sheet">
        <ComboEditSheet
          v-if="comboSheet.show"
          :preset-items="comboSheet.preset"
          @close="comboSheet.show = false"
          @saved="onComboSaved"
        />
      </Transition>

      <!-- 全屏看图（与相册共用同一组件） -->
      <Transition name="ft-sheet">
        <PhotoViewer
          v-if="viewer.show"
          :urls="viewer.urls"
          :index="viewer.index"
          :caption="`${date} · ${MEAL_LABEL[meal]}`"
          @close="closeViewer"
          @change="loadOriginal"
        >
          <view class="vw-del" role="button" @click="removePhoto">删除</view>
        </PhotoViewer>
      </Transition>
    </view>
  </view>
</template>

<style lang="scss" scoped>
/* 弹层是实底（晴窗：底部弹层不做玻璃——底下压着遮罩，没有可透的东西）；
   弹层里的分组用不透明白卡，和页面上的玻璃卡区分开 */
/* 透明的全屏容器；遮罩的颜色在 ft-overlay__hit 上（App.vue「弹层进出」） */
.ms-mask {
  position: fixed;
  inset: 0;
  z-index: 90;
}

.ms {
  position: fixed;
  left: 0;
  right: 0;
  bottom: 0;
  z-index: 91;
  max-height: 88vh;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  padding: 20rpx 40rpx calc(24rpx + env(safe-area-inset-bottom));
  background: $app-canvas-bottom;
  border-radius: $radius-xl $radius-xl 0 0;
  box-shadow: $shadow-sheet;
}

.ms__handle {
  flex-shrink: 0;
  width: 72rpx;
  height: 8rpx;
  margin: 0 auto 20rpx;
  border-radius: $radius-pill;
  background: $app-line;
}

.ms__head {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: 16rpx;
  padding-bottom: 24rpx;
}

.ms__ico {
  width: 64rpx;
  height: 64rpx;
  border-radius: $radius-sm;
  display: flex;
  align-items: center;
  justify-content: center;
}

.ms__ico--breakfast {
  background: $meal-breakfast-bg;
  color: $meal-breakfast-fg;
}

.ms__ico--lunch {
  background: $meal-lunch-bg;
  color: $meal-lunch-fg;
}

.ms__ico--dinner {
  background: $meal-dinner-bg;
  color: $meal-dinner-fg;
}

.ms__ico--snack {
  background: $meal-snack-bg;
  color: $meal-snack-fg;
}

.ms__title {
  font-size: $text-xl;
  font-weight: $weight-bold;
  color: $app-ink;
}

.ms__date {
  font-size: $text-sm;
  color: $app-ink-muted;
}

.ms__time {
  display: flex;
  align-items: center;
  gap: 6rpx;
  margin-left: 12rpx;
  padding: 6rpx 16rpx;
  border-radius: $radius-pill;
  background: $app-surface-2;
  font-size: $text-sm;
  color: $app-ink-2;
}

.ms__time-clear {
  width: 40rpx;
  height: 40rpx;
  margin-left: 8rpx;
  border-radius: 50%;
  background: $app-surface-2;
  color: $app-ink-muted;
  display: flex;
  align-items: center;
  justify-content: center;
}

.ms__close {
  margin-left: auto;
  width: 64rpx;
  height: 64rpx;
  border-radius: 50%;
  background: $app-surface-2;
  color: $app-ink-2;
  display: flex;
  align-items: center;
  justify-content: center;
}

/* 定高（原来是 max-height 72vh）：加载中和加载完一样高，面板升到一半不会因为内容到了突然变高、跳一下；
   屏幕矮（键盘弹起）时照样能被 flex 压缩 */
.ms__body {
  flex: 0 1 72vh;
  min-height: 0;
}

.ms__body--late {
  animation: ft-fade-in $dur-fast $ease-out;
}

.ms__loading {
  padding: 60rpx 0;
  text-align: center;
  font-size: $text-sm;
  color: $app-ink-muted;
}

.ms__pad {
  height: 40rpx;
}

/* ── 照片 ── */
.photo {
  margin-bottom: 24rpx;
}

.photo__grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 12rpx;
}

.photo__cell,
.photo__add {
  aspect-ratio: 1;
  border-radius: $radius-md;
  overflow: hidden;
  @include press(fill);
}

.photo__cell {
  position: relative;
  background: $app-surface-2;
}

.photo__img {
  display: block;
  width: 100%;
  height: 100%;
}

.photo__add {
  border: 2rpx dashed $app-line-dash;
  display: flex;
  align-items: center;
  justify-content: center;
  color: $app-ink-muted;
}

/* 看图浮层里的「删除」：深底胶囊，和说明胶囊并排（同相册） */
.vw-del {
  flex-shrink: 0;
  height: 80rpx;
  padding: 0 32rpx;
  display: flex;
  align-items: center;
  border-radius: $radius-pill;
  background: $viewer-scrim;
  font-size: $text-base;
  font-weight: $weight-bold;
  color: $viewer-ink;
  @include press(dim);
}

.photo__empty {
  height: 112rpx;
  border: 2rpx dashed $app-line-dash;
  border-radius: $radius-lg;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8rpx;
  font-size: $text-base;
  color: $app-ink-muted;
  @include press(fill);
}

/* ── 组合横滑条 ── */
.combar {
  white-space: nowrap;
  margin-bottom: 24rpx;
}

.combar__inner {
  display: inline-flex;
  gap: 16rpx;
  padding-bottom: 4rpx;
}

.combar__chip {
  display: flex;
  flex-direction: column;
  gap: 4rpx;
  padding: 16rpx 28rpx;
  background: $app-surface;
  border-radius: $radius-md;
  box-shadow: $shadow-sm;
  @include press(dim);
}

.combar__name {
  font-size: $text-base;
  font-weight: $weight-bold;
  color: $app-ink;
}

.combar__sub {
  font-size: $text-xs;
  color: $app-ink-muted;
}

/* ── 添加区 ── */
.asearch {
  display: flex;
  align-items: center;
  gap: 12rpx;
  height: 84rpx;
  padding: 0 28rpx;
  background: $app-surface;
  border-radius: $radius-pill;
  box-shadow: $shadow-sm;
}

.arow {
  display: flex;
  align-items: center;
  gap: 16rpx;
}

.arow .asearch {
  flex: 1;
  min-width: 0;
}

/* AI 识别：次要动作（橙色留给「添加」），白底描边胶囊，和搜索框同高 */
.aibtn {
  flex-shrink: 0;
  height: 84rpx;
  padding: 0 28rpx;
  border-radius: $radius-pill;
  background: $app-surface;
  box-shadow: $shadow-sm;
  display: flex;
  align-items: center;
  font-size: $text-base;
  font-weight: $weight-bold;
  color: $app-ink-2;
  @include press(shrink);
}

.aibtn--busy {
  opacity: 0.5;
}

.tmp__hint {
  display: block;
  padding-top: 8rpx;
  font-size: $text-sm;
  line-height: 1.6;
  color: $app-ink-muted;
}

.tmp__fld,
.tmp__basis {
  display: flex;
  align-items: center;
  gap: 16rpx;
  padding: 18rpx 0;
}

.tmp__fld + .tmp__fld,
.tmp__basis + .tmp__fld,
.tmp__fld + .tmp__basis {
  border-top: 1rpx solid $app-line-soft;
}

.tmp__basis {
  justify-content: space-between;
}

.tmp__label {
  flex-shrink: 0;
  font-size: $text-base;
  color: $app-ink-muted;
}

.tmp__opt {
  margin-left: 8rpx;
  font-size: $text-xs;
  color: $app-ink-subtle;
}

/* 待补 / 待核对：与「确认识别结果」页同一枚角标 */
.tmp__tag {
  margin-left: 8rpx;
  padding: 2rpx 12rpx;
  border-radius: $radius-pill;
  background: $accent-soft;
  font-size: $text-xs;
  color: $app-danger;
}

.tmp__input {
  flex: 1;
  min-width: 0;
  text-align: right;
  font-size: $text-md;
  color: $app-ink;
}

.tmp__seg {
  flex-shrink: 0;
  display: flex;
  @include seg-track-solid;
}

.tmp__seg-opt {
  padding: 6rpx 18rpx;
  border-radius: $radius-pill;
  font-size: $text-sm;
  color: $app-ink-muted;
}

.tmp__seg-opt--on {
  background: $app-surface-2;
  color: $app-ink;
  font-weight: $weight-bold;
}

.tmp__ask {
  margin: 16rpx 0 8rpx;
  padding: 20rpx 24rpx;
  border-radius: $radius-sm;
  background: $app-surface-2;
  display: flex;
  flex-direction: column;
  gap: 8rpx;
}

.tmp__ask-title {
  font-size: $text-sm;
  font-weight: $weight-bold;
  color: $app-ink;
}

.tmp__round {
  font-weight: normal;
  color: $app-ink-muted;
}

.tmp__q {
  font-size: $text-sm;
  line-height: 1.6;
  color: $app-ink-2;
}

.tmp__q--none {
  color: $app-ink-muted;
}

.tmp__reply {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin-top: 8rpx;
}

.tmp__reply-input {
  flex: 1;
  height: 72rpx;
  padding: 0 20rpx;
  border-radius: $radius-pill;
  background: $app-surface;
  font-size: $text-md;
  color: $app-ink;
}

.tmp__reply-btn {
  flex-shrink: 0;
  padding: 0 28rpx;
  line-height: 72rpx;
  border-radius: $radius-pill;
  background: $app-surface;
  box-shadow: $shadow-sm;
  font-size: $text-md;
  font-weight: $weight-bold;
  color: $app-ink;
}

.tmp__reply-btn--busy {
  opacity: 0.5;
}

/* 这一轮被 AI 改了的格子闪一下（主人改过的格子不会被改） */
.tmp__fld--flash {
  animation: tmp-flash 1.6s $ease-out;
}

@keyframes tmp-flash {
  0%,
  30% {
    background: $app-highlight;
  }
  100% {
    background: transparent;
  }
}

.tmp__foot {
  display: flex;
  justify-content: flex-end;
  padding-top: 16rpx;
}

.asearch__input {
  flex: 1;
  font-size: $text-md;
  color: $app-ink;
}

.asearch__ph {
  color: $app-ink-subtle;
}

.asearch__clear {
  width: 40rpx;
  height: 40rpx;
  border-radius: 50%;
  background: $app-surface-2;
  color: $app-ink-muted;
  display: flex;
  align-items: center;
  justify-content: center;
}

.pick {
  padding: 24rpx 28rpx;
  background: $app-surface;
  border-radius: $radius-lg;
  /* 用描边不用外投影：外投影画在盒子外面，会被 scroll-view 的边裁掉 */
  border: 3rpx solid $accent-ring;
}

.pick__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16rpx;
}

.pick__name {
  font-size: $text-lg;
  font-weight: $weight-bold;
  color: $app-ink;
}

.pick__cancel {
  flex-shrink: 0;
  font-size: $text-base;
  color: $app-ink-muted;
}

.pick__sub {
  padding-top: 6rpx;
  font-size: $text-sm;
  color: $app-ink-muted;
}

.pick__row {
  display: flex;
  align-items: center;
  gap: 16rpx;
  padding-top: 20rpx;
}

.pick__input {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 8rpx;
  height: 76rpx;
  padding: 0 20rpx;
  border-radius: $radius-sm;
  background: $app-surface-2;
}

.pick__input-field {
  flex: 1;
  min-width: 0;
  font-size: $text-lg;
  font-weight: $weight-heavy;
  color: $app-ink;
}

.pick__unit {
  font-size: $text-sm;
  color: $app-ink-muted;
}

.pick__btn {
  flex-shrink: 0;
  height: 76rpx;
  padding: 0 36rpx;
  border-radius: $radius-pill;
  background: $accent-bg;
  box-shadow: $accent-shadow;
  display: flex;
  align-items: center;
  font-size: $text-md;
  font-weight: $weight-bold;
  color: $app-surface;
  @include press(shrink);
}

.pick__btn--disabled {
  opacity: 0.5;
}

.pick__hint {
  display: block;
  padding-top: 12rpx;
  font-size: $text-sm;
  color: $app-ink-muted;
}

/* 「个 / g」切换（ADR 0063、0066）：挨着输入框，和 AI 识别草稿里的 g / ml 小分段同一个样子——
   选中＝深字 ＋ 灰蓝胶囊底（The Calm Selection Rule），不用黑底白字 */
.amt-seg {
  flex: none;
  @include seg-track-solid;
  padding: 4rpx;
}

.amt-seg__opt {
  @include press(dim);
  min-width: 40rpx;
  padding: 8rpx 18rpx;
  border-radius: $radius-pill;
  font-size: $text-sm;
  color: $app-ink-muted;
  text-align: center;
}

.amt-seg__opt--on {
  @include seg-item-on;
}

.foods {
  max-height: 540rpx;
  overflow-y: auto;
  margin-top: 16rpx;
  padding: 0 24rpx;
  background: $app-surface;
  border-radius: $radius-lg;
}



.snack-suggestion__label {
  display: block;
  font-size: $text-sm;
  font-weight: $weight-bold;
  color: $app-ink-2;
}

.foods__row + .foods__row {
  border-top: 1rpx solid $app-line-soft;
}

.foods__empty {
  padding: 40rpx 0;
  text-align: center;
  font-size: $text-sm;
  color: $app-ink-muted;
}

/* ── 本餐条目 ── */
.list {
  margin-top: 28rpx;
  padding: 8rpx 28rpx;
  background: $app-surface;
  border-radius: $radius-lg;
}

.list__head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  padding: 20rpx 0 12rpx;
}

.list__title {
  font-size: $text-title;
  font-weight: $weight-bold;
  color: $app-ink;
}

.list__sum {
  font-size: $text-base;
  color: $app-ink;
}

.list__head--sel {
  align-items: center;
}

.selops {
  display: flex;
  gap: 12rpx;
}

.selops__btn {
  padding: 8rpx 20rpx;
  border-radius: $radius-pill;
  background: $app-surface-2;
  font-size: $text-sm;
  color: $app-ink-2;
  @include press(dim);
}

.selops__btn.is-off {
  opacity: 0.4;
  pointer-events: none;
}

.selops__btn--quiet {
  background: transparent;
  color: $app-ink-muted;
}

.list__tip {
  display: block;
  padding-bottom: 8rpx;
  font-size: $text-xs;
  color: $app-ink-muted;
}

.check {
  width: 40rpx;
  height: 40rpx;
  flex-shrink: 0;
  margin-right: 16rpx;
  box-sizing: border-box;
  border-radius: 50%;
  border: 2rpx solid $app-line-dash;
  background: $app-surface;
  display: flex;
  align-items: center;
  justify-content: center;
}

.check--on {
  background: $app-ink;
  border-color: $app-ink;
}

.list__empty {
  padding: 16rpx 0 24rpx;
  font-size: $text-sm;
  color: $app-ink-muted;
}

.irow {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 0 16rpx;
  padding: 20rpx 0;
  border-top: 1rpx solid $app-line-soft;
  @include press(dim);
}


.irow__name {
  font-size: $text-md;
  color: $app-ink;
}



.irow__edit {
  margin-left: auto;
  display: flex;
  align-items: center;
  gap: 10rpx;
}

.irow__edit-input {
  width: 140rpx;
  height: 64rpx;
  padding: 0 16rpx;
  box-sizing: border-box;
  border-radius: $radius-sm;
  background: $app-surface-2;
  text-align: right;
  font-size: $text-md;
  font-weight: $weight-bold;
  color: $app-ink;
}

.irow__edit .amt-seg {
  background: $app-surface-2;
}

/* 灰底轨道上，选中项换成白胶囊（否则和轨道同色看不出来） */
.irow__edit .amt-seg__opt--on {
  background: $app-surface;
}

.irow__row {
  flex: 1;
  min-width: 0;
  padding: 0;
}

/* 行自己已经变暗了，里面这一层别再暗一次 */
.irow__row:active {
  opacity: 1;
}

.irow__edit-hint {
  width: 100%;
  padding-top: 8rpx;
  text-align: right;
  font-size: $text-xs;
  color: $app-ink-muted;
}

.irow__edit-unit {
  font-size: $text-sm;
  color: $app-ink-muted;
}

.irow__ok {
  width: 64rpx;
  height: 64rpx;
  border-radius: 50%;
  background: $app-ink;
  color: $app-surface;
  display: flex;
  align-items: center;
  justify-content: center;
}

/* ── 存为组合 / 整份加入的撤销条 ── */
.savecombo {
  display: flex;
  justify-content: center;
  padding-top: 24rpx;
}

.savecombo__btn {
  display: flex;
  align-items: center;
  gap: 8rpx;
  padding: 14rpx 28rpx;
  border-radius: $radius-pill;
  background: $app-surface-2;
  font-size: $text-base;
  color: $app-ink-2;
  @include press(dim);
}

/* 撤销条：深底白字，像一条 toast 钉在弹层底部 */
.undo {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 16rpx;
  padding: 20rpx 32rpx;
  border-radius: $radius-pill;
  background: $app-ink;
}

.undo__text {
  font-size: $text-base;
  color: $app-surface;
}

.undo__btn {
  font-size: $text-base;
  font-weight: $weight-bold;
  color: $accent-soft;
}
</style>
