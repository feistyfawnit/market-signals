import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { createRoot } from 'react-dom/client'
import {
  api, loadControls, loadIgHistory, loadMarket, loadPositions,
  type IgTradeHistory, type RsiReading, type Signal, type SignalGaps,
} from './api'
import { actionableRsi, fmt, money, pct, rsiBand, sortedTimeframes, utc, words } from './format'
import { errorMessage, REFRESH_MS, useResource } from './useResource'
import './styles.css'

type Market = Awaited<ReturnType<typeof loadMarket>>
type Controls = Awaited<ReturnType<typeof loadControls>>
type Positions = Awaited<ReturnType<typeof loadPositions>>
type Feedback = { label: string; body?: unknown; error?: string }
type Command = (label: string, path: string, method?: string, refresh?: () => Promise<void>) => void

const tabs = [
  ['monitor', 'Monitor'],
  ['positions', 'Positions & IG History'],
  ['controls', 'Controls & Test Bench'],
] as const
type Tab = typeof tabs[number][0]

function tabFromHash(): Tab {
  const hash = window.location.hash
  if (hash === '#positions' || hash === '#ig-history') return 'positions'
  if (hash === '#controls' || hash === '#bench') return 'controls'
  return 'monitor'
}

function DashboardTabs({ active, select }: { active: Tab; select: (tab: Tab) => void }) {
  return <div className="dashboard-tabs" role="tablist" aria-label="Dashboard sections" onKeyDown={event => {
    const current = tabs.findIndex(([id]) => id === active)
    const next = event.key === 'ArrowRight' ? (current + 1) % tabs.length
      : event.key === 'ArrowLeft' ? (current + tabs.length - 1) % tabs.length
        : event.key === 'Home' ? 0 : event.key === 'End' ? tabs.length - 1 : -1
    if (next < 0) return
    event.preventDefault()
    const [id] = tabs[next]
    select(id)
    event.currentTarget.querySelector<HTMLButtonElement>(`#tab-${id}`)?.focus()
  }}>
    {tabs.map(([id, label]) => <button key={id} role="tab" id={`tab-${id}`}
      aria-selected={active === id} aria-controls={`panel-${id}`} tabIndex={active === id ? 0 : -1}
      onClick={() => select(id)}>{label}</button>)}
  </div>
}

function Chip({ children, tone = 'neutral' }: { children: ReactNode; tone?: string }) {
  return <span className={`chip ${tone}`}>{children}</span>
}

function Blank({ children }: { children: ReactNode }) {
  return <p className="blank">{children}</p>
}

function ErrorNote({ error }: { error?: string }) {
  return error ? <p className="error" role="alert">{error}</p> : null
}

function RsiCell({ reading }: { reading?: RsiReading }) {
  if (reading?.rsi == null) {
    return reading?.status === 'INSUFFICIENT_HISTORY'
      ? <span className="muted-text" title={`${reading.historySize}/${reading.required} candles`}>Warmup</span>
      : <span className="muted-text" title={reading ? 'No candle data' : 'Not available'}>—</span>
  }
  const band = rsiBand(reading.rsi)
  return <span title={band.label}><Chip tone={band.tone}>{reading.rsi.toFixed(2)}</Chip></span>
}

function ActionableStrip({ data, loading }: { data?: Market; loading: boolean }) {
  const instruments = data?.instruments.flatMap(({ enabled, symbol, name }) => {
    const readings = enabled ? actionableRsi(data.snapshots[symbol]?.rsi ?? {}) : []
    return readings.length ? [{ symbol, name, readings }] : []
  }) ?? []

  return <section className="panel actionable" aria-labelledby="actionable-heading">
    <div><h2 id="actionable-heading">Actionable now</h2><small>RSI thresholds only · Not trade signals</small></div>
    {instruments.length > 0
      ? <ul className="actionable-list" tabIndex={0} aria-label="Instruments at RSI thresholds">
        {instruments.map(({ symbol, name, readings }) => <li key={symbol}>
          <strong>{name}</strong>
          {readings.map(({ timeframe, value, tone, label }) => <Chip key={tone} tone={tone}>
            {label} · {timeframe} {value.toFixed(2)}
          </Chip>)}
        </li>)}
      </ul>
      : <p className="muted-text">{data ? 'No instruments at the RSI thresholds.'
        : loading ? 'Loading RSI readings…' : 'Current RSI readings unavailable.'}</p>}
  </section>
}

