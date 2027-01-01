package com.trading.rsi.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static com.trading.rsi.service.TelegramNotificationService.describeFailure;

/**
 * Sends Telegram inline keyboard confirmation messages before live trades are executed.
 * Callback queries are dispatched here from {@link TelegramBotCommandService}'s single
 * {@code getUpdates} polling loop so confirmations and bot commands share one offset.
 *
 * Flow:
 *  1. awaitConfirmation() sends the keyboard and blocks the calling (async) thread
 *  2. handleCallbackQuery() completes the CompletableFuture when a button is pressed
 *  3. If no response within timeout, auto-skips the trade
 */
@Service
@Slf4j
public class TelegramConfirmationService {

    private final WebClient telegramClient;
    private final TelegramNotificationService telegramNotificationService;

    @Value("${notifications.telegram.bot-token:}")
    private String botToken;

    @Value("${notifications.telegram.chat-ids:}")
    private String chatIds;

    // How long to wait for a CONFIRM/SKIP button press before auto-skipping. Raised 120s→300s
    // (Jun 20 2026): 2 min was too tight for a mobile push → unlock → decide flow, causing
    // missed entries (a SOL dip that the sim caught +€32 was entered late manually for a ~€50
    // loss). 5 min keeps the entry close enough to the signal price while giving real reaction
    // time. Override with TRADING_CONFIRMATION_TIMEOUT_SECONDS.
    @Value("${trading.confirmation.timeout-seconds:300}")
    private long confirmationTimeoutSeconds;

    private final ConcurrentHashMap<String, Pending> pending = new ConcurrentHashMap<>();

    public TelegramConfirmationService(@Qualifier("telegramClient") WebClient telegramClient,
                                       TelegramNotificationService telegramNotificationService) {
        this.telegramClient = telegramClient;
        this.telegramNotificationService = telegramNotificationService;
    }

    /**
     * Handles an inline-keyboard callback query dispatched from the shared Telegram poller.
     */
    public void handleCallbackQuery(String callbackQueryId, String data, Long chatId, Long messageId) {
        if (data == null) return;
        boolean confirmed = data.endsWith(":confirm");
        boolean skip = data.endsWith(":skip");
        if (!confirmed && !skip) return;
        String key = data.substring(0, data.lastIndexOf(':'));
        Pending p = pending.get(key);
        if (p != null && !p.future.isDone()) {
            p.future.complete(confirmed);
            answerCallback(callbackQueryId, confirmed ? "\u2705 Trade confirmed" : "\u23ed Trade skipped");
            finalizeMessage(chatId, messageId, p, confirmed);
            log.info("Trade confirmation received: key={} confirmed={}", key, confirmed);
        }
    }

