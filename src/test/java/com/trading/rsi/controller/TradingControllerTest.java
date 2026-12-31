package com.trading.rsi.controller;

import com.trading.rsi.service.IGTradeHistoryService;
import com.trading.rsi.service.IGTradingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TradingControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private IGTradingService tradingService;

    @MockitoBean
    private IGTradeHistoryService igTradeHistoryService;

    @BeforeEach
    void setUp() {
        when(tradingService.isAutoExecutionEnabled()).thenReturn(false);
        when(tradingService.isKillSwitchActive()).thenReturn(false);
    }

    @Test
    void status_returnsAutoExecutionAndKillSwitchState() throws Exception {
        mockMvc.perform(get("/api/trading/status"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.autoExecutionEnabled").value(false))
            .andExpect(jsonPath("$.killSwitchActive").value(false));
    }

    @Test
    void igHistory_returnsSummaryBreakdownAndTransactions() throws Exception {
        var tx = new IGTradeHistoryService.IgTransaction(
                "DIAAAABRENT01", "Oil - Brent Crude", "CC.D.LCO.USS.IP", "LONG",
                "2026-07-10T09:00:00Z", "2026-07-10T15:00:00Z",
                new BigDecimal("74.50"), new BigDecimal("76.20"), new BigDecimal("1"),
                new BigDecimal("170.00"), "€", "DFB", "DEAL");
        var summary = new IGTradeHistoryService.TradeHistorySummary(
                1, 1, 0, 0, new BigDecimal("100.0"),
                new BigDecimal("170.00"), new BigDecimal("170.00"),
                new BigDecimal("170.00"), new BigDecimal("170.00"), "€");
        var breakdown = new IGTradeHistoryService.InstrumentBreakdown(
                "Oil - Brent Crude", "CC.D.LCO.USS.IP", 1, 1, 0,
                new BigDecimal("100.0"), new BigDecimal("170.00"), new BigDecimal("170.00"), "€");
        var response = new IGTradeHistoryService.TradeHistoryResponse(
                true, "IG_LIVE", null, "2026-04-21", "2026-07-20",
                summary, List.of(breakdown), List.of(tx));

        when(igTradeHistoryService.getTradeHistory(90, null, null)).thenReturn(response);

        mockMvc.perform(get("/api/trading/ig-history"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(true))
            .andExpect(jsonPath("$.source").value("IG_LIVE"))
            .andExpect(jsonPath("$.summary.totalTrades").value(1))
            .andExpect(jsonPath("$.summary.winRatePct").value(100.0))
            .andExpect(jsonPath("$.summary.netPnl").value(170.0))
            .andExpect(jsonPath("$.byInstrument[0].epic").value("CC.D.LCO.USS.IP"))
            .andExpect(jsonPath("$.transactions[0].reference").value("DIAAAABRENT01"));
    }

    @Test
    void igHistory_whenDisabled_returnsClearDisabledPayload() throws Exception {
        var empty = new IGTradeHistoryService.TradeHistorySummary(
                0, 0, 0, 0, new BigDecimal("0.0"),
                new BigDecimal("0.00"), new BigDecimal("0.00"), null, null, "€");
        var response = new IGTradeHistoryService.TradeHistoryResponse(
                false, "DISABLED", "IG API is disabled.", "2026-06-20", "2026-07-20",
                empty, List.of(), List.of());

        when(igTradeHistoryService.getTradeHistory(30, LocalDate.of(2026, 6, 20), LocalDate.of(2026, 7, 20)))
                .thenReturn(response);

        mockMvc.perform(get("/api/trading/ig-history")
                .param("days", "30")
                .param("from", "2026-06-20")
                .param("to", "2026-07-20"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.enabled").value(false))
            .andExpect(jsonPath("$.source").value("DISABLED"))
            .andExpect(jsonPath("$.transactions").isEmpty());
    }

    @Test
    void igHistory_whenFromAfterTo_returnsBadRequest() throws Exception {
        mockMvc.perform(get("/api/trading/ig-history")
                .param("from", "2026-07-20")
                .param("to", "2026-07-01"))
            .andExpect(status().isBadRequest());
    }

    @Test
    void activateKillSwitch_returnsConfirmation() throws Exception {
        mockMvc.perform(post("/api/trading/kill-switch/activate"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("KILL SWITCH ACTIVATED — all auto-trading stopped"));
    }

    @Test
    void deactivateKillSwitch_returnsConfirmation() throws Exception {
        mockMvc.perform(post("/api/trading/kill-switch/deactivate"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("Kill switch deactivated"));
    }
}
