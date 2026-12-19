export const metrics = { pv: '浏览量 PV', uv: '访客 UV', active: '活跃用户', added: '新增用户' }
export type Metric = keyof typeof metrics
export type Day = { day: string } & Record<Metric, number>
export interface Item { label: string; total: number }
export interface Report {
  measured: string; firstEvent?: string | null; accounts: number; online: number
  visitors: number; ips: number; active: number; newcomers: number; trend: Day[]
  pages: Item[]; sources: Item[]; regions: Item[]; zones: Item[]; devices: Item[]; features: Item[]
  retention: { offset: number; eligible: number; returned: number }[]
  dropped: number
}

const number = new Intl.NumberFormat('zh-CN')
export const count = (value: number | null) => value === null ? '—' : number.format(value)

// 注册数来自账号表，早于访问采集也有值。其余指标只有采集期内的 0 才表示没有访问。
export function valueOf(day: Day, metric: Metric, firstEvent: Report['firstEvent']) {
  return metric === 'added' || (firstEvent && day.day >= firstEvent.slice(0, 10)) ? day[metric] : null
}

// 纵轴从零起，保留整数刻度，小样本不产生半个用户。
export function chartScale(peak: number) {
  const raw = Math.max(1, peak / 4)
  const unit = 10 ** Math.floor(Math.log10(raw))
  const step = Math.ceil([1, 2, 2.5, 3, 4, 5, 6, 8, 10].find(n => n * unit >= raw)! * unit)
  const intervals = Math.max(1, Math.ceil(peak / step))
  return { top: intervals * step, ticks: Array.from({ length: intervals + 1 }, (_, i) => i * step) }
}
