package com.trading.rsi.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.trading.rsi.domain.PositionOutcome;
import com.trading.rsi.repository.InstrumentRepository;
import com.trading.rsi.repository.PositionOutcomeRepository;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import static com.trading.rsi.service.TelegramNotificationService.describeFailure;

/**
 * Single Telegram {@code getUpdates} poller and admin-only bot command handler.
 * Dispatches both inline-keyboard {@code callback_query} confirmations (to
 * {@link TelegramConfirmationService}) and admin text commands from chats
 * listed in {@code TELEGRAM_CHAT_IDS}. Unauthorized chats are silently ignored.
 */
@Service
@Slf4j
public class TelegramBotCommandService {

    private final WebClient telegramClient;
    private final TelegramNotificationService telegramNotificationService;
    private final TelegramConfirmationService telegramConfirmationService;
    private final NotificationService notificationService;
    private final IGTradingService igTradingService;
    private final InstrumentRepository instrumentRepository;
    private final PositionOutcomeRepository positionOutcomeRepository;

    @Value("${notifications.telegram.bot-token:}")
    private String botToken;

    private volatile long lastUpdateId = -1;

    public TelegramBotCommandService(@Qualifier("telegramClient") WebClient telegramClient,
                                     TelegramNotificationService telegramNotificationService,
                                     TelegramConfirmationService telegramConfirmationService,
                                     NotificationService notificationService,
                                     IGTradingService igTradingService,
                                     InstrumentRepository instrumentRepository,
                                     PositionOutcomeRepository positionOutcomeRepository) {
        this.telegramClient = telegramClient;
        this.telegramNotificationService = telegramNotificationService;
        this.telegramConfirmationService = telegramConfirmationService;
        this.notificationService = notificationService;
        this.igTradingService = igTradingService;
        this.instrumentRepository = instrumentRepository;
        this.positionOutcomeRepository = positionOutcomeRepository;
    }

    /**
     * Polls Telegram getUpdates every 5 seconds when Telegram is enabled.
     * No-op when TELEGRAM_ENABLED=false or credentials are missing.
     */
    @Scheduled(fixedDelay = 5000)
    public void pollUpdates() {
        if (!telegramNotificationService.isEnabled() || botToken == null || botToken.isBlank()) {
            return;
        }
        try {
            String url = "/bot" + botToken + "/getUpdates?timeout=0&offset=" + (lastUpdateId + 1);
            GetUpdatesResponse response = telegramClient
                    .get()
                    .uri(url)
                    .retrieve()
                    .bodyToMono(GetUpdatesResponse.class)
                    .block();
            if (response == null || !response.isOk() || response.getResult() == null) {
                return;
            }
            for (Update update : response.getResult()) {
                lastUpdateId = Math.max(lastUpdateId, update.getUpdateId());
                processUpdate(update);
            }
        } catch (Exception e) {
            log.error("Telegram update poll failed: {}", describeFailure(e));
        }
    }

    void processUpdate(Update update) {
        if (update == null) return;

        CallbackQuery cq = update.getCallbackQuery();
        if (cq != null) {
            Long chatId = (cq.getMessage() != null && cq.getMessage().getChat() != null)
                    ? cq.getMessage().getChat().getId()
                    : null;
            if (chatId == null || !telegramNotificationService.isAllowedChat(chatId)) {
                log.debug("Ignoring Telegram callback from unauthorized chat: {}", chatId);
                return;
            }
            telegramConfirmationService.handleCallbackQuery(
                    cq.getId(), cq.getData(), chatId, cq.getMessage().getMessageId());
            return;
        }

        Message msg = update.getMessage();
        if (msg == null || msg.getChat() == null || msg.getText() == null) {
            return;
        }
        long chatId = msg.getChat().getId();
        if (!telegramNotificationService.isAllowedChat(chatId)) {
            log.debug("Ignoring Telegram message from unauthorized chat: {}", chatId);
            return;
        }
        handleCommand(chatId, msg.getText());
    }

    void handleCommand(long chatId, String rawText) {
        String trimmed = rawText.trim();
        if (!trimmed.startsWith("/")) {
            return;
        }
        String[] parts = trimmed.split("\\s+");
        String command = parts[0].split("@", 2)[0].toLowerCase(Locale.ROOT);

        String reply = switch (command) {
            case "/help" -> formatHelp();
            case "/status" -> formatStatus();
            case "/positions" -> formatPositions();
            case "/notrade" -> handleNoTrade(parts);
            case "/mute" -> handleMute(parts, true);
            case "/unmute" -> handleMute(parts, false);
            case "/kill" -> handleKill(parts);
            default -> "Unknown command. Send /help for available commands.";
        };
        telegramNotificationService.sendPlainText(chatId, reply);
    }

