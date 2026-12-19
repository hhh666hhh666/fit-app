<script setup lang="ts">
import { useRoute } from 'vue-router'
import {
  ChartNoAxesCombined, Database, Dumbbell, LayoutDashboard, LogOut, PanelLeftClose,
  PanelLeftOpen, Salad, ScrollText, ShieldCheck, UsersRound, X
} from '@lucide/vue'
import Brand from './Brand.vue'

defineProps<{ username: string; collapsed?: boolean; mobile?: boolean }>()
defineEmits<{ close: []; toggle: []; logout: [] }>()
const route = useRoute()
const groups = [
  { title: '数据', links: [
    { path: '/overview', label: '数据概览', icon: LayoutDashboard },
    { path: '/analytics', label: '数据分析', icon: ChartNoAxesCombined }
  ] },
  { title: '内容与用户', links: [
    { path: '/foods', label: '预置食物', icon: Salad },
    { path: '/exercises', label: '预置动作', icon: Dumbbell },
    { path: '/users', label: '用户', icon: UsersRound }
  ] },
  { title: '系统', links: [
    { path: '/logs', label: '日志中心', icon: ScrollText },
    { path: '/security', label: '安全中心', icon: ShieldCheck },
    { path: '/space', label: '数据空间', icon: Database }
  ] }
]
</script>

<template>
  <div class="rail" :class="{ 'rail--collapsed': collapsed }">
    <div class="rail__top">
      <router-link to="/overview" aria-label="fit-app 管理端首页" @click="$emit('close')"><Brand /></router-link>
      <button v-if="mobile" class="icon-button" aria-label="关闭导航" @click="$emit('close')"><X /></button>
    </div>
    <nav class="rail__menu" aria-label="管理端">
      <div v-for="group in groups" :key="group.title" class="rail__group">
        <div v-if="!collapsed" class="rail__label">{{ group.title }}</div>
        <router-link v-for="link in group.links" :key="link.path" :to="link.path" class="rail__link"
          :aria-current="route.path.startsWith(link.path) ? 'page' : undefined"
          :aria-label="link.label" :title="collapsed ? link.label : undefined" @click="$emit('close')">
          <component :is="link.icon" />
          <span v-if="!collapsed">{{ link.label }}</span>
        </router-link>
      </div>
    </nav>

    <button v-if="!mobile" class="rail__link rail__toggle" :aria-expanded="!collapsed"
      :aria-label="collapsed ? '展开侧栏' : '收起侧栏'" :title="collapsed ? '展开侧栏' : undefined" @click="$emit('toggle')">
      <PanelLeftOpen v-if="collapsed" />
      <template v-else><PanelLeftClose />收起侧栏</template>
    </button>
    <div class="rail__account">
      <template v-if="!collapsed">
        <span class="avatar" aria-hidden="true">{{ Array.from(username)[0]?.toUpperCase() }}</span>
        <div class="rail__identity">
          <strong :title="username">{{ username }}</strong>
          <span>管理员</span>
        </div>
      </template>
      <button class="icon-button" aria-label="退出登录" :title="collapsed ? username + ' · 退出登录' : '退出登录'" @click="$emit('logout')">
        <LogOut />
      </button>
    </div>
  </div>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.rail {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding: admin-space(6) admin-space(4) admin-space(4);
  gap: admin-space(3);
  overflow-y: auto;
}

.rail__top, .rail__account {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-inline: admin-space(2);
}

.rail__top a {
  display: flex;
  border-radius: px($radius-sm);
}

.rail__menu {
  flex: 1 0 auto;
  padding-block: admin-space(5);
}

.rail__group + .rail__group {
  margin-top: admin-space(6);
}

.rail__label {
  font-size: px($text-sm);
  color: $admin-muted;
  margin: 0 admin-space(4) admin-space(2);
}

.rail__link {
  display: flex;
  align-items: center;
  gap: admin-space(3);
  padding-inline: admin-space(4);
  height: 44px;
  border-radius: px($radius-md);
  font-size: px($text-title);
  white-space: nowrap;
  color: $admin-secondary;
  @include press(fill);

  + .rail__link { margin-top: admin-space(1); }

  .lucide { width: 20px; height: 20px; }

  &:hover { background: $app-surface-2; }
  &[aria-current='page'] {
    background: $admin-selection;
    color: $admin-ink;
    font-weight: $weight-bold;
    .lucide { stroke-width: 2.2; }
  }
}

.rail__toggle {
  background: transparent;
  border: none;
  cursor: pointer;
  flex-shrink: 0;
  color: $admin-muted;
  font-size: px($text-base);
}

.rail__account {
  padding-top: admin-space(4);
  border-top: 1px solid $app-line;
  gap: admin-space(2.5);

  .icon-button {
    flex: none;
    color: $admin-muted;
    &:hover { color: $app-danger; }
  }
}

.rail__identity {
  flex: 1;
  min-width: 0;
  line-height: 1.4;
  strong {
    display: block;
    overflow: hidden;
    white-space: nowrap;
    text-overflow: ellipsis;
  }
  span {
    color: $admin-muted;
    font-size: px($text-sm);
  }
}

.rail--collapsed {
  .rail__link, .rail__account, .rail__top {
    justify-content: center;
    padding-inline: 0;
  }

  :deep(.brand__name), :deep(.brand__role) { display: none; }
  .rail__group + .rail__group {
    margin-top: admin-space(4);
    padding-top: admin-space(4);
    border-top: 1px solid $app-line;
  }
}

@media (max-height: 780px) {
  .rail { gap: admin-space(1); padding-block: admin-space(3); }
  .rail__menu { padding-block: admin-space(3); }
  .rail__group + .rail__group { margin-top: admin-space(3); }
  .rail__link { height: 40px; }
}

@media (min-width: 901px) and (max-width: 1100px) {
  .rail__top { padding-inline: 0; }
  :deep(.brand__name) { font-size: px($text-xl); }
}
</style>