function MarketPanel({ data }: { data: Market }) {
  if (!data.instruments.length) return <Blank>No instruments configured.</Blank>
  const timeframes = sortedTimeframes(data.instruments.map(item => item.timeframes))

  return <div className="table-scroll" tabIndex={0} role="region" aria-label="Instrument monitor">
    <table>
      <thead><tr>
        <th scope="col">Instrument</th><th scope="col">Status / last candle</th>
        {timeframes.map(tf => <th scope="col" className="number" key={tf}>RSI {tf}</th>)}
        <th scope="col">Trend</th><th scope="col" className="number">EMA</th>
        <th scope="col" className="number">ADX</th>
      </tr></thead>
      <tbody>{data.instruments.map(instrument => {
        const { id, symbol, name, enabled, source } = instrument
        const snapshot = enabled ? data.snapshots[symbol] : undefined
        const trend = snapshot?.trend
        const muted = data.muted.includes(symbol)
        const hasRsi = Object.values(snapshot?.rsi ?? {}).some(item => item.rsi != null)
        const warming = Object.values(snapshot?.rsi ?? {}).some(item => item.status === 'INSUFFICIENT_HISTORY')
        const direction = trend?.state === 'STRONG_UPTREND' ? 'Uptrend'
          : trend?.state === 'STRONG_DOWNTREND' ? 'Downtrend' : 'Neutral'
        return <tr key={id}>
          <th scope="row">{name}<small>{symbol} · {source}</small></th>
          <td>
            <Chip tone={hasRsi ? 'low' : warming ? 'near-high' : 'neutral'}>
              {!enabled ? 'Disabled' : hasRsi ? 'Data available' : warming ? 'Warming up' : 'No data'}
            </Chip>
            {snapshot?.lastCandleAt && <small>{utc(snapshot.lastCandleAt)} UTC</small>}
            {muted && <small>Alerts muted</small>}
          </td>
          {timeframes.map(tf => <td className="number" key={tf}><RsiCell reading={snapshot?.rsi[tf]} /></td>)}
          <td>
            {trend && (hasRsi || trend.ema != null || trend.state !== 'NEUTRAL')
              ? <Chip tone={direction === 'Uptrend' ? 'low' : direction === 'Downtrend' ? 'high' : 'neutral'}>{direction}</Chip>
              : '—'}
            {enabled && <small>{instrument.autoExecuteEnabled ? 'Auto-execute configured'
              : instrument.trendBuyDipEnabled && !instrument.trendBuyDipNotify ? 'Dip alerts silent'
                : !instrument.rsiSignalsEnabled ? 'RSI alerts off' : ''}</small>}
          </td>
          <td className="number">
            {fmt(trend?.ema)}{trend && <small>{trend.emaPeriod} · {trend.timeframe}</small>}
          </td>
          <td className="number">
            <span className={trend?.adx != null && trend.adxThreshold != null && trend.adx < trend.adxThreshold ? 'down' : ''}>
              {fmt(trend?.adx)}
            </span>
            {trend && <small>{trend.adxPeriod} · {trend.timeframe}</small>}
          </td>
        </tr>
      })}</tbody>
    </table>
  </div>
}

