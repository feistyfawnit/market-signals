package com.trading.rsi.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

@Service
@Slf4j
public class IGTradeHistoryService {

    private static final DateTimeFormatter IG_DATE_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss");
    private static final Duration TRANSACTIONS_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration ACTIVITY_TIMEOUT = Duration.ofSeconds(8);
    private static final int PAGE_SIZE = 200;

    private final IGAuthService authService;
    private final boolean demoDataEnabled;
    private final Clock clock;

    @Autowired
    public IGTradeHistoryService(
            IGAuthService authService,
            @Value("${market.ig.history.demo-data:false}") boolean demoDataEnabled) {
        this(authService, demoDataEnabled, Clock.systemUTC());
    }

    IGTradeHistoryService(IGAuthService authService, boolean demoDataEnabled, Clock clock) {
        this.authService = authService;
        this.demoDataEnabled = demoDataEnabled;
        this.clock = clock;
    }

    public TradeHistoryResponse getTradeHistory(int days, LocalDate from, LocalDate to) {
        int clampedDays = Math.max(1, Math.min(days, 365));
        LocalDate toDate = to != null ? to : LocalDate.now(clock);
        LocalDate fromDate = from != null ? from : toDate.minusDays(clampedDays);
        String fromStr = fromDate.toString();
        String toStr = toDate.toString();

        if (!authService.isEnabled()) {
            if (demoDataEnabled) {
                List<IgTransaction> demo = buildDemoTransactions(toDate).stream()
                        .filter(tx -> isWithinDateRange(tx.closeDateUtc(), fromDate, toDate))
                        .sorted(Comparator.comparing(IgTransaction::closeDateUtc,
                                Comparator.nullsLast(Comparator.reverseOrder())))
                        .toList();
                return buildResponse(true, "DEMO",
                        "Showing sample IG demo trade history (dashboard-demo profile).",
                        fromStr, toStr, demo);
            }
            return new TradeHistoryResponse(
                    false, "DISABLED",
                    "IG API is disabled. Set IG_ENABLED=true and configure IG credentials to load trade history.",
                    fromStr, toStr, emptySummary(), List.of(), List.of());
        }

        IGAuthService.IGSession session = authService.getSession();
        if (session == null) {
            return new TradeHistoryResponse(
                    true, "ERROR",
                    "IG session unavailable — check credentials or wait for auth backoff.",
                    fromStr, toStr, emptySummary(), List.of(), List.of());
        }

        String fromIso = fromDate.atStartOfDay().format(IG_DATE_TIME_FORMAT);
        String toIso = toDate.atTime(23, 59, 59).format(IG_DATE_TIME_FORMAT);

        try {
            IGTransactionsApiResponse raw = fetchTransactionsWithRetry(session, fromIso, toIso);
            IGAuthService.IGSession activeSession = authService.getSession();
            Map<String, String> dealEpics = activeSession != null
                    ? fetchActivityEpicMap(activeSession, fromIso, toIso)
                    : Map.of();

            List<IgTransaction> transactions = parseTransactions(raw, dealEpics);
            return buildResponse(true, "IG_LIVE", null, fromStr, toStr, transactions);
        } catch (WebClientResponseException wcre) {
            log.error("IG trade history request failed: {} body=[{}]",
                    wcre.getStatusCode(), wcre.getResponseBodyAsString());
            return new TradeHistoryResponse(
                    true, "ERROR",
                    "IG API returned " + wcre.getStatusCode().value() + " while fetching trade history.",
                    fromStr, toStr, emptySummary(), List.of(), List.of());
        } catch (Exception e) {
            log.error("Failed to fetch IG trade history: {}", e.getMessage());
            return new TradeHistoryResponse(
                    true, "ERROR",
                    "Failed to fetch IG trade history: " + e.getMessage(),
                    fromStr, toStr, emptySummary(), List.of(), List.of());
        }
    }

    private IGTransactionsApiResponse fetchTransactionsWithRetry(
            IGAuthService.IGSession session, String fromIso, String toIso) {
        try {
            return callTransactionsEndpoint(session, fromIso, toIso);
        } catch (WebClientResponseException wcre) {
            if (wcre.getStatusCode() == HttpStatus.UNAUTHORIZED) {
                log.warn("IG transactions returned 401 — invalidating session and retrying once");
                authService.invalidateSession();
                IGAuthService.IGSession refreshed = authService.getSession();
                if (refreshed != null) {
                    return callTransactionsEndpoint(refreshed, fromIso, toIso);
                }
            }
            throw wcre;
        }
    }

