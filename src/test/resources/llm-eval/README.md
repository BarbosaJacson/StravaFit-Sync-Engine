# Avaliação de prompts LLM — Golden Set

Objetivo: medir a qualidade das análises geradas antes e depois
da reestruturação dos prompts (InsightService e WeeklyPlannerService).

## Regras
- Casos commitados são sempre anonimizados (sem nome, datas deslocadas).
- Análises originais ficam em private/ e nunca são commitadas.
- Cada caso guarda: fatos calculados pelo Java, saída atual do LLM
  e avaliação nos critérios abaixo.

## Critérios (0 a 2 cada, total 0 a 10)
- Personalização: menciona algo específico deste treino/atleta?
- Não-repetição: abertura e frases diferem das análises anteriores?
- Fidelidade: números batem com o Java, sem dado ou citação inventada?
- Humanização: soa como treinador que conhece a pessoa?
- Utilidade: próximo passo claro e acionável?