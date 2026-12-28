package jackson.stravafit.llm;

public record LlmRequest(
        String systemInstruction,
        String userContent,
        double temperature,
        int maxOutputTokens,
        String promptVersion
) {
}