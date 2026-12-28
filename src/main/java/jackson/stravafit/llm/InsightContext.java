package jackson.stravafit.llm;

/**
 * Fatos que o Java já decidiu e calculou, prontos para o LLM narrar.
 * Campos opcionais podem ser nulos; o builder só inclui o que existe,
 * para o modelo nunca precisar completar dado que falta.
 */
public record InsightContext(
        String primeiroNome,
        String destaqueDoDia,
        String focoAnalise,
        String fatosDoTreino,
        String resumoHistorico,
        String objetivo,
        String proximoPasso,
        String conhecimentoRecuperado
) {
}
