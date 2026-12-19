<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Menu } from '@lucide/vue'
import { api, setToken } from '@/api'
import Brand from '@/components/Brand.vue'
import Navigation from '@/components/Navigation.vue'

const route = useRoute()
const router = useRouter()
const username = ref('')
const collapsed = ref(false)
const open = ref(false)
const main = ref<HTMLElement>()

watch(() => route.path, () => {
  open.value = false
  main.value?.focus({ preventScroll: true })
}, { flush: 'post' })

onMounted(async () => {
  try {
    username.value = (await api.get<{ username: string }>('/admin/me')).username
  } catch {
    // 不是管理员或已过期：api 层会送回登录页
  }
})

function logout() {
  setToken('')
  void router.replace({ name: 'login' })
}
</script>

<template>
  <div class="shell" :class="{ 'shell--compact': collapsed }">
    <button class="skip" @click="main?.focus()">跳到正文</button>
    <aside class="shell__aside">
      <Navigation :username="username" :collapsed="collapsed" @toggle="collapsed = !collapsed" @logout="logout" />
    </aside>
    <header class="shell__mobile">
      <Brand />
      <button class="icon-button" aria-label="打开导航" :aria-expanded="open" @click="open = true"><Menu /></button>
    </header>
    <el-drawer v-model="open" class="nav-drawer" direction="ltr" size="min(288px, 90vw)"
      title="管理端导航" :with-header="false" destroy-on-close>
      <Navigation mobile :username="username" @close="open = false" @logout="logout" />
    </el-drawer>
    <main ref="main" tabindex="-1">
      <router-view :key="route.name === 'food-edit' ? route.path : undefined" />
    </main>
  </div>
</template>

<style lang="scss">
@use '@/app' as *;

.shell {
  display: grid;
  grid-template-columns: 224px minmax(0, 1fr);
  min-height: 100vh;

  &--compact { grid-template-columns: 80px minmax(0, 1fr); }
  main { min-width: 0; outline: 0; }
}

.shell__aside {
  position: sticky;
  top: 0;
  height: 100vh;
  height: 100dvh;
  background: $glass-bg-strong;
  border-right: 1px solid $glass-edge;
}

.skip {
  position: fixed;
  top: admin-space(3);
  left: admin-space(3);
  z-index: 10;
  transform: translateY(-160%);
  background: $app-surface;
  border-radius: px($radius-xs);
  padding: admin-space(2);
  &:focus { transform: none; }
}

.shell__mobile { display: none; }

.nav-drawer.el-drawer .el-drawer__body { padding: 0; }

@media (max-width: 1100px) {
  .shell:not(.shell--compact) { grid-template-columns: 196px minmax(0, 1fr); }
}

@media (max-width: 900px) {
  .shell, .shell:not(.shell--compact) { display: block; }
  .shell__aside { display: none; }
  .shell__mobile {
    position: sticky;
    z-index: 10;
    top: 0;
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding: admin-space(2) admin-space(4);
    border-bottom: 1px solid $glass-edge;
    @include glass($glass-bg-strong);

    img { width: 32px; height: 32px; }
    .brand__name { font-size: px($text-xl); }
  }
}

.avatar {
  width: 36px;
  height: 36px;
  display: inline-grid;
  place-items: center;
  flex: none;
  border-radius: px($radius-pill);
  background: $admin-selection;
  color: $meal-count-fg;
  font: $weight-heavy px($text-lg) $font-num;
}
</style>
