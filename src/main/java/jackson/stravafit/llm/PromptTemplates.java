package jackson.stravafit.llm;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Carrega os templates de system instruction versionados de
 * src/main/resources/prompts/. Prompt é código: tem versão, revisão
 * e histórico no Git, fora dos métodos de serviço.
 */
@Component
public class PromptTemplates {

    public static final String INSIGHT_VERSION = "insight-v2";
    public static final String WEEKLY_VERSION = "weekly-v2";

    private final Map<String, String> cache = new ConcurrentHashMap<>();

    public String insightSystem() {
        return load("prompts/insight-system-v2.txt");
    }

    public String weeklySystem() {
        return load("prompts/weekly-system-v2.txt");
    }

    private String load(String classpathLocation) {
        return cache.computeIfAbsent(classpathLocation, location -> {
            try (InputStream input = new ClassPathResource(location).getInputStream()) {
                return new String(input.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("Template de prompt não encontrado: " + location, e);
            }
        });
    }
}
