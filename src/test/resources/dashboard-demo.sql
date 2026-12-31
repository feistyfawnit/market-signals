INSERT INTO candle_history (symbol, timeframe, candle_time, open, high, low, close, volume)
SELECT symbol, timeframe, DATEADD('MINUTE', (x - 40) * minutes, CURRENT_TIMESTAMP),
       price * 0.999, price * 1.002, price * 0.998, price, 1000 + x
FROM (
    SELECT i.symbol, tf.timeframe, tf.minutes, n.x,
           i.base * (1 + (i.drift * (n.x - 40) + i.wave * SIN(n.x * 0.72 + tf.minutes * 0.05)) / 1000) AS price
    FROM (VALUES
        ('SOLUSDT',              137,  3.3, 0.6, FALSE),
        ('BTCUSDT',            96400, -2.8, 0.6, FALSE),
        ('ETHUSDT',             3220,  1.5, 3.2, FALSE),
        ('IX.D.DAX.DAILY.IP',  22800,  0.8, 4.0, TRUE),
        ('IX.D.SPTRD.DAILY.IP', 6100,  1.8, 1.6, TRUE),
        ('IX.D.NASDAQ.CASH.IP',21900, -1.6, 3.0, TRUE),
        ('CS.D.USCGC.TODAY.IP', 2810, -0.4, 3.4, FALSE),
        ('CC.D.LCO.USS.IP',       76,  0.2, 7.1, FALSE)
    ) AS i(symbol, base, drift, wave, is_index)
    CROSS JOIN (VALUES ('15m', 15), ('30m', 30), ('1h', 60), ('4h', 240)) AS tf(timeframe, minutes)
    CROSS JOIN SYSTEM_RANGE(1, 40) AS n
    WHERE (i.is_index AND tf.timeframe <> '4h') OR (NOT i.is_index AND tf.timeframe <> '30m')
) AS candles;

INSERT INTO position_outcomes (symbol, signal_type, entry_price, entry_time, tp_price, sl_price, is_long)
VALUES
    ('SOLUSDT', 'TREND_BUY_DIP', 136.25, CURRENT_TIMESTAMP - INTERVAL '35' MINUTE, 143.25, 132.75, TRUE),
    ('IX.D.SPTRD.DAILY.IP', 'OVERSOLD', 6090, CURRENT_TIMESTAMP - INTERVAL '70' MINUTE, 6162, 6066, TRUE);

INSERT INTO position_outcomes
    (symbol, signal_type, entry_price, entry_time, exit_price, exit_time, tp_price, sl_price, is_long, pnl_pct, tp_hit, sl_hit, holding_hours)
VALUES
    ('BTCUSDT', 'TREND_SELL_RALLY', 98180, CURRENT_TIMESTAMP - INTERVAL '10' HOUR, 96442,
     CURRENT_TIMESTAMP - INTERVAL '4' HOUR, 96442, 99049, FALSE, 1.77, TRUE, FALSE, 6),
    ('ETHUSDT', 'TREND_BUY_DIP', 3254, CURRENT_TIMESTAMP - INTERVAL '23' HOUR, 3218,
     CURRENT_TIMESTAMP - INTERVAL '18' HOUR, 3326, 3218, TRUE, -1.11, FALSE, TRUE, 5);

INSERT INTO signal_logs (symbol, instrument_name, signal_type, current_price, created_at)
VALUES
    ('SOLUSDT', 'Solana', 'TREND_BUY_DIP', 136.25, LOCALTIMESTAMP - INTERVAL '35' MINUTE),
    ('IX.D.SPTRD.DAILY.IP', 'S&P 500', 'OVERSOLD', 6090, LOCALTIMESTAMP - INTERVAL '70' MINUTE),
    ('BTCUSDT', 'Bitcoin', 'TREND_SELL_RALLY', 98180, LOCALTIMESTAMP - INTERVAL '10' HOUR);

INSERT INTO filter_event_counts (filter_name, symbol, day, count)
VALUES
    ('ADX_RANGING', 'SOLUSDT', CURRENT_DATE, 3),
    ('EMA_SLOPE_FLAT', 'CS.D.USCGC.TODAY.IP', CURRENT_DATE, 5),
    ('DIP_DEDUPE', 'IX.D.SPTRD.DAILY.IP', CURRENT_DATE - 1, 2);
