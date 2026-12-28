package jackson.stravafit.llm;

import org.springframework.stereotype.Component;

/**
 * Decide, em Java, qual é o fato mais importante do treino.
 * É esse destaque que ancora a narrativa do LLM e quebra o molde:
 * treinos diferentes começam por fatos diferentes.
 */
@Component
public class WorkoutHighlightDetector {

    public record WorkoutFacts(
            double distanciaKm,
            int duracaoMin,
            String zonaDominante,
            double efficiencyIndex,
            Double efficiencyIndexHistorico,
            Integer diasDesdeUltimoTreino,
            Boolean planoCumprido,
            boolean recordeDeDistancia
    ) {
    }

    public String detect(WorkoutFacts facts) {
        if (facts.diasDesdeUltimoTreino() != null && facts.diasDesdeUltimoTreino() >= 7) {
            return "Retorno após " + facts.diasDesdeUltimoTreino()
                    + " dias sem treinar: o fato principal é ter voltado, não o desempenho.";
        }
        if (facts.recordeDeDistancia()) {
            return "Maior distância já registrada pelo atleta: " + formatKm(facts.distanciaKm()) + ".";
        }
        if (Boolean.FALSE.equals(facts.planoCumprido())) {
            return "Treino abaixo do planejado: reconhecer o dia difícil sem dramatizar "
                    + "e apontar o que ainda foi aproveitado.";
        }
        if (facts.efficiencyIndexHistorico() != null
                && facts.efficiencyIndex() >= facts.efficiencyIndexHistorico() * 1.05) {
            return "Eficiência acima da média histórica do atleta neste treino.";
        }
        if ("Z4".equals(facts.zonaDominante()) || "Z5".equals(facts.zonaDominante())) {
            return "Treino de alta intensidade, com predominância em " + facts.zonaDominante() + ".";
        }
        if (facts.duracaoMin() >= 90) {
            return "Longão de " + formatKm(facts.distanciaKm()) + " em " + facts.duracaoMin()
                    + " minutos, com foco em sustentação aeróbica.";
        }
        return "Treino de manutenção em " + facts.zonaDominante()
                + ", dentro do padrão recente do atleta.";
    }

    private String formatKm(double distanciaKm) {
        return String.format("%.1f km", distanciaKm).replace('.', ',');
    }
}
