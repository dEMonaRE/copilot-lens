package io.copilotlens.analyzer;

import io.copilotlens.parser.CopilotRequest;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Parse edilmiş Copilot isteklerini özet istatistiklere dönüştürür.
 * gain --history ve gain komutları için temel veri kaynağı.
 */
public class StatsAggregator {

    public record Report(
            int requestCount,
            long totalInputTokens,
            long totalOutputTokens,
            double avgInputTokens,
            double avgOutputTokens,
            int maxInputTokens,
            int maxOutputTokens,
            List<CopilotRequest> largestRequests,
            List<CopilotRequest> allRequests,
            Map<String, Integer> hourlyDistribution,
            Map<LocalDate, Integer> dailyDistribution,
            long firstTimestampMs,
            long lastTimestampMs,
            // P1.4: gap-capped active duration (ms). Sum of inter-event gaps,
            // each capped at 5 min so paused sessions aren't inflated.
            long activeDurationMs,
            // Yeni mimaride token yok, aktivite proxy metrikleri:
            Map<String, Integer> modelDistribution,
            Map<String, Integer> providerDistribution,
            double avgLatencyMs,
            int latencySampleCount,
            // Token kaynak ayrımı (Format 1 usage vs BPE tahmini vs heuristic vs tokenless)
            int reportedRequestCount,
            int estimatedRequestCount,
            int estimatedHeuristicRequestCount,
            int noneTokenRequestCount
    ) {}

    /** P1.4: cap any single inter-event gap at this many milliseconds. */
    private static final long MAX_GAP_MS = 5L * 60L * 1000L;

    public Report aggregate(List<CopilotRequest> requests) {
        if (requests.isEmpty()) {
            return new Report(0, 0, 0, 0, 0, 0, 0, List.of(), List.of(),
                    Map.of(), Map.of(), 0, 0, 0,
                    Map.of(), Map.of(), 0, 0,
                    0, 0, 0, 0);
        }

        int count = requests.stream().mapToInt(CopilotRequest::requestCount).sum();
        long totalIn = requests.stream().mapToLong(CopilotRequest::inputTokens).sum();
        long totalOut = requests.stream().mapToLong(CopilotRequest::outputTokens).sum();
        // Averages only cover requests whose tokens are known.
        int inCount = requests.stream().filter(r -> r.inputTokens() > 0)
                .mapToInt(CopilotRequest::requestCount).sum();
        // A turn total covers all calls of its turn, so each of them counts.
        int outCount = requests.stream()
                .filter(r -> r.outputTokens() > 0
                        || r.tokenSource() == CopilotRequest.TokenSource.TURN_TOTAL)
                .mapToInt(CopilotRequest::requestCount).sum();
        // Max, top-N and tempo are per single request, so aggregates are left out.
        List<CopilotRequest> single = requests.stream()
                .filter(r -> r.aggregate() == null)
                .collect(Collectors.toList());
        int maxIn = single.stream().mapToInt(CopilotRequest::inputTokens).max().orElse(0);
        int maxOut = single.stream()
                .filter(r -> r.tokenSource() != CopilotRequest.TokenSource.TURN_TOTAL)
                .mapToInt(CopilotRequest::outputTokens).max().orElse(0);

        List<CopilotRequest> largest = single.stream()
                .filter(r -> r.inputTokens() > 0)
                .sorted(Comparator.comparingInt(CopilotRequest::inputTokens).reversed())
                .limit(10)
                .collect(Collectors.toList());

        Map<String, Integer> hourly = new TreeMap<>();
        Map<LocalDate, Integer> daily = new TreeMap<>();
        for (CopilotRequest r : requests) {
            String hourKey = r.timestamp().getHour() + ":00";
            hourly.merge(hourKey, r.requestCount(), Integer::sum);

            LocalDate day = r.timestamp().toLocalDate();
            daily.merge(day, r.requestCount(), Integer::sum);
        }

        long firstMs = requests.get(0).timestamp()
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
        long lastMs = requests.get(requests.size() - 1).timestamp()
                .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();

        // P1.4: gap-capped active duration. Sort timestamps ascending, sum
        // each inter-event delta, capping any single gap at MAX_GAP_MS so
        // a paused session isn't counted as hours of activity.
        long activeDurationMs = 0;
        if (single.size() >= 2) {
            long[] ts = new long[single.size()];
            for (int i = 0; i < single.size(); i++) {
                ts[i] = single.get(i).timestamp()
                        .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            }
            java.util.Arrays.sort(ts);
            for (int i = 1; i < ts.length; i++) {
                long gap = ts[i] - ts[i - 1];
                if (gap < 0) gap = 0;
                if (gap > MAX_GAP_MS) gap = MAX_GAP_MS;
                activeDurationMs += gap;
            }
        }

        // Aktivite proxy metrikleri (yeni mimari için)
        Map<String, Integer> modelDist = new TreeMap<>();
        Map<String, Integer> providerDist = new TreeMap<>();
        long latencySum = 0;
        int latencyCount = 0;
        for (CopilotRequest r : requests) {
            if (r.model() != null && !r.model().isEmpty()) {
                modelDist.merge(r.model(), r.requestCount(), Integer::sum);
            }
            if (r.provider() != null && !r.provider().isEmpty()) {
                providerDist.merge(r.provider(), 1, Integer::sum);
            }
            if (r.latencyMs() != null) {
                latencySum += r.latencyMs();
                latencyCount++;
            }
        }
        double avgLatency = latencyCount > 0 ? (double) latencySum / latencyCount : 0;

        // Token kaynak ayrımı (REPORTED / ESTIMATED / ESTIMATED_HEURISTIC / NONE)
        int reported = 0, estimated = 0, heuristic = 0, noneTok = 0;
        for (CopilotRequest r : requests) {
            switch (r.tokenSource() == null ? CopilotRequest.TokenSource.NONE : r.tokenSource()) {
                case REPORTED, TURN_TOTAL -> reported += r.requestCount();
                case ESTIMATED -> estimated += r.requestCount();
                case ESTIMATED_HEURISTIC -> heuristic += r.requestCount();
                case NONE -> noneTok += r.requestCount();
            }
        }

        return new Report(
                count, totalIn, totalOut,
                inCount == 0 ? 0 : (double) totalIn / inCount,
                outCount == 0 ? 0 : (double) totalOut / outCount,
                maxIn, maxOut, largest, requests, hourly, daily,
                firstMs, lastMs, activeDurationMs,
                modelDist, providerDist, avgLatency, latencyCount,
                reported, estimated, heuristic, noneTok);
    }
}
