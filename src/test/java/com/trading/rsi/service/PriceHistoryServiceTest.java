package com.trading.rsi.service;

import com.trading.rsi.domain.CandleHistory;
import com.trading.rsi.model.Candle;
import com.trading.rsi.repository.CandleHistoryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PriceHistoryServiceTest {

    @Mock
    private CandleHistoryRepository candleHistoryRepository;

    @InjectMocks
    private PriceHistoryService priceHistoryService;

    @Test
    void updatePriceHistory_addsCandleToMemory() {
        Candle candle = createCandle(100.0);
        String key = "BTCUSDT:1h";

        priceHistoryService.updatePriceHistory(key, candle);

        List<BigDecimal> history = priceHistoryService.getPriceHistory(key);
        assertFalse(history.isEmpty());
        assertEquals(0, history.get(0).compareTo(BigDecimal.valueOf(100.0)));
    }

    @Test
    void updatePriceHistory_trimsOldEntries() {
        String key = "BTCUSDT:1h";
        
        // Add more than 100 candles
        for (int i = 0; i < 105; i++) {
            priceHistoryService.updatePriceHistory(key, createCandle(100.0 + i));
        }

        List<BigDecimal> history = priceHistoryService.getPriceHistory(key);
        assertTrue(history.size() <= 100, "History should be trimmed to 100");
    }

    @Test
    void hasMinimumHistory_withEnoughData_returnsTrue() {
        String key = "BTCUSDT:1h";
        
        for (int i = 0; i < 30; i++) {
            priceHistoryService.updatePriceHistory(key, createCandle(100.0 + i));
        }

        assertTrue(priceHistoryService.hasMinimumHistory(key, 28));
    }

    @Test
    void hasMinimumHistory_withInsufficientData_returnsFalse() {
        String key = "BTCUSDT:1h";
        
        for (int i = 0; i < 10; i++) {
            priceHistoryService.updatePriceHistory(key, createCandle(100.0 + i));
        }

        assertFalse(priceHistoryService.hasMinimumHistory(key, 28));
    }

    @Test
    void getLatestCandle_returnsMostRecent() {
        String key = "BTCUSDT:1h";
        Candle first = createCandle(100.0);
        Candle second = createCandle(105.0);
        
        priceHistoryService.updatePriceHistory(key, first);
        priceHistoryService.updatePriceHistory(key, second);

        Candle latest = priceHistoryService.getLatestCandle(key);
        assertEquals(0, latest.getClose().compareTo(BigDecimal.valueOf(105.0)));
    }

    @Test
    void buildKey_formatsCorrectly() {
        String key = priceHistoryService.buildKey("BTCUSDT", "1h");
        assertEquals("BTCUSDT:1h", key);
    }

    @Test
    void getPriceHistory_noData_returnsEmptyList() {
        List<BigDecimal> history = priceHistoryService.getPriceHistory("NONEXISTENT:1h");
        assertTrue(history.isEmpty());
    }

    @Test
    void updatePriceHistory_persistsToRepository() {
        String key = "BTCUSDT:1h";
        Candle candle = createCandle(100.0);

        priceHistoryService.updatePriceHistory(key, candle);

        verify(candleHistoryRepository, atLeastOnce()).insertIgnore(
                any(String.class), any(String.class), any(Instant.class),
                any(BigDecimal.class), any(BigDecimal.class), any(BigDecimal.class),
                any(BigDecimal.class), any(BigDecimal.class));
    }

    private Candle createCandle(double close) {
        return Candle.builder()
            .open(BigDecimal.valueOf(close - 1))
            .high(BigDecimal.valueOf(close + 1))
            .low(BigDecimal.valueOf(close - 2))
            .close(BigDecimal.valueOf(close))
            .volume(BigDecimal.valueOf(1000))
            .timestamp(Instant.now())
            .build();
    }

    @Test
    void loadFromDatabase_usesBoundedQueryPerPairAndLoadsChronologically() {
        Instant t1 = Instant.parse("2026-07-01T10:00:00Z");
        Instant t2 = Instant.parse("2026-07-01T10:15:00Z");
        Instant t3 = Instant.parse("2026-07-01T10:30:00Z");

        // Repository returns newest-first (DESC)
        CandleHistory newest = CandleHistory.builder()
                .symbol("SOLUSDT").timeframe("15m").candleTime(t3)
                .open(new BigDecimal("152")).high(new BigDecimal("155"))
                .low(new BigDecimal("151")).close(new BigDecimal("154"))
                .volume(new BigDecimal("500")).build();
        CandleHistory malformed = CandleHistory.builder()
                .symbol("SOLUSDT").timeframe("15m").candleTime(t2)
                .open(BigDecimal.ZERO).high(BigDecimal.ZERO)
                .low(BigDecimal.ZERO).close(BigDecimal.ZERO)
                .volume(BigDecimal.ONE).build();
        CandleHistory oldest = CandleHistory.builder()
                .symbol("SOLUSDT").timeframe("15m").candleTime(t1)
                .open(new BigDecimal("148")).high(new BigDecimal("151"))
                .low(new BigDecimal("147")).close(new BigDecimal("150"))
                .volume(new BigDecimal("400")).build();

        when(candleHistoryRepository.findDistinctSymbolAndTimeframe())
                .thenReturn(List.<Object[]>of(new Object[]{"SOLUSDT", "15m"}));
        when(candleHistoryRepository.findBySymbolAndTimeframeOrderByCandleTimeDesc("SOLUSDT", "15m", PageRequest.of(0, 100)))
                .thenReturn(List.of(newest, malformed, oldest));

        priceHistoryService.loadFromDatabase();

        verify(candleHistoryRepository, never()).findAll();
        verify(candleHistoryRepository).findBySymbolAndTimeframeOrderByCandleTimeDesc("SOLUSDT", "15m", PageRequest.of(0, 100));

        List<BigDecimal> prices = priceHistoryService.getPriceHistory("SOLUSDT:15m");
        assertEquals(2, prices.size(), "Malformed zero-OHLC candle should be skipped");
        assertEquals(0, prices.get(0).compareTo(new BigDecimal("150")), "Oldest valid candle first");
        assertEquals(0, prices.get(1).compareTo(new BigDecimal("154")), "Newest valid candle last");
        assertEquals(0, priceHistoryService.getLatestPrice("SOLUSDT").compareTo(new BigDecimal("154")));
    }

    @Test
    void loadFromDatabase_noPersistedPairs_doesNotQueryCandles() {
        when(candleHistoryRepository.findDistinctSymbolAndTimeframe()).thenReturn(List.of());

        priceHistoryService.loadFromDatabase();

        verify(candleHistoryRepository, never()).findAll();
        verify(candleHistoryRepository, never())
                .findBySymbolAndTimeframeOrderByCandleTimeDesc(any(), any(), any());
    }
}
