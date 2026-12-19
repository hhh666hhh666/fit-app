<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus'
import { ArrowLeft, ImagePlus, Save } from '@lucide/vue'
import { api } from '@/api'
import { timeText, type FoodDetail } from '@/types'
import { MAIN_FIELDS, OPTIONAL_GROUPS } from '@shared/food-fields'

// 新建 / 编辑预置食物（ADR 0048）：能量、蛋白质、脂肪、碳水、单位、分类必填，钠可以不填；
// 其余字段按七类分组折叠。字段清单和 App 共用 frontend/src/utils/food-fields.ts。
// 别名（ADR 0056）一个输入框，顿号、逗号或空格分隔；食物图片（ADR 0057）在已保存的预置上才能设，
// 选图后服务端居中截成方图（管理端没有裁剪框，要换取景就先在本机裁好再传）。

const route = useRoute()
const router = useRouter()
const id = computed(() => (route.params.id ? Number(route.params.id) : null))
const isNew = computed(() => id.value == null)

const REQUIRED = ['kcal', 'protein', 'fat', 'carb']
const NUM_KEYS = [...MAIN_FIELDS.map((f) => f.key), ...OPTIONAL_GROUPS.flatMap((g) => g.fields.map((f) => f.key)), 'gi']

const formRef = ref<FormInstance>()
// eslint-disable-next-line @typescript-eslint/no-explicit-any -- 表单字段由字段表动态生成
const form = reactive<Record<string, any>>({ name: '', aliases: '', unit: 'g', category: '', portionLabel: '', portionGrams: null, cookState: '' })
for (const k of NUM_KEYS) form[k] = null
const archived = ref(false)
const updatedAt = ref<string | undefined>()
const loading = ref(false)
const saving = ref(false)
const categories = ref<string[]>([])
const nameTaken = ref(false)
const openGroups = ref<string[]>([])

const rules: FormRules = {
  name: [{ required: true, whitespace: true, message: '名称不能为空', trigger: 'blur' }],
  category: [{ required: true, message: '分类不能为空', trigger: 'change' }],
  ...Object.fromEntries(REQUIRED.map((k) => [k, [{ required: true, message: '必填', trigger: 'blur' }]]))
}

onMounted(async () => {
  void api.get<string[]>('/admin/foods/categories').then((c) => (categories.value = c)).catch(() => {})
  if (isNew.value) return
  loading.value = true
  try {
    const f = await api.get<FoodDetail>(`/admin/foods/${id.value}`)
    form.name = f.name
    form.aliases = (f.aliases ?? []).join('、')
    form.unit = f.unit || 'g'
    form.category = f.category ?? ''
    form.portionLabel = f.portionLabel ?? ''
    form.portionGrams = f.portionGrams ?? null
    form.cookState = f.cookState ?? ''
    for (const k of NUM_KEYS) form[k] = f[k] == null ? null : Number(f[k])
    archived.value = f.archived === true
    updatedAt.value = f.updatedAt
    void loadImage(f.imageKey ?? null)
    // 有值的分组默认展开
    openGroups.value = OPTIONAL_GROUPS.filter((g) => g.fields.some((fd) => form[fd.key] != null)).map((g) => g.title)
  } catch {
    // api 层已经提示
  } finally {
    loading.value = false
  }
})

/** 同名只提示，不拦截：国标数据本身就有重名条目。 */
async function checkName() {
  const n = String(form.name ?? '').trim()
  if (!n) {
    nameTaken.value = false
    return
  }
  try {
    nameTaken.value = await api.get<boolean>('/admin/foods/name-taken', { name: n, excludeId: id.value })
  } catch {
    nameTaken.value = false
  }
}

// ── 食物图片：对所有人生效 ──

const imageUrl = ref<string | null>(null)
const imageKey = ref<string | null>(null)
const imageBusy = ref(false)
const fileInput = ref<HTMLInputElement>()