    private IGTransactionsApiResponse callTransactionsEndpoint(
            IGAuthService.IGSession session, String fromIso, String toIso) {
        return authService.getClient().get()
                .uri(uriBuilder -> uriBuilder
                        .path("/history/transactions")
                        .queryParam("type", "ALL_DEAL")
                        .queryParam("from", fromIso)
                        .queryParam("to", toIso)
                        .queryParam("pageSize", PAGE_SIZE)
                        .queryParam("pageNumber", 1)
                        .build())
                .header("X-IG-API-KEY", authService.getApiKey())
                .header("CST", session.getCst())
                .header("X-SECURITY-TOKEN", session.getSecurityToken())
                .header("Version", "2")
                .retrieve()
                .bodyToMono(IGTransactionsApiResponse.class)
                .block(TRANSACTIONS_TIMEOUT);
    }

    private Map<String, String> fetchActivityEpicMap(
            IGAuthService.IGSession session, String fromIso, String toIso) {
        try {
            IGActivityApiResponse response = authService.getClient().get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/history/activity")
                            .queryParam("from", fromIso)
                            .queryParam("to", toIso)
                            .queryParam("detailed", "true")
                            .queryParam("pageSize", PAGE_SIZE)
                            .build())
                    .header("X-IG-API-KEY", authService.getApiKey())
                    .header("CST", session.getCst())
                    .header("X-SECURITY-TOKEN", session.getSecurityToken())
                    .header("Version", "3")
                    .retrieve()
                    .bodyToMono(IGActivityApiResponse.class)
                    .block(ACTIVITY_TIMEOUT);

            if (response == null || response.getActivities() == null) {
                return Map.of();
            }
            Map<String, String> dealToEpic = new HashMap<>();
            for (IGActivityItem item : response.getActivities()) {
                if (item.getDealId() != null && !item.getDealId().isBlank()
                        && item.getEpic() != null && !item.getEpic().isBlank()) {
                    String dealId = item.getDealId().trim();
                    String epic = item.getEpic().trim();
                    dealToEpic.put(dealId, epic);
                    if (dealId.length() >= 8) {
                        dealToEpic.putIfAbsent(dealId.substring(dealId.length() - 8), epic);
                    }
                }
            }
            return dealToEpic;
        } catch (Exception e) {
            log.debug("Optional IG /history/activity lookup failed (continuing without epic enrichment): {}",
                    e.getMessage());
            return Map.of();
        }
    }

    private List<IgTransaction> parseTransactions(
            IGTransactionsApiResponse raw, Map<String, String> dealEpics) {
        if (raw == null || raw.getTransactions() == null) {
            return List.of();
        }
        List<IgTransaction> result = new ArrayList<>();
        for (IGTransactionItem item : raw.getTransactions()) {
            if (Boolean.TRUE.equals(item.getCashTransaction())) {
                continue;
            }
            BigDecimal pnl = parseMoney(item.getProfitAndLoss());
            BigDecimal openLevel = parseDecimal(item.getOpenLevel());
            BigDecimal closeLevel = parseDecimal(item.getCloseLevel());
            BigDecimal size = parseDecimal(item.getSize());
            if (pnl == null && closeLevel == null) {
                continue;
            }

            String currency = resolveCurrency(item.getCurrency(), item.getProfitAndLoss());
            String reference = item.getReference() != null ? item.getReference().trim() : "";
            String instrumentName = item.getInstrumentName() != null && !item.getInstrumentName().isBlank()
                    ? item.getInstrumentName().trim()
                    : "Unknown instrument";
            String epic = resolveEpic(reference, instrumentName, dealEpics);
            String direction = resolveDirection(size, openLevel, closeLevel, pnl);
            String closeDate = normalizeUtcTimestamp(firstNonBlank(item.getDateUtc(), item.getDate()));
            String openDate = normalizeUtcTimestamp(firstNonBlank(item.getOpenDateUtc(), null));

            result.add(new IgTransaction(
                    reference,
                    instrumentName,
                    epic,
                    direction,
                    openDate,
                    closeDate,
                    openLevel,
                    closeLevel,
                    size != null ? size.abs() : null,
                    pnl != null ? pnl : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                    currency,
                    item.getPeriod(),
                    item.getTransactionType()
            ));
        }
        result.sort(Comparator.comparing(IgTransaction::closeDateUtc,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return result;
    }

    private TradeHistoryResponse buildResponse(
            boolean enabled, String source, String message,
            String from, String to, List<IgTransaction> transactions) {
        TradeHistorySummary summary = computeSummary(transactions);
        List<InstrumentBreakdown> breakdown = computeBreakdown(transactions);
        return new TradeHistoryResponse(
                enabled, source, message, from, to, summary, breakdown, transactions);
    }

    static TradeHistorySummary computeSummary(List<IgTransaction> transactions) {
        if (transactions.isEmpty()) {
            return emptySummary();
        }
        int wins = 0;
        int losses = 0;
        int breakeven = 0;
        BigDecimal net = BigDecimal.ZERO;
        BigDecimal best = null;
        BigDecimal worst = null;
        Map<String, Integer> currencyCounts = new HashMap<>();

        for (IgTransaction tx : transactions) {
            BigDecimal pnl = tx.profitAndLoss() != null ? tx.profitAndLoss() : BigDecimal.ZERO;
            int cmp = pnl.compareTo(BigDecimal.ZERO);
            if (cmp > 0) wins++;
            else if (cmp < 0) losses++;
            else breakeven++;

            net = net.add(pnl);
            if (best == null || pnl.compareTo(best) > 0) best = pnl;
            if (worst == null || pnl.compareTo(worst) < 0) worst = pnl;
            if (tx.currency() != null && !tx.currency().isBlank()) {
                currencyCounts.merge(tx.currency(), 1, Integer::sum);
            }
        }

        int total = transactions.size();
        BigDecimal winRate = BigDecimal.valueOf(wins * 100.0 / total)
                .setScale(1, RoundingMode.HALF_UP);
        BigDecimal avg = net.divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        String primaryCurrency = currencyCounts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse("€");

        return new TradeHistorySummary(
                total, wins, losses, breakeven, winRate,
                net.setScale(2, RoundingMode.HALF_UP), avg,
                best.setScale(2, RoundingMode.HALF_UP),
                worst.setScale(2, RoundingMode.HALF_UP),
                primaryCurrency);
    }

    static List<InstrumentBreakdown> computeBreakdown(List<IgTransaction> transactions) {
        Map<String, List<IgTransaction>> grouped = new LinkedHashMap<>();
        for (IgTransaction tx : transactions) {
            grouped.computeIfAbsent(tx.instrumentName(), k -> new ArrayList<>()).add(tx);
        }

        List<InstrumentBreakdown> rows = new ArrayList<>();
        for (Map.Entry<String, List<IgTransaction>> entry : grouped.entrySet()) {
            List<IgTransaction> group = entry.getValue();
            TradeHistorySummary sub = computeSummary(group);
            String epic = group.stream()
                    .map(IgTransaction::epic)
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null);
            rows.add(new InstrumentBreakdown(
                    entry.getKey(),
                    epic,
                    sub.totalTrades(),
                    sub.wins(),
                    sub.losses(),
                    sub.winRatePct(),
                    sub.netPnl(),
                    sub.avgPnl(),
                    sub.currency()));
        }

        rows.sort(Comparator.comparingInt(InstrumentBreakdown::trades).reversed()
                .thenComparing(InstrumentBreakdown::netPnl, Comparator.reverseOrder()));
        return rows;
    }

    static BigDecimal parseMoney(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.trim().replace(",", "").replace(" ", "");
        boolean negative = cleaned.contains("-");
        StringBuilder numeric = new StringBuilder();
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if ((c >= '0' && c <= '9') || c == '.') {
                numeric.append(c);
            }
        }
        if (numeric.isEmpty()) return null;
        try {
            BigDecimal value = new BigDecimal(numeric.toString()).setScale(2, RoundingMode.HALF_UP);
            return negative ? value.negate() : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static BigDecimal parseDecimal(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String cleaned = raw.trim().replace(",", "").replace("+", "");
        if ("-".equals(cleaned)) return null;
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String resolveCurrency(String currencyField, String rawPnl) {
        if (currencyField != null && !currencyField.isBlank()) {
            return currencyField.trim();
        }
        if (rawPnl != null) {
            if (rawPnl.contains("€")) return "€";
            if (rawPnl.contains("£")) return "£";
            if (rawPnl.contains("$")) return "$";
        }
        return "€";
    }

    private static String resolveDirection(
            BigDecimal size, BigDecimal openLevel, BigDecimal closeLevel, BigDecimal pnl) {
        if (size != null && size.signum() != 0) {
            return size.signum() > 0 ? "LONG" : "SHORT";
        }
        if (openLevel != null && closeLevel != null && pnl != null && pnl.signum() != 0) {
            int priceDiff = closeLevel.compareTo(openLevel);
            if (priceDiff != 0) {
                return (priceDiff > 0) == (pnl.signum() > 0) ? "LONG" : "SHORT";
            }
        }
        return "UNKNOWN";
    }

    private static String resolveEpic(
            String reference, String instrumentName, Map<String, String> dealEpics) {
        if (reference != null && !reference.isBlank()) {
            String direct = dealEpics.get(reference);
            if (direct != null) return direct;
            if (reference.length() >= 8) {
                String suffix = dealEpics.get(reference.substring(reference.length() - 8));
                if (suffix != null) return suffix;
            }
        }
        String lower = instrumentName.toLowerCase(Locale.ROOT);
        if (lower.contains("brent")) return "CC.D.LCO.USS.IP";
        if (lower.contains("us 500") || lower.contains("s&p 500")) return "IX.D.SPTRD.DAILY.IP";
        if (lower.contains("germany 40") || lower.contains("dax")) return "IX.D.DAX.DAILY.IP";
        if (lower.contains("us tech 100") || lower.contains("nasdaq")) return "IX.D.NASDAQ.CASH.IP";
        if (lower.contains("gold")) return "CS.D.USCGC.TODAY.IP";
        if (lower.contains("solana")) return "CS.D.SOLUSD.CFD.IP";
        if (lower.contains("bitcoin")) return "CS.D.BITCOIN.CFD.IP";
        if (lower.contains("ether")) return "CS.D.ETHUSD.CFD.IP";
        return null;
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) return primary.trim();
        return fallback != null && !fallback.isBlank() ? fallback.trim() : null;
    }

    static String normalizeUtcTimestamp(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String trimmed = raw.trim();
        if (trimmed.length() == 19 && trimmed.charAt(10) == 'T') {
            return trimmed + "Z";
        }
        return trimmed;
    }

    private static boolean isWithinDateRange(String dateUtc, LocalDate from, LocalDate to) {
        if (dateUtc == null || dateUtc.length() < 10) return true;
        try {
            LocalDate date = LocalDate.parse(dateUtc.substring(0, 10));
            return !date.isBefore(from) && !date.isAfter(to);
        } catch (Exception e) {
            return true;
        }
    }

    private static TradeHistorySummary emptySummary() {
        return new TradeHistorySummary(
                0, 0, 0, 0,
                BigDecimal.ZERO.setScale(1, RoundingMode.HALF_UP),
                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP),
                null, null, "€");
    }

    private static List<IgTransaction> buildDemoTransactions(LocalDate anchorDate) {
        return List.of(
                demoTx("DIAAAABRENT01", "Oil - Brent Crude", "CC.D.LCO.USS.IP", "LONG",
                        anchorDate.minusDays(2).atTime(9, 15), anchorDate.minusDays(2).atTime(15, 40),
                        "74.80", "77.15", "1", "235.00"),
                demoTx("DIAAAABRENT02", "Oil - Brent Crude", "CC.D.LCO.USS.IP", "SHORT",
                        anchorDate.minusDays(6).atTime(13, 10), anchorDate.minusDays(6).atTime(18, 25),
                        "78.40", "76.95", "1", "145.00"),
                demoTx("DIAAAABRENT03", "Oil - Brent Crude", "CC.D.LCO.USS.IP", "LONG",
                        anchorDate.minusDays(11).atTime(8, 30), anchorDate.minusDays(11).atTime(11, 50),
                        "76.20", "75.35", "1", "-85.00"),
                demoTx("DIAAAABRENT04", "Oil - Brent Crude", "CC.D.LCO.USS.IP", "LONG",
                        anchorDate.minusDays(19).atTime(10, 5), anchorDate.minusDays(18).atTime(14, 15),
                        "73.50", "75.40", "1", "190.00"),
                demoTx("DIAAAASP5001", "US 500", "IX.D.SPTRD.DAILY.IP", "LONG",
                        anchorDate.minusDays(3).atTime(14, 45), anchorDate.minusDays(3).atTime(19, 30),
                        "6068.5", "6114.0", "1", "45.50"),
                demoTx("DIAAAASP5002", "US 500", "IX.D.SPTRD.DAILY.IP", "LONG",
                        anchorDate.minusDays(9).atTime(15, 0), anchorDate.minusDays(9).atTime(17, 10),
                        "6095.0", "6071.0", "1", "-24.00"),
                demoTx("DIAAAASP5003", "US 500", "IX.D.SPTRD.DAILY.IP", "LONG",
                        anchorDate.minusDays(15).atTime(14, 30), anchorDate.minusDays(14).atTime(16, 0),
                        "6012.0", "6088.5", "1", "76.50"),
                demoTx("DIAAAASOL001", "Solana", "CS.D.SOLUSD.CFD.IP", "LONG",
                        anchorDate.minusDays(4).atTime(6, 20), anchorDate.minusDays(4).atTime(14, 5),
                        "132.40", "138.90", "2", "130.00"),
                demoTx("DIAAAASOL002", "Solana", "CS.D.SOLUSD.CFD.IP", "LONG",
                        anchorDate.minusDays(14).atTime(2, 15), anchorDate.minusDays(14).atTime(7, 45),
                        "141.10", "137.80", "2", "-66.00"),
                demoTx("DIAAAAGOLD01", "Spot Gold", "CS.D.USCGC.TODAY.IP", "LONG",
                        anchorDate.minusDays(7).atTime(8, 0), anchorDate.minusDays(7).atTime(16, 20),
                        "2788.5", "2819.0", "1", "30.50"),
                demoTx("DIAAAADAX001", "Germany 40", "IX.D.DAX.DAILY.IP", "SHORT",
                        anchorDate.minusDays(25).atTime(9, 0), anchorDate.minusDays(25).atTime(13, 30),
                        "22940.0", "22865.0", "1", "75.00"),
                demoTx("DIAAAABRENT05", "Oil - Brent Crude", "CC.D.LCO.USS.IP", "LONG",
                        anchorDate.minusDays(42).atTime(11, 0), anchorDate.minusDays(41).atTime(15, 0),
                        "72.10", "73.85", "1", "175.00")
        );
    }

    private static IgTransaction demoTx(
            String ref, String name, String epic, String direction,
            LocalDateTime openUtc, LocalDateTime closeUtc,
            String openLevel, String closeLevel, String size, String pnl) {
        return new IgTransaction(
                ref, name, epic, direction,
                openUtc.atOffset(ZoneOffset.UTC).toInstant().toString(),
                closeUtc.atOffset(ZoneOffset.UTC).toInstant().toString(),
                new BigDecimal(openLevel),
                new BigDecimal(closeLevel),
                new BigDecimal(size),
                new BigDecimal(pnl).setScale(2, RoundingMode.HALF_UP),
                "€",
                "DFB",
                "DEAL");
    }

    public record TradeHistoryResponse(
            boolean enabled,
            String source,
            String message,
            String from,
            String to,
            TradeHistorySummary summary,
            List<InstrumentBreakdown> byInstrument,
            List<IgTransaction> transactions
    ) {}

    public record TradeHistorySummary(
            int totalTrades,
            int wins,
            int losses,
            int breakeven,
            BigDecimal winRatePct,
            BigDecimal netPnl,
            BigDecimal avgPnl,
            BigDecimal bestTrade,
            BigDecimal worstTrade,
            String currency
    ) {}

    public record InstrumentBreakdown(
            String instrumentName,
            String epic,
            int trades,
            int wins,
            int losses,
            BigDecimal winRatePct,
            BigDecimal netPnl,
            BigDecimal avgPnl,
            String currency
    ) {}

    public record IgTransaction(
            String reference,
            String instrumentName,
            String epic,
            String direction,
            String openDateUtc,
            String closeDateUtc,
            BigDecimal openLevel,
            BigDecimal closeLevel,
            BigDecimal size,
            BigDecimal profitAndLoss,
            String currency,
            String period,
            String transactionType
    ) {}

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class IGTransactionsApiResponse {
        private List<IGTransactionItem> transactions;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class IGTransactionItem {
        private String date;
        private String dateUtc;
        private String openDateUtc;
        private String instrumentName;
        private String period;
        private String profitAndLoss;
        private String transactionType;
        private String reference;
        private String openLevel;
        private String closeLevel;
        private String size;
        private String currency;
        private Boolean cashTransaction;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class IGActivityApiResponse {
        private List<IGActivityItem> activities;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    static class IGActivityItem {
        private String dealId;
        private String epic;
        private String type;
        private String date;
    }
}
