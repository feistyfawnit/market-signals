package com.trading.rsi.service;

import com.trading.rsi.domain.Instrument;
import com.trading.rsi.domain.SignalLog;
import com.trading.rsi.event.SignalEvent;
import com.trading.rsi.model.RsiSignal;
import com.trading.rsi.repository.InstrumentRepository;
import com.trading.rsi.repository.PositionOutcomeRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IGTradingServiceTest {

    @Mock
    private IGAuthService authService;

    @Mock
    private InstrumentRepository instrumentRepository;

    @Mock
    private PositionOutcomeRepository positionOutcomeRepository;

    @Mock
    private TelegramConfirmationService telegramConfirmationService;

    @Mock
    private TelegramNotificationService telegramNotificationService;

    private IGTradingService service;

    @BeforeEach
    void setUp() {
        service = new IGTradingService(
                authService,
                instrumentRepository,
                positionOutcomeRepository,
                telegramConfirmationService,
                telegramNotificationService
        );
        ReflectionTestUtils.setField(service, "autoExecutionEnabled", true);
        ReflectionTestUtils.setField(service, "requireManualApproval", true);
        ReflectionTestUtils.setField(service, "confirmationOnlyEnabled", false);
        ReflectionTestUtils.setField(service, "maxConcurrentPositions", 2);
        ReflectionTestUtils.setField(service, "dailyLossLimitPercent", 2);
        ReflectionTestUtils.setField(service, "quietHoursEnabled", false);
    }

    private RsiSignal buyDipSignal(String symbol) {
        return RsiSignal.builder()
                .symbol(symbol)
                .instrumentName("Test")
                .signalType(SignalLog.SignalType.TREND_BUY_DIP)
                .currentPrice(new BigDecimal("5000"))
                .silent(false)
                .build();
    }

    @Test
    void handleSignalEvent_manualApprovalRejected_skipsTrade() {
        Instrument sp500 = Instrument.builder()
                .symbol("IX.D.SPTRD.DAILY.IP")
                .autoExecuteEnabled(false)
                .build();
        when(instrumentRepository.findBySymbol("IX.D.SPTRD.DAILY.IP")).thenReturn(Optional.of(sp500));
        when(authService.isEnabled()).thenReturn(true);
        when(positionOutcomeRepository.findByExitTimeIsNull()).thenReturn(List.of());
        when(telegramConfirmationService.awaitConfirmation(eq("IX.D.SPTRD.DAILY.IP"), eq("BUY"), any()))
                .thenReturn(false);

        service.handleSignalEvent(new SignalEvent(this, buyDipSignal("IX.D.SPTRD.DAILY.IP")));

        verify(telegramConfirmationService).awaitConfirmation(eq("IX.D.SPTRD.DAILY.IP"), eq("BUY"), any());
        verify(authService, never()).getSession();
    }

    @Test
    void handleSignalEvent_manualApprovalServiceMissing_failsClosed() {
        IGTradingService serviceWithoutConfirm = new IGTradingService(
                authService,
                instrumentRepository,
                positionOutcomeRepository,
                null,
                telegramNotificationService
        );
        ReflectionTestUtils.setField(serviceWithoutConfirm, "autoExecutionEnabled", true);
        ReflectionTestUtils.setField(serviceWithoutConfirm, "requireManualApproval", true);
        ReflectionTestUtils.setField(serviceWithoutConfirm, "confirmationOnlyEnabled", false);
        ReflectionTestUtils.setField(serviceWithoutConfirm, "maxConcurrentPositions", 2);
        ReflectionTestUtils.setField(serviceWithoutConfirm, "dailyLossLimitPercent", 2);
        ReflectionTestUtils.setField(serviceWithoutConfirm, "quietHoursEnabled", false);

        Instrument dax = Instrument.builder()
                .symbol("IX.D.DAX.DAILY.IP")
                .autoExecuteEnabled(false)
                .build();
        when(instrumentRepository.findBySymbol("IX.D.DAX.DAILY.IP")).thenReturn(Optional.of(dax));
        when(authService.isEnabled()).thenReturn(true);
        when(positionOutcomeRepository.findByExitTimeIsNull()).thenReturn(List.of());

        serviceWithoutConfirm.handleSignalEvent(new SignalEvent(this, buyDipSignal("IX.D.DAX.DAILY.IP")));

        verify(authService, never()).getSession();
    }

    @Test
    void handleSignalEvent_instrumentAutoExecute_skipsConfirmation() {
        Instrument sol = Instrument.builder()
                .symbol("SOLUSDT")
                .autoExecuteEnabled(true)
                .build();
        when(instrumentRepository.findBySymbol("SOLUSDT")).thenReturn(Optional.of(sol));
        when(authService.isEnabled()).thenReturn(true);
        when(positionOutcomeRepository.findByExitTimeIsNull()).thenReturn(List.of());
        when(authService.getSession()).thenReturn(null); // aborts cleanly inside executeTrade after passing approval

        service.handleSignalEvent(new SignalEvent(this, buyDipSignal("SOLUSDT")));

        verify(telegramConfirmationService, never()).awaitConfirmation(any(), any(), any());
        verify(authService).getSession();
    }
}
