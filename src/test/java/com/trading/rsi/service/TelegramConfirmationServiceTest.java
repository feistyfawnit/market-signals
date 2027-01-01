package com.trading.rsi.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TelegramConfirmationServiceTest {

    @Mock
    private WebClient telegramClient;

    @Mock
    private TelegramNotificationService telegramNotificationService;

    private TelegramConfirmationService service;

    @BeforeEach
    void setUp() {
        service = new TelegramConfirmationService(telegramClient, telegramNotificationService);
        ReflectionTestUtils.setField(service, "botToken", "12345:valid-token");
        ReflectionTestUtils.setField(service, "chatIds", "999999");
        ReflectionTestUtils.setField(service, "confirmationTimeoutSeconds", 5L);
    }

    @Test
    void awaitConfirmation_telegramDisabled_failsClosed() {
        when(telegramNotificationService.isEnabled()).thenReturn(false);

        boolean approved = service.awaitConfirmation("SOLUSDT", "BUY", new BigDecimal("150"));

        assertFalse(approved);
        verifyNoInteractions(telegramClient);
    }

    @Test
    void awaitConfirmation_missingBotToken_failsClosed() {
        when(telegramNotificationService.isEnabled()).thenReturn(true);
        ReflectionTestUtils.setField(service, "botToken", "   ");

        boolean approved = service.awaitConfirmation("SOLUSDT", "BUY", new BigDecimal("150"));

        assertFalse(approved);
        verifyNoInteractions(telegramClient);
    }

    @Test
    void awaitConfirmation_missingChatIds_failsClosed() {
        when(telegramNotificationService.isEnabled()).thenReturn(true);
        ReflectionTestUtils.setField(service, "chatIds", " , ");

        boolean approved = service.awaitConfirmation("SOLUSDT", "BUY", new BigDecimal("150"));

        assertFalse(approved);
        verifyNoInteractions(telegramClient);
    }
}
