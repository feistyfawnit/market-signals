package com.trading.rsi.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class IGTradeHistoryServiceTest {

    private static final Clock FIXED_CLOCK =
            Clock.fixed(Instant.parse("2026-07-20T12:00:00Z"), ZoneOffset.UTC);

    @Test
    void getTradeHistory_whenIgDisabledAndNoDemo_returnsDisabledResponse() {
        IGAuthService authService = mock(IGAuthService.class);
        when(authService.isEnabled()).thenReturn(false);

        IGTradeHistoryService service = new IGTradeHistoryService(authService, false, FIXED_CLOCK);
        var result = service.getTradeHistory(90, null, null);

        assertThat(result.enabled()).isFalse();
        assertThat(result.source()).isEqualTo("DISABLED");
        assertThat(result.message()).contains("IG_ENABLED=true");
        assertThat(result.from()).isEqualTo("2026-04-21");
        assertThat(result.to()).isEqualTo("2026-07-20");
        assertThat(result.summary().totalTrades()).isZero();
        assertThat(result.byInstrument()).isEmpty();
        assertThat(result.transactions()).isEmpty();
    }

    @Test
    void getTradeHistory_whenDemoModeEnabled_returnsDemoTradesIncludingBrentOilAndRespectsDateRange() {
        IGAuthService authService = mock(IGAuthService.class);
        when(authService.isEnabled()).thenReturn(false);

        IGTradeHistoryService service = new IGTradeHistoryService(authService, true, FIXED_CLOCK);
        var ninetyDays = service.getTradeHistory(90, null, null);
        var thirtyDays = service.getTradeHistory(30, null, null);

        assertThat(ninetyDays.enabled()).isTrue();
        assertThat(ninetyDays.source()).isEqualTo("DEMO");
        assertThat(ninetyDays.summary().totalTrades()).isGreaterThan(thirtyDays.summary().totalTrades());
        assertThat(ninetyDays.byInstrument())
                .anySatisfy(b -> {
                    assertThat(b.instrumentName()).containsIgnoringCase("Brent");
                    assertThat(b.epic()).isEqualTo("CC.D.LCO.USS.IP");
                    assertThat(b.trades()).isGreaterThanOrEqualTo(4);
                });
    }

    @Test
    void getTradeHistory_whenIgEnabled_parsesTransactionsEnrichesEpicsAndComputesSummary() {
        List<ClientRequest> capturedRequests = new ArrayList<>();
        String txJson = """
                {
                  "transactions": [
                    {
                      "date": "2026-07-18",
                      "dateUtc": "2026-07-18T14:22:11",
                      "openDateUtc": "2026-07-18T09:10:00",
                      "instrumentName": "Oil - Brent Crude",
                      "period": "DFB",
                      "profitAndLoss": "€142.50",
                      "transactionType": "DEAL",
                      "reference": "DIAAAABRENT99",
                      "openLevel": "75.10",
                      "closeLevel": "76.525",
                      "size": "+1",
                      "currency": "€",
                      "cashTransaction": false
                    },
                    {
                      "date": "2026-07-16",
                      "dateUtc": "2026-07-16T17:05:00",
                      "openDateUtc": "2026-07-16T13:00:00",
                      "instrumentName": "Oil - Brent Crude",
                      "period": "DFB",
                      "profitAndLoss": "€-42.50",
                      "transactionType": "DEAL",
                      "reference": "DIAAAABRENT98",
                      "openLevel": "77.00",
                      "closeLevel": "77.425",
                      "size": "-1",
                      "currency": "€",
                      "cashTransaction": false
                    },
                    {
                      "date": "2026-07-15",
                      "dateUtc": "2026-07-15T18:30:00",
                      "openDateUtc": "2026-07-15T15:00:00",
                      "instrumentName": "US 500",
                      "period": "DFB",
                      "profitAndLoss": "€50.00",
                      "transactionType": "DEAL",
                      "reference": "DIAAAASP99",
                      "openLevel": "6050.0",
                      "closeLevel": "6100.0",
                      "size": "+1",
                      "currency": "€",
                      "cashTransaction": false
                    },
                    {
                      "date": "2026-07-14",
                      "dateUtc": "2026-07-14T10:00:00",
                      "instrumentName": "Funding",
                      "profitAndLoss": "€1000.00",
                      "transactionType": "DEPO",
                      "reference": "DEPO1",
                      "currency": "€",
                      "cashTransaction": true
                    }
                  ]
                }
                """;
        String activityJson = """
                {
                  "activities": [
                    { "dealId": "DIAAAABRENT99", "epic": "CC.D.LCO.USS.IP", "type": "POSITION" },
                    { "dealId": "DIAAAASP99", "epic": "IX.D.SPTRD.DAILY.IP", "type": "POSITION" }
                  ]
                }
                """;

        ExchangeFunction exchange = request -> {
            capturedRequests.add(request);
            String path = request.url().getPath();
            String body = path.contains("/history/activity") ? activityJson : txJson;
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(body)
                    .build());
        };

        IGAuthService authService = mockIgAuth(exchange);
        IGTradeHistoryService service = new IGTradeHistoryService(authService, false, FIXED_CLOCK);

        var result = service.getTradeHistory(30, LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 20));

        assertThat(result.enabled()).isTrue();
        assertThat(result.source()).isEqualTo("IG_LIVE");
        assertThat(result.message()).isNull();
        assertThat(result.transactions()).hasSize(3);
        assertThat(result.summary().totalTrades()).isEqualTo(3);
        assertThat(result.summary().wins()).isEqualTo(2);
        assertThat(result.summary().losses()).isEqualTo(1);
        assertThat(result.summary().winRatePct()).isEqualByComparingTo("66.7");
        assertThat(result.summary().netPnl()).isEqualByComparingTo("150.00");
        assertThat(result.summary().avgPnl()).isEqualByComparingTo("50.00");
        assertThat(result.summary().bestTrade()).isEqualByComparingTo("142.50");
        assertThat(result.summary().worstTrade()).isEqualByComparingTo("-42.50");
        assertThat(result.summary().currency()).isEqualTo("€");

        var first = result.transactions().get(0);
        assertThat(first.reference()).isEqualTo("DIAAAABRENT99");
        assertThat(first.epic()).isEqualTo("CC.D.LCO.USS.IP");
        assertThat(first.direction()).isEqualTo("LONG");
        assertThat(first.closeDateUtc()).isEqualTo("2026-07-18T14:22:11Z");

        var second = result.transactions().get(1);
        assertThat(second.direction()).isEqualTo("SHORT");
        assertThat(second.profitAndLoss()).isEqualByComparingTo("-42.50");

        assertThat(result.byInstrument()).hasSize(2);
        assertThat(result.byInstrument().get(0).instrumentName()).isEqualTo("Oil - Brent Crude");
        assertThat(result.byInstrument().get(0).netPnl()).isEqualByComparingTo("100.00");

        assertThat(capturedRequests).hasSize(2);
        assertThat(capturedRequests.get(0).headers().getFirst("Version")).isEqualTo("2");
        assertThat(capturedRequests.get(0).url().getQuery()).contains("type=ALL_DEAL", "pageSize=200");
        assertThat(capturedRequests.get(1).headers().getFirst("Version")).isEqualTo("3");
    }

    @Test
    void getTradeHistory_whenActivityEndpointFails_stillReturnsTransactions() {
        String txJson = """
                {
                  "transactions": [
                    {
                      "dateUtc": "2026-07-18T14:22:11",
                      "instrumentName": "Oil - Brent Crude",
                      "profitAndLoss": "€80.00",
                      "transactionType": "DEAL",
                      "reference": "REF1",
                      "openLevel": "75.0",
                      "closeLevel": "75.8",
                      "size": "+1",
                      "currency": "€",
                      "cashTransaction": false
                    }
                  ]
                }
                """;
        ExchangeFunction exchange = request -> {
            if (request.url().getPath().contains("/history/activity")) {
                return Mono.just(ClientResponse.create(HttpStatus.INTERNAL_SERVER_ERROR).build());
            }
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(txJson)
                    .build());
        };

        IGTradeHistoryService service = new IGTradeHistoryService(mockIgAuth(exchange), false, FIXED_CLOCK);
        var result = service.getTradeHistory(90, null, null);

        assertThat(result.source()).isEqualTo("IG_LIVE");
        assertThat(result.transactions()).hasSize(1);
        assertThat(result.transactions().get(0).epic()).isEqualTo("CC.D.LCO.USS.IP");
    }

    @Test
    void getTradeHistory_whenTransactionsReturns401_invalidatesSessionAndRetries() {
        AtomicInteger txCalls = new AtomicInteger();
        ExchangeFunction exchange = request -> {
            if (request.url().getPath().contains("/history/transactions") && txCalls.incrementAndGet() == 1) {
                return Mono.just(ClientResponse.create(HttpStatus.UNAUTHORIZED).build());
            }
            String body = request.url().getPath().contains("/history/activity")
                    ? "{\"activities\":[]}"
                    : "{\"transactions\":[]}";
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(body)
                    .build());
        };

        IGAuthService authService = mockIgAuth(exchange);
        IGTradeHistoryService service = new IGTradeHistoryService(authService, false, FIXED_CLOCK);
        var result = service.getTradeHistory(90, null, null);

        verify(authService).invalidateSession();
        assertThat(txCalls.get()).isEqualTo(2);
        assertThat(result.source()).isEqualTo("IG_LIVE");
    }

    @Test
    void getTradeHistory_whenSessionUnavailable_returnsErrorWithoutCrashing() {
        IGAuthService authService = mock(IGAuthService.class);
        when(authService.isEnabled()).thenReturn(true);
        when(authService.getSession()).thenReturn(null);

        IGTradeHistoryService service = new IGTradeHistoryService(authService, false, FIXED_CLOCK);
        var result = service.getTradeHistory(90, null, null);

        assertThat(result.enabled()).isTrue();
        assertThat(result.source()).isEqualTo("ERROR");
        assertThat(result.message()).contains("session unavailable");
    }

    @Test
    void parseMoney_handlesCurrencySymbolsSignsAndCommas() {
        assertThat(IGTradeHistoryService.parseMoney("€142.50")).isEqualByComparingTo(new BigDecimal("142.50"));
        assertThat(IGTradeHistoryService.parseMoney("-€45.20")).isEqualByComparingTo(new BigDecimal("-45.20"));
        assertThat(IGTradeHistoryService.parseMoney("€-45.20")).isEqualByComparingTo(new BigDecimal("-45.20"));
        assertThat(IGTradeHistoryService.parseMoney("£1,234.56")).isEqualByComparingTo(new BigDecimal("1234.56"));
        assertThat(IGTradeHistoryService.parseMoney("")).isNull();
    }

    private static IGAuthService mockIgAuth(ExchangeFunction exchange) {
        WebClient client = WebClient.builder()
                .baseUrl("https://demo-api.ig.com/gateway/deal")
                .exchangeFunction(exchange)
                .build();
        IGAuthService authService = mock(IGAuthService.class);
        when(authService.isEnabled()).thenReturn(true);
        when(authService.getApiKey()).thenReturn("test-api-key");
        when(authService.getClient()).thenReturn(client);
        when(authService.getSession()).thenReturn(new IGAuthService.IGSession("cst-token", "sec-token"));
        return authService;
    }
}
