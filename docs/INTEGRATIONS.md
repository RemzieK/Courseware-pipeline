# Интеграционни адаптери (UC-44, UC-68, UC-75, UC-76, UC-77)

Този документ обобщава интеграционните посоки на UniCloud от гледна точка на кода (SE 3): вход и брой материали за Екип 1, задачи към Екип 3 и събития към Екип 4. Пълният договорен формат е в `API_CONTRACTS.md` (раздели 3, 4 и 5); тук е само как е реализиран в backend-а и как се демонстрира.

---

## 1. Вход от Екип 1 (SSO / достъп по записване)

- **Какво:** OIDC Authorization Code Flow + PKCE S256 (`CustomOidcUserService`, `UserClaimService`, `SecurityConfig`). Токенът носи `sub`, `role` и `courses` (список с `courseOfferingId`); UniCloud синхронизира потребителя по `sub` → `users.external_subject`.
- **Какво UniCloud НЕ прави:** не пази имейл/име отделно от нуждата за показване, не управлява самите записвания – записванията идват в токена от Екип 1.
- **Код:** `backend/unicloud/src/main/java/bg/tu/unicloud/security/{CustomOidcUserService,UserClaimService,JwtAuthenticationFilter}.java`.
- **Договор:** `API_CONTRACTS.md` раздел 3; отворени въпроси в раздел 6 (точки 1, 3*).

## 2. Брой материали за Екип 1 и задачи към Екип 3

- **Брой материали за Екип 1 (UC-68):** достъпни само за `SERVICE`/`ADMIN`:
  - `GET /api/v1/integrations/courses/{courseOfferingId}/materials/count` – брои видимите материали със статус `PUBLISHED` за една курсова оферта; при нула резултати връща `publishedMaterials: 0` и `updatedAt: null`.
  - `GET /api/v1/integrations/courses/materials/count?courseOfferingIds=101,205` – съвместим bulk endpoint, който връща масив със същите полета за подадените оферти.
- **Задачи към Екип 3 (AutoJudge):** endpoint-ът също е достъпен само за `SERVICE`/`ADMIN`:
  - `GET /api/v1/integrations/assignments` – странициран списък с материали тип `ASSIGNMENT`, вкл. SHA-256 на файла. Поддържа `courseOfferingId` и `updatedSince` (UC-76) филтри.
- **UC-76 (Седмица 2):** всеки запис в списъка по-горе получава и `testMaterials` – тестовите архиви (`ASSIGNMENT_TESTS`) в **същото занятие** като условието (няма отделна таблица за връзката; групирането е по `lesson_id`). `ASSIGNMENT_TESTS` е нов тип материал, скрит за студенти **винаги, по тип**, независимо от флага `hidden` – виждат го само преподавателят-собственик, `ADMIN` и служебният токен на Екип 3. Същият токен вече сваля файлове и от двата типа (`GET /materials/{id}/file`), не само `ASSIGNMENT`. Разрешен формат за архива: `.zip`.
- **Защо `private, no-store`:** интеграционните отговори са защитени с bearer token; споделен кеш (Cloudflare) не трябва да ги кешира. За UC-68 Екип 1 пази последната успешна стойност от своята страна и я показва при недостъпност на UniCloud (вж. UC-43 и `API_CONTRACTS.md` §3.4).
- **Код:** `IntegrationController`, `IntegrationService`, `MaterialService#isRestrictedFromStudents`.
- **Договор:** `API_CONTRACTS.md` раздел 4 (4.6 за тестовите материали).

## 3. Събития към Екип 4 (анализи)

### 3.1 Какво изпращаме

При действие на студент UniCloud записва ред в outbox таблицата `integration_events` **в същата транзакция** като самото действие (transactional outbox, вж. `ADR-001-availability.md` §4) – действието и събитието или се запазват заедно, или нито едно:

| Събитие | Кога се пише | Къде в кода |
| --- | --- | --- |
| `material.read` | студент извиква `PUT /materials/{id}/read` | `ReadMarkService.markAsRead` |
| `material.unread` | студент извиква `DELETE /materials/{id}/read` | `ReadMarkService.unmarkAsRead` |
| `material.viewed` | автентикиран потребител извиква `GET /materials/{id}`; най-много едно събитие на студент+материал за 30 минути | `MaterialService.getMaterialById` |
| `material.published` | материал без `hidden` се създава, или скрит материал бива разкрит (`hidden: true → false`) – без `userId`, събитие за съдържание, не за студент | `MaterialService.createMaterial` / `updateMaterial` |
| `material.uploaded` | **не е свързано** – в `API_CONTRACTS.md` §6 (6ж) е маркирано като P2; остава за отделна задача | — |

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

При `2xx` събитието минава в `DELIVERED`. При грешка/timeout следва експоненциално изчакване по `API_CONTRACTS.md` §5.4: **10 s, 1 min, 5 min, после на всеки 15 min**, докато изтекат **24 часа** от `occurredAt` – тогава събитието минава в `FAILED` (dead letter), но **никога не се изтрива**.

