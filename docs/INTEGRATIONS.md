# Интеграционни адаптери (UC-44)

Този документ обобщава трите интеграционни посоки на UniCloud от гледна точка на кода (SE 3): вход от Екип 1, задачи към Екип 3 и събития към Екип 4. Пълният договорен формат е в `API_CONTRACTS.md` (раздели 3, 4 и 5); тук е само как е реализиран в backend-а и как се демонстрира.

---

## 1. Вход от Екип 1 (SSO / достъп по записване)

- **Какво:** OIDC Authorization Code Flow + PKCE S256 (`CustomOidcUserService`, `UserClaimService`, `SecurityConfig`). Токенът носи `sub`, `role` и `courses` (список с `courseOfferingId`); UniCloud синхронизира потребителя по `sub` → `users.external_subject`.
- **Какво UniCloud НЕ прави:** не пази имейл/име отделно от нуждата за показване, не управлява самите записвания – записванията идват в токена от Екип 1.
- **Код:** `backend/unicloud/src/main/java/bg/tu/unicloud/security/{CustomOidcUserService,UserClaimService,JwtAuthenticationFilter}.java`.
- **Договор:** `API_CONTRACTS.md` раздел 3; отворени въпроси в раздел 6 (точки 1, 3*).

## 2. Задачи към Екип 3 (AutoJudge)

- **Какво:** два публично документирани, но достъпни само за `SERVICE`/`ADMIN` ендпойнта:
  - `GET /api/v1/integrations/assignments` – странициран списък с материали тип `ASSIGNMENT`, вкл. SHA-256 на файла.
  - `GET /api/v1/integrations/courses/materials/count` – брой публикувани материали по `courseOfferingId`.
- **Защо `private, no-store`:** отговорите са специфични за извикващия служебен токен; споделен кеш (Cloudflare) не прави разлика по `Authorization`, затова не се кешират (вж. UC-43).
- **Код:** `IntegrationController`, `IntegrationService`.
- **Договор:** `API_CONTRACTS.md` раздел 4.

## 3. Събития към Екип 4 (анализи)

### 3.1 Какво изпращаме

При действие на студент UniCloud записва ред в outbox таблицата `integration_events` **в същата транзакция** като самото действие (transactional outbox, вж. `ADR-001-availability.md` §4) – действието и събитието или се запазват заедно, или нито едно:

| Събитие | Кога се пише | Къде в кода |
| --- | --- | --- |
| `material.read` | студент извиква `PUT /materials/{id}/read` | `ReadMarkService.markAsRead` |
| `material.unread` | студент извиква `DELETE /materials/{id}/read` | `ReadMarkService.unmarkAsRead` |
| `material.viewed` | автентикиран потребител извиква `GET /materials/{id}`; най-много едно събитие на студент+материал за 30 минути | `MaterialService.getMaterialById` |
| `material.uploaded` | **не е свързано в UC-44** – в `API_CONTRACTS.md` §6 (6ж) е маркирано като P2; остава за отделна задача | — |

`GET /materials/{id}` е публичен ендпойнт (достъпен и анонимно за каталога) – събитие `viewed` се пише само когато има автентикиран потребител, защото анонимна заявка няма чия самоличност да бъде псевдонимизирана.

### 3.2 Формат на събитието

Точно както в `API_CONTRACTS.md` §5.1, без допълнителни полета:

```json
{
  "eventId": "e7a1...",
  "type": "material.read",
  "occurredAt": "2026-11-16T06:17:43Z",
  "userId": "p-5d9e1b",
  "courseOfferingId": 101,
  "materialId": "3b2e8c1a-...",
  "version": 2
}
```

`userId` **никога** не е `sub`, имейл или UUID – виж 3.3.

### 3.3 Псевдонимизация (`userId`)

`UserAliasService.aliasFor(user)`: `HMAC-SHA256(secret, sub)`, първите 6 хекс символа, с представка `p-` (напр. `p-5d9e1b`). Тайната (`integrations.user-alias.secret` / env `USER_ALIAS_HMAC_SECRET`) е **само при UniCloud** – никога не се подава на Екип 4 и никога не се пази редом със събитието. Един и същ студент винаги получава един и същ псевдоним (детерминистична функция), но псевдонимът не може да бъде обърнат обратно към `sub` без тайната.

