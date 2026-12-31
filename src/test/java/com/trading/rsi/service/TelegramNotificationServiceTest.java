package com.trading.rsi.service;

import io.netty.handler.timeout.ReadTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;

class TelegramNotificationServiceTest {

    @Test
    void failureDescriptionOmitsBotTokenAndRetainsUsefulDetails() {
        URI uri = URI.create("https://api.telegram.org/botTEST_TOKEN/sendMessage");
        var request = new MockClientHttpRequest(HttpMethod.POST, uri);
        var httpError = WebClientResponseException.create(
                401, "Unauthorized", HttpHeaders.EMPTY, null, null, request);
        var timeout = new WebClientRequestException(
                ReadTimeoutException.INSTANCE, request.getMethod(), uri, HttpHeaders.EMPTY);

        assertThat(httpError.getMessage()).contains("TEST_TOKEN");
        assertThat(TelegramNotificationService.describeFailure(httpError)).isEqualTo("HTTP 401");
        assertThat(TelegramNotificationService.describeFailure(timeout)).isEqualTo("ReadTimeoutException");
    }
}
