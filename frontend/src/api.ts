export interface Instrument {
  id: number
  symbol: string
  name: string
  source: string
  enabled: boolean
  timeframes: string
  autoExecuteEnabled: boolean
  trendBuyDipEnabled: boolean
  trendBuyDipNotify: boolean
  rsiSignalsEnabled: boolean
}

export interface RsiReading {
  rsi?: number
  status?: 'NO_DATA' | 'INSUFFICIENT_HISTORY'
  historySize?: number
  required?: number
}

export interface Snapshot {
  rsi: Record<string, RsiReading>
  lastCandleAt: string | null
  trend?: {
    state: 'STRONG_UPTREND' | 'STRONG_DOWNTREND' | 'NEUTRAL'
    timeframe: string
    emaPeriod: number
    ema: number | null
    adxPeriod: number
    adx: number | null
    adxThreshold: number | null
  }
}

export interface TradingStatus {
  killSwitchActive: boolean
  autoExecutionEnabled: boolean
}

export interface Position {
  id: number
  symbol: string
  signalType: string
  isLong: boolean
  entryTime: string
  entryPrice: number
  exitTime: string | null
  exitPrice: number | null
  slPrice: number
  tpPrice: number
  pnlPct: number | null
  igLinked: boolean
}

export interface Pnl {
  openPositions: number
  closedPositions: number
  overall?: { winRatePct: number; avgPnlPct: number; expectancyPct: number }
}

export interface Signal {
  id: number
  symbol: string
  instrumentName: string
  signalType: string
  currentPrice: number
  createdAt: string
}

export interface SignalGaps {
  periodDays: number
  bySymbol: Record<string, { trendSignalsFired: number; totalSuppressed: number; filters: Record<string, number> }>
}

export interface IgTradeHistorySummary {
  totalTrades: number
  wins: number
  losses: number
  breakeven: number
  winRatePct: number
  netPnl: number
  avgPnl: number
  bestTrade: number | null
  worstTrade: number | null
  currency: string
}

export interface IgInstrumentBreakdown {
  instrumentName: string
  epic: string | null
  trades: number
  wins: number
  losses: number
  winRatePct: number
  netPnl: number
  avgPnl: number
  currency: string
}

export interface IgTransaction {
  reference: string
  instrumentName: string
  epic: string | null
  direction: 'LONG' | 'SHORT' | 'UNKNOWN'
  openDateUtc: string | null
  closeDateUtc: string | null
  openLevel: number | null
  closeLevel: number | null
  size: number | null
  profitAndLoss: number
  currency: string
  period: string | null
  transactionType: string | null
}

export interface IgTradeHistory {
  enabled: boolean
  source: 'IG_LIVE' | 'DEMO' | 'DISABLED' | 'ERROR'
  message: string | null
  from: string
  to: string
  summary: IgTradeHistorySummary
  byInstrument: IgInstrumentBreakdown[]
  transactions: IgTransaction[]
}

export async function api<T>(path: string, method = 'GET', signal?: AbortSignal): Promise<T> {
  const timeout = AbortSignal.timeout(15_000)
  const response = await fetch(`/api${path}`, {
    method,
    credentials: 'same-origin',
    cache: 'no-store',
    headers: { Accept: 'application/json' },
    signal: signal ? AbortSignal.any([timeout, signal]) : timeout,
  })
  if (response.status === 401) throw new Error('Sign-in required. Reload the page to sign in again.')
  if (!response.ok) throw new Error(`Request failed (${response.status} ${response.statusText})`)
  if (!response.headers.get('content-type')?.includes('application/json')) {
    throw new Error('Expected JSON from the market-signals API')
  }
  return response.json() as Promise<T>
}

export async function loadMarket(signal: AbortSignal) {
  const [instruments, snapshots, { muted }] = await Promise.all([
    api<Instrument[]>('/instruments', 'GET', signal),
    api<Record<string, Snapshot>>('/signals/rsi-snapshot?includeTrend=true', 'GET', signal),
    api<{ muted: string[] }>('/signals/muted', 'GET', signal),
  ])
  return { instruments, snapshots, muted }
}

export async function loadControls(signal: AbortSignal) {
  const [trading, { noTradeMode }] = await Promise.all([
    api<TradingStatus>('/trading/status', 'GET', signal),
    api<{ noTradeMode: boolean }>('/signals/no-trade-mode', 'GET', signal),
  ])
  return { ...trading, noTradeMode }
}

export async function loadPositions(signal: AbortSignal) {
  const [rows, pnl] = await Promise.all([
    api<{ open: Position[]; closed: Position[] }>('/positions/recent', 'GET', signal),
    api<Pnl>('/positions/pnl-summary', 'GET', signal),
  ])
  return { ...rows, pnl }
}

export async function loadIgHistory(days: number, signal?: AbortSignal) {
  return api<IgTradeHistory>(`/trading/ig-history?days=${days}`, 'GET', signal)
}
