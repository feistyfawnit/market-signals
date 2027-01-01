package com.trading.rsi.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@Slf4j
public class TelegramNotificationService {

    private final WebClient telegramClient;

    @Value("${notifications.telegram.enabled:false}")
    private boolean enabled;

    @Value("${notifications.telegram.bot-token:}")
    private String botToken;

    @Value("${notifications.telegram.chat-ids:}")
    private String chatIds;

    private static final int MAX_LENGTH = 4096;

    public TelegramNotificationService(@Qualifier("telegramClient") WebClient telegramClient) {
        this.telegramClient = telegramClient;
    }

    public boolean isEnabled() {
        return enabled && !botToken.isBlank() && !chatIds.isBlank();
    }

    public Set<String> getAllowedChatIds() {
        if (chatIds == null || chatIds.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(chatIds.split(","))
                .map(String::trim)
                .filter(id -> !id.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }

    public boolean isAllowedChat(long chatId) {
        return getAllowedChatIds().contains(String.valueOf(chatId));
    }

    public void send(String title, String body) {
        if (!isEnabled()) return;

        String text = truncate(title + "\n\n" + body);

        List<String> recipients = Arrays.stream(chatIds.split(","))
                .map(String::trim)
                .filter(id -> !id.isBlank())
                .toList();

        for (String chatId : recipients) {
            Map<String, String> payload = Map.of("chat_id", chatId, "text", text, "parse_mode", "HTML");
            telegramClient.post()
                    .uri("/bot" + botToken + "/sendMessage")
                    .bodyValue(payload)
                    .retrieve()
                    .bodyToMono(String.class)
                    .doOnSuccess(r -> log.info("Telegram notification sent to {}: {}", chatId, title))
                    .doOnError(e -> log.error("Failed to send Telegram to {}: {}", chatId, describeFailure(e)))
                    .onErrorResume(e -> Mono.empty())
                    .subscribe();
        }
    }

    public void sendPlainText(long chatId, String text) {
        if (!isEnabled()) return;

        Map<String, Object> payload = Map.of(
                "chat_id", String.valueOf(chatId),
                "text", truncate(text)
        );
        telegramClient.post()
                .uri("/bot" + botToken + "/sendMessage")
                .bodyValue(payload)
                .retrieve()
                .bodyToMono(String.class)
                .doOnError(e -> log.error("Failed to send Telegram reply to {}: {}", chatId, describeFailure(e)))
                .onErrorResume(e -> Mono.empty())
                .subscribe();
    }

    private static String truncate(String text) {
        if (text.length() > MAX_LENGTH) {
            return text.substring(0, MAX_LENGTH - 3) + "...";
        }
        return text;
    }

    static String describeFailure(Throwable error) {
        if (error instanceof WebClientResponseException response) {
            return "HTTP " + response.getStatusCode().value();
        }
        Throwable cause = error.getCause();
        return (cause != null ? cause : error).getClass().getSimpleName();
    }
}
