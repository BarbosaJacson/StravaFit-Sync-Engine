package jackson.stravafit.client;

import jackson.stravafit.llm.LlmRequest;
import jackson.stravafit.llm.LlmResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Component
public class GeminiClient {

    private final RestClient restClient;
    private final String apiKey;
    private final List<String> models;
    private final AtomicInteger currentModelIndex = new AtomicInteger(0);

    public GeminiClient(RestClient.Builder builder,
                        @Value("${gemini.api.key}") String apiKey,
                        @Value("${gemini.models.list:gemini-3.6-flash}") String modelsConfig) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setReadTimeout(300000);
        requestFactory.setConnectTimeout(30000);

        this.restClient = builder
                .baseUrl("https://generativelanguage.googleapis.com")
                .requestFactory(requestFactory)
                .build();

        this.apiKey = apiKey;
        this.models = Arrays.stream(modelsConfig.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    /**
     * Caminho legado: prompt único, sem system instruction.
     * Mantido até InsightService e WeeklyPlannerService migrarem para generate().
     */
    public String getInsight(String prompt) {
        Map<String, Object> requestBody = Map.of(
                "contents", List.of(
                        Map.of("parts", List.of(
                                Map.of("text", prompt)
                        ))
                )
        );

        RawResponse raw = executeWithRotation(requestBody);
        if (raw == null || raw.body() == null) {
            return "Erro persistente ao gerar insight da IA após múltiplas tentativas.";
        }
        return extractTextFromResponse(raw.body());
    }

    /**
     * Caminho novo (prompt v2): system instruction separada dos dados,
     * parâmetros de geração explícitos e metadados de uso na resposta.
     */
    public LlmResponse generate(LlmRequest request) {
        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("systemInstruction", Map.of(
                "parts", List.of(Map.of("text", request.systemInstruction()))
        ));
        requestBody.put("contents", List.of(
                Map.of(
                        "role", "user",
                        "parts", List.of(Map.of("text", request.userContent()))
                )
        ));
        requestBody.put("generationConfig", Map.of(
                "temperature", request.temperature(),
                "maxOutputTokens", request.maxOutputTokens()
        ));

        RawResponse raw = executeWithRotation(requestBody);
        if (raw == null || raw.body() == null) {
            throw new IllegalStateException(
                    "Falha ao gerar resposta do Gemini após múltiplas tentativas.");
        }

        Map<String, Object> body = raw.body();
        return new LlmResponse(
                extractTextFromResponse(body),
                raw.model(),
                request.promptVersion(),
                extractUsage(body, "promptTokenCount"),
                extractUsage(body, "candidatesTokenCount"),
                extractFinishReason(body)
        );
    }

    private record RawResponse(String model, Map<String, Object> body) {
    }

    private RawResponse executeWithRotation(Map<String, Object> requestBody) {
        for (int totalAttempt = 0; totalAttempt < models.size(); totalAttempt++) {
            String currentModel = models.get(currentModelIndex.get() % models.size());

            try {
                log.info("[GEMINI] Tentando consulta com o modelo: {}", currentModel);

                Map<String, Object> response = restClient.post()
                        .uri("/v1/models/{model}:generateContent", currentModel)
                        .header("x-goog-api-key", apiKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(requestBody)
                        .retrieve()
                        .body(new ParameterizedTypeReference<>() {
                        });

                return new RawResponse(currentModel, response);
            } catch (Exception e) {
                String errorMsg = e.getMessage() != null ? e.getMessage() : "";
                log.error("[GEMINI] Falha no modelo {}: {}", currentModel, errorMsg);

                boolean isNetworkError = e instanceof ResourceAccessException ||
                        errorMsg.contains("Broken pipe") ||
                        errorMsg.contains("Connection reset");
                boolean isRateLimit = errorMsg.contains("429");
                boolean isNotFound = errorMsg.contains("404");
                boolean isServiceUnavailable = errorMsg.contains("503");

                if (isRateLimit || isNotFound || isServiceUnavailable || isNetworkError) {
                    currentModelIndex.incrementAndGet();
                    log.warn("[GEMINI] Modelo {} falhou (Status: {}). Rotacionando...",
                            currentModel, isRateLimit ? "429-Cota" : (isNotFound ? "404-NãoEncontrado" : "Erro-Rede/503"));

                    long rotationDelay = 2000L + (totalAttempt * 1000L);
                    try {
                        Thread.sleep(rotationDelay);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return null;
                    }
                    continue;
                } else {
                    break;
                }
            }
        }
        log.error("[GEMINI] Todas as tentativas falharam após esgotar retries e rodízio de modelos.");
        return null;
    }

    private String extractTextFromResponse(Map<String, Object> response) {
        try {
            List<?> candidates = (List<?>) response.get("candidates");
            if (candidates == null || candidates.isEmpty()) return "Nenhum insight gerado.";
            Map<?, ?> firstCandidate = (Map<?, ?>) candidates.get(0);
            Map<?, ?> content = (Map<?, ?>) firstCandidate.get("content");
            List<?> parts = (List<?>) content.get("parts");
            Map<?, ?> firstPart = (Map<?, ?>) parts.get(0);
            return (String) firstPart.get("text");
        } catch (Exception e) {
            return "Erro ao processar resposta do Gemini.";
        }
    }

    private String extractFinishReason(Map<String, Object> response) {
        try {
            List<?> candidates = (List<?>) response.get("candidates");
            if (candidates == null || candidates.isEmpty()) return null;
            Map<?, ?> firstCandidate = (Map<?, ?>) candidates.get(0);
            Object finishReason = firstCandidate.get("finishReason");
            return finishReason != null ? finishReason.toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private Integer extractUsage(Map<String, Object> response, String field) {
        try {
            Map<?, ?> usage = (Map<?, ?>) response.get("usageMetadata");
            if (usage == null) return null;
            Object value = usage.get(field);
            return value instanceof Number number ? number.intValue() : null;
        } catch (Exception e) {
            return null;
        }
    }
}