function InstrumentControls({ data, loading, disabled, command, refresh }: {
  data?: Market; loading: boolean; disabled: boolean; command: Command; refresh: () => Promise<void>
}) {
  return <section className="panel" aria-labelledby="instrument-controls-heading">
    <div className="panel-heading"><h2 id="instrument-controls-heading">Instrument controls</h2></div>
    {data?.instruments.length
      ? <ul className="instrument-controls">{data.instruments.map(({ id, symbol, name, enabled, source }) => {
        const muted = data.muted.includes(symbol)
        return <li className="operation" key={id}>
          <div><strong>{name}</strong><small>{source} · {enabled ? 'Enabled' : 'Disabled'} · {muted ? 'Alerts muted' : 'Alerts unmuted'}</small></div>
          <div className="row-actions">
            <button disabled={disabled} aria-label={`${enabled ? 'Disable' : 'Enable'} ${name}`} onClick={() => {
              if (!enabled && source === 'IG' && !window.confirm(`Enable ${name}? This uses the IG data allowance.`)) return
              command(`${enabled ? 'Disable' : 'Enable'} ${name}`, `/instruments/${id}/toggle`, 'PATCH', refresh)
            }}>{enabled ? 'Disable' : 'Enable'}</button>
            <button disabled={disabled} aria-label={`${muted ? 'Unmute' : 'Mute'} ${name}`} aria-pressed={muted}
              onClick={() => command(`${muted ? 'Unmute' : 'Mute'} ${name}`,
                `/signals/${muted ? 'unmute' : 'mute'}/${encodeURIComponent(symbol)}`, 'POST', refresh)}>
              {muted ? 'Unmute' : 'Mute'}
            </button>
          </div>
        </li>
      })}</ul>
      : <Blank>{data ? 'No instruments configured.' : loading ? 'Loading instruments…' : 'Instrument controls unavailable.'}</Blank>}
  </section>
}

function Operations({ data, disabled, command, refresh }: {
  data?: Controls; disabled: boolean; command: Command; refresh: () => Promise<void>
}) {
  return <aside className="panel operations" aria-labelledby="operations-heading">
    <div className="panel-heading"><h2 id="operations-heading">Trading controls</h2>
      <Chip tone={data?.autoExecutionEnabled ? 'near-high' : 'neutral'}>
        {data ? `Auto-execution ${data.autoExecutionEnabled ? 'on' : 'off'}` : 'Status unavailable'}
      </Chip>
    </div>
    <div className="operation">
      <div><strong>Kill switch</strong><small>{data?.killSwitchActive ? 'All automated trading halted' : 'Automated trading permitted'}</small></div>
      <button className={data?.killSwitchActive ? 'danger active' : 'danger'} disabled={!data || disabled}
        onClick={() => {
          if (data?.killSwitchActive && !window.confirm('Release the kill switch? Eligible auto-trading can resume.')) return
          command(data?.killSwitchActive ? 'Release kill switch' : 'Activate kill switch',
            `/trading/kill-switch/${data?.killSwitchActive ? 'deactivate' : 'activate'}`, 'POST', refresh)
        }}>{data?.killSwitchActive ? 'Release halt' : 'Halt trading'}</button>
    </div>
    <div className="operation">
      <div><strong>No-trade mode</strong><small>Suppresses PARTIAL and WATCH only</small></div>
      <button aria-pressed={data?.noTradeMode} disabled={!data || disabled}
        onClick={() => command('Set no-trade mode', `/signals/no-trade-mode/${data?.noTradeMode ? 'off' : 'on'}`, 'POST', refresh)}>
        {data?.noTradeMode ? 'On · Turn off' : 'Off · Turn on'}
      </button>
    </div>
  </aside>
}

