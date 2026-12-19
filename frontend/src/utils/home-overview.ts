import type { BodyWeightPoint } from '@/api/body'

const STYLE_KEY = 'fitapp_home_style'
export const HOME_STYLES = [
  { key: 'overview', label: '数据概览（默认）', desc: '本周训练分布、体重趋势和个人纪录（PR）' },
  { key: 'classic', label: '经典简洁', desc: '保留本周和本月训练次数，隐藏 PR 标记' }
] as const
export type HomeStyle = typeof HOME_STYLES[number]['key']

export function getHomeStyle(): HomeStyle {
  try {
    return uni.getStorageSync(STYLE_KEY) === 'classic' ? 'classic' : 'overview'
  } catch {
    return 'overview'
  }
}

export function setHomeStyle(style: HomeStyle) {
  uni.setStorageSync(STYLE_KEY, style)
}

// 输入都是本地日历日期。用 UTC 做日期加减，避免夏令时使相邻两天差出一小时。
const DAY = 86400000
export function weekDates(today: string) {
  const date = new Date(today)
  const monday = date.getTime() - ((date.getUTCDay() + 6) % 7) * DAY
  return Array.from('一二三四五六日', (label, i) => ({
    label, date: new Date(monday + i * DAY).toISOString().slice(0, 10)
  }))
}

export function weightTrend(series: BodyWeightPoint[], today: string) {
  const start = Date.parse(today) - 13 * DAY
  const points = series
    .filter(p => p.date <= today && Date.parse(p.date) >= start)
    .map(p => ({ day: (Date.parse(p.date) - start) / DAY, kg: Number(p.weight) }))
    .sort((a, b) => a.day - b.day)
  const previous = points.filter(p => p.day < 7)
  const recent = points.filter(p => p.day >= 7)
  const mean = (group: typeof points) => group.reduce((sum, p) => sum + p.kg, 0) / group.length
  const diff = previous.length && recent.length ? mean(recent) - mean(previous) : null
  if (points.length < 2) return { diff, line: '', area: '' }
  const low = Math.min(...points.map(p => p.kg))
  const range = Math.max(...points.map(p => p.kg)) - low
  // 横轴保留缺测日的间距，纵轴上下各留 3 个单位给描边。
  const coords = points.map(p => [p.day * 10, range ? 23 - 20 * (p.kg - low) / range : 13])
  const line = 'M' + coords.map(p => p.join(' ')).join(' L')
  return { diff, line, area: line + ` L${coords[coords.length - 1][0]} 26 H${coords[0][0]} Z` }
}