    /**
     * Sends an inline keyboard to Telegram and blocks the calling thread for up to
     * {@code confirmationTimeoutSeconds} waiting for a CONFIRM/SKIP response.
     * Returns true to execute, false to skip.
     * If Telegram is not enabled, returns true immediately (auto-execute).
     */
    public boolean awaitConfirmation(String symbol, String direction, BigDecimal price) {
        if (!telegramNotificationService.isEnabled()) {
            log.debug("Telegram not enabled — auto-confirming trade {} {}", direction, symbol);
            return true;
        }
        String key = UUID.randomUUID().toString();
        Pending p = new Pending(new CompletableFuture<>());
        pending.put(key, p);
        try {
            sendInlineKeyboard(symbol, direction, price, key, p);
            log.info("Awaiting Telegram confirmation for {} {} @ {} (key={}, timeout={}s)",
                    direction, symbol, price, key, confirmationTimeoutSeconds);
            return p.future.get(confirmationTimeoutSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            log.info("Confirmation timed out for {} {} — auto-skipping", direction, symbol);
            return false;
        } catch (Exception e) {
            log.error("Confirmation await error for {} {}: {}", direction, symbol, e.getMessage());
            return false;
        } finally {
            pending.remove(key);
        }
    }

    /**
     * Sends the inline keyboard without blocking — for the /test-confirm endpoint.
     * Registers a real pending entry so pressing the button still shows a response in Telegram.
     * Auto-expires after {@code confirmationTimeoutSeconds}.
     */
    public void sendTestKeyboard(String symbol, String direction, BigDecimal price) {
        if (!telegramNotificationService.isEnabled()) {
            log.warn("Telegram not enabled — test keyboard not sent");
            return;
        }
        String key = "TEST_" + UUID.randomUUID();
        Pending p = new Pending(new CompletableFuture<>());
        pending.put(key, p);
        sendInlineKeyboard(symbol, direction, price, key, p);
        CompletableFuture.delayedExecutor(confirmationTimeoutSeconds, TimeUnit.SECONDS)
                .execute(() -> { pending.remove(key); p.future.completeExceptionally(new TimeoutException("test expired")); });
        log.info("Test confirmation keyboard sent for {} {} @ {}", direction, symbol, price);
    }

    private void sendInlineKeyboard(String symbol, String direction, BigDecimal price, String key, Pending p) {
        if (botToken.isBlank()) return;
        String chatId = Arrays.stream(chatIds.split(","))
                .map(String::trim).filter(s -> !s.isBlank()).findFirst().orElse("");
        if (chatId.isBlank()) return;

        String emoji = "BUY".equals(direction) ? "\uD83D\uDFE2" : "\uD83D\uDD34";
        String text = String.format("%s %s %s @ %s\n\nConfirm trade? Auto-skips in 2 min.",
                emoji, direction, symbol, price.stripTrailingZeros().toPlainString());
        p.prompt = text;

        Map<String, Object> payload = Map.of(
                "chat_id", chatId,
                "text", text,
                "reply_markup", Map.of("inline_keyboard", List.of(List.of(
                        Map.of("text", "\u2705 CONFIRM", "callback_data", key + ":confirm"),
                        Map.of("text", "\u23ed SKIP",    "callback_data", key + ":skip")
                )))
        );
        post("sendMessage", payload)
                .doOnError(e -> log.error("Failed to send confirmation keyboard: {}", describeFailure(e)))
                .onErrorResume(e -> Mono.empty())
                .subscribe();
    }

    /**
     * Rewrites the prompt message to show the decision and strips the inline keyboard,
     * so the user gets a persistent confirmation and can't press the button twice.
     */
    private void finalizeMessage(Long chatId, Long messageId, Pending p, boolean confirmed) {
        if (botToken.isBlank() || chatId == null || messageId == null) return;
        String decision = confirmed ? "\n\n\u2705 CONFIRMED \u2014 placing trade\u2026" : "\n\n\u23ed SKIPPED";
        String newText = (p.prompt != null ? p.prompt : "Trade") + decision;
        Map<String, Object> payload = Map.of(
                "chat_id", chatId,
                "message_id", messageId,
                "text", newText
        );
        post("editMessageText", payload)
                .doOnError(e -> log.warn("editMessageText failed: {}", describeFailure(e)))
                .onErrorResume(e -> Mono.empty())
                .subscribe();
    }

    private void answerCallback(String callbackQueryId, String text) {
        if (botToken.isBlank() || callbackQueryId == null) return;
        post("answerCallbackQuery", Map.of("callback_query_id", callbackQueryId, "text", text))
                .doOnError(e -> log.warn("answerCallbackQuery failed: {}", describeFailure(e)))
                .onErrorResume(e -> Mono.empty())
                .subscribe();
    }

    private Mono<String> post(String method, Map<String, Object> payload) {
        return telegramClient.post()
                .uri("/bot" + botToken + "/" + method)
                .bodyValue(payload)
                .retrieve()
                .bodyToMono(String.class);
    }

    private static class Pending {
        private final CompletableFuture<Boolean> future;
        private volatile String prompt;
        private Pending(CompletableFuture<Boolean> future) {
            this.future = future;
        }
    }
}
