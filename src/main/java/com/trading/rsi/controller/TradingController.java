package com.trading.rsi.controller;

import com.trading.rsi.service.IGTradeHistoryService;
import com.trading.rsi.service.IGTradingService;
import com.trading.rsi.service.TelegramConfirmationService;
import com.trading.rsi.service.TelegramNotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

@RestController
@RequestMapping("/api/trading")
@RequiredArgsConstructor
public class TradingController {

    private final IGTradingService tradingService;
    private final IGTradeHistoryService igTradeHistoryService;
    private final TelegramNotificationService telegramNotificationService;
    private final TelegramConfirmationService telegramConfirmationService;

    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> status() {
        return ResponseEntity.ok(Map.of(
                "autoExecutionEnabled", tradingService.isAutoExecutionEnabled(),
                "killSwitchActive", tradingService.isKillSwitchActive()
        ));
    }

    @GetMapping("/ig-history")
    public ResponseEntity<IGTradeHistoryService.TradeHistoryResponse> igHistory(
            @RequestParam(defaultValue = "90") int days,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "'from' date must not be after 'to' date");
        }
        return ResponseEntity.ok(igTradeHistoryService.getTradeHistory(days, from, to));
    }

    @PostMapping("/kill-switch/activate")
    public ResponseEntity<Map<String, String>> activateKillSwitch() {
        tradingService.activateKillSwitch();
        return ResponseEntity.ok(Map.of("status", "KILL SWITCH ACTIVATED — all auto-trading stopped"));
    }

    @PostMapping("/kill-switch/deactivate")
    public ResponseEntity<Map<String, String>> deactivateKillSwitch() {
        tradingService.deactivateKillSwitch();
        return ResponseEntity.ok(Map.of("status", "Kill switch deactivated"));
    }

    @PostMapping("/test-telegram")
    public ResponseEntity<Map<String, String>> testTelegram() {
        if (!telegramNotificationService.isEnabled()) {
            return ResponseEntity.ok(Map.of("status", "Telegram not enabled"));
        }
        telegramNotificationService.send("🧪 Test notification", "Market signals Telegram is working correctly.");
        return ResponseEntity.ok(Map.of("status", "Test notification sent"));
    }

    @PostMapping("/test-confirm")
    public ResponseEntity<Map<String, String>> testConfirm(
            @RequestParam(defaultValue = "SOLUSDT") String symbol,
            @RequestParam(defaultValue = "BUY") String direction,
            @RequestParam(defaultValue = "94.50") BigDecimal price) {
        if (!telegramNotificationService.isEnabled()) {
            return ResponseEntity.ok(Map.of("status", "Telegram not enabled"));
        }
        telegramConfirmationService.sendTestKeyboard(symbol, direction, price);
        return ResponseEntity.ok(Map.of("status", "Confirmation keyboard sent — check Telegram, respond within 2 min"));
    }
}
