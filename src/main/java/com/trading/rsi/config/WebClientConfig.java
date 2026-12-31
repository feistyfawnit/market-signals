package com.trading.rsi.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

@Configuration(proxyBeanMethods = false)
public class WebClientConfig {

    @Bean
    WebClient telegramClient(WebClient.Builder builder) {
        return builder.baseUrl("https://api.telegram.org").build();
    }
}
