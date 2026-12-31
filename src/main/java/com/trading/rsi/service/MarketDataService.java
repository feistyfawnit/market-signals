package com.trading.rsi.service;

import com.trading.rsi.domain.Instrument;
import com.trading.rsi.model.Candle;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Service;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;

@Service
@Slf4j
public class MarketDataService {
    
    private final WebClient binanceClient;
    private final IGMarketDataClient igMarketDataClient;
    
    public MarketDataService(
            @Value("${market.binance.base-url}") @NonNull String binanceUrl,
            IGMarketDataClient igMarketDataClient,
            WebClient.Builder webClientBuilder) {
        this.binanceClient = webClientBuilder.baseUrl(binanceUrl).build();
        this.igMarketDataClient = igMarketDataClient;
    }
    
    public Mono<List<Candle>> fetchCandles(Instrument instrument, String timeframe, int limit) {
        return switch (instrument.getSource()) {
            case BINANCE -> fetchBinanceCandles(instrument.getSymbol(), timeframe, limit);
            case IG -> igMarketDataClient.fetchCandles(instrument.getSymbol(), timeframe, limit);
            case FINNHUB, TWELVE_DATA -> Mono.error(new UnsupportedOperationException(
                    "Unsupported market data source: " + instrument.getSource()));
        };
    }

    public Mono<List<Candle>> fetchCandlesInRange(Instrument instrument, String timeframe, Instant from, Instant to) {
        return switch (instrument.getSource()) {
            case IG -> igMarketDataClient.fetchCandlesInRange(instrument.getSymbol(), timeframe, from, to);
            default -> Mono.error(new UnsupportedOperationException(
                    "Date-range fetch not supported for source: " + instrument.getSource()
                    + " — only IG instruments support historical retrospective analysis"));
        };
    }
    
    private Mono<List<Candle>> fetchBinanceCandles(String symbol, String timeframe, int limit) {
        String interval = convertTimeframeToBinanceInterval(timeframe);
        
        return binanceClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/api/v3/klines")
                        .queryParam("symbol", symbol)
                        .queryParam("interval", interval)
                        .queryParam("limit", limit)
                        .build())
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<List<List<?>>>() {})
                .retryWhen(Retry.backoff(3, Duration.ofSeconds(2))
                        .filter(e -> !(e instanceof WebClientResponseException wcre
                                && (wcre.getStatusCode().value() == 418 || wcre.getStatusCode().value() == 429))))
                .map(this::parseBinanceCandles)
                .doOnError(e -> {
                    if (e instanceof WebClientResponseException wcre) {
                        log.error("Binance HTTP {} for {} {}: {}",
                                wcre.getStatusCode().value(), symbol, timeframe, binanceRateLimitHint(wcre.getStatusCode().value()));
                    } else {
                        log.error("Error fetching Binance candles for {} {}: {}", symbol, timeframe, e.getMessage());
                    }
                });
    }
    
    private List<Candle> parseBinanceCandles(List<List<?>> rawData) {
        return rawData.stream()
                .map(kline -> Candle.builder()
                        .timestamp(Instant.ofEpochMilli(((Number) kline.get(0)).longValue()))
                        .open(new BigDecimal(kline.get(1).toString()))
                        .high(new BigDecimal(kline.get(2).toString()))
                        .low(new BigDecimal(kline.get(3).toString()))
                        .close(new BigDecimal(kline.get(4).toString()))
                        .volume(new BigDecimal(kline.get(5).toString()))
                        .build())
                .collect(Collectors.toList());
    }
    
    private String convertTimeframeToBinanceInterval(String timeframe) {
        return switch (timeframe.toLowerCase()) {
            case "1m" -> "1m";
            case "3m" -> "3m";
            case "5m" -> "5m";
            case "15m" -> "15m";
            case "30m" -> "30m";
            case "1h" -> "1h";
            case "4h" -> "4h";
            case "1d" -> "1d";
            case "2d" -> "2d";
            default -> "1m";
        };
    }
    
    private static String binanceRateLimitHint(int status) {
        return switch (status) {
            case 418 -> "IP banned by Binance — retrying makes the ban longer. Wait before restarting.";
            case 429 -> "Rate limit exceeded — reduce polling frequency or add delays between requests.";
            default -> "Unexpected HTTP error";
        };
    }
}
