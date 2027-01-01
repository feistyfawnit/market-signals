package com.trading.rsi.service;

import com.trading.rsi.domain.CandleHistory;
import com.trading.rsi.model.Candle;
import com.trading.rsi.repository.CandleHistoryRepository;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
@Slf4j
@RequiredArgsConstructor
public class PriceHistoryService {

    private static final int MAX_HISTORY_SIZE = 100;
    private static final int DB_TRIM_THRESHOLD = 120;

    private final CandleHistoryRepository candleHistoryRepository;

    private final Map<String, LinkedList<BigDecimal>> priceHistory = new ConcurrentHashMap<>();
    private final Map<String, LinkedList<Candle>> candleHistory = new ConcurrentHashMap<>();
    private final Map<String, Candle> latestCandleByKey = new ConcurrentHashMap<>();
    private final Map<String, BigDecimal> latestPriceBySymbol = new ConcurrentHashMap<>();

    @PostConstruct
    void loadFromDatabase() {
        List<Object[]> pairs = candleHistoryRepository.findDistinctSymbolAndTimeframe();
        if (pairs == null || pairs.isEmpty()) {
            log.info("No persisted candle history found — will warm up from API on first poll");
            return;
        }

        int keysLoaded = 0;
        int candlesLoaded = 0;
        for (Object[] pair : pairs) {
            if (pair == null || pair.length < 2 || pair[0] == null || pair[1] == null) continue;
            String symbol = pair[0].toString();
            String timeframe = pair[1].toString();
            String key = buildKey(symbol, timeframe);

            // Bounded per-(symbol, timeframe) query — only fetch the lookback window needed in memory
            // instead of loading the entire candle_history table into heap on startup.
            List<CandleHistory> descRows = candleHistoryRepository
                    .findBySymbolAndTimeframeOrderByCandleTimeDesc(symbol, timeframe, PageRequest.of(0, MAX_HISTORY_SIZE));
            if (descRows == null || descRows.isEmpty()) continue;

            int skipped = 0;
            // Query returns newest-first; iterate backwards to load oldest → newest.
            for (int i = descRows.size() - 1; i >= 0; i--) {
                CandleHistory row = descRows.get(i);
                Candle candle = Candle.builder()
                        .timestamp(row.getCandleTime())
                        .open(row.getOpen())
                        .high(row.getHigh())
                        .low(row.getLow())
                        .close(row.getClose())
                        .volume(row.getVolume())
                        .build();
                if (!isValidOhlc(candle)) {
                    // Pre-existing malformed row in DB (e.g. before the May 2026 fix) — skip,
                    // do not let it pollute the in-memory window. Cleanup of the DB row itself
                    // is a one-shot ops task, not on the hot path.
                    skipped++;
                    continue;
                }
                loadCandleIntoMemory(key, candle);
                candlesLoaded++;
            }
            if (skipped > 0) {
                log.warn("loadFromDatabase: skipped {} malformed candle(s) for key {}", skipped, key);
            }
            keysLoaded++;
        }
        log.info("Candle history loaded from DB: {} symbol/timeframe pairs, {} candles total (bounded to {} per pair)",
                keysLoaded, candlesLoaded, MAX_HISTORY_SIZE);
    }

    private void loadCandleIntoMemory(String key, Candle candle) {
        latestCandleByKey.put(key, candle);
        LinkedList<Candle> candles = candleHistory.computeIfAbsent(key, k -> new LinkedList<>());
        candles.addLast(candle);
        while (candles.size() > MAX_HISTORY_SIZE) candles.removeFirst();
        LinkedList<BigDecimal> history = priceHistory.computeIfAbsent(key, k -> new LinkedList<>());
        history.addLast(candle.getClose());
        while (history.size() > MAX_HISTORY_SIZE) history.removeFirst();
        String symbol = key.contains(":") ? key.split(":")[0] : key;
        latestPriceBySymbol.put(symbol, candle.getClose());
    }

