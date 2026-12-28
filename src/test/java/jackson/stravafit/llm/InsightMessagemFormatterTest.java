package jackson.stravafit.llm;

import jackson.stravafit.llm.InsightMessageFormatter.MessageData;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InsightMessageFormatterTest {

    private final InsightMessageFormatter formatter = new InsightMessageFormatter();

    @Test
    void montaCabecalhoMetricasENarrativa() {
        MessageData data = new MessageData(
                "Morning Run", "28/12/2026 05:46", "Umidade 95%",
                12.0, 89, "7:25 min/km", 129, 141, 2, 1.053,
                "Zona 2 predominante"
        );

        String message = formatter.format(data, "Bom trabalho na manutenção de hoje.");

        assertTrue(message.startsWith("NOVO TREINO ANALISADO: Morning Run"));
        assertTrue(message.startsWith("28/12/2026 05:46"));
        assertTrue(message.contains("12,0 km | 89 min"));
        assertTrue(message.contains("FC média 129 bpm"));
        assertTrue(message.contains("Bom trabalho na manutenção de hoje."));
        assertTrue(message.contains("Não substitui orientação médica"));
    }

    @Test
    void omiteClimaEStimuloQuandoAusentes() {
        MessageData data = new MessageData(
                "Corrida", "28/12/2026 06:00", null,
                5.0, 36, "7:12 min/km", 127, 135, 2, 1.125, null
        );

        String message = formatter.format(data, "Texto da análise.");

        assertFalse(message.contains("Clima:"));
        assertFalse(message.contains("Estímulo:"));
    }
}
