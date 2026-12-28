package jackson.stravafit.service;

import jackson.stravafit.client.GeminiClient;
import jackson.stravafit.llm.*;
import jackson.stravafit.model.*;
import jackson.stravafit.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Value;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;



@Slf4j
@Service
public class InsightService {

    private final GeminiClient geminiClient;
    private final ActivityRepository activityRepository;
    private final WorkoutPrescriptionRepository workoutPrescriptionRepository;
    private final ActivityService activityService;
    private final ActivitySummaryRepository activitySummaryRepository;
    private final UserRepository userRepository;
    private final KnowledgeService knowledgeService;
    private final InsightService self;
    private final UserGoalRepository userGoalRepository;
    private final UserGoalService userGoalService;
    private final PerformanceMetricsService performanceMetricsService;
    private final InsightPromptBuilder insightPromptBuilder;
    private final WorkoutHighlightDetector highlightDetector;
    private final boolean insightV2Enabled;
    private final InsightMessageFormatter messageFormatter;
    private final WorkoutAnalysisFocus analysisFocus;

    private static final ZoneId ZONE_SP = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter BRAZIL_FORMATTER = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final DateTimeFormatter NEXT_WORKOUT_FORMATTER = DateTimeFormatter.ofPattern("EEEE, dd/MM/yyyy");

    @Autowired
    public InsightService(GeminiClient geminiClient,
                          ActivityRepository activityRepository,
                          WorkoutPrescriptionRepository workoutPrescriptionRepository,
                          ActivitySummaryRepository activitySummaryRepository,
                          UserRepository userRepository,
                          ActivityService activityService,
                          @Lazy InsightService self,
                          KnowledgeService knowledgeService, OpenMeteoService openMeteoService,
                          UserGoalRepository userGoalRepository,
                          UserGoalService userGoalService, PerformanceMetricsService performanceMetricsService, InsightPromptBuilder insightPromptBuilder,
                          WorkoutHighlightDetector highlightDetector,
                          @Value("${llm.insight.v2.enabled:false}") boolean insightV2Enabled,
                          InsightMessageFormatter messageFormatter,
                          WorkoutAnalysisFocus analysisFocus) {
        this.geminiClient = geminiClient;
        this.activityRepository = activityRepository;
        this.workoutPrescriptionRepository = workoutPrescriptionRepository;
        this.activitySummaryRepository = activitySummaryRepository;
        this.userRepository = userRepository;
        this.activityService = activityService;
        this.self = self;
        this.knowledgeService = knowledgeService;
        this.userGoalRepository = userGoalRepository;
        this.userGoalService = userGoalService;
        this.performanceMetricsService = performanceMetricsService;
        this.insightPromptBuilder = insightPromptBuilder;
        this.highlightDetector = highlightDetector;
        this.insightV2Enabled = insightV2Enabled;
        this.messageFormatter = messageFormatter;
        this.analysisFocus = analysisFocus;
    }

    public record ClassificacaoResultado(String tipoEstimulo, int janelasInstaveis) {
    }
    // 1. Identifica o usuário
    private UserEntity resolverUsuario(StravaActivity activity) {
        Long athleteId = (activity != null && activity.getAthlete() != null)
                ? activity.getAthlete().getId() : null;
        return Optional.ofNullable(athleteId)
                .flatMap(userRepository::findByStravaAthleteId)
                .orElseGet(() -> userRepository.findById(1L)
                        .orElseThrow(() -> new IllegalStateException(
                                "Atleta principal (ID 1) não cadastrado no MySQL.")));
    }
    public String getActivityInsight(UserEntity user, StravaActivity activity, List<StravaActivity.MinuteAnalysis> analysis) {
        String climaHeader = performanceMetricsService.obterClimaSessao(activity).header();
        return generateInsight(user, activity, analysis, climaHeader);
    }

