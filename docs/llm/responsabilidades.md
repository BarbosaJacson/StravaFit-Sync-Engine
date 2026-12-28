# Responsabilidades — InsightService e WeeklyPlannerService

| Bloco atual do prompt | Dono correto | Ação |
|---|---|---|
| Persona e regras de tom | System instruction | Mover e versionar |
| Métricas, zonas, EI, nível | Java | Já é Java, manter |
| Documento científico inteiro | Recuperação estruturada | Trazer só o trecho aplicável |
| Histórico com análises anteriores | Java (resumo de tendência) | Não reinjetar texto do LLM |
| Nome da atividade do Strava | Dado delimitado | Tratar como dado, não instrução |
| Template numerado 1.0–6.0 | Java monta, LLM preenche campos | Saída estruturada |
| <user_summary> e <prescription_data> | Remover | Gerados e descartados hoje |
| Parâmetros da prescrição semanal | Java | LLM só justifica |
| Regra dos 80% | Java | Validar em código |
| Citações de autores | Recuperação com fonte | Só citar o que foi recuperado |
| Disclaimer de saúde | Java | Rodapé fixo fora do LLM |