package jackson.stravafit.llm;

import org.springframework.stereotype.Component;

/**
 * Monta o LlmRequest do insight: system instruction versionada de um lado,
 * dados delimitados do outro. Nenhuma instrução mora aqui dentro dos dados.
 */
@Component
public class InsightPromptBuilder {

    private static final double TEMPERATURE = 0.7;
    private static final int MAX_OUTPUT_TOKENS = 900;

    private final PromptTemplates templates;

    public InsightPromptBuilder(PromptTemplates templates) {
        this.templates = templates;
    }

    public LlmRequest build(InsightContext context) {
        return new LlmRequest(
                templates.insightSystem(),
                buildUserContent(context),
                TEMPERATURE,
                MAX_OUTPUT_TOKENS,
                PromptTemplates.INSIGHT_VERSION
        );
    }

    private String buildUserContent(InsightContext context) {
        StringBuilder content = new StringBuilder();
        appendSection(content, "atleta", context.primeiroNome());
        appendSection(content, "destaque_do_dia", context.destaqueDoDia());
        appendSection(content, "foco_da_analise", context.focoAnalise());
        appendSection(content, "fatos_do_treino", context.fatosDoTreino());
        appendSection(content, "historico", context.resumoHistorico());
        appendSection(content, "objetivo", context.objetivo());
        appendSection(content, "proximo_passo", context.proximoPasso());
        appendSection(content, "conhecimento_recuperado", context.conhecimentoRecuperado());
        return content.toString().trim();
    }

    private void appendSection(StringBuilder content, String tag, String value) {
        if (value == null || value.isBlank()) {
            return;
        }
        content.append('<').append(tag).append(">\n")
                .append(value.trim()).append('\n')
                .append("</").append(tag).append(">\n\n");
    }
}
