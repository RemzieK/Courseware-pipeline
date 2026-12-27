# DATA_MODEL – UniCloud, Екип 2

**Статус:** Одобрен модел за разработка (Седмица 1, UC-27)  
**Отговорници:** Златин Златинов (SE 1 – Backend & Data), Стилиян Тодоричков (SE 3 – Оптимизации и интеграции)  
**Технологии:** PostgreSQL 16+, Spring Data JPA, Hibernate, Flyway, Java 21  

---

## 1. Архитектурен преглед и ER Диаграма

Системата „Учебни материали и Медия“ е проектирана за **екстремно високо съотношение четене-към-запис (read-heavy)**, пиково натоварване в първите 5 минути на всяко занятие (08:15, 10:15, 14:15) и нулев бюджет (работа върху безплатни облачни инстанции с ограничени процесорни и паметови ресурси).

### Основни архитектурни принципи на модела:
1. **Йерархична структура на учебното съдържание:**  
   `Курс (Course)` → `Модул/Седмица (Module)` → `Занятие (Lesson)` → `Материал (Material)` → `Версия (MaterialVersion)`.
2. **Пълно версиониране на съдържанието:**  
   Всяка редакция или качване на обновен файл запазва предишната версия с нейната история и метаданни (автор, размер, дата, чексума).
3. **Изолация и защита на прогреса (ReadMark):**  
   Отметките за прочетени/прегледани материали са строго обвързани със студента и защитени срещу IDOR и дублиране.
4. **Оптимизация за бърз отговор при нулев бюджет:**  
   Използване на естествени типове на PostgreSQL (UUID, TIMESTAMPTZ, GIN Trigram), предварително подготвени индекси върху външните ключове и покриващи индекси за каталог и търсене.

### ER Диаграма

```mermaid
erDiagram
    USERS ||--o{ COURSES : "creates / teaches"
    USERS ||--o{ READ_MARKS : "marks as read"
    USERS ||--o{ MATERIAL_VERSIONS : "uploads"
    USERS {
        uuid id PK
        varchar email UK "nullable"
        varchar password_hash "nullable"
        varchar external_subject UK "OIDC sub"
        varchar full_name "nullable"
        varchar role
        boolean active
        timestamptz created_at
    }

    COURSES ||--o{ MODULES : "contains (ordered)"
    MODULES ||--o{ LESSONS : "contains (ordered)"
    LESSONS ||--o{ MATERIALS : "contains (ordered)"

    MATERIALS ||--o{ MATERIAL_VERSIONS : "has history"
    MATERIALS ||--o{ READ_MARKS : "tracked by"
    MATERIALS }o--o{ TAGS : "categorized by"

    COURSES ||--o{ INTEGRATION_EVENTS : "referenced by offering ID"
    MATERIALS ||--o{ INTEGRATION_EVENTS : "referenced by material ID"

    COURSES {
        uuid id PK
        varchar code UK "OIT-2026W"
        bigint external_course_offering_id UK
        varchar title
        varchar discipline
        varchar semester
        text description
        uuid teacher_id FK
        boolean archived
        timestamptz created_at
        timestamptz updated_at
    }

    MODULES {
        uuid id PK
        uuid course_id FK
        varchar title
        text description
        int order_index
        timestamptz created_at
        timestamptz updated_at
    }

    LESSONS {
        uuid id PK
        uuid module_id FK
        varchar title
        text description
        int order_index
        timestamptz created_at
        timestamptz updated_at
    }

    MATERIALS {
        uuid id PK
        uuid lesson_id FK
        varchar type "NOTES, PRESENTATION, VIDEO_LINK, ASSIGNMENT, LITERATURE, ASSIGNMENT_TESTS"
        varchar title
        text description
        varchar video_url
        int current_version
        boolean is_hidden
        varchar processing_status "UC-74: UPLOADED, PROCESSING, PUBLISHED, REJECTED"
        text extracted_text "UC-74: PDF text, searchable"
        varchar processing_error "UC-74: reason when REJECTED"
        timestamptz created_at
        timestamptz updated_at
    }

    MATERIAL_VERSIONS {
        uuid id PK
        uuid material_id FK
        int version_number
        varchar file_url
        varchar file_name
        varchar mime_type
        bigint file_size_bytes
        varchar file_hash "SHA-256"
        uuid uploaded_by FK
        timestamptz uploaded_at
        int page_count "UC-74: PDF only"
        int duration_seconds "UC-74: video only, via ffprobe"
    }

    TAGS {
        uuid id PK
        varchar name UK "normalized lowercase"
    }

    MATERIAL_TAGS {
        uuid material_id PK,FK
        uuid tag_id PK,FK
    }

    READ_MARKS {
        uuid id PK
        uuid user_id FK
        uuid material_id FK
        int version_at_read
        timestamptz read_at
    }

    INTEGRATION_EVENTS {
        uuid id PK
        uuid event_id UK
        varchar event_type
        timestamptz occurred_at
        varchar user_alias
        bigint course_offering_id
        uuid material_id
        int material_version
        jsonb payload
        timestamptz delivered_at
        timestamptz next_retry_at
        int retry_count
        varchar status
        text last_error
    }
```

