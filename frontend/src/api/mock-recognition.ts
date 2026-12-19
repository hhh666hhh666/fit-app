import type { FoodDraft, MealDraft, RecognitionTurn } from './nutrition'

/** 仅供开发环境演练识别、追问和取消。名称保留标记，避免把样例当成真实估算。 */
export async function mockRecognition(path: string, form: FormData, signal: AbortSignal): Promise<MealDraft | FoodDraft> {
  await new Promise<void>((resolve, reject) => {
    if (signal.aborted) return reject(signal.reason)
    const cancel = () => {
      clearTimeout(timer)
      reject(signal.reason)
    }
    const timer = setTimeout(() => {
      signal.removeEventListener('abort', cancel)
      resolve()
    }, 3200)
    signal.addEventListener('abort', cancel, { once: true })
  })
  if (path === '/food-recognition') {
    return {
      draft: { name: '【模拟】纯牛奶', unit: 'ml', kcal: 65, protein: 3.3, fat: 3.6, carb: 4.8, sodium: 54 },
      uncertain: [], missing: []
    }
  }
  const history: RecognitionTurn[] = JSON.parse(String(form.get('history') || '[]'))
  const round = 1 + history.filter(turn => turn.role === 'assistant').length
  const amount = String(form.get('reply') || '').match(/(\d{1,4})\s*(?:克|g|$)/i)
  const result = {
    name: '【模拟】鸡肉饭', kind: 'photo', unit: 'g', grams: Number(amount?.[1]) || (round === 1 ? 300 : 250),
    kcal: 165, protein: 8, fat: 5, carb: 22, sodium: 210, round
  } as const
  return {
    ...result, uncertain: [], missing: [], output: JSON.stringify(result),
    questions: round === 1 ? ['这是本地模拟结果。回复“180克”可以测试重新估算。'] : []
  }
}
