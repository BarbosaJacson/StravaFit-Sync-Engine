# 🏃‍♂️ StravaFit — Integration & Fitness Analytics API

![Java](https://img.shields.io/badge/Java-21-ED8B00?style=for-the-badge&logo=java&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.x-6DB33F?style=for-the-badge&logo=springboot&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL-8.0-4479A1?style=for-the-badge&logo=mysql&logoColor=white)
![MongoDB](https://img.shields.io/badge/MongoDB-47A248?style=for-the-badge&logo=mongodb&logoColor=white)
![Hibernate](https://img.shields.io/badge/Hibernate-JPA-59666C?style=for-the-badge&logo=hibernate&logoColor=white)

O **StravaFit Sync Engine** é uma API RESTful multiusuário desenvolvida em **Java 21** e **Spring Boot 3** para sincronizar automaticamente atividades do **Strava** (OAuth2 por atleta e Webhook), calcular métricas fisiológicas e zonas cardíacas (`FORMULA` ou `EXAM`), gerar análises pós-treino e prescrições semanais com **Gemini AI**, enviar notificações via **Telegram** e persistir dados em arquitetura híbrida (**MySQL** e **MongoDB**), com deploy no **Google Cloud Run**.

## 🎯 Problema e Solução

Atletas e corredores precisam transformar dados brutos de treino em decisões práticas de evolução e recuperação. O **StravaFit** centraliza e processa automaticamente cada atividade elegível (`Run`, `Walk` e `TrailRun`), isolando os dados por usuário (`user_id`) e integrando:

- **Pace médio, fracionado e velocidade normalizada** (Polinômio de Minetti)
- **Zonas de Frequência Cardíaca (Z1–Z5)** por fórmula (`Karvonen`) ou exame cardiopulmonar (`LV1` / `LV2` / `FC Máx`)
- **Efficiency Index (EI), Pace Drift e VO₂ estimado** por sessão
- **Contexto climático** via **Open-Meteo** e protocolos científicos/objetivos no **MongoDB**
- **Análise pós-treino e planejamento semanal** com **Gemini AI** e entrega via **Telegram**

Através desta estrutura, o projeto possibilita consultas performáticas e staging de dados limpos para futuras sincronizações automáticas.

---

## 🛠️ Tecnologias e Ferramentas

- **Linguagem & Framework:** Java 21 | Spring Boot 3
- **Segurança & Autenticação:** Spring Security | Google OAuth2 / OIDC | Strava OAuth2
- **Persistência de Dados:** Spring Data JPA / Hibernate (MySQL) | Spring Data MongoDB (MongoDB)
- **IA & Integrações:** Gemini API | Strava API & Webhook | Telegram Bot API | Open-Meteo API
- **Infraestrutura & Build:** Maven | Docker | Google Cloud Run
- **Frontend Estático:** HTML, CSS e JavaScript (`src/main/resources/static`)

---

## 🏗️ Arquitetura do Projeto

O sistema segue uma arquitetura em camadas com isolamento multiusuário (`user_id`), orquestração assíncrona e integrações desacopladas:

```text
StravaFit-Sync-Engine/
├── src/main/java/jackson/stravafit/
│   ├── client/       # Clientes HTTP externos (StravaClient, GeminiClient, TelegramClient)
│   ├── config/       # Segurança OAuth2/OIDC e RestClient (SecurityConfig, RestClientConfig)
│   ├── controller/   # Endpoints REST (/api/me, /api/goals, /api/strava, /api/sync, debug)
│   ├── model/        # Entidades JPA e DTOs (UserEntity, ActivityEntity, UserGoalEntity, etc.)
│   ├── repository/   # Interfaces JPA (MySQL) e consultas isoladas por userId
│   └── service/      # Regras de negócio (SyncScheduler, ActivityService, PerformanceMetricsService,
│                     # InsightService, WeeklyPlannerService, KnowledgeService, TrainingStyleService)
└── src/main/resources/
    └── static/       # Painel web inicial (index.html, css/, js/, images/)
---

## 📊 Principais Funcionalidades

- [x] **Autenticação e Multiusuário:** Login via Google OAuth2 / OIDC (`SecurityConfig`, `GoogleOAuthUserService`) com isolamento de dados por `user_id`.
- [x] **Integração Strava por Atleta:** Conexão OAuth2 individual, renovação de tokens e sincronização automática via Webhook e agendador (`SyncScheduler`, `UserSyncProcessor`).
- [x] **Métricas Fisiológicas e Zonas de FC:** Cálculo por fórmula (`Karvonen` / `FORMULA`) ou exame (`LV1`, `LV2`, `FC Máx` / `EXAM`), *Efficiency Index*, *Pace Drift* e filtragem de modalidades (`Run`, `Walk`, `TrailRun`).
- [x] **Modelagem Híbrida de Dados:** MySQL via JPA/Hibernate para entidades e histórico relacional; MongoDB para base científica/estilos de treino.
- [x] **IA e Notificações:** Geração de insights pós-treino e planejamento semanal com **Gemini AI**, contexto climático via **Open-Meteo** e envio via **Telegram**.
- [x] **Objetivos e Frequência Semanal:** Gestão de objetivos (`ROUTINE_CONSISTENCY`, `CARDIO_LONGEVITY`, `HIGH_PERFORMANCE`), frequência semanal e dias de treino.
- [ ] **Dashboard Web Completo:** Base estática inicial em `src/main/resources/static`; evolução visual em andamento.

---

## 🚀 Como Executar

### Pré-requisitos
- **JDK 21** e **Maven** (ou wrapper `./mvnw`)
- **MySQL** e **MongoDB** acessíveis (locais ou gerenciados)
- Credenciais configuradas via variáveis de ambiente (Google OAuth2, Strava, Gemini, Telegram, bancos)

### Execução Local
1. **Clonar o repositório:**
   ```bash
   git clone [https://github.com/BarbosaJacson/StravaFit-Sync-Engine.git](https://github.com/BarbosaJacson/StravaFit-Sync-Engine.git)
   cd StravaFit-Sync-Engine
---

👨‍💻 **Desenvolvido por Jacson Barbosa**  
[![LinkedIn](https://img.shields.io/badge/LinkedIn-0077B5?style=for-the-badge&logo=linkedin&logoColor=white)](https://www.linkedin.com/in/)
[![GitHub](https://img.shields.io/badge/GitHub-100000?style=for-the-badge&logo=github&logoColor=white)](https://github.com/BarbosaJacson)