async function loadImage(key: string | null) {
  if (imageUrl.value) URL.revokeObjectURL(imageUrl.value)
  imageUrl.value = null
  imageKey.value = key
  if (!key || id.value == null) return
  imageUrl.value = await api.blobUrl(`/admin/foods/${id.value}/image?v=${key}`)
}

onBeforeUnmount(() => {
  if (imageUrl.value) URL.revokeObjectURL(imageUrl.value)
})

async function onFile(e: Event) {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file || id.value == null) return
  if (!['image/jpeg', 'image/png'].includes(file.type)) {
    ElMessage.error('只支持 JPEG/PNG 图片')
    return
  }
  imageBusy.value = true
  try {
    const fd = new FormData()
    fd.append('file', file)
    const f = await api.postForm<FoodDetail>(`/admin/foods/${id.value}/image`, fd)
    await loadImage(f.imageKey ?? null)
    ElMessage.success('图片已更新')
  } catch {
    // api 层已经提示
  } finally {
    imageBusy.value = false
  }
}

async function removeImage() {
  if (id.value == null) return
  try {
    await ElMessageBox.confirm('旧图会直接删除，所有人都看不到这张图了。', '去掉图片？', {
      confirmButtonText: '去掉',
      cancelButtonText: '取消',
      type: 'warning'
    })
  } catch {
    return
  }
  imageBusy.value = true
  try {
    await api.del(`/admin/foods/${id.value}/image`)
    await loadImage(null)
    ElMessage.success('已去掉图片')
  } catch {
    // api 层已经提示
  } finally {
    imageBusy.value = false
  }
}

function payload() {
  const body: Record<string, unknown> = {
    name: String(form.name ?? '').trim(),
    // 别名按分隔符拆开交给服务端规整（去重、去掉和名字一样的、上限 10 个各 16 字）
    aliases: String(form.aliases ?? '')
      .split(/[、，,；;/|\s]+/)
      .map((a) => a.trim())
      .filter(Boolean),
    unit: form.unit,
    category: String(form.category ?? '').trim()
  }
  for (const k of NUM_KEYS) body[k] = form[k] === '' || form[k] == null ? null : Number(form[k])
  const label = String(form.portionLabel ?? '').trim()
  const grams = form.portionGrams == null || form.portionGrams === '' ? null : Number(form.portionGrams)
  // 常用份成对：只填了一半就当没填
  body.portionLabel = label && grams != null ? label : null
  body.portionGrams = label && grams != null ? grams : null
  // 生重／熟重（ADR 0063）：空＝不标（也是取消标记的办法）
  body.cookState = form.cookState === 'raw' || form.cookState === 'cooked' ? form.cookState : null
  return body
}

async function save() {
  const ok = await formRef.value?.validate().catch(() => false)
  if (!ok) return
  saving.value = true
  try {
    if (isNew.value) {
      await api.post<FoodDetail>('/admin/foods', payload())
      ElMessage.success('已新增')
    } else {
      await api.put<FoodDetail>(`/admin/foods/${id.value}`, payload())
      ElMessage.success('已保存')
    }
    void router.push({ name: 'foods' })
  } catch {
    // api 层已经提示
  } finally {
    saving.value = false
  }
}

async function toggleArchived() {
  if (id.value == null) return
  const next = !archived.value
  const verb = next ? '下架' : '重新上架'
  try {
    await ElMessageBox.confirm(
      next
        ? '没用过它的人再也搜不到；用过的人仍能看到，带「已下架」标签，可以自己删掉。已有记录和组合不受影响。'
        : '所有人都能再看到它，用户之前对它的删除会作废。',
      `${verb}「${form.name}」？`,
      { confirmButtonText: verb, cancelButtonText: '取消', type: next ? 'warning' : 'info' }
    )
  } catch {
    return
  }
  try {
    await api.post(`/admin/foods/${next ? 'archive' : 'unarchive'}`, { ids: [id.value] })
    archived.value = next
    ElMessage.success(`已${verb}`)
  } catch {
    // api 层已经提示
  }
}

