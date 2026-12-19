<script setup lang="ts">
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, Eye, EyeOff, LockKeyhole, UserRound } from '@lucide/vue'
import { api, ApiError, setToken } from '@/api'
import Brand from '@/components/Brand.vue'
import LoginBackdrop from '@/components/LoginBackdrop.vue'
import { useNarrow } from '@/useNarrow'

// 复用 App 登录。只有 /admin/me 确认管理员身份后才进入管理端（ADR 0048）。
const router = useRouter()
const narrow = useNarrow()
const form = reactive({ username: '', password: '' })
const busy = ref(false)
const visible = ref(false)
const message = ref('')

async function submit() {
  if (busy.value) return
  if (!form.username.trim() || !form.password) {
    message.value = '请输入用户名和密码'
    return
  }
  busy.value = true
  message.value = ''
  try {
    const { token } = await api.post<{ token: string }>('/auth/login', {
      username: form.username.trim(),
      password: form.password
    })
    setToken(token)
    try {
      await api.get('/admin/me')
    } catch (e) {
      setToken('')
      throw e
    }
    await router.replace({ name: 'overview' })
  } catch (e) {
    // 登录页的 401、403 不经过 api 层的全局提示。
    if (e instanceof ApiError && e.code === 403) message.value = '这个账号没有管理权限'
    if (e instanceof ApiError && e.code === 401) message.value = '登录失败，请检查用户名和密码'
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <main class="login">
    <LoginBackdrop />
    <section class="login__panel" aria-labelledby="login-title">
      <h1 id="login-title"><Brand /></h1>
      <p>请使用有管理权限的 App 账号登录</p>
      <el-form label-position="top" size="large" @submit.prevent="submit" @input="message = ''">
        <el-form-item label="用户名" for="username">
          <el-input id="username" v-model="form.username" name="username" autocomplete="username"
            :autofocus="!narrow" autocapitalize="none" :spellcheck="false" placeholder="输入用户名">
            <template #prefix><UserRound /></template>
          </el-input>
        </el-form-item>
        <el-form-item label="密码" for="password">
          <el-input id="password" v-model="form.password" name="password" :type="visible ? 'text' : 'password'"
            autocomplete="current-password" placeholder="输入密码">
            <template #prefix><LockKeyhole /></template>
            <template #suffix>
              <button class="icon-button" type="button" :aria-label="visible ? '隐藏密码' : '显示密码'"
                @click="visible = !visible">
                <EyeOff v-if="visible" /><Eye v-else />
              </button>
            </template>
          </el-input>
        </el-form-item>
        <div v-if="message" class="login__error" role="alert">{{ message }}</div>
        <el-button type="primary" native-type="submit" :loading="busy">
          {{ busy ? '正在登录…' : '登录' }} <ArrowRight v-if="!busy" />
        </el-button>
      </el-form>
    </section>
  </main>
</template>

<style scoped lang="scss">
@use '@/app' as *;

.login {
  position: relative;
  isolation: isolate;
  display: flex;
  justify-content: flex-end;
  align-items: center;
  min-height: 100vh;
  min-height: 100svh;
  padding: admin-space(8) $admin-login-inset;
  @include admin-login-sky;
}

.login__panel {
  width: min(420px, 100%);
  padding: admin-space(11) admin-space(10);
  border: 1px solid $glass-edge;
  border-radius: px($radius-xl);
  box-shadow: $admin-float-shadow;
  @include glass($admin-panel);

  h1 {
    display: flex;
    :deep(.brand) { gap: admin-space(3); }
    :deep(img) { width: 48px; height: 48px; }
    :deep(.brand__name) { font-size: px($text-3xl); }
    :deep(.brand__role) { font-size: px($text-xl); color: $admin-ink; }
  }

  p {
    margin: admin-space(4) 0 admin-space(8);
    color: $admin-secondary;
  }

  :deep(.el-input__wrapper) {
    height: 48px;
    border-radius: px($radius-md);
    padding-inline: admin-space(4);
    background: $glass-edge;
    &:not(.is-focus) { box-shadow: inset 0 0 0 1px $app-line; }
  }

  :deep(.el-input__inner) { font-size: px($text-title); color: $admin-ink; }
  :deep(.el-form-item__label) { font-size: px($text-md); }
  .el-form-item { margin-bottom: admin-space(5); }
  .icon-button { margin-right: admin-space(-2); }
  .el-button {
    width: 100%;
    height: 48px;
    margin-top: admin-space(3);
    font-size: px($text-lg);
  }
}

.login__error {
  color: $app-danger;
  font-weight: $weight-bold;
}

@media (max-width: 1000px) {
  .login { padding-inline: $admin-login-inset-compact; }
}

@media (max-width: 760px) {
  .login {
    justify-content: center;
    padding: admin-space(5);
  }
  .login__panel {
    padding: admin-space(8) admin-space(6);
  }
}
</style>
