package jackson.stravafit.service;

import jackson.stravafit.model.ActivitySummaryEntity;
import jackson.stravafit.model.UserEntity;
import jackson.stravafit.repository.ActivitySummaryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.LinkedHashMap;
import java.util.Map;
import jackson.stravafit.model.StravaActivity;
import java.util.DoubleSummaryStatistics;
import java.util.HashMap;
import java.util.Objects;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PerformanceMetricsService {

    private final ActivitySummaryRepository activitySummaryRepository;
    private final OpenMeteoService openMeteoService;
    public static final double DEFAULT_BEGINNER_EI = 0.70;
    private final ActivityService activityService;

    public enum TipoSessaoSemanal {
        BASE_CURTA("Base Curta Aeróbica", 1, "Cenário 1 — Base/Aeróbico"),
        INTENSIDADE_TIROS("Intensidade / Tiros", 2, "Cenário 2 — Anaeróbico/Tiros"),
        BASE_LONGA("Base Longa (Longão)", 1, "Cenário 1 — Base/Aeróbico");

        private final String descricao;
        private final int cenario;
        private final String rotuloCenario;

        TipoSessaoSemanal(String descricao, int cenario, String rotuloCenario) {
            this.descricao = descricao;
            this.cenario = cenario;
            this.rotuloCenario = rotuloCenario;
        }

        public String getDescricao() {
            return descricao;
        }

        public int getCenario() {
            return cenario;
        }

        public String getRotuloCenario() {
            return rotuloCenario;
        }
    }
    public Map<DayOfWeek, TipoSessaoSemanal> mapearPapeisDosDias(List<DayOfWeek> diasOrdenados) {
        Map<DayOfWeek, TipoSessaoSemanal> mapa = new LinkedHashMap<>();
        if (diasOrdenados == null || diasOrdenados.isEmpty()) {
            return mapa;
        }

        int totalDias = diasOrdenados.size();
        if (totalDias == 1) {
            mapa.put(diasOrdenados.get(0), TipoSessaoSemanal.BASE_CURTA);
            return mapa;
        }

        if (totalDias == 2) {
            mapa.put(diasOrdenados.get(0), TipoSessaoSemanal.BASE_CURTA);
            mapa.put(diasOrdenados.get(1), TipoSessaoSemanal.BASE_LONGA);
            return mapa;
        }

        int indiceLongao = totalDias - 1;
        int indiceIntensidade = totalDias / 2;

        for (int i = 0; i < totalDias; i++) {
            DayOfWeek dia = diasOrdenados.get(i);
            if (i == indiceLongao) {
                mapa.put(dia, TipoSessaoSemanal.BASE_LONGA);
            } else if (i == indiceIntensidade) {
                mapa.put(dia, TipoSessaoSemanal.INTENSIDADE_TIROS);
            } else {
                mapa.put(dia, TipoSessaoSemanal.BASE_CURTA);
            }
        }
        return mapa;
    }
    public List<ActivitySummaryEntity> buscarTreinosNoPeriodo(Long userId, LocalDateTime inicio, LocalDateTime fim) {
        if (userId == null || inicio == null || fim == null) {
            return List.of();
        }
        List<ActivitySummaryEntity> encontrados = activitySummaryRepository
                .findByUserIdAndStartDateBetweenOrderByStartDateAsc(userId, inicio, fim);
        return encontrados != null ? encontrados : List.of();
    }

    public String formatarResumoTreinos(List<ActivitySummaryEntity> treinos) {
        if (treinos == null || treinos.isEmpty()) {
            return "Nenhum treino registrado no período.";
        }

        StringBuilder sb = new StringBuilder();
        for (ActivitySummaryEntity treino : treinos) {
            sb.append("- Data: ").append(treino.getStartDate())
                    .append(" | Cenário: ").append(treino.getDetectedScenario())
                    .append(" | Zona Dominante: ").append(treino.getDominantZone())
                    .append(" | EI: ").append(treino.getEfficiencyIndex())
                    .append("\n");
        }
        return sb.toString().trim();
    }
    public record ClassificacaoResultado(String tipoEstimulo, int janelasInstaveis) {}

    public record SessionMetrics(
            double distanciaKm,
            String paceMedio,
            double avgHr,
            double maxHr,
            double sdHr,
            double maiorPico,
            double maiorVariacao,
            Map<Integer, Double> zonePercentages,
            String zonaPredominante,
            double z2Percent,
            double efficiencyIndex,
            boolean paceDriftPresente,
            double paceDriftPercent,
            String resumoMinutoAMinuto
    ) {}

    public SessionMetrics calcularMetricasSessao(
            List<StravaActivity.MinuteAnalysis> analysis,
            Double distanceMeters,
            Double averageSpeedMps,
            UserEntity user) {

        double distanciaKm = (distanceMeters != null) ? distanceMeters / 1000.0 : 0.0;
        String paceMedio = formatarPace(averageSpeedMps);

        if (analysis == null || analysis.isEmpty()) {
            return new SessionMetrics(
                    distanciaKm, paceMedio, 0.0, 0.0, 0.0, 0.0, 0.0,
                    Map.of(1, 0.0, 2, 0.0, 3, 0.0, 4, 0.0, 5, 0.0),
                    "N/A", 0.0, 0.0, false, 0.0, "Sem dados minuto a minuto."
            );
        }

        List<Double> hrData = analysis.stream()
                .map(StravaActivity.MinuteAnalysis::getAverageHeartRate)
                .filter(Objects::nonNull)
                .toList();

        DoubleSummaryStatistics hrStats = hrData.stream()
                .mapToDouble(Double::doubleValue)
                .summaryStatistics();

        double avgHr = hrStats.getCount() > 0 ? hrStats.getAverage() : 0.0;
        double maxHr = hrStats.getCount() > 0 ? hrStats.getMax() : 0.0;

        double variancia = hrData.stream()
                .mapToDouble(hr -> Math.pow(hr - avgHr, 2))
                .average()
                .orElse(0.0);
        double sdHr = Math.sqrt(variancia);

        double maiorPico = analysis.stream()
                .map(StravaActivity.MinuteAnalysis::getMaxHeartRate)
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .max()
                .orElse(maxHr);

        double maiorVariacao = 0.0;
        for (int i = 1; i < hrData.size(); i++) {
            double diff = Math.abs(hrData.get(i) - hrData.get(i - 1));
            if (diff > maiorVariacao) {
                maiorVariacao = diff;
            }
        }

        Integer hrMaxUser = (user != null && user.getHrMax() != null) ? user.getHrMax() : 185;
        Integer hrRestUser = (user != null && user.getHrResting() != null) ? user.getHrResting() : 60;
        String hrZoneSource = (user != null) ? user.getHrZoneSource() : null;
        Integer lv1 = (user != null) ? user.getZ2MaxBpm() : null;
        Integer lv2 = (user != null) ? user.getZ4MaxBpm() : null;

        Map<Integer, Long> zoneCounts = hrData.stream()
                .map(bpm -> activityService.resolveZoneForBpm(bpm, hrZoneSource, lv1, lv2, hrMaxUser, hrRestUser))
                .filter(z -> z > 0)
                .collect(Collectors.groupingBy(z -> z, Collectors.counting()));

        long totalMinutos = hrData.size();
        Map<Integer, Double> zonePercentages = new HashMap<>();
        int zonaDom = 1;
        double maiorPct = -1.0;

        for (int z = 1; z <= 5; z++) {
            long count = zoneCounts.getOrDefault(z, 0L);
            double pct = totalMinutos > 0 ? (count * 100.0) / totalMinutos : 0.0;
            zonePercentages.put(z, pct);
            if (pct > maiorPct) {
                maiorPct = pct;
                zonaDom = z;
            }
        }

        String zonaPredominante = totalMinutos > 0
                ? String.format("Z%d (%.1f%%)", zonaDom, maiorPct)
                : "N/A";
        double z2Percent = zonePercentages.getOrDefault(2, 0.0);

        double speedMpm = (averageSpeedMps != null && averageSpeedMps > 0) ? averageSpeedMps * 60.0 : 0.0;
        double efficiencyIndex = (avgHr > 0 && speedMpm > 0) ? (speedMpm / avgHr) : 0.0;

        double paceDriftPercent = calcularPaceDriftPercent(analysis);
        boolean paceDriftPresente = paceDriftPercent > 5.0;

        String resumoMinutos = analysis.stream()
                .map(m -> String.format("Min %d: FC %.0f bpm (Z%d) | Pace %.2f min/km",
                        m.getMinute(), m.getAverageHeartRate(), m.getZone(), m.getNormalizedPaceMinKm()))
                .collect(Collectors.joining("\n"));

        return new SessionMetrics(
                distanciaKm, paceMedio, avgHr, maxHr, sdHr, maiorPico, maiorVariacao,
                zonePercentages, zonaPredominante, z2Percent, efficiencyIndex,
                paceDriftPresente, paceDriftPercent, resumoMinutos
        );
    }

    public ClassificacaoResultado classificarEstimuloFisiologico(
            List<StravaActivity.MinuteAnalysis> analysis,
            UserEntity user) {
        if (analysis == null || analysis.isEmpty()) {
            return new ClassificacaoResultado("Cenário 1 — Base / Aeróbico Contínuo", 0);
        }

        Integer hrMaxUser = (user != null && user.getHrMax() != null) ? user.getHrMax() : 185;
        Integer hrRestUser = (user != null && user.getHrResting() != null) ? user.getHrResting() : 60;
        String hrZoneSource = (user != null) ? user.getHrZoneSource() : null;
        Integer lv1 = (user != null) ? user.getZ2MaxBpm() : null;
        Integer lv2 = (user != null) ? user.getZ4MaxBpm() : null;

        int janelasInstaveis = 0;
        for (StravaActivity.MinuteAnalysis m : analysis) {
            double bpmMedio = m.getAverageHeartRate();
            if (bpmMedio > 0) {
                int zona = activityService.resolveZoneForBpm(
                        bpmMedio, hrZoneSource, lv1, lv2, hrMaxUser, hrRestUser);
                if (zona >= 3) {
                    janelasInstaveis++;
                }
            }
        }

        boolean ehIntenso = janelasInstaveis >= 4;
        String tipoEstimulo = ehIntenso
                ? "Cenário 2 — Anaeróbico / Tiros ou Intensidade"
                : "Cenário 1 — Base / Aeróbico Contínuo";

        return new ClassificacaoResultado(tipoEstimulo, janelasInstaveis);
    }

    private String formatarPace(Double averageSpeedMps) {
        if (averageSpeedMps == null || averageSpeedMps <= 0) {
            return "0:00 /km";
        }
        double paceDecimal = (1000.0 / averageSpeedMps) / 60.0;
        int minutos = (int) paceDecimal;
        int segundos = (int) Math.round((paceDecimal - minutos) * 60.0);
        if (segundos == 60) {
            minutos++;
            segundos = 0;
        }
        return String.format("%d:%02d /km", minutos, segundos);
    }

    private double calcularPaceDriftPercent(List<StravaActivity.MinuteAnalysis> analysis) {
        if (analysis.size() < 6) {
            return 0.0;
        }
        int meio = analysis.size() / 2;
        double efPrimeiraMetade = calcularEficienciaMetade(analysis.subList(0, meio));
        double efSegundaMetade = calcularEficienciaMetade(analysis.subList(meio, analysis.size()));
        if (efPrimeiraMetade <= 0.0 || efSegundaMetade <= 0.0) {
            return 0.0;
        }
        return ((efPrimeiraMetade - efSegundaMetade) / efPrimeiraMetade) * 100.0;
    }

    private double calcularEficienciaMetade(List<StravaActivity.MinuteAnalysis> trecho) {
        double avgHr = trecho.stream()
                .map(StravaActivity.MinuteAnalysis::getAverageHeartRate)
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        double avgSpeedMpm = trecho.stream()
                .map(StravaActivity.MinuteAnalysis::getNormalizedSpeedMpm)
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
        return (avgHr > 0 && avgSpeedMpm > 0) ? (avgSpeedMpm / avgHr) : 0.0;
    }
        public Set<DayOfWeek> resolverDiasDeTreinoSet(UserEntity user) {
        if (user == null || user.getTrainingDays() == null || user.getTrainingDays().isBlank()) {
            return EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY);
        }

        Set<DayOfWeek> parsed = new LinkedHashSet<>();
        for (String token : user.getTrainingDays().split("[,;\\s]+")) {
            DayOfWeek day = mapTokenToDayOfWeek(token);
            if (day != null) {
                parsed.add(day);
            }
        }

        if (parsed.isEmpty()) {
            return EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY);
        }

        List<DayOfWeek> ordered = new ArrayList<>(parsed);
        ordered.sort(Comparator.comparingInt(DayOfWeek::getValue));

        if (user.getWeeklyFrequency() != null && user.getWeeklyFrequency() > 0 && ordered.size() > user.getWeeklyFrequency()) {
            ordered = ordered.subList(0, user.getWeeklyFrequency());
        }

        return new LinkedHashSet<>(ordered);
    }

    public List<DayOfWeek> resolverDiasDeTreinoLista(UserEntity user) {
        return Collections.unmodifiableList(new ArrayList<>(resolverDiasDeTreinoSet(user)));
    }

    public double calcularMediaEIPorDiaEScenario(
            Long userId,
            int cenario,
            DayOfWeek diaDaSemana,
            int limiteTreinos,
            double fallbackEI) {

        if (userId == null || diaDaSemana == null) {
            return fallbackEI;
        }

        int safeLimit = limiteTreinos > 0 ? limiteTreinos : 5;
        List<ActivitySummaryEntity> historico = activitySummaryRepository
                .findTop10ByUserIdAndDetectedScenarioOrderByStartDateDesc(userId, cenario);

        if (historico == null || historico.isEmpty()) {
            return fallbackEI;
        }

        List<ActivitySummaryEntity> ultimosDoDia = historico.stream()
                .filter(a -> a.getStartDate() != null && a.getStartDate().getDayOfWeek() == diaDaSemana)
                .limit(safeLimit)
                .toList();

        if (ultimosDoDia.isEmpty()) {
            return fallbackEI;
        }

        return ultimosDoDia.stream()
                .filter(a -> a.getEfficiencyIndex() != null)
                .mapToDouble(ActivitySummaryEntity::getEfficiencyIndex)
                .average()
                .orElse(fallbackEI);
    }
    public String obterResumoClimaSessao(Double latitude, Double longitude, ZonedDateTime activityDate) {
        if (latitude == null || longitude == null || activityDate == null) {
            return "Dados climáticos indisponíveis para a sessão.";
        }

        try {
            LocalDateTime dataLocal = activityDate.toLocalDateTime();
            jackson.stravafit.model.WeatherData weatherData =
                    openMeteoService.getWeatherForLocation(latitude, longitude, dataLocal);
            if (weatherData == null) {
                return "Dados climáticos indisponíveis para a sessão.";
            }
            String clima = weatherData.toString();
            if (clima.isBlank()) {
                return "Dados climáticos indisponíveis para a sessão.";
            }
            return clima;
        } catch (Exception ex) {
            log.warn("Falha ao consultar clima histórico via OpenMeteoService: {}", ex.getMessage());
            return "Dados climáticos indisponíveis para a sessão.";
        }
    }
    public double calcularMediaEIPorDiaEScenario(
            Long userId,
            int cenario,
            DayOfWeek diaDaSemana,
            int limiteTreinos) {
        return calcularMediaEIPorDiaEScenario(userId, cenario, diaDaSemana, limiteTreinos, DEFAULT_BEGINNER_EI);
    }
    private double[] obterCortesNivel(String gender, String goalCategory, int cenario) {
        boolean isFemale = "FEMALE".equalsIgnoreCase(gender);
        String goal = normalizarObjetivo(goalCategory);

        if ("HIGH_PERFORMANCE".equals(goal) && cenario == 2) {
            return isFemale
                    ? new double[]{0.74, 0.80, 0.86, 0.92, 0.98, 1.04, 1.10, 1.15, 1.19}
                    : new double[]{0.75, 0.81, 0.87, 0.93, 0.99, 1.05, 1.10, 1.15, 1.20};
        }

        if (isFemale) {
            return new double[]{0.74, 0.79, 0.84, 0.89, 0.94, 0.99, 1.03, 1.07, 1.11, 1.15, 1.19};
        }

        return new double[]{0.75, 0.80, 0.85, 0.90, 0.95, 1.00, 1.04, 1.08, 1.12, 1.16, 1.20};
    }

    private String normalizarObjetivo(String goalCategory) {
        if (goalCategory == null || goalCategory.isBlank()) {
            return "ROUTINE_CONSISTENCY";
        }
        return goalCategory.trim().toUpperCase();
    }

    public int calcularNivelPorEI(double mediaEI, String gender, String goalCategory, int cenario) {
        String goal = normalizarObjetivo(goalCategory);
        int nivelMaximo = ("HIGH_PERFORMANCE".equals(goal) && cenario == 2) ? 10 : 12;

        double[] cortes = obterCortesNivel(gender, goal, cenario);
        for (int i = cortes.length - 1; i >= 0; i--) {
            if (mediaEI >= cortes[i]) {
                return Math.min(nivelMaximo, i + 2);
            }
        }
        return 1;
    }

    private DayOfWeek mapTokenToDayOfWeek(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return null;
        }
        String clean = rawToken.trim().toUpperCase();
        return switch (clean) {
            case "SEG", "SEGUNDA", "SEGUNDA-FEIRA", "MONDAY", "MON" -> DayOfWeek.MONDAY;
            case "TER", "TERCA", "TERÇA", "TERCA-FEIRA", "TERÇA-FEIRA", "TUESDAY", "TUE" -> DayOfWeek.TUESDAY;
            case "QUA", "QUARTA", "QUARTA-FEIRA", "WEDNESDAY", "WED" -> DayOfWeek.WEDNESDAY;
            case "QUI", "QUINTA", "QUINTA-FEIRA", "THURSDAY", "THU" -> DayOfWeek.THURSDAY;
            case "SEX", "SEXTA", "SEXTA-FEIRA", "FRIDAY", "FRI" -> DayOfWeek.FRIDAY;
            case "SAB", "SÁB", "SABADO", "SÁBADO", "SATURDAY", "SAT" -> DayOfWeek.SATURDAY;
            case "DOM", "DOMINGO", "SUNDAY", "SUN" -> DayOfWeek.SUNDAY;
            default -> {
                try {
                    yield DayOfWeek.valueOf(clean);
                } catch (IllegalArgumentException ex) {
                    yield null;
                }
            }
        };
    }

}