---

## 2. Детайлен модел на таблиците и релациите

Всички таблици използват **UUID v4** за първични ключове, осигурявайки съвместимост с `API_CONTRACTS.md` и разпределените системи (Екипи 1, 3, 4). Всички клеймове за време се съхраняват в **UTC (`TIMESTAMPTZ`)**.

### 2.1. Таблица `users`
Съхранява потребителите и ролите им. Потребителят се свързва с OIDC чрез `external_subject`; `email` и `full_name` са незадължителни и не се вземат от токена. `password_hash` остава nullable само за преходна съвместимост и не е основен механизъм за вход.

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Уникален идентификатор |
| `email` | `VARCHAR(100)` | `NULL, UNIQUE` | Незадължителен имейл; не се попълва от token claims |
| `password_hash` | `VARCHAR(255)` | `NULL` | Преходна, незадължителна локална хеширана парола |
| `external_subject` | `VARCHAR(255)` | `NULL, UNIQUE` | Външен OIDC subject; не се използва като псевдоним за webhook |
| `full_name` | `VARCHAR(150)` | `NULL` | Незадължително име; не се попълва от token claims |
| `role` | `VARCHAR(30)` | `NOT NULL, CHECK (role IN ('STUDENT', 'TEACHER', 'ADMIN', 'DEAN', 'INSPECTOR', 'SERVICE'))` | Роля в системата |
| `active` | `BOOLEAN` | `NOT NULL DEFAULT true` | Статус на профила |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Дата на създаване |

- **Индекси:**  
  - `uk_users_email` (UNIQUE B-tree) върху `email`; допуска множество `NULL` стойности
  - `uk_users_external_subject` (UNIQUE B-tree) върху `external_subject`

---

### 2.2. Таблица `courses`
Представлява учебен курс. Бизнес идентификаторът `code` спазва формата `<ДИСЦИПЛИНА>-<ГОДИНА><СЕМЕСТЪР>` (напр. `OIT-2026W`).

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Първичен ключ |
| `code` | `VARCHAR(30)` | `NOT NULL, UNIQUE` | Код на курс (напр. `OIT-2026W`) |
| `external_course_offering_id` | `BIGINT` | `NULL, UNIQUE` | Числов идентификатор на конкретното предлагане, предоставян от външната система; отделен от вътрешния UUID и `code` |
| `title` | `VARCHAR(200)` | `NOT NULL` | Име на курса |
| `discipline` | `VARCHAR(100)` | `NOT NULL` | Дисциплина / направление |
| `semester` | `VARCHAR(20)` | `NOT NULL` | Семестър (напр. `2026W`, `2026S`) |
| `description` | `TEXT` | `NULL` | Описание на курса и изисквания |
| `teacher_id` | `UUID` | `NOT NULL, REFERENCES users(id) ON DELETE RESTRICT` | Преподавател / титуляр |
| `archived` | `BOOLEAN` | `NOT NULL DEFAULT false` | Флаг за архив |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Време на създаване |
| `updated_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Време на последна промяна |

- **Релации:**  
  - `users (1) -> courses (N)`: Връзка преподавател към курс. `ON DELETE RESTRICT` предотвратява изтриване на преподавател с активни курсове.
- **Индекси:**  
  - `uk_courses_code` (UNIQUE B-tree) върху `code`
  - `uk_courses_external_offering` (UNIQUE B-tree) върху `external_course_offering_id`
  - `idx_courses_teacher_id` (B-tree) върху `teacher_id`
  - `idx_courses_discipline_semester` (B-tree) върху `(discipline, semester)`

---

### 2.3. Таблица `modules`
Организационна единица в курса (учебна седмица или тематичен модул).

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Първичен ключ |
| `course_id` | `UUID` | `NOT NULL, REFERENCES courses(id) ON DELETE CASCADE` | Връзка към курс |
| `title` | `VARCHAR(200)` | `NOT NULL` | Заглавие на модула/седмицата |
| `description` | `TEXT` | `NULL` | Кратко описание |
| `order_index` | `INT` | `NOT NULL DEFAULT 0` | Позиция за сортиране |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Време на създаване |
| `updated_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Време на промяна |

