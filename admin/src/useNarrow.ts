import { onUnmounted, ref } from 'vue'

// 只在组件本身需要切换模式时使用。普通排版留给 CSS。
export function useNarrow() {
  const query = window.matchMedia('(max-width: 760px)')
  const narrow = ref(query.matches)
  function update() { narrow.value = query.matches }
  query.addEventListener('change', update)
  onUnmounted(() => query.removeEventListener('change', update))
  return narrow
}
