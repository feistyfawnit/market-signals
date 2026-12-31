package com.trading.rsi.controller;

import com.trading.rsi.domain.Instrument;
import com.trading.rsi.model.Candle;
import com.trading.rsi.repository.InstrumentRepository;
import com.trading.rsi.repository.SignalLogRepository;
import com.trading.rsi.service.MarketDataService;
import com.trading.rsi.service.NotificationService;
import com.trading.rsi.service.PriceHistoryService;
import com.trading.rsi.service.RsiCalculator;
import com.trading.rsi.service.TrendDetectionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SignalControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private SignalLogRepository signalLogRepository;

    @MockitoBean
    private InstrumentRepository instrumentRepository;

    @MockitoBean
    private PriceHistoryService priceHistoryService;

    @MockitoBean
    private RsiCalculator rsiCalculator;

    @MockitoBean
    private MarketDataService marketDataService;

    @MockitoBean
    private NotificationService notificationService;

    @MockitoBean
    private TrendDetectionService trendDetectionService;

    @BeforeEach
    void setUp() {
        when(signalLogRepository.findAll()).thenReturn(Collections.emptyList());
        when(signalLogRepository.findBySymbolOrderByCreatedAtDesc(any())).thenReturn(Collections.emptyList());
        when(signalLogRepository.findByCreatedAtAfter(any(LocalDateTime.class))).thenReturn(Collections.emptyList());
        when(instrumentRepository.findByEnabledTrue()).thenReturn(Collections.emptyList());
    }

    @Test
    void getAllSignals_returnsEmptyList() throws Exception {
        mockMvc.perform(get("/api/signals"))
            .andExpect(status().isOk())
            .andExpect(content().json("[]"));
    }

    @Test
    void getRecentSignals_returnsFilteredByHours() throws Exception {
        mockMvc.perform(get("/api/signals/recent").param("hours", "24"))
            .andExpect(status().isOk());
    }

    @Test
    void getSignalsBySymbol_usesCorrectPath() throws Exception {
        mockMvc.perform(get("/api/signals/symbol/BTCUSDT"))
            .andExpect(status().isOk());
    }

    @Test
    void getRsiSnapshot_returnsMap() throws Exception {
        mockMvc.perform(get("/api/signals/rsi-snapshot"))
            .andExpect(status().isOk());
    }

    @Test
    void rsiSnapshotIncludesTrendAndCandleTimeOnlyOnRequest() throws Exception {
        Instrument instrument = Instrument.builder().symbol("BTCUSDT").name("Bitcoin")
                .source(Instrument.DataSource.BINANCE).timeframes("1h").build();
        Instant time = Instant.parse("2026-07-01T12:00:00Z");
        when(instrumentRepository.findByEnabledTrue()).thenReturn(List.of(instrument));
        when(priceHistoryService.buildKey("BTCUSDT", "1h")).thenReturn("BTCUSDT:1h");
        when(priceHistoryService.getPriceHistory("BTCUSDT:1h")).thenReturn(List.of(BigDecimal.TEN));
        when(priceHistoryService.getLatestCandle("BTCUSDT:1h")).thenReturn(Candle.builder().timestamp(time).build());
        when(rsiCalculator.calculateRsi(List.of(BigDecimal.TEN), 14)).thenReturn(BigDecimal.valueOf(70));
        when(trendDetectionService.getTrendSnapshot("BTCUSDT")).thenReturn(new TrendDetectionService.TrendSnapshot(
                TrendDetectionService.TrendState.STRONG_UPTREND, "1h", 20, BigDecimal.valueOf(9), 14,
                BigDecimal.valueOf(17), 12.0));

        mockMvc.perform(get("/api/signals/rsi-snapshot"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.BTCUSDT.rsi['1h'].rsi").value(70.0))
                .andExpect(jsonPath("$.BTCUSDT.trend").doesNotExist())
                .andExpect(jsonPath("$.BTCUSDT.lastCandleAt").doesNotExist());

        mockMvc.perform(get("/api/signals/rsi-snapshot").param("includeTrend", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.BTCUSDT.rsi['1h'].rsi").value(70.0))
                .andExpect(jsonPath("$.BTCUSDT.trend.state").value("STRONG_UPTREND"))
                .andExpect(jsonPath("$.BTCUSDT.trend.adx").value(17))
                .andExpect(jsonPath("$.BTCUSDT.lastCandleAt").value(time.toString()));
    }
}
