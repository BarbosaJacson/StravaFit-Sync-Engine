package jackson.stravafit.llm;

import jackson.stravafit.llm.WorkoutHighlightDetector.WorkoutFacts;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkoutHighlightDetectorTest {

    private final WorkoutHighlightDetector detector = new WorkoutHighlightDetector();

    @Test
    void retornoAposPausaTemPrioridadeMaxima() {
        WorkoutFacts facts = new WorkoutFacts(5.0, 36, "Z2", 1.125, 1.0, 10, true, true);

        assertTrue(detector.detect(facts).startsWith("Retorno após 10 dias"));
    }

    @Test
    void recordeDeDistanciaVenceOutrosDestaques() {
        WorkoutFacts facts = new WorkoutFacts(14.5, 96, "Z2", 1.110, 1.0, 2, true, true);

        assertTrue(detector.detect(facts).contains("Maior distância"));
    }

    @Test
    void planoNaoCumpridoEhReconhecidoComHonestidade() {
        WorkoutFacts facts = new WorkoutFacts(4.0, 30, "Z3", 0.95, 1.1, 1, false, false);

        assertTrue(detector.detect(facts).contains("abaixo do planejado"));
    }

    @Test
    void eficienciaAcimaDoHistoricoViraDestaque() {
        WorkoutFacts facts = new WorkoutFacts(5.2, 33, "Z2", 1.152, 1.05, 2, true, false);

        assertTrue(detector.detect(facts).contains("acima da média histórica"));
    }

    @Test
    void longaoSemOutroDestaqueEhDescritoComoLongao() {
        WorkoutFacts facts = new WorkoutFacts(14.5, 96, "Z2", 1.110, 1.142, 2, true, false);

        assertTrue(detector.detect(facts).startsWith("Longão de 14,5 km"));
    }

    @Test
    void treinoComumCaiNoPadraoDeManutencao() {
        WorkoutFacts facts = new WorkoutFacts(5.0, 36, "Z2", 1.125, 1.142, 2, true, false);

        assertTrue(detector.detect(facts).contains("manutenção em Z2"));
    }
}
