package jackson.stravafit.service;

import jackson.stravafit.model.Gender;
import jackson.stravafit.model.GoalCategory;
import lombok.extern.slf4j.Slf4j;
import org.bson.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;


@Slf4j
@Service
public class KnowledgeService {

    private final MongoTemplate mongoTemplate;
    private final Map<String, String> contextCache = new ConcurrentHashMap<>();
    private final String baseCollectionName;

    public KnowledgeService(
            MongoTemplate mongoTemplate,
            @Value("${stravafit.mongodb.knowledge-collection:training_styles}") String baseCollectionName) {
        this.mongoTemplate = mongoTemplate;
        this.baseCollectionName = baseCollectionName;
    }

    public String getScientificContext(Gender gender) {
        try {
            Gender activeGender = (gender != null) ? gender : Gender.MALE;
            String cacheKey = activeGender.name();

            if (contextCache.containsKey(cacheKey)) {
                log.info("[CACHE] Retornando contexto científico em memória para o gênero: {}", activeGender);
                return contextCache.get(cacheKey);
            }

            String suffix = (activeGender == Gender.FEMALE) ? "_female" : "_male";
            String collectionName = baseCollectionName + suffix;
            log.info("[MONGO] Buscando documentos de inteligência na coleção '{}'...", collectionName);

            String profileId = (activeGender == Gender.FEMALE) ? "atleta_profile_female" : "atleta_profile_male";
            GoalCategory activeGoal = null; // futuramente pode vir como parâmetro do método

            Criteria criterioFinal = (activeGoal != null)
                    ? new Criteria().orOperator(
                    Criteria.where("_id").is(profileId),
                    Criteria.where("goalCategory").is(activeGoal.name())
            )
                    : Criteria.where("_id").is(profileId);

            Query query = new Query(criterioFinal);
            List<Document> documentos = mongoTemplate.find(query, Document.class, collectionName);

            if (documentos.isEmpty()) {
                log.warn("[MONGO] Nenhum documento foi encontrado na coleção '{}'.", collectionName);
                return null;
            }
            String jsonUnificado = documentos.stream()
                    .filter(Objects::nonNull)
                    .map(Document::toJson)
                    .collect(Collectors.joining("\n\n"));

            StringBuilder sb = new StringBuilder();
            sb.append(jsonUnificado).append("\n\n");
            sb.append("--- BASE DE CONHECIMENTO COMPLETA DO MONGODB (COLEÇÃO: ")
                    .append(collectionName.toUpperCase())
                    .append(") ---\n\n");

            String finalContext = sb.toString();
            contextCache.put(cacheKey, finalContext);
            log.info("[CACHE] Contexto para '{}' salvo no cache com sucesso ({} documentos).", activeGender, documentos.size());

            return finalContext;

        } catch (Exception e) {
            log.error("[MONGO] Erro crítico ao extrair os documentos do MongoDB para o gênero {}: {}", gender, e.getMessage(), e);
            return null;
        }
    }
    public void clearCache() {
        log.info("[CACHE] Limpando o cache de conhecimento científico em memória.");
        contextCache.clear();
    }
}