- **Релации:**  
  - `courses (1) -> modules (N)`: При изтриване на курс се изтриват и модулите му (`CASCADE`).
- **Индекси:**  
  - `idx_modules_course_order` (B-tree) върху `(course_id, order_index ASC)`

---

### 2.4. Таблица `lessons`
Конкретно учебно занятие (лекция, упражнение, семинар) в модула.

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Първичен ключ |
| `module_id` | `UUID` | `NOT NULL, REFERENCES modules(id) ON DELETE CASCADE` | Връзка към модул |
| `title` | `VARCHAR(200)` | `NOT NULL` | Заглавие на занятието |
| `description` | `TEXT` | `NULL` | Теми и конспект за занятието |
| `order_index` | `INT` | `NOT NULL DEFAULT 0` | Позиция в модула |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Време на създаване |
| `updated_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Време на промяна |

- **Релации:**  
  - `modules (1) -> lessons (N)`: `ON DELETE CASCADE`.
- **Индекси:**  
  - `idx_lessons_module_order` (B-tree) върху `(module_id, order_index ASC)`

---

### 2.5. Таблица `materials`
Описва учебен материал. Видео лекциите се съхраняват като външни препратки (`video_url`), а презентациите и документите имат версии в `material_versions`.

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Първичен ключ |
| `lesson_id` | `UUID` | `NOT NULL, REFERENCES lessons(id) ON DELETE CASCADE` | Връзка към занятие |
| `type` | `VARCHAR(30)` | `NOT NULL, CHECK (type IN ('NOTES', 'PRESENTATION', 'VIDEO_LINK', 'ASSIGNMENT', 'LITERATURE', 'ASSIGNMENT_TESTS'))` | Категория на материала. `ASSIGNMENT_TESTS` (UC-76) е тестов архив за задача - винаги скрит за студенти, по тип |
| `title` | `VARCHAR(255)` | `NOT NULL` | Заглавие на материала |
| `description` | `TEXT` | `NULL` | Описание / указания |
| `video_url` | `VARCHAR(1000)` | `NULL` | URL за видео (при тип `VIDEO_LINK`) |
| `current_version` | `INT` | `NOT NULL DEFAULT 1` | Номер на актуалната версия |
| `is_hidden` | `BOOLEAN` | `NOT NULL DEFAULT false` | Скрит ли е за студенти (US-05) |
| `visibility_status` | `VARCHAR(20)` | `NOT NULL DEFAULT 'PUBLISHED', CHECK (visibility_status IN ('DRAFT', 'SCHEDULED', 'PUBLISHED'))` | UC-96: жизнен цикъл на видимостта |
| `publish_at` | `TIMESTAMPTZ` | `NULL` | UC-96: дата за автоматично публикуване при `SCHEDULED` |
| `processing_status` | `VARCHAR(20)` | `NOT NULL DEFAULT 'PUBLISHED', CHECK (processing_status IN ('UPLOADED', 'PROCESSING', 'PUBLISHED', 'REJECTED'))` | UC-74: статус на обработка на текущия файл. Материали без файл за обработка (видео връзки, чисти бележки) остават `PUBLISHED` веднага |
| `extracted_text` | `TEXT` | `NULL` | UC-74: текст, извлечен от PDF (Apache PDFBox) при обработка — използва се от търсачката (UC-31) |
| `processing_error` | `VARCHAR(500)` | `NULL` | UC-74: причина за `REJECTED`, ако обработката е неуспешна |
| `created_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Време на създаване |
| `updated_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Време на промяна |

- **Релации:**  
  - `lessons (1) -> materials (N)`: `ON DELETE CASCADE`.
- **Индекси:**  
  - `idx_materials_lesson_hidden` (B-tree) върху `(lesson_id, is_hidden)` — ключов индекс при показване на съдържание за студенти.
  - `idx_materials_type` (B-tree) върху `type` — филтриране по вид (напр. само задачи за Екип 3).
  - `idx_materials_lesson_hidden_status` (B-tree) върху `(lesson_id, is_hidden, processing_status)` — UC-74: студентите виждат само `is_hidden = false AND processing_status = 'PUBLISHED'`.
- **Видимост за студенти (UC-67/UC-74/UC-76):** материал е видим за студент само ако `is_hidden = false`, `processing_status = 'PUBLISHED'` **и** `type != 'ASSIGNMENT_TESTS'`; преподавателят-собственик, `ADMIN`, `DEAN` и `INSPECTOR` виждат материала независимо от статуса/типа (както вече правят за `is_hidden`). Служебният токен на Екип 3 (`SERVICE`) вижда и сваля `ASSIGNMENT`/`ASSIGNMENT_TESTS` файлове през отделна проверка по тип в `MaterialService`, без общ достъп до скрити материали.

---

### 2.6. Таблица `material_versions`
Съхранява физическите файлове и тяхната хронология (US-04, UC-29). При качване на нов файл се увеличава номерът на версията, без да се трие старата.

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Първичен ключ |
| `material_id` | `UUID` | `NOT NULL, REFERENCES materials(id) ON DELETE CASCADE` | Връзка към материал |
| `version_number` | `INT` | `NOT NULL` | Пореден номер на версия (1, 2, ...) |
| `file_url` | `VARCHAR(1000)` | `NOT NULL` | Адрес на файла в обектното хранилище |
| `file_name` | `VARCHAR(255)` | `NOT NULL` | Оригинално име на файла |
| `mime_type` | `VARCHAR(100)` | `NOT NULL` | MIME тип (напр. `application/pdf`) |
| `file_size_bytes` | `BIGINT` | `NOT NULL` | Размер в байтове (до 50 MB) |
| `file_hash` | `VARCHAR(64)` | `NULL` | SHA-256 хеш за цялост и сигурност |
| `uploaded_by` | `UUID` | `NOT NULL, REFERENCES users(id)` | Потребител, качил версията |
| `uploaded_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Дата и час на качване |
| `page_count` | `INT` | `NULL` | UC-74: брой страници — попълнено само за обработени PDF файлове |
| `duration_seconds` | `INT` | `NULL` | UC-74: продължителност в секунди (ffprobe) — попълнено само за обработени видео файлове |

