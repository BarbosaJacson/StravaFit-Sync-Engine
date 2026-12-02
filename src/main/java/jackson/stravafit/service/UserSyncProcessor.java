package jackson.stravafit.service;

import jackson.stravafit.client.TelegramClient;
import jackson.stravafit.model.ActivityEntity;
import jackson.stravafit.model.StravaActivity;
import jackson.stravafit.model.TokenResponse;
import jackson.stravafit.model.UserEntity;
import jackson.stravafit.repository.ActivityRepository;
import jackson.stravafit.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserSyncProcessor {

    private final ActivityService activityService;
    private final StravaAuthService authService;
    private final InsightService insightService;
    private final TelegramClient telegramClient;
    private final ActivityRepository activityRepository;
    private final UserRepository userRepository;


    private static final Set<Long> ATIVIDADES_EM_PROCESSAMENTO = ConcurrentHashMap.newKeySet();
    private static final ZoneId ZONE_SP = ZoneId.of("America/Sao_Paulo");

    /**
     * Este método intercepta a execução e garante que ela rode de fato
     * em uma Thread assíncrona separada gerenciada pelo Spring.
     */
    @Async
    public void processarSincronizacaoAssincrona(UserEntity user) {
        log.info("[ASYNC-WORKER] Iniciando sincronização em background para o usuário: {}", user.getName());
        sincronizarUsuario(user);
    }

    private void sincronizarUsuario(UserEntity user) {
        try {
            ActivityService.ActivityPageResponse response =
                    activityService.getActivitiesWithHeartRate(user.getStravaAccessToken(), 1);

            if (response.activities().isEmpty()) {
                log.info("   [STRAVA] Nenhuma atividade compatível encontrada para {}. Encerrando execução.", user.getName());
                return;
            }

            List<StravaActivity> atividadesElegiveis = response.activities().stream()
                    .filter(act -> isModalidadePermitida(act.getSportType()))
                    .toList();

            if (atividadesElegiveis.isEmpty()) {
                log.info("   [STRAVA] Atividade fora das modalidades permitidas (Run/Walk/TrailRun) para {}. Interrompendo fluxo.", user.getName());
                return;
            }

            List<StravaActivity> atividadesOrdenadas = atividadesElegiveis.stream()
                    .sorted(Comparator.comparing(
                            act -> parseDate(act.getStartDateLocal()),
                            Comparator.nullsLast(Comparator.reverseOrder())
                    ))
                    .toList();

            Optional<StravaActivity> treinoPendente = atividadesOrdenadas.stream()
                    .filter(activity -> {
                        if (!isActivityRecent(activity.getStartDateLocal(), 30)) {
                            return false;
                        }
                        Optional<ActivityEntity> entityOpt = activityRepository.findById(activity.getId());
                        if (entityOpt.isEmpty()) {
                            return true;
                        }
                        ActivityEntity entity = entityOpt.get();
                        return !isValidInsight(entity.getGeminiInsight());
                    })
                    .findFirst();

            if (treinoPendente.isPresent()) {
                StravaActivity activity = treinoPendente.get();
                log.info("-> NOVO TREINO DETECTADO PARA ANÁLISE: {} (ID: {}) | Atleta: {}", activity.getName(), activity.getId(), user.getName());
                processarEEnviar(user, activity);
            } else {
                log.info("-> Nenhum treino novo pendente para {}. Verificando último insight elegível...", user.getName());
                enviarLembreteUltimoInsight(user);
            }

        } catch (HttpClientErrorException.Unauthorized e) {
            if (renovarToken(user)) {
                sincronizarUsuario(user);
            } else {
                log.error("ERRO CRÍTICO: Falha na renovação do token para {}. Sincronização abortada.", user.getName());
            }
        } catch (Exception e) {
            log.error("ERRO NA SINCRONIZAÇÃO de {}: {}", user.getName(), e.getMessage());
        }
    }

    private void processarEEnviar(UserEntity user, StravaActivity activity) {
        // Tenta adicionar o ID da atividade no Set.
        // Se o .add() retornar FALSE, significa que outra Thread já está processando esse treino agora!
        if (!ATIVIDADES_EM_PROCESSAMENTO.add(activity.getId())) {
            log.warn("   [DUPLICIDADE] A atividade {} já está sendo processada por outra thread ativa. Abortando execução duplicada.", activity.getId());
            return;
        }

        try {
            if (!isModalidadePermitida(activity.getSportType())) {
                log.info("   [STRAVA] Atividade {} (tipo: {}) não é Run/Walk/TrailRun. Interrompendo processamento.",
                        activity.getId(), activity.getSportType());
                return;
            }

            Integer hrMax = user.getHrMax();
            Integer hrResting = user.getHrResting();
            String hrZoneSource = user.getHrZoneSource();
            Integer lv1 = user.getZ2MaxBpm();
            Integer lv2 = user.getZ4MaxBpm();

            List<StravaActivity.ActivityStream> streams =
                    activityService.getActivityStreams(user.getStravaAccessToken(), activity.getId());

            List<StravaActivity.MinuteAnalysis> minuteAnalysis =
                    activityService.aggregateStreamsByMinute(streams, null, hrZoneSource, lv1, lv2, hrMax, hrResting);

            String insight = insightService.getActivityInsight(activity, minuteAnalysis);

            String zonaDominante = activityService.calculateDominantZoneSummary(
                    activityService.getHeartRateStream(streams), hrZoneSource, lv1, lv2, hrMax, hrResting);

            if (isValidInsight(insight)) {
                telegramClient.sendMessage("NOVO TREINO ANALISADO: " + activity.getName() + "\n\n" + insight);
                activityService.saveActivity(user, activity, minuteAnalysis, zonaDominante, insight);
                log.info("   [TELEGRAM] Análise do novo treino enviada.");
            } else {
                log.warn("   [GEMINI] Falha temporária. Atividade salva sem insight.");
                activityService.saveActivity(user, activity, minuteAnalysis, zonaDominante, null);
            }
        } catch (Exception e) {
            log.error("Erro ao processar e enviar atividade {}: {}", activity.getId(), e.getMessage(), e);
        } finally {
            // MUITO IMPORTANTE: Garante que ao terminar (com sucesso ou erro), o ID é removido da trava
            ATIVIDADES_EM_PROCESSAMENTO.remove(activity.getId());
        }
    }


    private void enviarLembreteUltimoInsight(UserEntity user) {
        activityRepository.findTopByUserIdOrderByStartDateDesc(user.getId()).ifPresentOrElse(activity -> {
            String type = activity.getSportType();
            if (isModalidadePermitida(type) && isValidInsight(activity.getGeminiInsight())) {
                String lembrete = "RELEMBRANDO ÚLTIMO TREINO: " + activity.getName() + "\n\n" + activity.getGeminiInsight();
                telegramClient.sendMessage(lembrete);
                log.info("   [TELEGRAM] Fallback executado para {}: Último insight reenviado.", user.getName());
            } else {
                log.info("   [FALLBACK] Última atividade de {} (tipo: {}) não elegível para reenvio de insight.",
                        user.getName(), type);
            }
        }, () -> log.warn("   [FALLBACK] Nenhum treino encontrado no banco para {}.", user.getName()));
    }

    private boolean isModalidadePermitida(String sportType) {
        return "Run".equalsIgnoreCase(sportType)
                || "Walk".equalsIgnoreCase(sportType)
                || "TrailRun".equalsIgnoreCase(sportType);
    }

    private boolean isActivityRecent(String dateStr, int maxDays) {
        LocalDateTime activityDate = parseDate(dateStr);
        if (activityDate.equals(LocalDateTime.MIN)) {
            return false;
        }
        LocalDateTime cutoffDate = LocalDateTime.now().minusDays(maxDays);
        return activityDate.isAfter(cutoffDate);
    }

    private boolean renovarToken(UserEntity user) {
        try {
            TokenResponse novoToken = authService.refreshToken(user.getStravaRefreshToken());
            user.setStravaAccessToken(novoToken.getAccessToken());
            if (novoToken.getRefreshToken() != null && !novoToken.getRefreshToken().isBlank()) {
                user.setStravaRefreshToken(novoToken.getRefreshToken());
            }
            user.setStravaTokenExpiresAt(novoToken.getExpiresAt());
            userRepository.save(user);
            log.info("Token Strava renovado e salvo no MySQL para {}.", user.getName());
            return true;
        } catch (Exception e) {
            log.error("ERRO CRÍTICO na renovação do token de {}: {}", user.getName(), e.getMessage());
            return false;
        }
    }

    private boolean isValidInsight(String insight) {
        return insight != null && !insight.isEmpty() && !insight.startsWith("Erro");
    }

    private LocalDateTime parseDate(String dateStr) {
        if (dateStr == null || dateStr.isBlank()) {
            return LocalDateTime.MIN;
        }
        try {
            String normalized = dateStr.replace("Z", "");

            boolean hasOffset = normalized.contains("+") ||
                    (normalized.lastIndexOf("-") > 10);

            if (hasOffset) {
                return OffsetDateTime.parse(dateStr)
                        .atZoneSameInstant(ZONE_SP)
                        .toLocalDateTime();
            }
            return LocalDateTime.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        } catch (Exception e) {
            log.warn("[SYNC-PARSER] Falha ao converter data '{}': {}", dateStr, e.getMessage());
            return LocalDateTime.MIN;
        }
    }
}
