package jackson.stravafit.llm;

import org.springframework.stereotype.Component;

/**
 * Monta a mensagem final do insight. Cabeçalho, métricas e rodapé são
 * responsabilidade do Java; o LLM entrega somente a narrativa.
 */
@Component
public class InsightMessageFormatter {

    public record MessageData(
            String nomeAtividade,
            String dataHora,
            String clima,
            double distanciaKm,
            int duracaoMin,
            String paceMedio,
            double fcMedia,
            double fcMaxima,
            int zonaDominante,
            double efficiencyIndex,
            String classificacaoEstimulo
    ) {
    }

    public String format(MessageData data, String narrativa) {
        StringBuilder message = new StringBuilder();
        message.append("NOVO TREINO ANALISADO: ").append(data.nomeAtividade()).append("\n\n");
        message.append(data.dataHora()).append('\n');
        if (data.clima() != null && !data.clima().isBlank()) {
            message.append("Clima: ").append(data.clima().trim()).append('\n');
        }
        message.append('\n');
        message.append(String.format(
                "%.1f km | %d min | Pace %s | FC média %.0f bpm | FC máxima %.0f bpm | Zona dominante Z%d | Eficiência %.3f%n",
                data.distanciaKm(), data.duracaoMin(), data.paceMedio(),
                data.fcMedia(), data.fcMaxima(), data.zonaDominante(), data.efficiencyIndex()
        ).replace('.', ','));
        if (data.classificacaoEstimulo() != null && !data.classificacaoEstimulo().isBlank()) {
            message.append("Estímulo: ").append(data.classificacaoEstimulo().trim()).append('\n');
        }
        message.append('\n').append(narrativa.trim()).append("\n\n");
        message.append("Análise automática de treino. Não substitui orientação médica ou de um profissional de educação física.");
        return message.toString();
    }
}