- **Релации:**  
  - `materials (1) -> material_versions (N)`: `ON DELETE CASCADE`.
  - `users (1) -> material_versions (N)`: Автор на файла.
- **Ограничения и Индекси:**  
  - `uk_material_version` (UNIQUE B-tree) върху `(material_id, version_number)`
  - `idx_material_versions_lookup` (B-tree) върху `(material_id, version_number DESC)`

---

### 2.7. Таблици `tags` и `material_tags`
Позволяват класификация и филтриране на материали чрез тагове (M:N връзка).

#### `tags`
| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Първичен ключ |
| `name` | `VARCHAR(50)` | `NOT NULL, UNIQUE` | Нормализиран таг (lowercase, trimmed) |

#### `material_tags` (Join Table)
| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `material_id` | `UUID` | `NOT NULL, REFERENCES materials(id) ON DELETE CASCADE` | Материал |
| `tag_id` | `UUID` | `NOT NULL, REFERENCES tags(id) ON DELETE CASCADE` | Таг |

- **Първичен ключ и Индекси:**  
  - `PRIMARY KEY (material_id, tag_id)`
  - `idx_material_tags_tag_id` (B-tree) върху `tag_id`

---

### 2.8. Таблица `read_marks`
Служи за отбелязване на прочетено/прегледано съдържание от студентите (US-09, UC-41). Предотвратява дубликати и гарантира бърза проверка на личния прогрес в курс.

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Първичен ключ |
| `user_id` | `UUID` | `NOT NULL, REFERENCES users(id) ON DELETE CASCADE` | Студент |
| `material_id` | `UUID` | `NOT NULL, REFERENCES materials(id) ON DELETE CASCADE` | Прочетен материал |
| `version_at_read` | `INT` | `NOT NULL DEFAULT 1` | Версия на материала при прочитане |
| `read_at` | `TIMESTAMPTZ` | `NOT NULL DEFAULT clock_timestamp()` | Дата и час на прочитане |

