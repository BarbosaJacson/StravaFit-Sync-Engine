package jackson.stravafit.llm;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkoutAnalysisFocusTest {

    private final WorkoutAnalysisFocus focus = new WorkoutAnalysisFocus();

    @Test
    void intervaladoAvaliaEsforcoERecuperacao() {
        String result = focus.focusFor("INTENSO / INTERVALADO (TIROS)", 2, 33);

        assertTrue(result.contains("intervalado"));
        assertTrue(result.contains("Recuperação entre esforços"));
    }

    @Test
    void zonaAltaTambemEhTratadaComoIntensa() {
        String result = focus.focusFor("TEMPO", 4, 40);

        assertTrue(result.contains("intervalado/intenso"));
    }

    @Test
    void longaoAvaliaDurabilidade() {
        String result = focus.focusFor("ZONA 2 PREDOMINANTE (FATMAX)", 2, 96);

        assertTrue(result.contains("Longão"));
        assertTrue(result.contains("Durabilidade"));
    }

    @Test
    void rodagemLeveAvaliaEstabilidade() {
        String result = focus.focusFor("ZONA 2 PREDOMINANTE (FATMAX)", 2, 36);

        assertTrue(result.contains("Estabilidade cardíaca"));
    }
}
