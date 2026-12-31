package com.trading.rsi.controller;

import com.trading.rsi.domain.PositionOutcome;
import com.trading.rsi.domain.SignalLog;
import com.trading.rsi.repository.PositionOutcomeRepository;
import com.trading.rsi.service.PositionOutcomeService;
import com.trading.rsi.service.PositionReportService;
import com.trading.rsi.service.SignalGapService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/positions")
@RequiredArgsConstructor
public class PositionController {

    private final PositionOutcomeService positionOutcomeService;
    private final PositionReportService positionReportService;
    private final SignalGapService signalGapService;
    private final PositionOutcomeRepository positionOutcomeRepository;

    @GetMapping("/recent")
    public Map<String, List<PositionRow>> getRecentPositions() {
        return Map.of(
                "open", positionOutcomeRepository.findByExitTimeIsNull().stream()
                        .sorted(Comparator.comparing(PositionOutcome::getEntryTime).reversed())
                        .map(PositionRow::from)
                        .toList(),
                "closed", positionOutcomeRepository.findTop50ByExitTimeIsNotNullOrderByExitTimeDesc().stream()
                        .map(PositionRow::from)
                        .toList());
    }

    public record PositionRow(Long id, String symbol, SignalLog.SignalType signalType, boolean isLong,
                              Instant entryTime, BigDecimal entryPrice, Instant exitTime, BigDecimal exitPrice,
                              BigDecimal slPrice, BigDecimal tpPrice, BigDecimal pnlPct, boolean igLinked) {
        private static PositionRow from(PositionOutcome position) {
            return new PositionRow(position.getId(), position.getSymbol(), position.getSignalType(),
                    Boolean.TRUE.equals(position.getIsLong()), position.getEntryTime(), position.getEntryPrice(),
                    position.getExitTime(), position.getExitPrice(), position.getSlPrice(), position.getTpPrice(),
                    position.getPnlPct(), position.getIgDealId() != null);
        }
    }

    @GetMapping("/pnl-summary")
    public Map<String, Object> getPnlSummary() {
        return positionOutcomeService.getPnlSummary();
    }

    @GetMapping(value = "/pnl-report", produces = MediaType.TEXT_PLAIN_VALUE)
    public String getPnlReport() {
        return positionReportService.generateReport();
    }

    @GetMapping(value = "/pnl-report/csv", produces = "text/csv")
    public String getPnlCsv() {
        return positionReportService.generateCsv();
    }

    @GetMapping("/signal-gaps")
    public Map<String, Object> getSignalGaps() {
        return signalGapService.getSignalGapsReport();
    }

    @PostMapping("/recalculate")
    public Map<String, Object> recalculateClosedPositions() {
        int updated = positionOutcomeService.recalculateClosedPositions();
        return Map.of("status", "ok", "recalculated", updated);
    }
}