const unitText = computed(() => (form.unit === 'ml' ? '100ml' : '100g'))
</script>

<template>
  <section class="page">
    <div class="page__head">
      <div>
        <h1 class="page__title">
          {{ isNew ? '新增预置食物' : '编辑预置食物' }}
          <el-tag v-if="archived" type="info">已下架</el-tag>
        </h1>
        <p v-if="!isNew" class="page__hint">
          最近更新 {{ timeText(updatedAt) }}。保存后所有人的组合按新数据重算，过去的饮食记录不变。
        </p>
      </div>
      <div class="actions">
        <el-button @click="router.push({ name: 'foods' })"><ArrowLeft />返回列表</el-button>
        <el-button v-if="!isNew" :disabled="loading" @click="toggleArchived">{{ archived ? '重新上架' : '下架' }}</el-button>
        <el-button type="primary" :loading="saving" :disabled="loading" @click="save">
          <Save v-if="!saving" />保存
        </el-button>
      </div>
    </div>

    <el-form ref="formRef" v-loading="loading" :model="form" :rules="rules" label-position="top"
      class="food-form" scroll-to-error @submit.prevent>
      <section class="card">
        <div class="card__head"><h2 class="card__title">基本信息</h2></div>
        <el-form-item label="名称" prop="name">
          <el-input v-model="form.name" maxlength="64" show-word-limit @blur="checkName" />
          <p class="form__tip">名称末尾的 * 表示营养数据由外部补全，可信度较低，App 会注明。</p>
          <p v-if="nameTaken" class="form__tip form__warn">已有同名的预置食物，请确认没有重复录入。</p>
        </el-form-item>
        <el-form-item label="别名">
          <el-input v-model="form.aliases" maxlength="200" placeholder="例如肥肠、大肠头" />
          <p class="form__tip">用顿号、逗号或空格分隔，最多 10 个，每个不超过 16 字。搜索与名称同等匹配，名称方括号内的叫法无需重复填写。</p>
        </el-form-item>
        <el-form-item label="分类" prop="category">
          <el-select v-model="form.category" filterable allow-create default-first-option placeholder="选择已有分类，或输入新分类">
            <el-option v-for="c in categories" :key="c" :label="c" :value="c" />
          </el-select>
        </el-form-item>

        <div class="food-form__options">
          <el-form-item label="单位" prop="unit">
            <el-radio-group v-model="form.unit">
              <el-radio-button value="g">每 100 g</el-radio-button>
              <el-radio-button value="ml">每 100 ml</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item label="营养数据的称重状态">
            <el-radio-group v-model="form.cookState">
              <el-radio-button value="">不标</el-radio-button>
              <el-radio-button value="raw">生重</el-radio-button>
              <el-radio-button value="cooked">熟重</el-radio-button>
            </el-radio-group>
          </el-form-item>
        </div>
        <el-form-item label="食物图片">
          <p v-if="isNew" class="form__tip">保存后可上传图片。</p>
          <div v-else class="pic">
            <img v-if="imageUrl" :src="imageUrl" class="pic__img" alt="食物图片" width="84" height="84" />
            <div v-else class="pic__img pic__img--empty"><ImagePlus /></div>
            <div>
              <input ref="fileInput" type="file" accept="image/jpeg,image/png" hidden @change="onFile" />
              <div class="actions">
                <el-button :loading="imageBusy" @click="fileInput?.click()">{{ imageKey ? '换一张' : '上传图片' }}</el-button>
                <el-button v-if="imageKey" :disabled="imageBusy" type="danger" plain @click="removeImage">去掉</el-button>
              </div>
              <p class="form__tip">JPEG 或 PNG 将居中裁成方图。上传后立即对所有人生效，不占用用户照片空间。</p>
            </div>
          </div>
        </el-form-item>
      </section>

      <section class="card">
        <div class="card__head">
          <h2 class="card__title">主要营养</h2>
          <span class="page__hint">每 {{ unitText }}</span>
        </div>
        <div class="field-grid">
          <el-form-item v-for="f in MAIN_FIELDS" :key="f.key" :label="f.label" :prop="f.key">
            <el-input-number v-model="form[f.key]" :min="0" :precision="2" :controls="false" />
            <p v-if="f.key === 'sodium'" class="form__tip">没有实测值可留空</p>
          </el-form-item>
          <el-form-item label="升糖指数 GI">
            <el-input-number v-model="form.gi" :min="0" :precision="1" :controls="false" />
            <p class="form__tip">选填，葡萄糖为 100</p>
          </el-form-item>
        </div>
        <div class="card__head food-form__portion">
          <h2 class="card__title">常用份</h2>
          <span class="page__hint">选填，单位和用量一起填写</span>
        </div>
        <div class="field-grid">
          <el-form-item label="份量单位">
            <el-input v-model="form.portionLabel" maxlength="4" placeholder="例如个、杯" />
          </el-form-item>
          <el-form-item :label="form.unit === 'ml' ? '每份容量（ml）' : '每份重量（g）'">
            <el-input-number v-model="form.portionGrams" :min="0" :precision="2" :controls="false" />
          </el-form-item>
        </div>
      </section>

      <section class="card food-form__more">
        <div class="card__head">
          <h2 class="card__title">其余营养</h2><span class="page__hint">选填 · 每 {{ unitText }}</span>
        </div>
        <el-collapse v-model="openGroups">
          <el-collapse-item v-for="g in OPTIONAL_GROUPS" :key="g.title" :name="g.title" :title="g.title">
            <div class="field-grid">
              <el-form-item v-for="f in g.fields" :key="f.key" :label="f.label">
                <el-input-number v-model="form[f.key]" :min="0" :precision="2" :controls="false" />
              </el-form-item>
            </div>
          </el-collapse-item>
        </el-collapse>
      </section>
    </el-form>
  </section>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.food-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: admin-space(5);
  container-type: inline-size;

  :deep(.el-input-number) { width: 100%; }
  :deep(.el-input-number .el-input__inner) { text-align: right; font-family: $font-num; }
  :deep(.el-form-item) { margin-bottom: admin-space(5); }
  :deep(.el-collapse) {
    --el-collapse-header-bg-color: transparent;
    --el-collapse-content-bg-color: transparent;
  }
}