`retry_count` има ограничение в базата (`CHECK ... BETWEEN 0 AND 3`), затова колоната спира да се увеличава след третия неуспешен опит (10s→1min→5min); 15-минутният повтарящ се период продължава **без** да пипа `retryCount` – `IntegrationEventRepository.findDispatchableEvents` не филтрира по `retryCount`, само по `status`/`nextRetryAt`, затова "наситените" редове продължават да се вземат.

**Ръчно повторно пускане (dead letter):** `POST /api/v1/integrations/team4-events/dead-letters/resubmit` (само `ADMIN`) връща всички `FAILED` събития обратно в `PENDING` с нулиран брояч и опресняван `occurredAt` (нов 24-часов прозорец) – нищо не е загубено. Вижда се в `Team4WebhookDispatcher.resubmitDeadLetters()`.

**Кога се изпраща:** `Team4DispatchScheduler` (`@Scheduled`, период `integrations.team4.dispatcher.fixed-delay-ms`, по подразбиране 15 s) извиква `Team4WebhookDispatcher.dispatchPendingEvents()`. Може да се изключи с `integrations.team4.dispatcher.enabled=false` (напр. в тестове, за да не се надбягва с проверките).

**Без дублирани (`eventId`):** всеки ред пази ОДИН `eventId`, генериран веднъж при създаването му – при всеки повторен опит се изпраща СЪЩИЯТ `eventId` (не се създава нов ред), затова де-дупликацията на страната на Екип 4 по `eventId` работи коректно дори след множество неуспешни опити.

### 3.5 Критерии за приемане

**UC-44 (Седмица 1) – „поне едно събитие, реално или с фалшив адрес“:**

Екип 4 все още не е изпратил реалния адрес на приемника (`API_CONTRACTS.md` §6, въпрос 4), затова:

- `integrations.team4.webhook-url` по подразбиране е плейсхолдър адрес (`https://events.team4.unicloud.tu-sofia.bg/webhook`), заменим с env `TEAM4_WEBHOOK_URL` в деня, в който получим реалния.
- Механизмът е изцяло функционален и тестван end-to-end: студент отбелязва материал → ред в `integration_events` → `Team4WebhookDispatcher` подписва и изпраща `POST` (в теста – към локален mock приемник, виж `CoursewareApiIntegrationTest#testTeam4IntegrationEventRecordedAndDispatched`) → събитието минава в `DELIVERED`.
- Демо: отвори материал → отбележи като прочетен → провери реда в `integration_events` (статус `PENDING` → `DELIVERED` след следващия цикъл на `Team4DispatchScheduler`, или веднага след ръчно извикване на `dispatchPendingEvents()`).

**UC-75 (Седмица 2) – „при спрян Екип 4 събитията чакат и се доставят след възстановяване, без загубени и без дублирани“:**

Тествано end-to-end с mock приемник, който временно връща `503` (`CoursewareApiIntegrationTest#testTeam4RetriesWithBackoffAndDeliversAfterRecovery`): събитие → 2 неуспешни опита (backoff 10s, 1min) докато Екип 4 е "свален" → приемникът се "връща" → доставка при следващия опит, статус `DELIVERED`, **един и същ** `eventId` във всичките 3 опита, **един** ред в `integration_events` през цялото време. Отделен тест (`testTeam4DeadLettersAfter24hAndResubmits`) доказва, че събитие на 25+ часа без доставка минава в `FAILED`, редът не се изтрива, и `resubmitDeadLetters()` го връща в `PENDING` за нов 24-часов цикъл.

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

## 4. Договорни тестове (UC-77)

`PartnerApiContractTest` проверява автоматично, при всеки CI run, че точно тези формати – без да изисква Docker (чист H2) – отговарят на `API_CONTRACTS.md` чрез JSON Schema (`src/test/resources/contracts/*.schema.json`, библиотека `com.networknt:json-schema-validator`):

| Схема | Какво проверява | Раздел в `API_CONTRACTS.md` |
| --- | --- | --- |
| `team1-jwt-claims.schema.json` | Твърденията (claims) в токен от Екип 1 – точно декодираният payload на JWT, не само Java типовете | §3.2 |
| `team1-materials-count-response.schema.json` | `GET /integrations/courses/materials/count` | §3.4 |
| `team3-assignments-response.schema.json` | `GET /integrations/assignments`, вкл. вложения масив `testMaterials` (UC-76) | §4.2, §4.6 |
| `team4-webhook-event.schema.json` | Точния JSON, който `Team4WebhookDispatcher` изпраща (и за студентско, и за content събитие) | §5.1, §5.4 |

При промяна на договора (нов claim, ново поле в отговор) – първо се обновява `API_CONTRACTS.md`, после съответната `.schema.json`, иначе този тест пада в CI и показва точно какво се разминава.

---

## Отговорници

- **Изпращането към Екип 4 (код, тайни в средата):** Стилиян Тодоричков (SE 3) – `API_CONTRACTS.md` §5.2.
- **Обмен на споделената тайна по защитен канал:** Хадел Мислими (Security) + Екип 4 – UC-63 (Седмица 2).