    public void updatePriceHistory(String key, Candle candle) {
        if (!isValidOhlc(candle)) {
            log.warn("Rejecting malformed candle for {} @ {}: O={} H={} L={} C={} (likely IG session-close artefact)",
                    key,
                    candle != null ? candle.getTimestamp() : "null",
                    candle != null ? candle.getOpen()  : null,
                    candle != null ? candle.getHigh()  : null,
                    candle != null ? candle.getLow()   : null,
                    candle != null ? candle.getClose() : null);
            return;
        }
        latestCandleByKey.put(key, candle);
        LinkedList<Candle> candles = candleHistory.computeIfAbsent(key, k -> new LinkedList<>());
        synchronized (candles) {
            candles.addLast(candle);
            if (candles.size() > MAX_HISTORY_SIZE) {
                candles.removeFirst();
            }
        }
        updatePriceHistory(key, candle.getClose());
        persistCandle(key, candle);
    }

    /**
     * Returns true iff the candle has all four OHLC values present and strictly positive.
     * Rejects the IG session-close artefact pattern observed May 2026 (S&P at 22:00 UTC Fri):
     * candles arriving with O=H=L=C=0 and a tiny volume (1–10). Such rows poison
     * {@code daily_price_summary} via {@code BigDecimal::min} on low and last-candle close,
     * which in turn corrupts the Suppressed-Signal Retrospective averages.
     *
     * <p>Also guards against null OHLC fields. Volume is intentionally not checked —
     * legitimate quiet periods can have zero volume.
     */
    static boolean isValidOhlc(Candle c) {
        return c != null
            && c.getOpen()  != null && c.getOpen().signum()  > 0
            && c.getHigh()  != null && c.getHigh().signum()  > 0
            && c.getLow()   != null && c.getLow().signum()   > 0
            && c.getClose() != null && c.getClose().signum() > 0;
    }

    public void updatePriceHistory(String key, BigDecimal closePrice) {
        LinkedList<BigDecimal> history = priceHistory.computeIfAbsent(key, k -> new LinkedList<>());
        synchronized (history) {
            history.addLast(closePrice);
            if (history.size() > MAX_HISTORY_SIZE) {
                history.removeFirst();
            }
        }
        String symbol = key.contains(":") ? key.split(":")[0] : key;
        latestPriceBySymbol.put(symbol, closePrice);
    }

    private void persistCandle(String key, Candle candle) {
        if (candle.getTimestamp() == null) return;
        String[] parts = key.split(":", 2);
        if (parts.length != 2) return;
        String symbol = parts[0];
        String timeframe = parts[1];

        try {
            candleHistoryRepository.insertIgnore(symbol, timeframe, candle.getTimestamp(),
                    candle.getOpen(), candle.getHigh(), candle.getLow(), candle.getClose(), candle.getVolume());

            long count = candleHistoryRepository.countBySymbolAndTimeframe(symbol, timeframe);
            if (count > DB_TRIM_THRESHOLD) {
                candleHistoryRepository.trimToLatest(symbol, timeframe, MAX_HISTORY_SIZE);
            }
        } catch (Exception e) {
            log.warn("Failed to persist candle for {}: {}", key, e.getMessage());
        }
    }
    
    public List<BigDecimal> getPriceHistory(String key) {
        LinkedList<BigDecimal> history = priceHistory.get(key);
        if (history == null) return List.of();
        synchronized (history) {
            return new ArrayList<>(history);
        }
    }
    
    public boolean hasMinimumHistory(String key, int requiredSize) {
        LinkedList<BigDecimal> history = priceHistory.get(key);
        if (history == null) return false;
        synchronized (history) {
            return history.size() >= requiredSize;
        }
    }
    
    public List<Candle> getCandleHistory(String key) {
        LinkedList<Candle> candles = candleHistory.get(key);
        if (candles == null) return List.of();
        synchronized (candles) {
            return new ArrayList<>(candles);
        }
    }

    public Candle getLatestCandle(String key) {
        return latestCandleByKey.get(key);
    }

    public BigDecimal getLatestPrice(String symbol) {
        return latestPriceBySymbol.get(symbol);
    }

    public void clearHistory(String key) {
        priceHistory.remove(key);
        candleHistory.remove(key);
        latestCandleByKey.remove(key);
    }
    
    public String buildKey(String symbol, String timeframe) {
        return symbol + ":" + timeframe;
    }
}
