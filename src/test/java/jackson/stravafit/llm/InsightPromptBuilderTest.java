package jackson.stravafit.llm;
import jackson.stravafit.llm.InsightContext;
import jackson.stravafit.llm.InsightPromptBuilder;
import jackson.stravafit.llm.LlmRequest;
import jackson.stravafit.llm.PromptTemplates;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InsightPromptBuilderTest {

    private final InsightPromptBuilder builder = new InsightPromptBuilder(new PromptTemplates() {
        @Override
        public String insightSystem() {
            return "SYSTEM-INSTRUCTION-DE-TESTE";
        }
    });

    @Test
    void montaDadosDelimitadosComContextoCompleto() {
        InsightContext context = new InsightContext(
                "Atleta",
                "Longão mais longo do ciclo",
                "Foco de teste",
                "14,5 km em 96 min, FC média 134 bpm, Zona 2 predominante",
                "Eficiência média dos últimos 10 treinos: 1,142",
                "Meia maratona",
                "Rodagem leve na terça",
                null
        );

        LlmRequest request = builder.build(context);

        assertTrue(request.userContent().contains("<atleta>\nAtleta\n</atleta>"));
        assertTrue(request.userContent().contains("<destaque_do_dia>"));
        assertTrue(request.userContent().contains("<fatos_do_treino>"));
        assertTrue(request.userContent().contains("<historico>"));
        assertTrue(request.userContent().contains("<objetivo>"));
        assertTrue(request.userContent().contains("<proximo_passo>"));
    }

    @Test
    void omiteSecoesNulasOuVazias() {
        InsightContext context = new InsightContext(
                "Atleta",
                null,
                null,
                "5,0 km em 36 min, FC média 127 bpm",
                "   ",
                null,
                null,
                null
        );

        LlmRequest request = builder.build(context);

        assertFalse(request.userContent().contains("<destaque_do_dia>"));
        assertFalse(request.userContent().contains("<historico>"));
        assertFalse(request.userContent().contains("<objetivo>"));
        assertFalse(request.userContent().contains("<proximo_passo>"));
        assertFalse(request.userContent().contains("<conhecimento_recuperado>"));
    }

    @Test
    void systemInstructionNuncaSeMisturaComDados() {
        InsightContext context = new InsightContext(
                "Atleta", null, null,"5,0 km em 36 min", null, null, null, null
        );

        LlmRequest request = builder.build(context);

        assertEquals("SYSTEM-INSTRUCTION-DE-TESTE", request.systemInstruction());
        assertFalse(request.userContent().contains("SYSTEM-INSTRUCTION-DE-TESTE"));
    }

    @Test
    void carregaVersaoEParametrosDeGeracao() {
        InsightContext context = new InsightContext(
                "Atleta", null, null, "5,0 km em 36 min", null, null, null, null
        );

        LlmRequest request = builder.build(context);

        assertEquals(PromptTemplates.INSIGHT_VERSION, request.promptVersion());
        assertEquals(0.7, request.temperature());
        assertEquals(900, request.maxOutputTokens());
    }
}
