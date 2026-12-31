package com.trading.rsi.controller;

import com.trading.rsi.domain.FilterEventCount;
import com.trading.rsi.domain.PositionOutcome;
import com.trading.rsi.domain.SignalLog;
import com.trading.rsi.repository.FilterEventCountRepository;
import com.trading.rsi.repository.PositionOutcomeRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.stream.IntStream;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class PositionControllerTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private PositionOutcomeRepository repository;

    @Autowired
    private FilterEventCountRepository filterEvents;

    @Test
    void returnsOpenAndAtMostFiftyClosedPositionsNewestFirst() throws Exception {
        Instant start = Instant.parse("2026-07-01T12:00:00Z");
        repository.save(position("OPEN_OLD", start).build());
        repository.save(position("OPEN_NEW", start.plusSeconds(1)).igDealId("ig-test-id").build());
        repository.saveAll(IntStream.rangeClosed(0, 50)
                .mapToObj(i -> position("CLOSED_" + i, start).exitTime(start.plusSeconds(60 + i))
                        .exitPrice(BigDecimal.valueOf(8)).pnlPct(BigDecimal.valueOf(-20)).build())
                .toList());

        mockMvc.perform(get("/api/positions/recent"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.open", hasSize(2)))
                .andExpect(jsonPath("$.open[0].symbol").value("OPEN_NEW"))
                .andExpect(jsonPath("$.open[0].igLinked").value(true))
                .andExpect(jsonPath("$.open[0].igDealId").doesNotExist())
                .andExpect(jsonPath("$.closed", hasSize(50)))
                .andExpect(jsonPath("$.closed[0].symbol").value("CLOSED_50"))
                .andExpect(jsonPath("$.closed[0].pnlPct").value(-20))
                .andExpect(jsonPath("$.closed[49].symbol").value("CLOSED_1"));
    }

    @Test
    void existingSignalGapsEndpointReturnsCountByInstrumentAndFilter() throws Exception {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        filterEvents.save(FilterEventCount.builder().symbol("SOLUSDT").filterName("ADX_RANGING")
                .day(today).count(3).build());
        filterEvents.save(FilterEventCount.builder().symbol("SOLUSDT").filterName("ADX_RANGING")
                .day(today.minusDays(31)).count(7).build());

        mockMvc.perform(get("/api/positions/signal-gaps"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bySymbol.SOLUSDT.filters.ADX_RANGING").value(3))
                .andExpect(jsonPath("$.bySymbol.SOLUSDT.totalSuppressed").value(3));
    }

    private PositionOutcome.PositionOutcomeBuilder position(String symbol, Instant entryTime) {
        return PositionOutcome.builder().symbol(symbol).entryTime(entryTime).entryPrice(BigDecimal.TEN)
                .signalType(SignalLog.SignalType.TREND_BUY_DIP).isLong(true)
                .slPrice(BigDecimal.valueOf(8)).tpPrice(BigDecimal.valueOf(14));
    }
}