    private String generateInsight(UserEntity user, StravaActivity activity,
                                   List<StravaActivity.MinuteAnalysis> analysis, String climaHeader) {

        // 1. Dados base da atividade
        Long activityId = activity.getId();
        String name = activity.getName();
        String dateStr = activity.getStartDateLocal();
        Double distance = activity.getDistance() != null ? activity.getDistance() / 1000.0 : 0.0;       // km
        Double averageSpeed = activity.getAverageSpeed() != null ? activity.getAverageSpeed() * 3.6 : 0.0; // km/h
        ZonedDateTime activityDate = parseToZonedDateTime(dateStr);
        LocalDate dataTreino = activityDate.toLocalDate();
        String proximoTreinoData = performanceMetricsService.calcularProximaDataTreino(
                activityDate, performanceMetricsService.resolverDiasDeTreinoSet(user));
        PerformanceMetricsService.SessionMetrics metrics = performanceMetricsService.calcularMetricasSessao(
                analysis, activity.getDistance(), activity.getAverageSpeed(), user);
        log.info("[INSIGHT] Data recebida: {} | Data normalizada SP: {} | LocalDate: {}",
                dateStr, activityDate, dataTreino);

        // 2. Plano vigente na data do treino (também define o nível detectado)
        Optional<WorkoutPrescriptionEntity> prescricaoAnterior = workoutPrescriptionRepository
                .findTopByUserIdAndScheduledDateLessThanEqualOrderByScheduledDateDescCreatedAtDesc(
                        user.getId(), dataTreino);

        // 3. Objetivo ativo e diretriz de estilo
        Optional<UserGoalEntity> objetivoAtivoOpt = userGoalRepository
                .findFirstByUserIdAndActiveTrueOrderByCreatedAtDesc(user.getId());
        String styleContextMongo = userGoalService.getActiveStyleContext(user);

        // 4. Classificação do estímulo
        PerformanceMetricsService.ClassificacaoResultado resultado =
                performanceMetricsService.classificarEstimuloFisiologico(analysis, user);
        String tipoEstimuloReal = resultado.tipoEstimulo();
        int janelasInstaveis = resultado.janelasInstaveis();
        boolean ehTiro = resultado.ehTiros();

        // 5. Sessão atual em memória (ainda não está no banco)
        ActivitySummaryEntity treinoAtualVirtual = new ActivitySummaryEntity();
        treinoAtualVirtual.setActivityId(activityId);
        treinoAtualVirtual.setStartDate(activityDate.toLocalDateTime());
        treinoAtualVirtual.setDistanceKm(metrics.distanciaKm());
        treinoAtualVirtual.setTotalTimeMinutes(metrics.duracaoMin());
        treinoAtualVirtual.setAverageHeartRate(metrics.avgHr());
        treinoAtualVirtual.setEfficiencyIndex(metrics.efficiencyIndex());

        // 6. Histórico por cenário e médias de EI
        PerformanceMetricsService.HistoricoCenarios historico =
                performanceMetricsService.montarHistoricoCenarios(user, activityId, treinoAtualVirtual, ehTiro);
        List<ActivitySummaryEntity> listaTiros = historico.tiros();
        List<ActivitySummaryEntity> listaCenario1 = historico.cenario1();
        double mediaEficienciaTiros = historico.mediaEITiros();
        double mediaEficienciaZ2Curto = historico.mediaEIBaseCurta();
        double mediaEficienciaZ2Longo = historico.mediaEIBaseLonga();

        // 7. Próxima prescrição e níveis de progressão
        LocalDate dataProximo = parseNextWorkoutDate(proximoTreinoData);

        Optional<WorkoutPrescriptionEntity> proximaPrescricao = workoutPrescriptionRepository
                .findTopByUserIdAndScheduledDateOrderByCreatedAtDesc(user.getId(), dataProximo);

        int nivelAtualCenario1 = workoutPrescriptionRepository
                .findTopByUserIdAndTargetScenarioOrderByScheduledDateDescCreatedAtDesc(user.getId(), 1)
                .map(WorkoutPrescriptionEntity::getTargetLevel)
                .orElse(1);

        int nivelAtualCenario2 = workoutPrescriptionRepository
                .findTopByUserIdAndTargetScenarioOrderByScheduledDateDescCreatedAtDesc(user.getId(), 2)
                .map(WorkoutPrescriptionEntity::getTargetLevel)
                .orElse(1);

        // 8. Cenário e nível detectados (reaproveita o plano da etapa 2)
        int cenarioDetectado = ehTiro ? 2 : 1;
        int nivelDetectado = prescricaoAnterior.map(WorkoutPrescriptionEntity::getTargetLevel).orElse(1);

        // 9. LINHA DO TEMPO CRONOLÓGICA GLOBAL

        List<ActivitySummaryEntity> historicoGlobalFiltrado = new ArrayList<>();
        historicoGlobalFiltrado.addAll(listaTiros);
        historicoGlobalFiltrado.addAll(listaCenario1);
        historicoGlobalFiltrado.sort(Comparator.comparing(ActivitySummaryEntity::getStartDate).reversed());

        // 9. Linha do tempo global das últimas atividades (para o prompt)
        String historicoPerformanceGlobal = performanceMetricsService.formatarLinhaDoTempo(historico.linhaDoTempo(), 9);
        if (insightV2Enabled) {
            return generateInsightV2(user, activityId, activityDate, metrics,
                    tipoEstimuloReal, ehTiro,
                    mediaEficienciaTiros, mediaEficienciaZ2Curto, mediaEficienciaZ2Longo,
                    historicoPerformanceGlobal, climaHeader, proximoTreinoData,
                    cenarioDetectado, nivelDetectado, name, analysisFocus);
        }

        // 10. Passamos o prompt estruturado com todas as variáveis instanciadas e o 'user'
        String prompt = buildProfessionalPrompt(
                user,
                name,
                metrics,
                activityDate,
                proximoTreinoData,
                prescricaoAnterior.orElse(null),
                proximaPrescricao.orElse(null),
                nivelAtualCenario1,
                nivelAtualCenario2,
                tipoEstimuloReal,
                janelasInstaveis,
                mediaEficienciaTiros,
                mediaEficienciaZ2Curto,
                mediaEficienciaZ2Longo,
                historicoPerformanceGlobal,
                climaHeader, objetivoAtivoOpt.orElse(null),
                styleContextMongo
        );

        String rawAiResponse = geminiClient.getInsight(prompt);
        String cleanResult = removeXmlBlock(rawAiResponse);


        // 12. Persiste os dados técnicos calculados oficialmente no MySQL
        self.persistirDadosTecnicos(activityId, user.getId(), activityDate, metrics, cleanResult, rawAiResponse, tipoEstimuloReal, cenarioDetectado, nivelDetectado);
        return sanitizeOutput(cleanResult);

    }
    private String generateInsightV2(UserEntity user, Long activityId, ZonedDateTime activityDate,
                                     PerformanceMetricsService.SessionMetrics metrics,
                                     String tipoEstimuloReal, boolean ehTiro,
                                     double mediaEficienciaTiros, double mediaEficienciaZ2Curto,
                                     double mediaEficienciaZ2Longo, String historicoPerformanceGlobal,
                                     String climaHeader, String proximoTreinoData,
                                     int cenarioDetectado, int nivelDetectado, String nomeAtividade, WorkoutAnalysisFocus analysisFocus) {

        double eiHistorico = ehTiro ? mediaEficienciaTiros
                : (metrics.duracaoMin() >= 90 ? mediaEficienciaZ2Longo : mediaEficienciaZ2Curto);

        String destaque = highlightDetector.detect(new WorkoutHighlightDetector.WorkoutFacts(
                metrics.distanciaKm(),
                metrics.duracaoMin(),
                "Z" + metrics.zonaDominante(),
                metrics.efficiencyIndex(),
                eiHistorico > 0 ? eiHistorico : null,
                null,
                null,
                false
        ));

        String fatos = """
            Distância: %.1f km | Duração: %d min | Pace médio: %s
            FC média: %.0f bpm | FC máxima: %.0f bpm | Zona dominante: Z%d
            Efficiency Index: %.3f | Classificação do estímulo: %s
            Clima: %s
            """.formatted(metrics.distanciaKm(), metrics.duracaoMin(), metrics.paceMedio(),
                metrics.avgHr(), metrics.maxHr(), metrics.zonaDominante(),
                metrics.efficiencyIndex(), tipoEstimuloReal, climaHeader);

        String primeiroNome = user.getName() != null
                ? user.getName().trim().split("\\s+")[0] : null;

        InsightContext context = new InsightContext(
                primeiroNome,
                destaque,
                analysisFocus.focusFor(tipoEstimuloReal, metrics.zonaDominante(), metrics.duracaoMin()),
                fatos,
                historicoPerformanceGlobal,
                user.getTargetObjective(),
                "Próximo treino: " + proximoTreinoData,
                null
        );

        LlmResponse response = geminiClient.generate(insightPromptBuilder.build(context));
        log.info("[INSIGHT-V2] modelo={} versao={} tokensEntrada={} tokensSaida={} finishReason={}",
                response.model(), response.promptVersion(),
                response.inputTokens(), response.outputTokens(), response.finishReason());

        self.persistirDadosTecnicos(activityId, user.getId(), activityDate, metrics,
                response.text(), response.text(), tipoEstimuloReal, cenarioDetectado, nivelDetectado);
        String mensagem = messageFormatter.format(new InsightMessageFormatter.MessageData(
                nomeAtividade,
                activityDate.format(BRAZIL_FORMATTER),
                climaHeader,
                metrics.distanciaKm(),
                metrics.duracaoMin(),
                metrics.paceMedio(),
                metrics.avgHr(),
                metrics.maxHr(),
                metrics.zonaDominante(),
                metrics.efficiencyIndex(),
                tipoEstimuloReal
        ), response.text());
        return sanitizeOutput(mensagem);

    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void persistirDadosTecnicos(Long activityId, Long userId, ZonedDateTime activityDate, PerformanceMetricsService.SessionMetrics metrics,
                                       String cleanResult, String rawAiResponse,
                                       String tipoEstimuloReal, int cenarioDetectado, int nivelDetectado) {
        try {
            ActivitySummaryEntity summary = activitySummaryRepository.findByActivityId(activityId)
                    .orElseGet(() -> activitySummaryRepository.findById(activityId)
                            .orElse(new ActivitySummaryEntity()));

            UserEntity owner = (userId != null)
                    ? userRepository.findById(userId).orElse(null)
                    : null;

            summary.setActivityId(activityId);
            if (owner != null) {
                summary.setUser(owner);
            }
            summary.setStartDate(activityDate.toLocalDateTime());
            summary.setDistanceKm(metrics.distanciaKm());
            summary.setTotalTimeMinutes(metrics.duracaoMin());
            summary.setAverageHeartRate(metrics.avgHr());
            summary.setMaxHeartRate((int) metrics.maiorPico());
            summary.setDominantZone(metrics.zonaDominante());
            summary.setEfficiencyIndex(metrics.efficiencyIndex());
            summary.setAiAnalysisSummary(sanitizeOutput(cleanResult));
            summary.setRealStimulusType(tipoEstimuloReal);
            summary.setDetectedScenario(cenarioDetectado);
            summary.setDetectedLevel(nivelDetectado);

            activitySummaryRepository.saveAndFlush(summary);
            log.info("[DB] Sumário de performance persistido/atualizado com sucesso para atividade: {}", activityId);

        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            log.warn("[DB] Concorrência detectada: Atividade {} já foi gravada por outra thread.", activityId);
        } catch (Exception e) {
            log.error("[DB] Falha ao persistir dados técnicos para a atividade {}: {}", activityId, e.getMessage());
        }
    }

    private String buildProfessionalPrompt(UserEntity user, String name, PerformanceMetricsService.SessionMetrics metrics, ZonedDateTime date, String proximoTreinoData,
                                           WorkoutPrescriptionEntity prescricaoAnterior,
                                           WorkoutPrescriptionEntity proximaPrescricao,
                                           int nivelAtualCenario1,
                                           int nivelAtualCenario2,
                                           String tipoEstimuloReal,
                                           int picosIntervalados,
                                           double mediaEficienciaTiros,
                                           double mediaEficienciaZ2Curto,
                                           double mediaEficienciaZ2Longo,
                                           String historicoPerformanceGlobal,
                                           String climaHeader, UserGoalEntity objetivoAtivo,
                                           String styleContextMongo) {
        String dataFormatada = date.format(BRAZIL_FORMATTER);
        String scientificContext = knowledgeService.getScientificContext(user.getGender());

        int hrMax = user.getHrMax();
        int hrRest = user.getHrResting();
        String nomeAtletaReal = (user.getName() != null && !user.getName().isBlank()) ? user.getName() : "Atleta";
        List<DayOfWeek> diasAtletaOrdenados = performanceMetricsService.resolverDiasDeTreinoLista(user);
        String resumoDiasAtleta = diasAtletaOrdenados.stream()
                .map(DayOfWeek::name)
                .collect(Collectors.joining(", "));
        //Métricas
        PerformanceMetricsService.HistoricoMedioMetrics histMedio =
                performanceMetricsService.calcularHistoricoMedio(user.getId(), hrMax, hrRest);

        StringBuilder sb = new StringBuilder();

        sb.append("VOCÊ É O FISIOLOGISTA E TREINADOR CHEFE DO PROJETO STRAVAFIT.\n");
        sb.append("SUA MISSÃO É ANALISAR O TREINO ATUAL, EMITIR UM DIAGNÓSTICO FISIOLÓGICO, PRESCREVER A RECUPERAÇÃO E GERAR O PRÓXIMO TREINO.\n\n");

        sb.append("🚨 REGRA MANDATÓRIA DE LINGUAGEM E TOM DE VOZ:\n");
        sb.append("--- TOM DE VOZ E ESTILO DE COMUNICAÇÃO ---\n");
        sb.append("- PERSONA: Você é um treinador de corrida parceiro, amigável e especialista em fisiologia. O tom deve ser leve, motivador, humano e descontraído (como uma conversa no WhatsApp pós-treino).\n");
        sb.append("- TRATAMENTO: Fale diretamente com o atleta (").append(nomeAtletaReal).append(") usando 'você'. Use apenas o PRIMEIRO NOME de forma amigável (ex: 'Fala, ").append(nomeAtletaReal).append("!', 'Show de bola, ").append(nomeAtletaReal).append("'). NUNCA use o nome completo em todas as frases.\n");
        sb.append("- LINGUAGEM NATURAL: Seja fluido e variado. É PROIBIDO iniciar várias frases seguidas com 'Eu' (ex: PROIBIDO usar 'Eu observei...', 'Eu vejo...', 'Eu classifiquei...').\n");
        sb.append("- PROIBIDO TERCEIRA PESSOA: Nunca fale 'o atleta', 'o corredor' ou 'ele'. Fale direto com ELE de forma pessoal.\n\n");

        sb.append("--- EXEMPLOS DE LINGUAGEM ESPERADA ---\n");

        sb.append("✅ JEITO CERTO (Natural, parceiro e descontraído):\n");
        sb.append("  'Fala, ").append(nomeAtletaReal).append("! Beleza? Cara, que treino sensacional você entregou hoje! Fechar os 10.1 km cravando 95% do tempo na Zona 2 mostra um controle de ritmo absurdo.\n");
        sb.append("  Seu Efficiency Index bateu 1.117, o que é uma marca excelente. Na prática, seu corpo tá ficando cada vez mais eficiente em queimar gordura como combustível. O coração trabalhou super estável, mesmo com essa garoa e umidade alta...'\n\n");

        sb.append("REGRA DE FORMATAÇÃO: GERE A RESPOSTA USANDO APENAS TEXTO PURO, TÍTULOS EM MAIÚSCULAS E QUEBRAS DE LINHA. É ESTRITAMENTE PROIBIDO O USO DE MARKDOWN.\n\n");
        sb.append("--- CONDIÇÕES CLIMÁTICAS NO MOMENTO DO TREINO ---\n");

        sb.append("INSTRUÇÃO FISIOLÓGICA: Considere o estresse térmico acima na análise. Se a umidade for alta (>80%) ou a temperatura for elevada (>25°C), mencione o impacto no aumento da Frequência Cardíaca (débito cardíaco) para termorregulação e dê recomendações de hidratação e recuperação.\n\n");

        sb.append("--- CLASSIFICAÇÃO FISIOLÓGICA REAL DA ATIVIDADE (CÁLCULO MATEMÁTICO DO SISTEMA) ---\n");
        sb.append("- TIPO DE ESTÍMULO EXECUTADO HOJE: ").append(tipoEstimuloReal).append("\n");
        sb.append("- DESVIO PADRÃO DA FC DO TREINO: ").append(String.format("%.2f", metrics.sdHr())).append(" bpm\n");
        sb.append("- PICOS INTERVALADOS BPM (3m, Desvio >= 8.0 bpm): ").append(picosIntervalados).append(" disparos identificados\n");
        sb.append("- INSTRUÇÃO DE CENÁRIO: Se o estímulo foi 'INTENSO / INTERVALADO (TIROS)', acione o 'CENÁRIO 2'. Se foi 'CONTÍNUO / ESTÁVEL', acione o 'CENÁRIO 1'.\n\n");

        if (scientificContext != null && !scientificContext.isBlank()) {
            sb.append("--- BASE DE CONHECIMENTO CIENTÍFICO E DIRETRIZES DO MONGODB ---\n");
            sb.append(scientificContext).append("\n\n");
        }

        sb.append("--- CONTEXTO HISTÓRICO DE LEITURA INTERNA (ÚLTIMAS ATIVIDADES GLOBAIS) ---\n");
        sb.append("ATENÇÃO IA: Use o histórico abaixo APENAS como base de conhecimento interna para avaliar a evolução na Seção 4.0. É PROIBIDO IMPRIMIR ESTE BLOCO NO TELEGRAM:\n");
        sb.append(historicoPerformanceGlobal).append("\n\n");

        sb.append("--- OBJETIVO ATIVO E DIRETRIZ DE ESTILO DO ATLETA ---\n");
        if (objetivoAtivo != null) {
            sb.append("- Categoria do Objetivo: ").append(objetivoAtivo.getCategory());
            if (objetivoAtivo.getCategory() != null) {
                sb.append(" (").append(objetivoAtivo.getCategory().getLabel()).append(")");
            }
            sb.append("\n");
            sb.append("- Código de Estilo de Treino: ").append(objetivoAtivo.getTrainingStyleCode()).append("\n");
            if (objetivoAtivo.getEvent() != null) {
                sb.append("- Evento/Prova Vinculada: ").append(objetivoAtivo.getEvent().getEventName())
                        .append(" | Data: ").append(objetivoAtivo.getEvent().getEventDate())
                        .append(" | Distância Alvo: ").append(objetivoAtivo.getEvent().getTargetDistanceKm()).append(" km\n");
            }
        } else {
            sb.append("- Objetivo Ativo: Não definido (usar rotina/consistência padrão).\n");
        }
        if (styleContextMongo != null && !styleContextMongo.isBlank()) {
            sb.append("- Diretriz do Estilo no MongoDB:\n").append(styleContextMongo).append("\n");
        }
        sb.append("\n");

        sb.append("--- DADOS DO TREINO ATUAL ---\n");
        sb.append("DADOS DO TREINO: ").append(name).append(" | ").append(String.format("%.1f km", metrics.distanciaKm())).append(" | Pace Médio: ").append(metrics.paceMedio()).append("\n");
        sb.append("DURACAO: ").append(metrics.duracaoMin()).append(" min | FC Méd: ").append(String.format("%.0f", metrics.avgHr())).append(" bpm | FC Max: ").append(String.format("%.0f", metrics.maiorPico())).append(" bpm | Zona Pred: Z").append(metrics.zonaDominante()).append(" | Efic: ").append(String.format("%.3f", metrics.efficiencyIndex())).append(" | VO2: ").append(String.format("%.1f", metrics.vo2Estimado())).append("\n");
        sb.append("DESVIO PADRÃO DA FC: ").append(String.format("%.1f", metrics.sdHr())).append(" bpm | COMPORTAMENTO CARDÍACO: ").append(metrics.comportamentoCardiaco()).append("\n\n");

        sb.append("--- NÍVEIS DE PROGRESSÃO ATUAIS DO ATLETA (DEFINIDOS NO PLANEJAMENTO SEMANAL) ---\n");
        sb.append("- Nível Atual no Cenário 1 (Rodagens/Longão): NÍVEL ").append(nivelAtualCenario1).append("\n");
        sb.append("- Nível Atual no Cenário 2 (Tiros de Quinta): NÍVEL ").append(nivelAtualCenario2).append("\n");
        sb.append("REGRA INVIOLÁVEL: Você está ESTRITAMENTE PROIBIDA de recalcular, alterar, promover ou rebaixar o nível determinado acima.\n\n");

        sb.append("=================================================================\n");
        sb.append("🚨 DIRECTIVE DE SAÍDA EXCLUSIVA (ESTRITO CUMPRIMENTO MANDATÓRIO) 🚨\n");
        sb.append("=================================================================\n");
        sb.append("ATENÇÃO IA: IGNORE A IMPRESSÃO DE TUDO O QUE FOI LIDO ACIMA.\n");
        sb.append("Sua resposta para o usuário/Telegram DEVE COMEÇAR EXATAMENTE na linha '🏃‍♂️ StravaFit IA...'.\n");
        sb.append("É ESTRITAMENTE PROIBIDO incluir logs, historicosUnificados ou historicoPerformanceGlobal na resposta.\n");
        sb.append("RENDERIZE APENAS A ESTRUTURA A SEGUIR:\n\n");

        sb.append("🏃‍♂️ StravaFit IA - Análise de Eficiência Metabólica\n\n");
        sb.append(dataFormatada).append("\n");
        sb.append("🌤️ CLIMA: ").append(climaHeader).append("\n\n");
        sb.append("📌 CENÁRIO: [Título Exato do Cenário do MongoDB]\n\n");
        sb.append("⚡ INTENSIDADE: [Mapear Intensidade baseada na Zona Predominante] | Estabilidade Fisiológica: ").append(String.format("%.1f", metrics.sdHr())).append(" bpm (Desvio Padrão)\n\n");
        sb.append("📊 MÉTRICAS: ")
                .append(String.format("%.1f km", metrics.distanciaKm()))
                .append(" | ")
                .append(String.format("%d min", metrics.duracaoMin()))
                .append(" | FC Méd: ")
                .append(String.format("%.0f", metrics.avgHr()))
                .append(" bpm | FC Max: ")
                .append(String.format("%.0f", metrics.maiorPico()))
                .append(" bpm | Zona Pred: Z").append(metrics.zonaDominante())
                .append(" | Efic: ").append(String.format("%.3f", metrics.efficiencyIndex()))
                .append(" | VO2: ").append(String.format("%.1f", metrics.vo2Estimado()))
                .append(" | Pace: ").append(metrics.paceMedio())
                .append(" | Altitude: ").append(metrics.ganhoAlt()).append("\n\n");

        sb.append("📊 ESFORÇO POR ZONA CARDÍACA:\n");
        Map<Integer, PerformanceMetricsService.FaixaZonaBpm> faixasZona =
                performanceMetricsService.obterFaixasZonaBpm(user);
        Map<Integer, Double> zonePercentages = metrics.zonePercentages();

        for (int zona = 1; zona <= 5; zona++) {
            double pct = zonePercentages.getOrDefault(zona, 0.0);
            PerformanceMetricsService.FaixaZonaBpm faixa = faixasZona.get(zona);
            int bpmMin = (faixa != null) ? faixa.minBpm() : 0;
            int bpmMax = (faixa != null) ? faixa.maxBpm() : 0;

            String descricaoZona = switch (zona) {
                case 1 -> String.format("Z-1 (Ativa / Recuperação) [%d - %d bpm]", bpmMin, bpmMax);
                case 2 -> String.format("Z-2 (Aeróbica / FatMax) [%d - %d bpm]", bpmMin, bpmMax);
                case 3 -> String.format("Z-3 (Tempo / Ritmo) [%d - %d bpm]", bpmMin, bpmMax);
                case 4 -> String.format("Z-4 (Limiar Anaeróbico) [%d - %d bpm]", bpmMin, bpmMax);
                case 5 -> String.format("Z-5 (Capacidade Anaeróbica / Pico) [%d - %d bpm]", bpmMin, bpmMax);
                default -> "Zona " + zona;
            };
            sb.append(String.format("  - %s: %.1f%%\n", descricaoZona, pct));
        }
        sb.append("\n\n");

        sb.append("📈 MÉDIAS DE EFICIÊNCIA ACUMULADAS (5 treinos) | DIAS DO ATLETA (").append(resumoDiasAtleta).append("):\n");
        sb.append("• Base Curta / Cenário 1: ").append(String.format("%.3f", mediaEficienciaZ2Curto)).append(" | Nível ").append(nivelAtualCenario1).append("\n");
        sb.append("• Tiros / Cenário 2: ").append(String.format("%.3f", mediaEficienciaTiros)).append(" | Nível ").append(nivelAtualCenario2).append("\n");
        sb.append("• Base Longa / Cenário 1: ").append(String.format("%.3f", mediaEficienciaZ2Longo)).append(" | Nível ").append(nivelAtualCenario1).append("\n\n");

        sb.append("📊 HISTÓRICO MÉDIO (10 treinos):\n");
        sb.append("- VO2 Máx Médio: ").append(String.format("%.1f", histMedio.vo2MaxMedio())).append(" ml/kg/min\n");
        sb.append("- FC Máxima Média: ").append(histMedio.fcMaximaMedia()).append(" bpm\n");
        sb.append("- FC Média Geral: ").append(histMedio.fcMediaGeral()).append(" bpm\n");
        sb.append("- Pace Médio: ").append(histMedio.paceMedioFormatado()).append(" min/km\n");
        sb.append("- Eficiência Média: ").append(String.format("%.3f", histMedio.eficienciaMedia())).append(" (m/bpm*min)\n\n");

        if (prescricaoAnterior != null) {
            sb.append("📋 PLANO:\n").append(prescricaoAnterior.getScheduledDate()).append("\n");
            sb.append("- Tipo Planejado: ").append(prescricaoAnterior.getType()).append("\n");
            sb.append("- Duração/Volume: ").append(prescricaoAnterior.getDuration()).append("\n");
            sb.append("- Intensidade Alvo: ").append(prescricaoAnterior.getIntensity()).append("\n");
            sb.append("- Foco Técnico: ").append(prescricaoAnterior.getFocus()).append("\n\n");
        }

        String dataTreinoFormatada = date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        sb.append("1.0 - 📋 CUMPRIMENTO DO PLANO PARA O TREINO DE ").append(dataTreinoFormatada).append(":\n");
        sb.append("STATUS: [CUMPRIDO | CUMPRIDO PARCIALMENTE | NÃO CUMPRIDO]\n");
        sb.append("[Escreva em texto corrido a justificativa técnica do cumprimento ou desvio do plano baseando-se na prescrição fornecida. Use o nome do atleta (")
                .append(nomeAtletaReal)
                .append(") no texto de forma amigável e próxima. ");
        sb.append("⚠️ INSTRUÇÃO SOBRE AS DATAS:\n")
                .append("- Compare a data do 'PLANO DO TREINO' com a data em que o treino foi efetivamente realizado.\n")
                .append("- Se as datas forem iguais, siga a análise normalmente sem necessidade de se aprofundar no agendamento.\n")
                .append("- Se o treino foi realizado antes ou depois da data agendada, apenas comente brevemente sobre o impacto no descanso necessário e na prescrição dos próximos treinos.\n\n");

        sb.append("2.0 - 👨‍⚕️ DIAGNÓSTICO TÉCNICO FISIOLÓGICO");
        sb.append("[FOCO EXCLUSIVO: BIOQUÍMICA E CÉLULA]\n");
        sb.append("• Classifique o Efficiency Index de hoje (")
                .append(String.format("%.3f", metrics.efficiencyIndex()))
                .append(") Se dirija ao atleta pelo nome, e compare o EfficiencyIndex com a tabela 'legendas_eficiencia_gerais' presente no contexto científico (scientificContext). Imprima EXATAMENTE e APENAS o texto da linha/legenda correspondente (com o emoji(bolinha colorida) e intervalo).\n");
        sb.append("• Desenvolva a análise metabólica focando EXCLUSIVAMENTE nas vias energéticas (FatMax, oxidação lipídica, biogênese mitocondrial PGC-1alpha, preservação de glicogênio e depuração de lactato).\n");
        sb.append("• Cite formalmente os autores do MongoDB (Casanova et al., San-Millán & Brooks, Seiler).\n");
        sb.append("• É ESTRITAMENTE PROIBIDO citar desvio padrão em bpm, picos intervalados ou oscilação de ritmo nesta seção.\n\n");

        sb.append("3.0 - 🫀 ANÁLISE DE RITMO E COMPORTAMENTO CARDÍACO:\n");
        sb.append("[FOCO EXCLUSIVO: DINÂMICA TEMPORAL, CARDÍACA, PACE DRIFT E EFICIÊNCIA]\n");
        sb.append("• Use o nome do atleta (").append(nomeAtletaReal).append(") e desenvolva a análise focando na estabilidade do ritmo e na curva da Frequência Cardíaca ao longo do tempo.\n");
        sb.append("• ANÁLISE MULTIFATORIAL DE IMPACTO AMBIENTAL (CLIMA E ALTIMETRIA):\n");
        sb.append("  - Condições Climáticas: ").append(climaHeader).append("\n");
        sb.append("  - Altimetria Acumulada: +").append(String.format("%.0f", metrics.ganhoAlt())).append("m / -").append(String.format("%.0f", Math.abs(metrics.perdaAlt()))).append("m\n");
        sb.append("  - Variação em Circuito: ").append(String.format("%.0f", metrics.ganhoAlt() + Math.abs(metrics.perdaAlt()))).append("m\n");
        sb.append("• Justifique a estabilidade utilizando o Desvio Padrão de ").append(String.format("%.1f", metrics.sdHr())).append(" bpm e as ").append(picosIntervalados).append(" janelas instáveis identificadas pelo sistema.\n");
        sb.append("• Avalie a presença ou ausência de Pace Drift (desacoplamento cardiovascular) entre a primeira e a segunda metade do treino.\n\n");

        sb.append("  - DIRETRIZ DE IMPACTO AMBIENTAL: Em casos de STATUS [CUMPRIDO PARCIALMENTE | NÃO CUMPRIDO] ou desempenho excepcional/abaixo do esperado, analise OBRIGATORIAMENTE o impacto direto do ganho/perda de elevação e das condições climáticas sobre o ritmo, fadiga e frequência cardíaca do atleta, utilizando os dados abaixo:\n")
                .append("     Condições Climáticas: ").append(climaHeader).append("\n")
                .append("     Altimetria Acumulada: +").append(String.format("%.0f", metrics.ganhoAlt())).append("m de ganho / -").append(String.format("%.0f", Math.abs(metrics.perdaAlt())))
                .append("m de perda (Variação Total em Circuito: ")
                .append(String.format("%.0f", metrics.ganhoAlt() + Math.abs(metrics.perdaAlt()))).append("m)\n")
                .append("     Elevação x Efficiency Index: O Efficiency Index de ")
                .append(String.format("%.3f", metrics.efficiencyIndex()))
                .append(" já matematicamente contempla essa variação altimétrica, mas o custo neuromuscular e térmico das subidas/descidas/clima deve ser explicitado no diagnóstico.\n\n");

        sb.append("• Justifique a estabilidade utilizando o Desvio Padrão de ").append(String.format("%.1f", metrics.sdHr())).append(" bpm e as ").append(picosIntervalados).append(" picos intervalados identificadas pelo sistema.\n");
        sb.append("• Avalie a presença ou ausência de Pace Drift (desacoplamento cardiovascular) entre a primeira e a segunda metade do treino.\n");
        sb.append("• CORRELAÇÃO POSITIVA (VO2MÁX x EFIC): Explique como o VO2máx estimado de hoje (")
                .append(String.format("%.1f", metrics.vo2Estimado()))
                .append(") se correlaciona positivamente com o Efficiency Index (")
                .append(String.format("%.3f", metrics.efficiencyIndex()))
                .append("). Demonstre como a estabilidade do ritmo e o baixo custo cardiovascular por batimento hoje refletem ganhos reais em economia de corrida em relação à sua média histórica.\n");

        sb.append("• É ESTRITAMENTE PROIBIDO repetir explicações sobre PGC-1alpha, mitocôndrias ou autores já citados na Seção 2.0.\n\n");
        sb.append("4.0 - 🎯 CONCLUSÃO E PRÓXIMO PASSO \n");
        sb.append("- OBJETIVO DA SEÇÃO: Fazer um fechamento leve, sucinto e 100% focado no progresso. É ESTRITAMENTE PROIBIDO repetir números, médias históricas ou teorias fisiológicas já explicadas nas seções 2.0 e 3.0.\n");
        sb.append("- LINGUAGEM: Use linguagem simples, descontraída e motivadora (como uma conversa direta de treinador para atleta).\n");
        sb.append("- REGRAS DINÂMICAS DE CONTEÚDO:\n");
        sb.append("  • Diga em poucas palavras o que o treino executado HOJE agrega na prática.\n");
        sb.append("  • Conecte o treino de hoje ao próximo treino agendado (").append(proximoTreinoData)
                .append(") e aos dias de treino configurados pelo atleta (").append(resumoDiasAtleta).append(").\n");

        sb.append("--- ESTRUTURA DO EXEMPLO DE CONCLUSÃO (ADAPTE AO DIA E TREINO REAL) ---\n");
        sb.append("✅ '4.0 - 🎯 CONCLUSÃO E PRÓXIMO PASSO\n");
        sb.append("  [Primeiro Nome], o treino de hoje [Tipo do Treino de Hoje] cumpriu perfeitamente o papel de [Benefício Prático em linguagem simples]. É essa consistência que garante o corpo pronto para [Conexão com o Próximo Treino Prescrito]!\n");
        sb.append("  Você tá construindo um ritmo cada vez mais sólido. 🚀'\n\n");

        sb.append("5.0 - 🍽️ NUTRIÇÃO / DESCANSO 💤\n");
        sb.append("[Prescreva a estratégia detalhada de alimentação pré/pós treino e janelas de repouso conforme as diretrizes do MongoDB para o tipo de treino realizado HOJE. Se foi Z2 use 'light_moderated_days', se foi Tiros use 'high_intensity_days']\n\n");


        sb.append("6.0 - 📅 PRESCRIÇÃO STRAFIT PREDICT:\n\n");
        sb.append("PRÓXIMO TREINO: ").append(proximoTreinoData.toUpperCase()).append("\n\n");

        sb.append("--- RESUMO EXECUTIVO PARA LEITURA RÁPIDA (OPCIONAL / FRONTEND) ---\n");
        sb.append("Após concluir todas as seções (1.0 a 6.0) e antes do XML, gere o bloco abaixo em TEXTO PURO (máximo de 2 a 3 linhas por item), resumindo APENAS o que você escreveu na análise detalhada:\n");
        sb.append("<user_summary>\n");
        sb.append("1.0 CUMPRIMENTO: [Resumo em até 2 linhas do status e principal motivo para ").append(nomeAtletaReal).append(".]\n");
        sb.append("2.0 - 👨‍⚕️ DIAGNÓSTICO TÉCNICO FISIOLÓGICO: [Resumo em até 3 linhas o desempenho metabólico correlacionando com o EfficiencyIndex]");
        sb.append("3.0 RITMO, FC E CLIMA: [Resumo em até 3 linhas do comportamento cardíaco, estabilidade e impacto de clima/altimetria.]\n");
        sb.append("✅ '4.0 - 🎯 CONCLUSÃO E PRÓXIMO PASSO\n");
        sb.append("5.0 NUTRIÇÃO E DESCANSO: [Resumo em até 2 linhas da estratégia pré/pós e janela de recuperação.]\n");
        sb.append("</user_summary>\n");

        sb.append("LIMITES DO RESUMO:\n");
        sb.append("- Máximo de 2 a 3 frases curtas por tópico.\n");
        sb.append("- Preserve os termos: Efficiency Index (EI), Pace, FC e altimetria (quando disponíveis).\n");
        sb.append("- Não invente nem recalcule indicadores ausentes.\n");
        sb.append("- Tom de treinador humano direto, sem repetir conclusões literais do relatório.\n");


        if (proximaPrescricao != null) {
            sb.append("TIPO DE ESTÍMULO: ").append(proximaPrescricao.getType()).append("\n\n");
            sb.append("NÍVEL ATUAL DE PROGRESSÃO: NÍVEL ").append(proximaPrescricao.getTargetLevel()).append("\n\n");
            sb.append("OBJETIVO: ").append(proximaPrescricao.getFocus()).append("\n\n");
            sb.append("ESTRUTURA DO TREINO:\n");
            sb.append("DURAÇÃO/VOLUME: ").append(proximaPrescricao.getDuration()).append("\n");
            sb.append("INTENSIDADE: ").append(proximaPrescricao.getIntensity()).append("\n");
            sb.append("MÉTODO: ").append(proximaPrescricao.getMethod()).append("\n\n");
        } else {
            // Fallback: orienta a IA caso não haja prescrição agendada no MySQL
            sb.append("A prescrição para o próximo treino será atualizada pelo planejamento semanal na próxima segunda-feira.\n\n");
        }
        sb.append("--- INSTRUÇÃO TÉCNICA DO SISTEMA ---\n");
        sb.append("Ao final do relatório, adicione OBRIGATORIAMENTE o bloco XML abaixo UMA ÚNICA VEZ:\n");
        sb.append("<prescription_data>\n");
        sb.append("  <scheduled_date>").append(parseNextWorkoutDate(proximoTreinoData).format(DateTimeFormatter.ISO_LOCAL_DATE)).append("</scheduled_date>\n");
        sb.append("  <type>[Tipo do treino]</type>\n");
        sb.append("  <duration>[Duração]</duration>\n");
        sb.append("  <intensity>[Intensidade]</intensity>\n");
        sb.append("  <focus>[Foco]</focus>\n");
        sb.append("  <method>[Método]</method>\n");
        sb.append("</prescription_data>\n");

        return sb.toString();
    }
    private String removeXmlBlock(String text) {
        if (text == null) return "";
        return text.replaceAll("(?s)<prescription_data>.*?</prescription_data>", "").trim();
    }

    private String sanitizeOutput(String text) {
        if (text == null) return "";
        return text.replaceAll("[*#`]", "").trim();
    }

    private LocalDate parseNextWorkoutDate(String proximoTreinoData) {
        return LocalDate.parse(proximoTreinoData.split(", ")[1], DateTimeFormatter.ofPattern("dd/MM/yyyy"));
    }

    private ZonedDateTime parseToZonedDateTime(String dateStr) {
        if (dateStr == null || dateStr.isBlank()) {
            return ZonedDateTime.now(ZONE_SP);
        }

        try {
            // 1. Tenta ISO ZonedDateTime pleno (ex: 2026-10-03T06:00:00Z ou com offset)
            return ZonedDateTime.parse(dateStr).withZoneSameInstant(ZONE_SP);
        } catch (Exception e1) {
            try {
                // 2. Tenta OffsetDateTime
                return java.time.OffsetDateTime.parse(dateStr).atZoneSameInstant(ZONE_SP);
            } catch (Exception e2) {
                try {
                    // 3. Tenta Instant forçando o indicador 'Z' se omitido
                    String utcStr = dateStr.endsWith("Z") ? dateStr : dateStr + "Z";
                    return java.time.Instant.parse(utcStr).atZone(ZONE_SP);
                } catch (Exception e3) {
                    try {
                        // 4. Fallback final: String ISO Local pura (ex: 2026-10-03T06:00:00)
                        String normalized = dateStr.length() >= 19
                                ? dateStr.substring(0, 19).replace(" ", "T")
                                : dateStr;
                        return java.time.LocalDateTime.parse(normalized).atZone(ZONE_SP);
                    } catch (Exception e4) {
                        log.warn("[INSIGHT-PARSER] Falha ao converter data '{}'. Usando fuso SP atual.", dateStr);
                        return ZonedDateTime.now(ZONE_SP);
                    }
                }
            }
        }
    }
}