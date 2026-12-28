package jackson.stravafit.llm;

import org.springframework.stereotype.Component;

/**
 * Define a lente de análise conforme o tipo do treino.
 * Cada tipo de sessão pede perguntas diferentes: intervalado avalia
 * repetições e recuperação; Zona 2 avalia estabilidade; longão avalia
 * durabilidade. O Java escolhe a lente, o LLM escreve dentro dela.
 */
@Component
public class WorkoutAnalysisFocus {

    public String focusFor(String tipoEstimulo, int zonaDominante, int duracaoMin) {
        String tipo = tipoEstimulo != null ? tipoEstimulo.toUpperCase() : "";

        if (tipo.contains("INTERVALADO") || tipo.contains("TIROS")
                || zonaDominante >= 4) {
            return """
                    Treino intervalado/intenso. Avalie, nesta ordem de importância:
                    1. Qualidade do esforço principal: tempo nas zonas altas, pico de FC e se a intensidade foi a planejada.
                    2. Recuperação entre esforços: a FC caiu o suficiente nos intervalos?
                    3. Consistência: o ritmo se manteve ou desabou nas últimas repetições?
                    4. Custo da sessão e o que ela pede de recuperação antes do próximo treino forte.
                    Não trate este treino como rodagem leve nem elogie economia aeróbica como fato principal.""";
        }

        if (duracaoMin >= 90) {
            return """
                    Longão. Avalie, nesta ordem de importância:
                    1. Durabilidade: ritmo e FC se mantiveram estáveis até o fim ou houve deriva?
                    2. Controle de intensidade: permaneceu na zona planejada sem virar treino de ritmo?
                    3. Custo acumulado: clima, altimetria e tempo total sobre as pernas.
                    4. Recuperação e reposição proporcionais ao tamanho da sessão.""";
        }

        if (zonaDominante <= 2) {
            return """
                    Rodagem aeróbica em Zona 1/2. Avalie, nesta ordem de importância:
                    1. Estabilidade cardíaca: FC controlada e dentro da faixa planejada.
                    2. Eficiência: o que o índice de eficiência diz comparado ao histórico do atleta.
                    3. Disciplina de intensidade: resistiu a acelerar além do objetivo da sessão?
                    4. Papel desta rodagem na semana: base, recuperação ou manutenção.""";
        }

        return """
                Treino de ritmo/tempo. Avalie, nesta ordem de importância:
                1. Sustentação do esforço: ritmo firme sem quebra no final.
                2. Resposta cardíaca ao esforço contínuo em zona moderada/alta.
                3. Comparação com sessões semelhantes do histórico.
                4. Recuperação necessária antes do próximo estímulo.""";
    }
}