function PositionPanel({ data, labels }: { data: Positions; labels: Record<string, string> }) {
  const [view, setView] = useState<'open' | 'closed'>('open')
  const rows = data[view]
  return <>
    <div className="metrics">
      <div><small>Open positions</small><strong>{fmt(data.pnl.openPositions)}</strong></div>
      <div><small>Closed positions</small><strong>{fmt(data.pnl.closedPositions)}</strong></div>
      <div><small>Win rate</small><strong>{data.pnl.overall ? `${data.pnl.overall.winRatePct}%` : '—'}</strong></div>
      <div><small>Avg. closed P&L</small>
        <strong className={data.pnl.overall && data.pnl.overall.avgPnlPct < 0 ? 'down' : 'up'}>{pct(data.pnl.overall?.avgPnlPct)}</strong>
      </div>
    </div>
    <div className="panel positions">
      <div className="panel-heading position-bar">
        <div className="row-actions" role="group" aria-label="Position state">
          <button aria-pressed={view === 'open'} onClick={() => setView('open')}>Open</button>
          <button aria-pressed={view === 'closed'} onClick={() => setView('closed')}>Closed</button>
        </div>
        <span className="muted-text">{view === 'closed' ? 'Latest 50 closed' : 'All open positions'} · UTC</span>
      </div>
      {rows.length ? <div className="table-scroll" tabIndex={0} role="region" aria-label={`${view} positions`}>
        <table><thead><tr>
          <th scope="col">Instrument / signal</th><th scope="col">Direction</th><th scope="col">Opened</th>
          <th scope="col" className="number">Entry</th>
          {view === 'open' ? <><th scope="col" className="number">Stop</th><th scope="col" className="number">Target</th></>
            : <><th scope="col">Closed</th><th scope="col" className="number">Exit</th><th scope="col" className="number">P&L</th></>}
        </tr></thead><tbody>{rows.map(row => <tr key={row.id}>
          <th scope="row">{labels[row.symbol] ?? row.symbol}<small>{words(row.signalType)}</small></th>
          <td><Chip tone={row.isLong ? 'low' : 'high'}>{row.isLong ? 'Long' : 'Short'}</Chip>
            <small>{row.igLinked ? 'IG linked' : 'No IG link'}</small></td>
          <td>{utc(row.entryTime)}</td><td className="number">{fmt(row.entryPrice)}</td>
          {view === 'open' ? <><td className="number">{fmt(row.slPrice)}</td><td className="number">{fmt(row.tpPrice)}</td></>
            : <><td>{utc(row.exitTime)}</td><td className="number">{fmt(row.exitPrice)}</td>
              <td className={`number ${row.pnlPct == null ? '' : row.pnlPct < 0 ? 'down' : 'up'}`}>{pct(row.pnlPct)}</td></>}
        </tr>)}</tbody></table>
      </div> : <Blank>No {view} positions to display.</Blank>}
    </div>
  </>
}