### 3.4 Подпис и изпращане към Екип 4

`Team4WebhookDispatcher` взима чакащи събития (`IntegrationEventRepository.findDispatchableEvents`) и прави `POST` към `integrations.team4.webhook-url` със заглавките от `API_CONTRACTS.md` §5.2:

| Заглавка | Съдържание |
| --- | --- |
| `Content-Type` | `application/json` |
| `X-UniCloud-Event-Id` | `eventId` от тялото |
| `X-UniCloud-Timestamp` | Unix секунди на изпращането |
| `X-UniCloud-Signature` | `sha256=` + HMAC-SHA256 (hex) на `<timestamp>.<точното изпратено тяло>` със **споделената** тайна (`integrations.team4.signing-secret` / env `TEAM4_WEBHOOK_SECRET`) |

При `2xx` събитието минава в `DELIVERED`. При грешка/timeout: `retryCount++`, `lastError` се пази, следва ново опитване след 10 s; след 3 неуспешни опита събитието минава в `FAILED` и чака ръчно повторно пускане. Пълната схема с експоненциално изчакване (10 s / 1 min / 5 min / ...) и dead-letter е **UC-75 (Седмица 2)** – тя надгражда същата `integration_events` таблица, не я заменя.

**Кога се изпраща:** `Team4DispatchScheduler` (`@Scheduled`, период `integrations.team4.dispatcher.fixed-delay-ms`, по подразбиране 15 s) извиква `Team4WebhookDispatcher.dispatchPendingEvents()`. Може да се изключи с `integrations.team4.dispatcher.enabled=false` (напр. в тестове, за да не се надбягва с проверките).

### 3.5 Критерий за приемане на UC-44: „поне едно събитие, реално или с фалшив адрес“

Екип 4 все още не е изпратил реалния адрес на приемника (`API_CONTRACTS.md` §6, въпрос 4), затова:

- `integrations.team4.webhook-url` по подразбиране е плейсхолдър адрес (`https://events.team4.unicloud.tu-sofia.bg/webhook`), заменим с env `TEAM4_WEBHOOK_URL` в деня, в който получим реалния.
- Механизмът е изцяло функционален и тестван end-to-end: студент отбелязва материал → ред в `integration_events` → `Team4WebhookDispatcher` подписва и изпраща `POST` (в теста – към локален mock приемник, виж `CoursewareApiIntegrationTest#testTeam4IntegrationEventRecordedAndDispatched`) → събитието минава в `DELIVERED`.
- Демо: отвори материал → отбележи като прочетен → провери реда в `integration_events` (статус `PENDING` → `DELIVERED` след следващия цикъл на `Team4DispatchScheduler`, или веднага след ръчно извикване на `dispatchPendingEvents()`).

### 3.6 Конфигурация

| Свойство | Env override | По подразбиране | Бележка |
| --- | --- | --- | --- |
| `integrations.user-alias.secret` | `USER_ALIAS_HMAC_SECRET` | плейсхолдър, **да се смени** | никога не се споделя с Екип 4 |
| `integrations.team4.webhook-url` | `TEAM4_WEBHOOK_URL` | плейсхолдър адрес | до реалния адрес от Екип 4 |
| `integrations.team4.signing-secret` | `TEAM4_WEBHOOK_SECRET` | плейсхолдър, **да се смени** | споделената тайна с Екип 4 (вж. `API_CONTRACTS.md` §5.2 и `PRODUCT_BACKLOG_WEEK2.md` UC-63 за обмена по защитен канал) |
| `integrations.team4.dispatcher.enabled` | — | `true` | `false` в тестовата конфигурация |
| `integrations.team4.dispatcher.fixed-delay-ms` | — | `15000` | период на фоновото изпращане |

И двете тайни **задължително** се сменят извън `dev`/CI плейсхолдърите преди реален deploy – никога в Git (проверява се от Gitleaks, вж. `CI_SECURITY_CONTROLS.md`).

---

## Отговорници

- **Изпращането към Екип 4 (код, тайни в средата):** Стилиян Тодоричков (SE 3) – `API_CONTRACTS.md` §5.2.
- **Обмен на споделената тайна по защитен канал:** Хадел Мислими (Security) + Екип 4 – UC-63 (Седмица 2).