    private String formatHelp() {
        return """
                Available commands:
                /status - Service status summary
                /positions - List open positions
                /notrade on|off - Toggle no-trade mode
                /mute <SYMBOL> - Mute alerts for a symbol
                /unmute <SYMBOL> - Unmute alerts for a symbol
                /kill on|off - Toggle trading kill switch
                /help - Show this help""";
    }

    private String formatStatus() {
        boolean killSwitch = igTradingService.isKillSwitchActive();
        boolean noTrade = notificationService.isNoTradeModeActive();
        int enabledInstruments = instrumentRepository.findByEnabledTrue().size();
        int openPositions = positionOutcomeRepository.findByExitTimeIsNull().size();
        Set<String> muted = notificationService.getMutedSymbols();

        StringBuilder sb = new StringBuilder();
        sb.append("Status:\n");
        sb.append("Kill switch: ").append(killSwitch ? "ON" : "OFF").append('\n');
        sb.append("No-trade mode: ").append(noTrade ? "ON" : "OFF").append('\n');
        sb.append("Enabled instruments: ").append(enabledInstruments).append('\n');
        sb.append("Open positions: ").append(openPositions);
        if (muted != null && !muted.isEmpty()) {
            String mutedList = muted.stream().sorted().collect(Collectors.joining(", "));
            sb.append("\nMuted: ").append(mutedList);
        }
        return sb.toString();
    }

    private String formatPositions() {
        List<PositionOutcome> open = positionOutcomeRepository.findByExitTimeIsNull();
        if (open.isEmpty()) {
            return "No open positions";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("Open positions (").append(open.size()).append("):");
        for (PositionOutcome p : open) {
            String direction = Boolean.FALSE.equals(p.getIsLong()) ? "SHORT" : "LONG";
            String mode = (p.getIgDealId() != null && !p.getIgDealId().isBlank()) ? "LIVE" : "PAPER";
            sb.append("\n- ")
              .append(p.getSymbol()).append(' ').append(direction)
              .append(" @ ").append(formatPrice(p.getEntryPrice()))
              .append(" | SL ").append(formatPrice(p.getSlPrice()))
              .append(" | TP ").append(formatPrice(p.getTpPrice()))
              .append(" | ").append(mode);
            if (p.getPnlPct() != null) {
                sb.append(" (").append(p.getPnlPct().stripTrailingZeros().toPlainString()).append("%)");
            }
        }
        return sb.toString();
    }

    private String handleNoTrade(String[] parts) {
        if (parts.length < 2) {
            return "Usage: /notrade on|off";
        }
        String arg = parts[1].toLowerCase(Locale.ROOT);
        if ("on".equals(arg)) {
            notificationService.enableNoTradeMode();
            return "No-trade mode: ON";
        }
        if ("off".equals(arg)) {
            notificationService.disableNoTradeMode();
            return "No-trade mode: OFF";
        }
        return "Usage: /notrade on|off";
    }

    private String handleMute(String[] parts, boolean mute) {
        if (parts.length < 2 || parts[1].isBlank()) {
            return mute ? "Usage: /mute <SYMBOL>" : "Usage: /unmute <SYMBOL>";
        }
        String symbol = parts[1].trim().toUpperCase(Locale.ROOT);
        if (mute) {
            notificationService.muteSymbol(symbol);
            return "Muted " + symbol;
        }
        notificationService.unmuteSymbol(symbol);
        return "Unmuted " + symbol;
    }

    private String handleKill(String[] parts) {
        if (parts.length < 2) {
            return "Usage: /kill on|off";
        }
        String arg = parts[1].toLowerCase(Locale.ROOT);
        if ("on".equals(arg)) {
            igTradingService.activateKillSwitch();
            return "Kill switch: ON (auto-trading stopped)";
        }
        if ("off".equals(arg)) {
            igTradingService.deactivateKillSwitch();
            return "Kill switch: OFF (auto-trading resumed)";
        }
        return "Usage: /kill on|off";
    }

    private static String formatPrice(BigDecimal price) {
        return price == null ? "n/a" : price.stripTrailingZeros().toPlainString();
    }

    long getLastUpdateId() {
        return lastUpdateId;
    }

    @Data
    static class GetUpdatesResponse {
        private boolean ok;
        private List<Update> result;
    }

    @Data
    static class Update {
        @JsonProperty("update_id")
        private long updateId;
        private Message message;
        @JsonProperty("callback_query")
        private CallbackQuery callbackQuery;
    }

    @Data
    static class CallbackQuery {
        private String id;
        private String data;
        private Message message;
    }

    @Data
    static class Message {
        @JsonProperty("message_id")
        private long messageId;
        private Chat chat;
        private String text;
    }

    @Data
    static class Chat {
        private long id;
    }
}
