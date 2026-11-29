package jackson.stravafit.controller;

import jackson.stravafit.model.UserEntity;
import jackson.stravafit.repository.UserRepository;
import jackson.stravafit.service.SyncScheduler;
import jackson.stravafit.service.WeeklyPlannerService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SyncController {

    private final SyncScheduler syncScheduler;
    private final UserRepository userRepository;
    private final WeeklyPlannerService weeklyPlannerService;

    @PostMapping("/sync")
    public ResponseEntity<Map<String, String>> triggerSync() {
        log.info("[API] Gatilho manual recebido via controller. Disparando sincronização assíncrona...");

        // 🎯 Dispara o processo em background de forma assíncrona (Método agora retorna void)
        syncScheduler.executarSincronizacao();

        // 🎯 Retorna imediatamente em milissegundos sem esperar o processamento acabar!
        return ResponseEntity.ok(Map.of(
                "status", "Sincronização iniciada",
                "message", "O motor do StravaFit começou a processar os dados em segundo plano. Verifique os logs e o Telegram."
        ));
    }
    @PostMapping("/weekly-plan/request")
    public ResponseEntity requestWeeklyPlan(
            @AuthenticationPrincipal OidcUser oidcUser) {
        if (oidcUser == null) {
            return ResponseEntity.status(401).build();
        }

        UserEntity user = userRepository.findByGoogleId(oidcUser.getSubject())
                .orElseThrow(() -> new IllegalStateException("Usuário autenticado não encontrado no banco de dados."));

        WeeklyPlannerService.SolicitacaoPlanejamentoResult resultado =
                weeklyPlannerService.solicitarPlanejamentoSemanalUsuario(user);

        int status = resultado.permitido() ? 200 : 409;
        return ResponseEntity.status(status).body(Map.of(
                "generated", resultado.permitido(),
                "message", resultado.mensagem()
        ));
    }
}