.food-form__options {
  display: flex;
  flex-wrap: wrap;
  gap: 0 admin-space(5);
}

.food-form__portion {
  border-top: 1px solid $app-line;
  margin-top: admin-space(2);
  padding-top: admin-space(5);
}

.field-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 0 admin-space(4);
}

.food-form__more {
  grid-column: 1 / -1;
  .field-grid {
    grid-template-columns: repeat(auto-fill, minmax(min(100%, 194px), 1fr));
    padding-top: admin-space(3);
  }
}

.form__tip {
  width: 100%;
  margin-top: admin-space(1);
  font-size: px($text-sm);
  line-height: 1.65;
  color: $admin-muted;
}

.form__warn { color: $admin-warning; }

.pic {
  display: flex;
  align-items: center;
  gap: admin-space(4);
}

.pic__img {
  width: 84px;
  height: 84px;
  flex: none;
  border-radius: px($radius-md);
  object-fit: cover;
}

.pic__img--empty {
  display: grid;
  place-items: center;
  background: $app-canvas;
  font-size: px($text-xl);
  color: $admin-muted;
}

@container (max-width: 922px) {
  .food-form > .card { grid-column: 1 / -1; }
}

@container (max-width: 480px) {
  .pic { flex-wrap: wrap; }
  .field-grid { gap: 0 admin-space(2); }
}
</style>
