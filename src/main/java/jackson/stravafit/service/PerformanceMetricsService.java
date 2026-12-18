package jackson.stravafit.service;

import jackson.stravafit.model.ActivityEntity;
import jackson.stravafit.model.ActivitySummaryEntity;
import jackson.stravafit.model.StravaActivity;
import jackson.stravafit.model.UserEntity;
import jackson.stravafit.model.WeatherData;
import jackson.stravafit.repository.ActivityRepository;
import jackson.stravafit.repository.ActivitySummaryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PerformanceMetricsService {

    private final ActivitySummaryRepository activitySummaryRepository;
    private final OpenMeteoService openMeteoService;
    public static final double DEFAULT_BEGINNER_EI = 0.70;
    private final ActivityService activityService;
    private final ActivityRepository activityRepository;
    private static final ZoneId ZONE_SP = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter NEXT_WORKOUT_FORMATTER =
            DateTimeFormatter.ofPattern("EEEE, dd/MM/yyyy");

    private static final String CLIMA_INDISPONIVEL = "Dados climáticos indisponíveis para a sessão.";
    private static final int HR_MAX_PADRAO = 185;
    private static final int HR_REST_PADRAO = 60;
    private static final String CLIMA_HEADER_INDISPONIVEL = "🌤️ CLIMA DURANTE O TREINO: Dados indisponíveis";
    private static final int JANELA_CLASSIFICACAO = 3;
    private static final double DESVIO_PICO_BPM = 8.0;
    private static final int LIMITE_MEDIA_EI_CENARIO = 5;

    // ------------------------------------------------------------------
    // Tipos
    // ------------------------------------------------------------------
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
    public record HistoricoCenarios(
            List<ActivitySummaryEntity> tiros,
            List<ActivitySummaryEntity> cenario1,
            List<ActivitySummaryEntity> linhaDoTempo,   // tiros + cenário 1, mais recente primeiro
            double mediaEIBaseCurta,
            double mediaEIBaseLonga,
            double mediaEITiros,
            double mediaEIUltimos10) {}

    public HistoricoCenarios montarHistoricoCenarios(
            UserEntity user,
            Long activityId,
            ActivitySummaryEntity sessaoAtual,
            boolean ehTiro) {

        Long userId = user != null ? user.getId() : null;
        LocalDate dataTreino = sessaoAtual.getStartDate().toLocalDate();

        List<ActivitySummaryEntity> tiros = historicoSemSessaoAtual(userId, 2, activityId, dataTreino);
        List<ActivitySummaryEntity> cenario1 = historicoSemSessaoAtual(userId, 1, activityId, dataTreino);

        // A sessão de hoje ainda não está no banco: entra na lista do cenário detectado
        (ehTiro ? tiros : cenario1).add(sessaoAtual);

        Comparator<ActivitySummaryEntity> maisRecentePrimeiro =
                Comparator.comparing(ActivitySummaryEntity::getStartDate).reversed();
        tiros.sort(maisRecentePrimeiro);
        cenario1.sort(maisRecentePrimeiro);

        List<ActivitySummaryEntity> linhaDoTempo = new ArrayList<>(tiros);
        linhaDoTempo.addAll(cenario1);
        linhaDoTempo.sort(maisRecentePrimeiro);

        // Papéis dos dias (curta / intensidade / longa) vêm de uma única regra
        Map<DayOfWeek, TipoSessaoSemanal> papeis = mapearPapeisDosDias(resolverDiasDeTreinoLista(user));

        return new HistoricoCenarios(
                tiros,
                cenario1,
                linhaDoTempo,
                calcularMediaEI(filtrarPorPapel(cenario1, papeis, TipoSessaoSemanal.BASE_CURTA)),
                calcularMediaEI(filtrarPorPapel(cenario1, papeis, TipoSessaoSemanal.BASE_LONGA)),
                calcularMediaEI(tiros),
                calcularMediaEI(linhaDoTempo, 10));
    }

    private List<ActivitySummaryEntity> historicoSemSessaoAtual(
            Long userId, int cenario, Long activityId, LocalDate dataTreino) {
        if (userId == null) {
            return new ArrayList<>();
        }
        List<ActivitySummaryEntity> original = activitySummaryRepository
                .findTop10ByUserIdAndDetectedScenarioOrderByStartDateDesc(userId, cenario);
        if (original == null) {
            return new ArrayList<>();
        }
        return original.stream()
                .filter(a -> a != null && a.getStartDate() != null)
                .filter(a -> !a.getStartDate().toLocalDate().equals(dataTreino))
                .filter(a -> a.getActivityId() == null || !a.getActivityId().equals(activityId))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    private List<ActivitySummaryEntity> filtrarPorPapel(
            List<ActivitySummaryEntity> lista,
            Map<DayOfWeek, TipoSessaoSemanal> papeis,
            TipoSessaoSemanal papel) {
        return lista.stream()
                .filter(a -> papeis.get(a.getStartDate().getDayOfWeek()) == papel)
                .toList();
    }

    private double calcularMediaEI(List<ActivitySummaryEntity> lista) {
        return calcularMediaEI(lista, LIMITE_MEDIA_EI_CENARIO);
    }

    private double calcularMediaEI(List<ActivitySummaryEntity> lista, int limite) {
        return lista.stream()
                .map(ActivitySummaryEntity::getEfficiencyIndex)
                .filter(ei -> ei != null && ei > 0)
                .limit(limite)
                .mapToDouble(Double::doubleValue)
                .average()
                .orElse(0.0);
    }
    private static final DateTimeFormatter DATA_CURTA = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final int MAX_CHARS_DIAGNOSTICO = 600;   // 0 = sem limite

    public String formatarLinhaDoTempo(List<ActivitySummaryEntity> linhaDoTempo, int limite) {
        StringBuilder sb = new StringBuilder();

        for (ActivitySummaryEntity a : linhaDoTempo.stream().limit(limite).toList()) {
            String tipo = (a.getDetectedScenario() != null && a.getDetectedScenario() == 2)
                    ? "TIROS" : "Z2 / RODAGEM";
            String ef = a.getEfficiencyIndex() != null
                    ? String.format("%.3f", a.getEfficiencyIndex().doubleValue()) : "N/D";
            String fc = a.getAverageHeartRate() != null
                    ? String.format("%.0f", a.getAverageHeartRate().doubleValue()) : "N/D";

            sb.append(String.format("• Data: %s (%s) | Efficiency: %s | FC Méd: %s bpm\n",
                    a.getStartDate().format(DATA_CURTA), tipo, ef, fc));

            String diagnostico = a.getAiAnalysisSummary();
            if (diagnostico != null && !diagnostico.isBlank()) {
                String texto = diagnostico.replace('\n', ' ').trim();
                if (MAX_CHARS_DIAGNOSTICO > 0 && texto.length() > MAX_CHARS_DIAGNOSTICO) {
                    texto = texto.substring(0, MAX_CHARS_DIAGNOSTICO) + "…";
                }
                sb.append("  [Diagnóstico Anterior]: ").append(texto).append("\n");
            }
            sb.append("\n");
        }
        return sb.toString();
    }
    public String calcularProximaDataTreino(ZonedDateTime date, Set<DayOfWeek> diasDeTreino) {
        LocalDate today = LocalDate.now(ZONE_SP);
        LocalDate baseDate = (date != null && !date.toLocalDate().isBefore(today))
                ? date.toLocalDate()
                : today;
        LocalDate dataIteracao = baseDate.plusDays(1);

        Set<DayOfWeek> diasValidos = (diasDeTreino != null && !diasDeTreino.isEmpty())
                ? diasDeTreino
                : Set.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY);

        int tentativas = 0;
        while (!diasValidos.contains(dataIteracao.getDayOfWeek()) && tentativas < 7) {
            dataIteracao = dataIteracao.plusDays(1);
            tentativas++;
        }

        return dataIteracao.format(NEXT_WORKOUT_FORMATTER.withLocale(Locale.forLanguageTag("pt-BR")));
    }

           public record SessionMetrics(
            double distanciaKm,
            String paceMedio,
            double avgHr,
            double maxHr,
            double sdHr,
            double maiorPico,
            double maiorVariacao,
            Map<Integer, Double> zonePercentages,
            int zonaDominante,
            double z2Percent,
            double efficiencyIndex,
            boolean paceDriftPresente,
            double paceDriftPercent,
            String resumoMinutoAMinuto,
            Double vo2Estimado,
            double ganhoAlt,
            double perdaAlt,
            int duracaoMin,
            String comportamentoCardiaco
    ) {}

    public record FaixaZonaBpm(int minBpm, int maxBpm) {}

    public record HistoricoMedioMetrics(
            int quantidadeTreinos,
            double vo2MaxMedio,
            int fcMaximaMedia,
            int fcMediaGeral,
            String paceMedioFormatado,
            double eficienciaMedia
    ) {}
    public Map<Integer, FaixaZonaBpm> obterFaixasZonaBpm(UserEntity user) {
        PerfilFc perfil = PerfilFc.de(user);
        Map<Integer, Integer> minBpms = new HashMap<>();
        Map<Integer, Integer> maxBpms = new HashMap<>();

        int piso = Math.max(40, perfil.hrRest());
        int teto = Math.max(piso + 10, perfil.hrMax());

        for (int bpm = piso; bpm <= teto; bpm++) {
            int zona = resolverZona(bpm, perfil);
            if (zona >= 1 && zona <= 5) {
                minBpms.merge(zona, bpm, Math::min);
                maxBpms.merge(zona, bpm, Math::max);
            }
        }

        Map<Integer, FaixaZonaBpm> faixas = new LinkedHashMap<>();
        for (int z = 1; z <= 5; z++) {
            if (minBpms.containsKey(z) && maxBpms.containsKey(z)) {
                faixas.put(z, new FaixaZonaBpm(minBpms.get(z), maxBpms.get(z)));
            }
        }
        return faixas;
    }

    /** Perfil de FC do usuário, montado uma única vez por chamada. */
    private record PerfilFc(int hrMax, int hrRest, String zoneSource, Integer lv1, Integer lv2) {
        static PerfilFc de(UserEntity user) {
            if (user == null) {
                return new PerfilFc(HR_MAX_PADRAO, HR_REST_PADRAO, null, null, null);
            }
            return new PerfilFc(
                    user.getHrMax() != null ? user.getHrMax() : HR_MAX_PADRAO,
                    user.getHrResting() != null ? user.getHrResting() : HR_REST_PADRAO,
                    user.getHrZoneSource(),
                    user.getZ2MaxBpm(),
                    user.getZ4MaxBpm());
        }
    }

    // ------------------------------------------------------------------
    // Helpers compartilhados
    // ------------------------------------------------------------------

    private static Set<DayOfWeek> diasPadrao() {
        return EnumSet.of(DayOfWeek.TUESDAY, DayOfWeek.THURSDAY, DayOfWeek.SATURDAY);
    }

    private int resolverZona(double bpm, PerfilFc p) {
        return activityService.resolveZoneForBpm(bpm, p.zoneSource(), p.lv1(), p.lv2(), p.hrMax(), p.hrRest());
    }


    /** Usa a zona já calculada no MinuteAnalysis; só recalcula se não vier preenchida. */
    private int zonaDoMinuto(StravaActivity.MinuteAnalysis m, PerfilFc perfil) {
        Integer zonaPronta = m.getZone();
        if (zonaPronta != null && zonaPronta > 0) {
            return zonaPronta;
        }
        return resolverZona(m.getAverageHeartRate(), perfil);
    }

    private static double velocidadeMps(double distKm, double tempoMin) {
        return (distKm > 0 && tempoMin > 0) ? (distKm * 1000.0) / (tempoMin * 60.0) : 0.0;
    }

    private static double calcularEficiencia(double speedMpm, double avgHr) {
        return (avgHr > 0 && speedMpm > 0) ? speedMpm / avgHr : 0.0;
    }

    private static String formatarPaceSegundos(double segPorKm) {
        int min = (int) (segPorKm / 60);
        int seg = (int) Math.round(segPorKm % 60);
        if (seg == 60) {
            min++;
            seg = 0;
        }
        return String.format("%d:%02d", min, seg);
    }

    private static void addSePositivo(List<Double> lista, Double v) {
        if (v != null && v > 0) {
            lista.add(v);
        }
    }

    private double media(List<Double> valores) {
        return valores.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
    }

    // ------------------------------------------------------------------
    // Planejamento semanal
    // ------------------------------------------------------------------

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

        // Com 2 dias: índice 0 vira BASE_CURTA e o último vira BASE_LONGA (coberto pelo loop)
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

    public Set<DayOfWeek> resolverDiasDeTreinoSet(UserEntity user) {
        if (user == null || user.getTrainingDays() == null || user.getTrainingDays().isBlank()) {
            return diasPadrao();
        }

        Set<DayOfWeek> parsed = EnumSet.noneOf(DayOfWeek.class); // já ordena de segunda a domingo
        for (String token : user.getTrainingDays().split("[,;\\s]+")) {
            DayOfWeek day = mapTokenToDayOfWeek(token);
            if (day != null) {
                parsed.add(day);
            }
        }
        if (parsed.isEmpty()) {
            return diasPadrao();
        }

        Integer freq = user.getWeeklyFrequency();
        if (freq != null && freq > 0 && parsed.size() > freq) {
            Set<DayOfWeek> limitado = EnumSet.noneOf(DayOfWeek.class);
            parsed.stream().limit(freq).forEach(limitado::add);
            return limitado;
        }
        return parsed;
    }

    public List<DayOfWeek> resolverDiasDeTreinoLista(UserEntity user) {
        return List.copyOf(resolverDiasDeTreinoSet(user));
    }

    // ------------------------------------------------------------------
    // Treinos no período
    // ------------------------------------------------------------------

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

    // ------------------------------------------------------------------
    // Métricas de sessão
    // ------------------------------------------------------------------

    private Double calcularVo2EstimadoSessao(
            double velocidadeMpm,
            double avgHr,
            Integer hrMax,
            Integer hrRest) {

        if (velocidadeMpm <= 0 || avgHr <= 0) {
            return null;
        }

        // Estimativa base pelo ritmo/velocidade já em m/min
        double vo2Ritmo = (0.2 * velocidadeMpm) + 3.5;

        // Ajuste pela FC relativa quando FC máxima disponível
        double fatorEsforco = 1.0;
        if (hrMax != null && hrMax > 0) {
            double fcRelativa = Math.min(1.05, Math.max(0.45, avgHr / hrMax));
            fatorEsforco = 0.85 + (0.25 * fcRelativa);
        }

        double vo2Calculado = Math.max(15.0, Math.min(85.0, vo2Ritmo * fatorEsforco));
        return Math.round(vo2Calculado * 10.0) / 10.0;
    }

    public SessionMetrics calcularMetricasSessao(
            List<StravaActivity.MinuteAnalysis> analysis,
            Double distanceMeters,
            Double averageSpeedMps,
            UserEntity user) {

        double distanciaKm = (distanceMeters != null) ? distanceMeters / 1000.0 : 0.0;
        String paceMedio = formatarPace(averageSpeedMps);
        double speedMpm = (averageSpeedMps != null && averageSpeedMps > 0) ? averageSpeedMps * 60.0 : 0.0;
        PerfilFc perfil = PerfilFc.de(user);

        if (analysis == null || analysis.isEmpty()) {
            // Sem FC média o VO2 estimado sempre retornava null, então nem chamo o cálculo
            return new SessionMetrics(
                    distanciaKm, paceMedio, 0.0, 0.0, 0.0, 0.0, 0.0,
                    Map.of(1, 0.0, 2, 0.0, 3, 0.0, 4, 0.0, 5, 0.0),
                    0, 0.0, 0.0, false,
                    0.0, "Sem dados minuto a minuto.", null,
                    0.0, 0.0, 0, "N/A"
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

        double sdHr = Math.sqrt(hrData.stream()
                .mapToDouble(hr -> Math.pow(hr - avgHr, 2))
                .average()
                .orElse(0.0));

        double maiorPico = analysis.stream()
                .map(StravaActivity.MinuteAnalysis::getMaxHeartRate)
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .max()
                .orElse(maxHr);

        double maiorVariacao = 0.0;
        for (int i = 1; i < hrData.size(); i++) {
            maiorVariacao = Math.max(maiorVariacao, Math.abs(hrData.get(i) - hrData.get(i - 1)));
        }

        // Contagem de zonas reaproveitando a zona já calculada em cada minuto
        int[] contagemZonas = new int[6];
        for (StravaActivity.MinuteAnalysis m : analysis) {
            int z = zonaDoMinuto(m, perfil);
            if (z >= 1 && z <= 5) {
                contagemZonas[z]++;
            }
        }

        long totalMinutos = hrData.size();
        Map<Integer, Double> zonePercentages = new HashMap<>();
        int zonaDom = 1;
        double maiorPct = -1.0;
        for (int z = 1; z <= 5; z++) {
            double pct = totalMinutos > 0 ? (contagemZonas[z] * 100.0) / totalMinutos : 0.0;
            zonePercentages.put(z, pct);
            if (pct > maiorPct) {
                maiorPct = pct;
                zonaDom = z;
            }
        }

        String Dominante = totalMinutos > 0
                ? String.format("Z%d (%.1f%%)", zonaDom, maiorPct)
                : "N/A";
        double z2Percent = zonePercentages.getOrDefault(2, 0.0);
        double efficiencyIndex = calcularEficiencia(speedMpm, avgHr);
        double paceDriftPercent = calcularPaceDriftPercent(analysis);
        boolean paceDriftPresente = paceDriftPercent > 5.0;

        String resumoMinutos = analysis.stream()
                .map(m -> String.format("Min %d: FC %.0f bpm (Z%d) | Pace %.2f min/km",
                        m.getMinute(), m.getAverageHeartRate(), m.getZone(), m.getNormalizedPaceMinKm()))
                .collect(Collectors.joining("\n"));

        double ganhoAlt = 0.0;
        double perdaAlt = 0.0;
        for (int i = 1; i < analysis.size(); i++) {
            Double atual = analysis.get(i).getAverageElevation();
            Double anterior = analysis.get(i - 1).getAverageElevation();
            if (atual != null && anterior != null) {
                double diff = atual - anterior;
                if (diff > 0) {
                    ganhoAlt += diff;
                } else {
                    perdaAlt -= diff;
                }
            }
        }

        Double vo2Estimado = calcularVo2EstimadoSessao(speedMpm, avgHr, perfil.hrMax(), perfil.hrRest());
        int duracaoMin = analysis.size();
        int zonaDominante = totalMinutos > 0 ? zonaDom : 0;
        String comportamento = classificarComportamentoCardiaco(analysis, avgHr);

        return new SessionMetrics(
                distanciaKm, paceMedio, avgHr, maxHr, sdHr, maiorPico, maiorVariacao,
                zonePercentages, zonaDominante, z2Percent, efficiencyIndex,
                paceDriftPresente, paceDriftPercent, resumoMinutos, vo2Estimado, ganhoAlt, perdaAlt, duracaoMin, comportamento
        );
    }
    private String classificarComportamentoCardiaco(List<StravaActivity.MinuteAnalysis> analysis, double avgHr) {
        int meio = analysis.size() / 2;
        double primeira = analysis.stream().limit(meio)
                .map(StravaActivity.MinuteAnalysis::getAverageHeartRate)
                .filter(Objects::nonNull).mapToDouble(Double::doubleValue)
                .average().orElse(avgHr);
        double segunda = analysis.stream().skip(meio)
                .map(StravaActivity.MinuteAnalysis::getAverageHeartRate)
                .filter(Objects::nonNull).mapToDouble(Double::doubleValue)
                .average().orElse(avgHr);
        return (segunda > primeira * 1.05) ? "subindo gradualmente (drift)" : "predominantemente estável";
    }

    public static final String ESTIMULO_TIROS = "INTENSO / INTERVALADO (TIROS)";
    public static final String ESTIMULO_CONTINUO = "CONTÍNUO / ESTÁVEL (RODAGEM OU LONGÃO)";
    public static final String ESTIMULO_INDEFINIDO = "NÃO IDENTIFICADO (DADOS INSUFICIENTES)";

    public record ClassificacaoResultado(String tipoEstimulo, int janelasInstaveis) {
        public boolean ehTiros() {
            return ESTIMULO_TIROS.equals(tipoEstimulo);
        }
    }
    public ClassificacaoResultado classificarEstimuloFisiologico(
            List<StravaActivity.MinuteAnalysis> analysis,
            UserEntity user) {

        if (analysis == null || analysis.size() < 5) {
            return new ClassificacaoResultado(ESTIMULO_INDEFINIDO, 0);
        }

        List<Double> fcs = analysis.stream()
                .map(StravaActivity.MinuteAnalysis::getAverageHeartRate)
                .filter(Objects::nonNull)
                .toList();

        if (fcs.size() < JANELA_CLASSIFICACAO) {
            return new ClassificacaoResultado(ESTIMULO_CONTINUO, 0);
        }

        int picos = 0;
        for (int i = 0; i <= fcs.size() - JANELA_CLASSIFICACAO; i++) {
            List<Double> janela = fcs.subList(i, i + JANELA_CLASSIFICACAO);
            double mediaJanela = media(janela);
            double desvio = Math.sqrt(janela.stream()
                    .mapToDouble(fc -> Math.pow(fc - mediaJanela, 2))
                    .average()
                    .orElse(0.0));
            if (desvio >= DESVIO_PICO_BPM) {
                picos++;
            }
        }

        double fcMax = analysis.stream()
                .map(StravaActivity.MinuteAnalysis::getMaxHeartRate)
                .filter(Objects::nonNull)
                .mapToDouble(Double::doubleValue)
                .max()
                .orElse(0.0);
        double amplitude = fcMax - media(fcs);

        log.info("[CLASSIFICADOR] Picos instáveis (>=8bpm): {} | Amplitude (Max - Média): {} bpm",
                picos, String.format("%.1f", amplitude));

        boolean intenso = picos >= 6 || (amplitude >= 20.0 && picos >= 3);
        return new ClassificacaoResultado(intenso ? ESTIMULO_TIROS : ESTIMULO_CONTINUO, picos);
    }
    private String formatarPace(Double averageSpeedMps) {
        if (averageSpeedMps == null || averageSpeedMps <= 0) {
            return "0:00 /km";
        }
        return formatarPaceSegundos(1000.0 / averageSpeedMps) + " /km";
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
        return calcularEficiencia(avgSpeedMpm, avgHr);
    }

    // ------------------------------------------------------------------
    // Histórico médio
    // ------------------------------------------------------------------

    public HistoricoMedioMetrics calcularHistoricoMedio(Long userId, int hrMaxFallback, int hrRestFallback) {
        HistoricoMedioMetrics vazio = new HistoricoMedioMetrics(0, 0.0, 0, 0, "0:00", 0.0);
        if (userId == null) {
            return vazio;
        }

        List<ActivityEntity> treinos = activityRepository.findTop10ByUserIdOrderByStartDateDesc(userId);
        if (treinos == null || treinos.isEmpty()) {
            return vazio;
        }

        List<Double> vo2s = new ArrayList<>();
        List<Double> fcsMax = new ArrayList<>();
        List<Double> fcsMedia = new ArrayList<>();
        List<Double> paces = new ArrayList<>();   // segundos por km
        List<Double> efs = new ArrayList<>();

        for (ActivityEntity a : treinos) {
            if (a == null) {
                continue;
            }

            double distKm   = a.getDistanceKm() != null ? a.getDistanceKm() : 0.0;
            double tempoMin = a.getTotalTimeMinutes() != null ? a.getTotalTimeMinutes() : 0.0;
            double fcMed    = a.getAverageHeartRate() != null ? a.getAverageHeartRate() : 0.0;
            double fcMax    = a.getMaxHeartRate() != null ? a.getMaxHeartRate() : hrMaxFallback;

            double speedMps = velocidadeMps(distKm, tempoMin);
            double speedMpm = speedMps * 60.0;

            addSePositivo(vo2s, calcularVo2EstimadoSessao(speedMpm, fcMed, (int) Math.round(fcMax), hrRestFallback));
            addSePositivo(fcsMax, fcMax);
            addSePositivo(fcsMedia, fcMed);
            addSePositivo(paces, speedMps > 0 ? 1000.0 / speedMps : 0.0);
            addSePositivo(efs, calcularEficiencia(speedMpm, fcMed));
        }

        return new HistoricoMedioMetrics(
                treinos.size(),
                Math.round(media(vo2s) * 10.0) / 10.0,
                (int) Math.round(media(fcsMax)),
                (int) Math.round(media(fcsMedia)),
                formatarPaceSegundos(media(paces)),
                Math.round(media(efs) * 1000.0) / 1000.0
        );
    }

    // ------------------------------------------------------------------
    // EI por dia/cenário e nível
    // ------------------------------------------------------------------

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

    public double calcularMediaEIPorDiaEScenario(
            Long userId,
            int cenario,
            DayOfWeek diaDaSemana,
            int limiteTreinos) {
        return calcularMediaEIPorDiaEScenario(userId, cenario, diaDaSemana, limiteTreinos, DEFAULT_BEGINNER_EI);
    }

    /** Recebe o objetivo já normalizado (ver calcularNivelPorEI). */
    public double[] obterCortesNivel(String gender, String goal, int cenario) {
        boolean isFemale = "FEMALE".equalsIgnoreCase(gender);

        if (cenario == 2) {
            if ("HIGH_PERFORMANCE".equals(goal)) {
                return isFemale
                        ? new double[]{0.74, 0.80, 0.86, 0.92, 0.98, 1.04, 1.10, 1.15, 1.20}
                        : new double[]{0.75, 0.81, 0.87, 0.93, 0.99, 1.05, 1.10, 1.15, 1.21};
            }
            return isFemale
                    ? new double[]{0.74, 0.79, 0.84, 0.89, 0.94, 0.99, 1.04, 1.09, 1.14, 1.17, 1.20}
                    : new double[]{0.75, 0.80, 0.85, 0.90, 0.95, 1.00, 1.05, 1.10, 1.15, 1.18, 1.20};
        }

        // Cenário 1 (Aeróbico — 11 cortes para níveis 2 a 12)
        if (isFemale && "ROUTINE_CONSISTENCY".equals(goal)) {
            return new double[]{0.74, 0.79, 0.84, 0.89, 0.94, 0.99, 1.03, 1.07, 1.10, 1.12, 1.14};
        }
        if (isFemale && "CARDIO_LONGEVITY".equals(goal)) {
            return new double[]{0.74, 0.79, 0.84, 0.89, 0.95, 1.00, 1.05, 1.10, 1.14, 1.17, 1.20};
        }
        if (isFemale && "HIGH_PERFORMANCE".equals(goal)) {
            return new double[]{0.74, 0.79, 0.84, 0.90, 0.95, 1.00, 1.05, 1.10, 1.14, 1.17, 1.20};
        }

        if ("ROUTINE_CONSISTENCY".equals(goal)) {
            return new double[]{0.75, 0.80, 0.85, 0.90, 0.95, 1.00, 1.04, 1.08, 1.11, 1.13, 1.15};
        }
        return new double[]{0.75, 0.80, 0.85, 0.90, 0.95, 1.00, 1.05, 1.10, 1.14, 1.17, 1.20};
    }
    public int resolverCenarioDoDia(UserEntity user, DayOfWeek dia) {
        if (dia == null) {
            return 1;
        }
        Map<DayOfWeek, TipoSessaoSemanal> papeis = mapearPapeisDosDias(resolverDiasDeTreinoLista(user));
        TipoSessaoSemanal papel = papeis.get(dia);
        return (papel != null) ? papel.getCenario() : 1;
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

    // ------------------------------------------------------------------
    // Clima
    // ------------------------------------------------------------------

    public record ClimaSessao(String header, Double latitude, Double longitude,
                              LocalDateTime inicioLocal, boolean disponivel) {}

    public ClimaSessao obterClimaSessao(StravaActivity activity) {
        if (activity == null) {
            return new ClimaSessao(CLIMA_HEADER_INDISPONIVEL, null, null, null, false);
        }

        Double lat = activity.getLatitude();
        Double lng = activity.getLongitude();
        LocalDateTime inicio = parseInicioLocal(activity.getStartDateLocal());

        if (lat != null && lng != null && inicio != null) {
            try {
                WeatherData weather = openMeteoService.getWeatherForLocation(lat, lng, inicio);
                if (weather != null && weather.hasData()) {
                    return new ClimaSessao(weather.toTelegramFormat(), lat, lng, inicio, true);
                }
            } catch (Exception ex) {
                log.warn("[CLIMA] Falha ao consultar clima: {}", ex.getMessage());
            }
        }
        return new ClimaSessao(CLIMA_HEADER_INDISPONIVEL, lat, lng, inicio, false);
    }
    /** start_date_local do Strava vem como hora local com um "Z" que não é UTC real. */
    private LocalDateTime parseInicioLocal(String startDateLocal) {
        if (startDateLocal == null || startDateLocal.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(startDateLocal.replace("Z", ""), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (Exception e) {
            log.warn("[CLIMA] Falha ao converter data da atividade: {}", e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Parsing de dias
    // ------------------------------------------------------------------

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