- **Ограничения и Индекси:**  
  - `uk_user_material_read` (UNIQUE B-tree) върху `(user_id, material_id)` — гарантира, че студент има най-много един запис за даден материал.
  - `idx_read_marks_user_id` (B-tree) върху `user_id` — мигновено зареждане на списъка с прочетени материали за текущия студент.

### 2.9. Таблица `integration_events`
Надежден outbox за webhook събития към Екип 4. `read_marks` остава източникът на видимото състояние „прочетено“; тази таблица пази събитията за повторно изпращане и дедупликация, а не прогреса на потребителя.

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY DEFAULT gen_random_uuid()` | Вътрешен ключ |
| `event_id` | `UUID` | `NOT NULL, UNIQUE` | Идентификатор за дедупликация при получателя |
| `event_type` | `VARCHAR(30)` | `NOT NULL` | `material.viewed`, `material.read`, `material.unread`, `material.uploaded` или `material.published` |
| `occurred_at` | `TIMESTAMPTZ` | `NOT NULL` | Време на настъпване на събитието; при dead-letter резубмит (UC-75) се опреснява на текущото време, за да получи събитието нов 24-часов прозорец за доставка |
| `user_alias` | `VARCHAR(255)` | `NULL` (UC-75) | Псевдоним за интеграцията; не OIDC subject, вътрешен UUID, имейл или име. `NULL` за събития за съдържание (`material.published`) – няма студент, няма псевдоним |
| `course_offering_id` | `BIGINT` | `NULL` | Външен идентификатор на предлагането |
| `material_id` | `UUID` | `NULL` | Идентификатор на материал |
| `material_version` | `INT` | `NULL` | Версия на материала при събитието |
| `payload` | `JSONB` | `NOT NULL` | Тяло на webhook събитието |
| `delivered_at` | `TIMESTAMPTZ` | `NULL` | Успешно приемане от получателя |
| `next_retry_at` | `TIMESTAMPTZ` | `NULL` | Най-ранно време за следващ опит |
| `retry_count` | `INT` | `NOT NULL DEFAULT 0, 0..3` | Брояч на опитите; ограничен до 3 от CHECK ограничение – 15-минутният повтарящ се период (UC-75) продължава, без да увеличава повече колоната (вж. `idx_integration_events_retry`) |
| `status` | `VARCHAR(20)` | `NOT NULL DEFAULT 'PENDING'` | `PENDING`, `DELIVERED` или `FAILED` |
| `last_error` | `TEXT` | `NULL` | Последна грешка при доставяне |

- **Индекси и ограничения:**
  - `uk_integration_events_event_id` (UNIQUE B-tree) върху `event_id` — не позволява дублиране.
  - `idx_integration_events_retry` (B-tree) върху `(status, next_retry_at)` — намиране на чакащи събития за изпращане.
  - Успешно доставените събития са `DELIVERED` и не се изпращат повторно. Неуспешните опитват по схема 10s/1min/5min/15min (после на всеки 15 мин) до 24 ч. от `occurred_at`, после минават в `FAILED` (dead letter) – **никога не се изтриват**, `POST /api/v1/integrations/team4-events/dead-letters/resubmit` (ADMIN) ги връща в `PENDING`.
- `user_alias` се създава извън базата чрез HMAC с отделен environment secret; тайната и реалният OIDC subject не се съхраняват в outbox payload-а.

`ASSIGNMENT` остава тип `Material`, а условието и историята му се пазят в `Material`/`MaterialVersion`. Не се добавят модели за срокове, точки, предавания, оценки или тестове; тестовете са отговорност на Екип 3.

---

### 2.10. Таблица `audit_log` (UC-122)
`audit_log` е append-only журнал за административни и сигурносни действия. Записите се добавят с отделна PostgreSQL sequence и са свързани в SHA-256 hash chain. Таблица има trigger, който забранява `UPDATE` и `DELETE`.

| Колона | Тип | Ограничения | Описание |
| --- | --- | --- | --- |
| `id` | `UUID` | `PRIMARY KEY` | Уникален идентификатор на audit запис |
| `sequence_number` | `BIGINT` | `NOT NULL, UNIQUE` | Монотонен пореден номер |
| `occurred_at` | `TIMESTAMPTZ(3)` | `NOT NULL` | UTC време с милисекундна точност |
| `actor_sub` | `VARCHAR(255)` | `NOT NULL` | OIDC subject или `SYSTEM` |
| `actor_role` | `VARCHAR(30)` | `NOT NULL` | Роля на действата страна |
| `action` | `VARCHAR(50)` | `NOT NULL` | Тип на audit събитието |
| `entity_type` | `VARCHAR(50)` | `NOT NULL` | Тип на обекта |
| `entity_id` | `VARCHAR(255)` | `NOT NULL` | Идентификатор на обекта |
| `details` | `TEXT` | `NULL` | Канонично JSON представяне на допълнителните данни |
| `file_hash` | `VARCHAR(64)` | `NULL` | SHA-256 хеш на качен/редактиран файл |
| `previous_hash` | `VARCHAR(64)` | `NOT NULL` | Предишен `entry_hash` |
| `entry_hash` | `VARCHAR(64)` | `NOT NULL, UNIQUE` | SHA-256 хеш на каноничния payload |

Записите се създавят за качване на версия, публикуване или скриване, смяна на видимост, промяна на роля/права, добавяне или премахване на `read_mark` и изтриване на course/module/lesson. Четенето е достъпно само за `INSPECTOR` и `ADMIN` през `GET /api/v1/audit-log`; верификацията е достъпна през `GET /api/v1/audit-log/verify`.

---

## 3. Оптимизация за пикови натоварвания и търсене (UC-31, UC-42)

В началото на всяка лекция (08:15 ч.) хиляди студенти правят паралелни заявки за отваряне на курса и търсене на материали. Тъй като инфраструктурата работи на безплатни облачни инстанции, базата данни е конфигурирана за максимална ефективност без тежки изчисления при четене:

### 3.1. Разширение `pg_trgm` за Fuzzy търсене на кирилица
За да изпълни изискването от UC-31 (търсене на кирилица с толеранс към 1 сбъркана буква и p95 отговор < 500 ms), в схемата се активира разширението:
```sql
CREATE EXTENSION IF NOT EXISTS pg_trgm;
```

### 3.2. GIN Trigram индекси
Пълнотекстовото търсене през `LIKE '%...%'` или regex предизвиква пълно сканиране на таблицата (Full Table Scan). За избягването му се създават GIN Trigram индекси:
```sql
-- Търсене в материали по заглавие и описание:
CREATE INDEX idx_materials_title_trgm ON materials USING gin (title gin_trgm_ops);
CREATE INDEX idx_materials_description_trgm ON materials USING gin (description gin_trgm_ops);