function IgHistoryPanel({ data }: { data: IgTradeHistory }) {
  const [selectedInstrument, setSelectedInstrument] = useState<string>('ALL')
  const validFilter = selectedInstrument === 'ALL'
    || data.byInstrument.some(item => item.instrumentName === selectedInstrument)
  const activeFilter = validFilter ? selectedInstrument : 'ALL'

  if (!data.enabled || data.source === 'ERROR') {
    return <div className="panel">
      <div className="panel-heading">
        <h3>{data.source === 'ERROR' ? 'IG history unavailable' : 'IG API disabled'}</h3>
        <Chip tone={data.source === 'ERROR' ? 'high' : 'neutral'}>
          {data.source === 'ERROR' ? 'Error' : 'Disabled'}
        </Chip>
      </div>
      <p className="ig-note">{data.message ?? 'Enable IG credentials to pull closed deals from IG.'}</p>
    </div>
  }

  const activeBreakdown = activeFilter === 'ALL'
    ? null
    : data.byInstrument.find(item => item.instrumentName === activeFilter) ?? null

  const metrics = activeBreakdown
    ? {
        totalTrades: activeBreakdown.trades,
        wins: activeBreakdown.wins,
        losses: activeBreakdown.losses,
        winRatePct: activeBreakdown.winRatePct,
        netPnl: activeBreakdown.netPnl,
        avgPnl: activeBreakdown.avgPnl,
        currency: activeBreakdown.currency,
      }
    : data.summary

  const rows = activeFilter === 'ALL'
    ? data.transactions
    : data.transactions.filter(tx => tx.instrumentName === activeFilter)

  return <div className="ig-stack">
    {data.message && <div className="panel"><p className="ig-note">{data.message}</p></div>}
    <div className="metrics">
      <div>
        <small>{activeFilter === 'ALL' ? 'Closed IG trades' : `${activeFilter} trades`}</small>
        <strong>{fmt(metrics.totalTrades)}</strong>
        <small>{metrics.wins}W / {metrics.losses}L · {data.from} to {data.to}</small>
      </div>
      <div>
        <small>Win rate</small>
        <strong>{metrics.totalTrades ? `${metrics.winRatePct.toFixed(1)}%` : '—'}</strong>
      </div>
      <div>
        <small>Net P&amp;L</small>
        <strong className={metrics.netPnl < 0 ? 'down' : metrics.netPnl > 0 ? 'up' : ''}>
          {money(metrics.netPnl, metrics.currency)}
        </strong>
      </div>
      <div>
        <small>Avg. P&amp;L / trade</small>
        <strong className={metrics.avgPnl < 0 ? 'down' : metrics.avgPnl > 0 ? 'up' : ''}>
          {metrics.totalTrades ? money(metrics.avgPnl, metrics.currency) : '—'}
        </strong>
      </div>
    </div>

    {data.byInstrument.length > 0 && <div className="panel">
      <div className="panel-heading">
        <h3>By instrument</h3>
        <span className="muted-text">Use Filter to narrow trades</span>
      </div>
      <div className="table-scroll" tabIndex={0} role="region" aria-label="IG performance by instrument">
        <table>
          <thead><tr>
            <th scope="col">Instrument</th>
            <th scope="col" className="number">Trades</th>
            <th scope="col" className="number">W / L</th>
            <th scope="col" className="number">Win rate</th>
            <th scope="col" className="number">Net P&amp;L</th>
            <th scope="col" className="number">Avg. P&amp;L</th>
            <th scope="col">Filter</th>
          </tr></thead>
          <tbody>{data.byInstrument.map(item => {
            const selected = activeFilter === item.instrumentName
            return <tr key={item.instrumentName} className={selected ? 'ig-row-selected' : ''}>
              <th scope="row">{item.instrumentName}<small>{item.epic ?? 'IG market'}</small></th>
              <td className="number">{fmt(item.trades)}</td>
              <td className="number">{item.wins} / {item.losses}</td>
              <td className="number">{item.winRatePct.toFixed(1)}%</td>
              <td className={`number ${item.netPnl < 0 ? 'down' : item.netPnl > 0 ? 'up' : ''}`}>
                {money(item.netPnl, item.currency)}
              </td>
              <td className={`number ${item.avgPnl < 0 ? 'down' : item.avgPnl > 0 ? 'up' : ''}`}>
                {money(item.avgPnl, item.currency)}
              </td>
              <td>
                <button aria-pressed={selected} onClick={() => setSelectedInstrument(selected ? 'ALL' : item.instrumentName)}>
                  {selected ? 'Showing' : 'Filter'}
                </button>
              </td>
            </tr>
          })}</tbody>
        </table>
      </div>
    </div>}

    <div className="panel positions">
      <div className="panel-heading position-bar">
        <div className="ig-filters" role="group" aria-label="Filter IG trades by instrument">
          <button aria-pressed={activeFilter === 'ALL'} onClick={() => setSelectedInstrument('ALL')}>
            All ({data.transactions.length})
          </button>
          {data.byInstrument.map(item => <button
            key={item.instrumentName}
            aria-pressed={activeFilter === item.instrumentName}
            onClick={() => setSelectedInstrument(item.instrumentName)}>
            {item.instrumentName} ({item.trades})
          </button>)}
        </div>
        <span className="muted-text">{rows.length} closed deals · UTC</span>
      </div>
      {rows.length ? <div className="table-scroll" tabIndex={0} role="region" aria-label="IG closed trades">
        <table>
          <thead><tr>
            <th scope="col">Instrument</th>
            <th scope="col">Direction</th>
            <th scope="col">Opened</th>
            <th scope="col">Closed</th>
            <th scope="col" className="number">Open</th>
            <th scope="col" className="number">Close</th>
            <th scope="col" className="number">Size</th>
            <th scope="col" className="number">P&amp;L</th>
          </tr></thead>
          <tbody>{rows.map((tx, idx) => <tr key={`${tx.reference || tx.closeDateUtc || idx}-${idx}`}>
            <th scope="row">
              {tx.instrumentName}
              <small>{[tx.epic, tx.reference].filter(Boolean).join(' · ')}</small>
            </th>
            <td>
              <Chip tone={tx.direction === 'LONG' ? 'low' : tx.direction === 'SHORT' ? 'high' : 'neutral'}>
                {tx.direction === 'LONG' ? 'Long' : tx.direction === 'SHORT' ? 'Short' : 'Deal'}
              </Chip>
              {tx.period && <small>{tx.period}</small>}
            </td>
            <td>{utc(tx.openDateUtc)}</td>
            <td>{utc(tx.closeDateUtc)}</td>
            <td className="number">{fmt(tx.openLevel)}</td>
            <td className="number">{fmt(tx.closeLevel)}</td>
            <td className="number">{fmt(tx.size)}</td>
            <td className={`number ${tx.profitAndLoss < 0 ? 'down' : tx.profitAndLoss > 0 ? 'up' : ''}`}>
              {money(tx.profitAndLoss, tx.currency)}
            </td>
          </tr>)}</tbody>
        </table>
      </div> : <Blank>No closed IG trades in this date window.</Blank>}
    </div>
  </div>
}

