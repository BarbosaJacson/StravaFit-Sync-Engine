package jackson.stravafit.service;

import jackson.stravafit.model.UserEntity;
import jackson.stravafit.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class SyncScheduler {

    private final UserRepository userRepository;
    private final UserSyncProcessor userSyncProcessor; // Novo processador assíncrono injetado

    @Value("${strava.auto-start:false}")
    private boolean autoStart;

    @EventListener(ApplicationReadyEvent.class)
    public void autoExecutarNoStartup() {
        if (autoStart) {
            log.info("[STARTUP] Aplicação iniciada com sucesso. Disparando motor automaticamente...");
            executarSincronizacao();
        } else {
            log.info("[STARTUP] Modo Webhook ativo. Aguardando requisições externas na porta 8080...");
        }
    }

    public void executarSincronizacao() {
        log.info("\n=== [MOTOR] Sincronização sob demanda iniciada ===");
        List<UserEntity> usuarios = userRepository.findAll().stream()
                .filter(u -> u.getStravaAccessToken() != null && !u.getStravaAccessToken().isBlank())
                .toList();

        if (usuarios.isEmpty()) {
            log.warn("[MOTOR] Nenhum usuário com token Strava configurado no banco.");
            return;
        }

        for (UserEntity user : usuarios) {
            // Delega para processar de forma totalmente assíncrona em background
            userSyncProcessor.processarSincronizacaoAssincrona(user);
        }
    }

    public void executarSincronizacaoPorAtleta(Long stravaAthleteId) {
        log.info("\n=== [MOTOR] Sincronização por Webhook para atleta Strava ID: {} ===", stravaAthleteId);
        userRepository.findByStravaAthleteId(stravaAthleteId)
                .ifPresentOrElse(
                        // Delega para processar de forma totalmente assíncrona em background
                        userSyncProcessor::processarSincronizacaoAssincrona,
                        () -> log.warn("[WEBHOOK] Nenhum usuário cadastrado com stravaAthleteId: {}", stravaAthleteId)
                );
    }
}