-- Търсене в курсове по заглавие и дисциплина:
CREATE INDEX idx_courses_title_trgm ON courses USING gin (title gin_trgm_ops);
CREATE INDEX idx_courses_discipline_trgm ON courses USING gin (discipline gin_trgm_ops);

-- Търсене по тагове:
CREATE INDEX idx_tags_name_trgm ON tags USING gin (name gin_trgm_ops);
```

### 3.3. Индекси за покриване на пиковите операции
1. **Каталог и зареждане на курс (`GET /courses/{id}`):**  
   Заявката събира структурата `course -> modules -> lessons -> materials`. Всички външни ключове имат директни B-tree индекси с подреждане (`order_index ASC`), което елиминира `filesort` операциите в PostgreSQL.
2. **Проверка на личния прогрес (`GET /courses/{id}/progress`):**  
   Индексът `uk_user_material_read` върху `(user_id, material_id)` и индексът `idx_read_marks_user_id` гарантират, че заявката филтрира материалите само с индексиран `Index Scan` / `Bitmap Index Scan`.
3. **Филтриране на скрити материали за студенти:**  
   Композитният индекс `idx_materials_lesson_hidden (lesson_id, is_hidden)` гарантира бързо филтриране без преглеждане на скрити чернови.

### 3.4. Ограничаване на блокировките (Lock Contention)
- При запис на отметка за прочетено (`PUT /materials/{id}/read`) се използва идемпотентна операция:
  `INSERT INTO read_marks ... ON CONFLICT (user_id, material_id) DO UPDATE SET read_at = EXCLUDED.read_at, version_at_read = EXCLUDED.version_at_read;`
  Това предпазва връзките към базата данни от изключения и транзакционни откази при дублирани кликове от потребителите.
