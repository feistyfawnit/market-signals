import assert from 'node:assert/strict'
import { test } from 'node:test'
import { actionableRsi, fmt, money, pct, rsiBand, sortedTimeframes } from './format.ts'

test('RSI bands include the 30 and 70 boundaries', () => {
  assert.equal(rsiBand(30).label, 'Oversold')
  assert.equal(rsiBand(30.01).label, 'Near oversold')
  assert.equal(rsiBand(50).label, 'Neutral')
  assert.equal(rsiBand(69.99).label, 'Near overbought')
  assert.equal(rsiBand(70).label, 'Overbought')
})

test('configured timeframes are deduplicated and ordered by duration', () => {
  assert.deepEqual(sortedTimeframes(['1h, 4h, 15m', '1h, 30m', '', '1d']), ['15m', '30m', '1h', '4h', '1d'])
})

test('actionable RSI excludes warmup and near misses and includes exact thresholds', () => {
  const summary = actionableRsi({
    '1m': {}, '5m': { rsi: 30.01 }, '15m': { rsi: 30 },
    '30m': { rsi: 69.99 }, '1h': { rsi: 70 },
  })
  assert.deepEqual(summary.map(({ timeframe, label }) => [timeframe, label]), [
    ['15m', 'Oversold'], ['1h', 'Overbought'],
  ])
  assert.deepEqual(actionableRsi({ '1h': {}, '4h': { rsi: 50 } }), [])
})

test('actionable RSI retains one extreme per side, preferring the shortest timeframe on ties', () => {
  const summary = actionableRsi({
    '4h': { rsi: 0 }, '2h': { rsi: 82 }, '1h': { rsi: 0 },
    '30m': { rsi: 79 }, '15m': { rsi: 24 },
  })
  assert.deepEqual(summary.map(({ timeframe, value }) => [timeframe, value]), [
    ['1h', 0], ['2h', 82],
  ])
})

test('missing values and zero are distinct', () => {
  assert.equal(fmt(0), '0')
  assert.equal(fmt(null), '—')
  assert.equal(pct(0), '0.00%')
  assert.equal(pct(1.42), '+1.42%')
  assert.equal(pct(null), '—')
  assert.equal(money(0), '€0.00')
  assert.equal(money(142.5), '+€142.50')
  assert.equal(money(-45.2, '£'), '-£45.20')
  assert.equal(money(null), '—')
})
