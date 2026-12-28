package jackson.stravafit.llm;

public record LlmResponse(
        String text,
        String model,
        String promptVersion,
        Integer inputTokens,
        Integer outputTokens,
        String finishReason
) {
}