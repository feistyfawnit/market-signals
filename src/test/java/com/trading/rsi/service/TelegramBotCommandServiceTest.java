package com.trading.rsi.service;

import com.trading.rsi.domain.Instrument;
import com.trading.rsi.domain.PositionOutcome;
import com.trading.rsi.domain.SignalLog;
import com.trading.rsi.repository.InstrumentRepository;
import com.trading.rsi.repository.PositionOutcomeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TelegramBotCommandServiceTest {

    private static final long ALLOWED_CHAT_ID = 12345L;
    private static final long UNAUTHORIZED_CHAT_ID = 99999L;

    @Mock
    private ExchangeFunction exchangeFunction;
    @Mock
    private TelegramNotificationService telegramNotificationService;
    @Mock
    private TelegramConfirmationService telegramConfirmationService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private IGTradingService igTradingService;
    @Mock
    private InstrumentRepository instrumentRepository;
    @Mock
    private PositionOutcomeRepository positionOutcomeRepository;

    private TelegramBotCommandService service;

    @BeforeEach
    void setUp() {
        WebClient webClient = WebClient.builder().exchangeFunction(exchangeFunction).build();
        service = new TelegramBotCommandService(
                webClient,
                telegramNotificationService,
                telegramConfirmationService,
                notificationService,
                igTradingService,
                instrumentRepository,
                positionOutcomeRepository
        );
        ReflectionTestUtils.setField(service, "botToken", "SECRET_BOT_TOKEN");
        lenient().when(telegramNotificationService.isEnabled()).thenReturn(true);
        lenient().when(telegramNotificationService.isAllowedChat(ALLOWED_CHAT_ID)).thenReturn(true);
        lenient().when(telegramNotificationService.isAllowedChat(UNAUTHORIZED_CHAT_ID)).thenReturn(false);
    }

    @Test
    void pollUpdates_doesNotPollWhenTelegramDisabled() {
        when(telegramNotificationService.isEnabled()).thenReturn(false);

        service.pollUpdates();

        verifyNoInteractions(exchangeFunction);
    }

    @Test
    void unauthorizedChatMessage_isSilentlyIgnored() {
        service.processUpdate(messageUpdate(1L, UNAUTHORIZED_CHAT_ID, "/kill on"));

        verify(telegramNotificationService, never()).sendPlainText(anyLong(), anyString());
        verifyNoInteractions(igTradingService, notificationService);
    }

    @Test
    void unauthorizedChatCallback_isSilentlyIgnored() {
        service.processUpdate(callbackUpdate(2L, "cb-unauth", "key-1:confirm", UNAUTHORIZED_CHAT_ID, 55L));

        verifyNoInteractions(telegramConfirmationService);
    }

    @Test
    void helpCommand_listsAvailableCommandsAndStripsBotMention() {
        service.processUpdate(messageUpdate(1L, ALLOWED_CHAT_ID, "/help@MarketSignalsBot"));

        String reply = captureReply(ALLOWED_CHAT_ID);
        assertThat(reply)
                .contains("/status")
                .contains("/positions")
                .contains("/notrade on|off")
                .contains("/mute <SYMBOL>")
                .contains("/unmute <SYMBOL>")
                .contains("/kill on|off")
                .contains("/help");
    }

    @Test
    void statusCommand_reportsRuntimeSummary() {
        when(igTradingService.isKillSwitchActive()).thenReturn(true);
        when(notificationService.isNoTradeModeActive()).thenReturn(true);
        when(instrumentRepository.findByEnabledTrue()).thenReturn(List.of(new Instrument(), new Instrument(), new Instrument()));
        when(positionOutcomeRepository.findByExitTimeIsNull()).thenReturn(List.of(new PositionOutcome()));
        when(notificationService.getMutedSymbols()).thenReturn(Set.of("ETHUSDT", "BTCUSDT"));

        service.processUpdate(messageUpdate(1L, ALLOWED_CHAT_ID, "/status"));

        String reply = captureReply(ALLOWED_CHAT_ID);
        assertThat(reply)
                .contains("Kill switch: ON")
                .contains("No-trade mode: ON")
                .contains("Enabled instruments: 3")
                .contains("Open positions: 1")
                .contains("Muted: BTCUSDT, ETHUSDT");
    }

    @Test
    void positionsCommand_whenEmpty_repliesNoOpenPositions() {
        when(positionOutcomeRepository.findByExitTimeIsNull()).thenReturn(List.of());

        service.processUpdate(messageUpdate(1L, ALLOWED_CHAT_ID, "/positions"));

        assertThat(captureReply(ALLOWED_CHAT_ID)).isEqualTo("No open positions");
    }

    @Test
    void positionsCommand_listsOpenPositions() {
        PositionOutcome liveLong = PositionOutcome.builder()
                .symbol("SOLUSDT")
                .signalType(SignalLog.SignalType.TREND_BUY_DIP)
                .isLong(true)
                .entryPrice(new BigDecimal("145.20000000"))
                .slPrice(new BigDecimal("142.10000000"))
                .tpPrice(new BigDecimal("151.40000000"))
                .igDealId("DEAL-1")
                .entryTime(Instant.now())
                .build();
        PositionOutcome paperShort = PositionOutcome.builder()
                .symbol("BTCUSDT")
                .signalType(SignalLog.SignalType.TREND_SELL_RALLY)
                .isLong(false)
                .entryPrice(new BigDecimal("65000.00000000"))
                .slPrice(new BigDecimal("66300.00000000"))
                .tpPrice(new BigDecimal("62400.00000000"))
                .entryTime(Instant.now())
                .build();
        when(positionOutcomeRepository.findByExitTimeIsNull()).thenReturn(List.of(liveLong, paperShort));

        service.processUpdate(messageUpdate(1L, ALLOWED_CHAT_ID, "/positions"));

        String reply = captureReply(ALLOWED_CHAT_ID);
        assertThat(reply)
                .contains("Open positions (2):")
                .contains("- SOLUSDT LONG @ 145.2 | SL 142.1 | TP 151.4 | LIVE")
                .contains("- BTCUSDT SHORT @ 65000 | SL 66300 | TP 62400 | PAPER");
    }

    @Test
    void noTradeCommand_togglesOnOffAndValidatesUsage() {
        service.processUpdate(messageUpdate(1L, ALLOWED_CHAT_ID, "/notrade on"));
        verify(notificationService).enableNoTradeMode();
        assertThat(captureReply(ALLOWED_CHAT_ID)).isEqualTo("No-trade mode: ON");

        service.processUpdate(messageUpdate(2L, ALLOWED_CHAT_ID, "/notrade off"));
        verify(notificationService).disableNoTradeMode();

        service.processUpdate(messageUpdate(3L, ALLOWED_CHAT_ID, "/notrade"));
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramNotificationService, org.mockito.Mockito.times(3))
                .sendPlainText(eq(ALLOWED_CHAT_ID), captor.capture());
        assertThat(captor.getAllValues().get(1)).isEqualTo("No-trade mode: OFF");
        assertThat(captor.getAllValues().get(2)).isEqualTo("Usage: /notrade on|off");
    }

    @Test
    void muteAndUnmuteCommands_normalizeSymbolAndValidateUsage() {
        service.processUpdate(messageUpdate(1L, ALLOWED_CHAT_ID, "/mute solusdt"));
        verify(notificationService).muteSymbol("SOLUSDT");

        service.processUpdate(messageUpdate(2L, ALLOWED_CHAT_ID, "/unmute SOLUSDT"));
        verify(notificationService).unmuteSymbol("SOLUSDT");

        service.processUpdate(messageUpdate(3L, ALLOWED_CHAT_ID, "/mute"));

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramNotificationService, org.mockito.Mockito.times(3))
                .sendPlainText(eq(ALLOWED_CHAT_ID), captor.capture());
        assertThat(captor.getAllValues()).containsExactly(
                "Muted SOLUSDT",
                "Unmuted SOLUSDT",
                "Usage: /mute <SYMBOL>"
        );
    }

    @Test
    void killCommand_togglesKillSwitchAndValidatesUsage() {
        service.processUpdate(messageUpdate(1L, ALLOWED_CHAT_ID, "/kill on"));
        verify(igTradingService).activateKillSwitch();

        service.processUpdate(messageUpdate(2L, ALLOWED_CHAT_ID, "/kill off"));
        verify(igTradingService).deactivateKillSwitch();

        service.processUpdate(messageUpdate(3L, ALLOWED_CHAT_ID, "/kill maybe"));

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramNotificationService, org.mockito.Mockito.times(3))
                .sendPlainText(eq(ALLOWED_CHAT_ID), captor.capture());
        assertThat(captor.getAllValues()).containsExactly(
                "Kill switch: ON (auto-trading stopped)",
                "Kill switch: OFF (auto-trading resumed)",
                "Usage: /kill on|off"
        );
    }

    @Test
    void nonCommandTextIsIgnoredAndUnknownCommandRepliesWithHelpHint() {
        service.processUpdate(messageUpdate(1L, ALLOWED_CHAT_ID, "just chatting"));
        verify(telegramNotificationService, never()).sendPlainText(anyLong(), anyString());

        service.processUpdate(messageUpdate(2L, ALLOWED_CHAT_ID, "/unknown"));
        assertThat(captureReply(ALLOWED_CHAT_ID))
                .isEqualTo("Unknown command. Send /help for available commands.");
    }

    @Test
    void pollUpdates_handlesCallbackQueriesAndCommandsWithSharedOffset() {
        when(igTradingService.isKillSwitchActive()).thenReturn(false);
        when(notificationService.isNoTradeModeActive()).thenReturn(false);
        when(instrumentRepository.findByEnabledTrue()).thenReturn(List.of());
        when(positionOutcomeRepository.findByExitTimeIsNull()).thenReturn(List.of());
        when(notificationService.getMutedSymbols()).thenReturn(Set.of());

        String firstResponseJson = """
                {
                  "ok": true,
                  "result": [
                    {
                      "update_id": 100,
                      "callback_query": {
                        "id": "cb-1",
                        "data": "trade-key-1:confirm",
                        "message": {
                          "message_id": 77,
                          "chat": { "id": 12345 }
                        }
                      }
                    },
                    {
                      "update_id": 101,
                      "message": {
                        "message_id": 78,
                        "chat": { "id": 12345 },
                        "text": "/status"
                      }
                    },
                    {
                      "update_id": 102,
                      "message": {
                        "message_id": 79,
                        "chat": { "id": 99999 },
                        "text": "/kill on"
                      }
                    }
                  ]
                }
                """;
        String secondResponseJson = """
                { "ok": true, "result": [] }
                """;

        List<String> requestedUris = new ArrayList<>();
        when(exchangeFunction.exchange(any(ClientRequest.class))).thenAnswer(inv -> {
            ClientRequest req = inv.getArgument(0);
            requestedUris.add(req.url().toString());
            String body = requestedUris.size() == 1 ? firstResponseJson : secondResponseJson;
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(body)
                    .build());
        });

        service.pollUpdates();
        service.pollUpdates();

        verify(telegramConfirmationService).handleCallbackQuery("cb-1", "trade-key-1:confirm", ALLOWED_CHAT_ID, 77L);
        verify(telegramNotificationService).sendPlainText(eq(ALLOWED_CHAT_ID), anyString());
        verify(igTradingService, never()).activateKillSwitch();

        assertThat(service.getLastUpdateId()).isEqualTo(102L);
        assertThat(requestedUris).hasSize(2);
        assertThat(requestedUris.get(0)).endsWith("/getUpdates?timeout=0&offset=0");
        assertThat(requestedUris.get(1)).endsWith("/getUpdates?timeout=0&offset=103");
    }

    private String captureReply(long chatId) {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramNotificationService).sendPlainText(eq(chatId), captor.capture());
        return captor.getValue();
    }

    private static TelegramBotCommandService.Update messageUpdate(long updateId, long chatId, String text) {
        TelegramBotCommandService.Chat chat = new TelegramBotCommandService.Chat();
        chat.setId(chatId);
        TelegramBotCommandService.Message msg = new TelegramBotCommandService.Message();
        msg.setMessageId(10L);
        msg.setChat(chat);
        msg.setText(text);
        TelegramBotCommandService.Update update = new TelegramBotCommandService.Update();
        update.setUpdateId(updateId);
        update.setMessage(msg);
        return update;
    }

    private static TelegramBotCommandService.Update callbackUpdate(
            long updateId, String callbackId, String data, long chatId, long messageId) {
        TelegramBotCommandService.Chat chat = new TelegramBotCommandService.Chat();
        chat.setId(chatId);
        TelegramBotCommandService.Message msg = new TelegramBotCommandService.Message();
        msg.setMessageId(messageId);
        msg.setChat(chat);
        TelegramBotCommandService.CallbackQuery cq = new TelegramBotCommandService.CallbackQuery();
        cq.setId(callbackId);
        cq.setData(data);
        cq.setMessage(msg);
        TelegramBotCommandService.Update update = new TelegramBotCommandService.Update();
        update.setUpdateId(updateId);
        update.setCallbackQuery(cq);
        return update;
    }
}