function ResponseView({ value }: { value?: Feedback }) {
  if (!value) return null
  const { body, error, label } = value
  const status = body && typeof body === 'object'
    ? 'status' in body ? body.status : 'message' in body ? body.message : undefined
    : undefined
  return <div className="feedback">
    <p role="status" className={error ? 'down' : 'muted-text'}>
      <strong>{label}:</strong> {error ?? (typeof status === 'string' ? status : body === undefined ? 'Request in progress…' : 'API response received')}
    </p>
    {body !== undefined && <details className="response-drawer">
      <summary>Raw JSON response</summary>
      <pre>{JSON.stringify(body, null, 2)}</pre>
    </details>}
  </div>
}

function TestBench() {
  const [pending, setPending] = useState(false)
  const [feedback, setFeedback] = useState<Feedback>()
  const [signals, setSignals] = useState<Signal[]>()
  const [gaps, setGaps] = useState<SignalGaps>()

  async function run<T>(label: string, path: string, method: string, onResult?: (result: T) => void) {
    setPending(true)
    setFeedback({ label })
    try {
      const body = await api<T>(path, method)
      onResult?.(body)
      setFeedback({ label, body })
    } catch (error) {
      setFeedback({ label, error: errorMessage(error) })
    } finally {
      setPending(false)
    }
  }

  return <section id="bench" className="panel" aria-labelledby="bench-heading">
    <div className="panel-heading"><h2 id="bench-heading">PO test bench</h2><Chip>On demand</Chip></div>
    <div className="bench-actions">
      <button disabled={pending} onClick={() => void run('Telegram notification', '/trading/test-telegram', 'POST')}>Test Telegram</button>
      <button disabled={pending} onClick={() => void run('Confirmation keyboard', '/trading/test-confirm', 'POST')}>Test confirmation keyboard</button>
      <button disabled={pending} onClick={() => void run('Recent signals · 24h', '/signals/recent?hours=24', 'GET',
        (result: Signal[]) => setSignals([...result].sort((a, b) => b.createdAt.localeCompare(a.createdAt))))}>Load recent signals</button>
      <button disabled={pending} onClick={() => void run('Filter / suppression counts', '/positions/signal-gaps', 'GET', setGaps)}>Load suppression counts</button>
    </div>
    <p className="hint">Telegram checks do not place IG orders.</p>
    <ResponseView value={feedback} />
    {signals && <div className="bench-list">
      <h3>Recent signals · {signals.length} in 24h</h3>
      {signals.length ? <ul>{signals.slice(0, 10).map(signal => <li key={signal.id}>
        <strong>{signal.instrumentName || signal.symbol}</strong>
        <small>{words(signal.signalType)} · {fmt(signal.currentPrice)} · {signal.createdAt.replace('T', ' ').slice(0, 16)} server time</small>
      </li>)}</ul> : <p className="muted-text">No signals in the last 24 hours.</p>}
    </div>}
    {gaps && <div className="bench-list">
      <h3>Suppressions · {gaps.periodDays} days</h3>
      {Object.keys(gaps.bySymbol).length ? <ul>{Object.entries(gaps.bySymbol).map(([symbol, counts]) => <li key={symbol}>
        <strong>{symbol} · {fmt(counts.totalSuppressed)} suppressed</strong>
        <small>{Object.entries(counts.filters).map(([filter, count]) => `${words(filter)}: ${fmt(count)}`).join(' · ') || 'No filter counts'}</small>
      </li>)}</ul> : <p className="muted-text">No suppression data in this window.</p>}
    </div>}
  </section>
}

