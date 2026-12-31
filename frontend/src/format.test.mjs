import assert from 'node:assert/strict'
import { test } from 'node:test'
import { fmt, money, pct, rsiBand, sortedTimeframes } from './format.ts'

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
