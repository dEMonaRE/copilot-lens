package io.copilotlens.parser;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Bir Copilot API çağrısının parse edilmiş hali.
 * VSCode, IntelliJ, Cursor ve Windsurf parser'ları bu modele dönüştürür.
 *
 * Token alanları eski/standart format için. Yeni IDE mimarilerinde
 * (VSCode Copilot Chat 0.60+, IntelliJ 2025+) token sayıları log'a
 * düşmediği için inputTokens=outputTokens=0 olabilir — bu durumda
 * model/provider/latencyMs alanları aktivite metriği olarak kullanılır.
 *
 * {@link TokenSource} her kayıt için token sayılarının nereden geldiğini
 * belirtir: log-reported (usage satırı / JSON-RPC data), BPE-estimated
 * (yerel tiktoken sayımı) veya none (hiç token yok).
 *
 * P0 (VSCode chat-session reader) ek alanlar ekler:
 * sessionId, agent, promptText, responseText, toolsUsed. Hepsi nullable —
 * log-tabanlı parser'lar için null kalır, geriye uyumlu.
 */
public record CopilotRequest(
        LocalDateTime timestamp,
        Ide ide,
        String endpoint,
        int inputTokens,
        int outputTokens,
        int messageCount,
        String summary,
        String workspaceHint,
        String model,
        String provider,
        Integer latencyMs,
        TokenSource tokenSource,
        // ---- P0 alanları (nullable) ----
        String sessionId,
        String agent,
        String promptText,
        String responseText,
        List<String> toolsUsed,
        /** Non-null when this record sums several API calls (Copilot CLI). */
        Aggregate aggregate
) {
    public enum Ide { VSCODE, INTELLIJ, CURSOR, WINDSURF, CLI }

    public CopilotRequest {
        model = normalizeModel(model);
    }

    /** The same model is logged with and without its custom-endpoint vendor prefix. */
    public static String normalizeModel(String model) {
        return model != null && model.toLowerCase(java.util.Locale.ROOT).contains("allianz-coder")
                ? "allianz-coder" : model;
    }

    /** Cache tokens are part of inputTokens, not in addition to it. */
    public record Aggregate(int requests, long cacheReadTokens, long cacheWriteTokens,
                            double premiumRequests, int prompts, long promptChars) {}

    /** A record for one API call. */
    public CopilotRequest(LocalDateTime timestamp, Ide ide, String endpoint,
                          int inputTokens, int outputTokens, int messageCount,
                          String summary, String workspaceHint, String model, String provider,
                          Integer latencyMs, TokenSource tokenSource, String sessionId,
                          String agent, String promptText, String responseText,
                          List<String> toolsUsed) {
        this(timestamp, ide, endpoint, inputTokens, outputTokens, messageCount, summary,
                workspaceHint, model, provider, latencyMs, tokenSource, sessionId, agent,
                promptText, responseText, toolsUsed, null);
    }

    public int requestCount() {
        return aggregate == null ? 1 : aggregate.requests();
    }

    /**
     * Token sayısının nereden geldiğini belirtir.
     *  - REPORTED: log'daki "usage"/JSON-RPC "data" alanından
     *  - ESTIMATED: BPE (jtokkit) ile yerel hesaplama — request body
     *    look-ahead ile bulundu, model-aware encoding seçildi
     *  - ESTIMATED_HEURISTIC: body bulunamadı, summary/endpoint metni
     *    üzerinden karakter tabanlı heuristic kullanıldı (düşük güven)
     *  - NONE: token bilgisi yok (log kaynağında token yok, tahmin de
     *    yapılamadı — yeni VSCode log formatında output hep buraya düşer)
     *  - TURN_TOTAL: VS Code chat stores one output total per turn; a call of a
     *    multi-call turn, whose output is not a single-call value
     */
    public enum TokenSource { REPORTED, ESTIMATED, ESTIMATED_HEURISTIC, NONE, TURN_TOTAL }

    public int totalTokens() {
        return inputTokens + outputTokens;
    }

    public boolean isComplete() {
        return outputTokens > 0;
    }

    /** Convenience for P0 callers: any of the rich-session fields populated? */
    public boolean hasSessionContent() {
        return (sessionId != null && !sessionId.isEmpty())
                || (promptText != null && !promptText.isEmpty())
                || (responseText != null && !responseText.isEmpty())
                || (toolsUsed != null && !toolsUsed.isEmpty());
    }

    /**
     * Backward-compatible factory: token-counted requests.
     * Default tokenSource = ESTIMATED; çağıran kod gerekirse
     * {@link #ofReported} ile overwrite edebilir.
     */
    public static CopilotRequest of(LocalDateTime ts, Ide ide, String endpoint,
                                     int inTok, int outTok, int msgs,
                                     String summary, String workspace) {
        return new CopilotRequest(ts, ide, endpoint, inTok, outTok, msgs,
                summary, workspace, null, null, null, TokenSource.ESTIMATED,
                null, null, null, null, null);
    }

    /**
     * Log'dan gelen usage satırıyla overwrite edilmiş kayıt.
     */
    public static CopilotRequest ofReported(LocalDateTime ts, Ide ide, String endpoint,
                                             int inTok, int outTok, int msgs,
                                             String summary, String workspace) {
        return new CopilotRequest(ts, ide, endpoint, inTok, outTok, msgs,
                summary, workspace, null, null, null, TokenSource.REPORTED,
                null, null, null, null, null);
    }

    /**
     * Look-ahead ile bulunan body'nin BPE sayımı (Format 2 fallback).
     * Model/provider/latencyMs taşır; token sayısı yereldir.
     */
    public static CopilotRequest ofEstimated(LocalDateTime ts, Ide ide, String endpoint,
                                              int inTok, int outTok, int msgs,
                                              String summary, String workspace,
                                              String model, String provider,
                                              Integer latencyMs) {
        return new CopilotRequest(ts, ide, endpoint, inTok, outTok, msgs,
                summary, workspace, model, provider, latencyMs, TokenSource.ESTIMATED,
                null, null, null, null, null);
    }

    /**
     * Body bulunamadığında summary veya URL'den yapılan heuristic tahmin.
     * Düşük güvenilirlik: kod/prose ayrımı yapılamadığı için sapma yüksek.
     */
    public static CopilotRequest ofEstimatedHeuristic(LocalDateTime ts, Ide ide, String endpoint,
                                                       int inTok, int outTok, int msgs,
                                                       String summary, String workspace,
                                                       String model, String provider,
                                                       Integer latencyMs) {
        return new CopilotRequest(ts, ide, endpoint, inTok, outTok, msgs,
                summary, workspace, model, provider, latencyMs,
                TokenSource.ESTIMATED_HEURISTIC,
                null, null, null, null, null);
    }

    /**
     * Backward-compatible factory: activity proxy (no tokens, but model+provider+latency).
     */
    public static CopilotRequest proxy(LocalDateTime ts, Ide ide, String endpoint,
                                       String model, String provider, Integer latencyMs,
                                       String summary) {
        return new CopilotRequest(ts, ide, endpoint, 0, 0, 1,
                summary, null, model, provider, latencyMs, TokenSource.NONE,
                null, null, null, null, null);
    }
}