function App() {
  const [tab, setTab] = useState(tabFromHash)
  const [igDays, setIgDays] = useState<number>(90)
  const loadIgHistoryForDays = useCallback((signal: AbortSignal) => loadIgHistory(igDays, signal), [igDays])
  const market = useResource(loadMarket)
  const controls = useResource(loadControls)
  const positions = useResource(loadPositions)
  const igHistory = useResource(loadIgHistoryForDays)
  const [pending, setPending] = useState(false)
  const [feedback, setFeedback] = useState<Feedback>()
  const refreshing = market.loading || controls.loading || positions.loading || igHistory.loading
  const degraded = Boolean(market.error || controls.error || positions.error || igHistory.error)
  const labels = Object.fromEntries(market.data?.instruments.map(item => [item.symbol, item.name]) ?? [])

  useEffect(() => {
    const updateTab = () => setTab(tabFromHash())
    window.addEventListener('hashchange', updateTab)
    return () => window.removeEventListener('hashchange', updateTab)
  }, [])

  function selectTab(selected: Tab) {
    setTab(selected)
    window.history.replaceState(null, '', `#${selected}`)
  }

  async function command(label: string, path: string, method = 'POST', refresh?: () => Promise<void>) {
    setPending(true)
    setFeedback({ label })
    try {
      const body = await api<unknown>(path, method)
      setFeedback({ label, body })
      await refresh?.()
    } catch (error) {
      setFeedback({ label, error: errorMessage(error) })
      await refresh?.()
    } finally {
      setPending(false)
    }
  }

  return <>
    <header className="topbar">
      <div className="shell topbar-inner">
        <a className="brand" href="#top"><span className="mark" aria-hidden="true">
          <svg viewBox="0 0 24 24" width="22" height="22" fill="none">
            <path d="M3 13h4l3-7 3 12 3-7h5" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />
          </svg>
        </span>LucidLynx <small>MARKET SIGNALS</small></a>
        <a className="docs-link" href="/swagger-ui.html">API docs ↗</a>
      </div>
    </header>
    <main id="top" className="shell">
      <div className="dashboard-heading">
        <div>
          <p className="eyebrow">OPERATIONS</p>
          <h1>Market dashboard</h1>
        </div>
        <div className="sync">
          <Chip tone={degraded ? 'high' : refreshing ? 'neutral' : 'low'}>
            <span className="dot" />{degraded ? 'Partial data' : refreshing ? 'Refreshing' : 'API connected'}
          </Chip>
          <span className="muted-text">{market.updatedAt ? `Market updated ${utc(market.updatedAt)} UTC` : `Refreshes every ${REFRESH_MS / 1_000}s`}</span>
          <button disabled={refreshing || pending} onClick={() => {
            void Promise.all([market.refresh(), controls.refresh(), positions.refresh(), igHistory.refresh()])
          }}>↻ Refresh</button>
        </div>
      </div>
      <DashboardTabs active={tab} select={selectTab} />

      <div className="tab-panel" id="panel-monitor" role="tabpanel" aria-labelledby="tab-monitor" tabIndex={0} hidden={tab !== 'monitor'}>
        <ActionableStrip data={market.error ? undefined : market.data} loading={market.loading} />
        <section id="monitor">
          <div className="section-heading"><h2>RSI &amp; trend monitor</h2>
            <div className="legend"><Chip tone="low">≤30 oversold</Chip><Chip tone="high">≥70 overbought</Chip></div>
          </div>
          <ErrorNote error={market.error} />
          <div className="panel">
            {market.data ? <MarketPanel data={market.data} />
              : <Blank>{market.loading ? 'Loading instruments…' : 'Market data unavailable.'}</Blank>}
          </div>
        </section>
      </div>
      <div className="tab-panel" id="panel-positions" role="tabpanel" aria-labelledby="tab-positions" tabIndex={0} hidden={tab !== 'positions'}>
        <section id="positions">
          <div className="section-heading"><h2>Positions &amp; P&amp;L</h2>
            <a href="/api/positions/pnl-report/csv">Download P&amp;L CSV</a>
          </div>
          <ErrorNote error={positions.error} />
          {positions.data ? <PositionPanel data={positions.data} labels={labels} />
            : <div className="panel"><Blank>{positions.loading ? 'Loading positions…' : 'Positions unavailable.'}</Blank></div>}
        </section>
        <section id="ig-history">
          <div className="section-heading">
            <h2>IG trade history</h2>
            <div className="row-actions">
              {igHistory.data && <Chip tone={igHistory.data.source === 'IG_LIVE' ? 'low' : igHistory.data.source === 'DEMO' ? 'near-high' : igHistory.data.source === 'ERROR' ? 'high' : 'neutral'}>
                {igHistory.data.source === 'IG_LIVE' ? 'IG live' : igHistory.data.source === 'DEMO' ? 'Demo data' : igHistory.data.source === 'ERROR' ? 'IG error' : 'IG disabled'}
              </Chip>}
              <div className="row-actions" role="group" aria-label="IG history lookback window">
                {[30, 90, 180].map(days => <button key={days} aria-pressed={igDays === days} disabled={igHistory.loading}
                  onClick={() => setIgDays(days)}>{days}d</button>)}
              </div>
            </div>
          </div>
          <ErrorNote error={igHistory.error} />
          {igHistory.data ? <IgHistoryPanel data={igHistory.data} />
            : <div className="panel"><Blank>{igHistory.loading ? 'Loading IG trade history…' : 'IG trade history unavailable.'}</Blank></div>}
        </section>
      </div>
      <div className="tab-panel" id="panel-controls" role="tabpanel" aria-labelledby="tab-controls" tabIndex={0} hidden={tab !== 'controls'}>
        <div className="controls-grid">
          <div className="controls-stack">
            <ErrorNote error={controls.error} />
            <Operations data={controls.data} disabled={pending || controls.loading || Boolean(controls.error)}
              command={command} refresh={controls.refresh} />
            {feedback && <div className="panel"><ResponseView value={feedback} /></div>}
            <TestBench />
          </div>
          <div>
            <ErrorNote error={market.error} />
            <InstrumentControls data={market.data} loading={market.loading} disabled={pending || market.loading || Boolean(market.error)}
              command={command} refresh={market.refresh} />
          </div>
        </div>
      </div>
      <footer>LucidLynx Market Signals <span>Operator dashboard</span></footer>
    </main>
  </>
}

createRoot(document.getElementById('root')!).render(<App />)
