export function rsiBand(value: number) {
  if (value <= 30) return { tone: 'low', label: 'Oversold' }
  if (value >= 70) return { tone: 'high', label: 'Overbought' }
  if (value <= 40) return { tone: 'near-low', label: 'Near oversold' }
  if (value >= 60) return { tone: 'near-high', label: 'Near overbought' }
  return { tone: 'neutral', label: 'Neutral' }
}

const decimal = new Intl.NumberFormat('en', { maximumFractionDigits: 4 })
const fixed2 = new Intl.NumberFormat('en', { minimumFractionDigits: 2, maximumFractionDigits: 2 })
const dateTime = new Intl.DateTimeFormat('en-GB', {
  timeZone: 'UTC', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit',
})

export const fmt = (value: number | null | undefined) => value == null ? '—' : decimal.format(value)
export const pct = (value: number | null | undefined) => value == null ? '—' : `${value > 0 ? '+' : ''}${value.toFixed(2)}%`
export const money = (value: number | null | undefined, currency = '€') => {
  if (value == null) return '—'
  const sign = value > 0 ? '+' : value < 0 ? '-' : ''
  return `${sign}${currency}${fixed2.format(Math.abs(value))}`
}
export const utc = (value: string | Date | null | undefined) => value ? dateTime.format(new Date(value)) : '—'
export const words = (value: string) => value.replaceAll('_', ' ')

export function sortedTimeframes(configs: string[]) {
  const minutes = (value: string) => Number.parseFloat(value) *
    ({ m: 1, h: 60, d: 1440, w: 10080 }[value.slice(-1)] ?? 1)
  return [...new Set(configs.flatMap(config => config.split(',').map(tf => tf.trim()).filter(Boolean)))]
    .sort((a, b) => minutes(a) - minutes(b))
}

type RsiExtreme = { timeframe: string; value: number; tone: 'low' | 'high'; label: string }

export function actionableRsi(readings: Record<string, { rsi?: number }>) {
  const extremes: Partial<Record<RsiExtreme['tone'], RsiExtreme>> = {}
  for (const timeframe of sortedTimeframes(Object.keys(readings))) {
    const value = readings[timeframe].rsi
    if (value == null) continue
    const { tone, label } = rsiBand(value)
    if (tone !== 'low' && tone !== 'high') continue
    const previous = extremes[tone]
    if (!previous || (tone === 'low' ? value < previous.value : value > previous.value)) {
      extremes[tone] = { timeframe, value, tone, label }
    }
  }
  return [extremes.low, extremes.high].filter(reading => reading !== undefined)
}
