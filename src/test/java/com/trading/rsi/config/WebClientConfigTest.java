package com.trading.rsi.config;

import io.netty.handler.timeout.ReadTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.http.client.reactive.ClientHttpConnectorAutoConfiguration;
import org.springframework.boot.autoconfigure.web.reactive.function.client.WebClientAutoConfiguration;
import org.springframework.boot.http.client.reactive.ClientHttpConnectorSettings;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;
import reactor.netty.DisposableServer;
import reactor.netty.http.server.HttpServer;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebClientConfigTest {

    @Test
    void bootConfiguredClientTimesOutWhenTheServerDoesNotRespond() {
        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withConfiguration(AutoConfigurations.of(
                        ClientHttpConnectorAutoConfiguration.class, WebClientAutoConfiguration.class))
                .withUserConfiguration(WebClientConfig.class)
                .withPropertyValues("spring.http.reactiveclient.read-timeout=500ms")
                .run(context -> {
                    assertThat(context.getBean(ClientHttpConnectorSettings.class).connectTimeout())
                            .isEqualTo(Duration.ofSeconds(3));

                    DisposableServer server = HttpServer.create()
                            .host("127.0.0.1")
                            .handle((request, response) -> Mono.never())
                            .bindNow();
                    try {
                        WebClient client = context.getBean("telegramClient", WebClient.class);
                        assertThatThrownBy(() -> client.get()
                                .uri("http://127.0.0.1:" + server.port())
                                .retrieve()
                                .bodyToMono(String.class)
                                .block(Duration.ofSeconds(5)))
                                .isInstanceOf(WebClientRequestException.class)
                                .hasCauseInstanceOf(ReadTimeoutException.class);
                    } finally {
                        server.disposeNow();
                    }
                });
    }
}
