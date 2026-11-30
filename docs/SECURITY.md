# Модел на заплахите и сигурност на UniCloud (Threat Model)

Този документ описва основните активи, входните точки и модела на заплахите по STRIDE методологията за проекта UniCloud, съобразено с използването на REST API с JSON.

---

## 1. Основни активи (Assets)
Системата защитава следните критични ресурси:
* **Потребителски акаунти и автентикация:** Данни за вход на студенти, преподаватели и администратори.
* **Учебни материали:** Качени файлове (PDF, презентации, видео линкове) и техните версии.
* **Потребителски статуси (Отметки):** Данни за това кой студент кои материали е маркирал като „прочетени“.
* **REST API endpoints:** Крайни точки за комуникация с JSON данни между Frontend-а и Backend-а.

---

## 2. Входни точки (Entry Points)
* **Автентикация / Login API:** Точка за вход на потребителите.
* **Интерфейс за качване на файлове (Upload API):** Използва се за добавяне на учебни материали.
* **Каталог и търсачка:** REST заявки за филтриране и преглед на курсове.
* **Административни функции:** Управление на правата и ролите в системата.

---

## 3. Модел на заплахите по STRIDE

| Категория по STRIDE | Описание на заплахата в контекста на UniCloud | Предвидена мярка за защита |
| :--- | :--- | :--- |
| **Spoofing** (Лъжене на самоличността) | Злоумишленик фалшифицира JSON Web Token (JWT) или се представя за друг потребител. | Използване на сигурна автентикация и валидация на токените на сървъра. |
| **Tampering** (Неоторизирана промяна на данни) | Студент се опитва да промени JSON заявка към API-то, за да редактира чужд материал. | Server-side проверка на правата (предотвратяване на IDOR/BOLA). |
| **Repudiation** (Опити за отричане на действия) | Потребител извършва чувствителна операция (напр. триење на материал), а после отрича. | Поддържане на сигурни системни логове на Backend ниво. |
| **Information Disclosure** (Изтичане на информация) | Студент получава достъп до скрити преподавателски материали през незащитени API маршрути. | Строга ролева система и забрана студент да управлява чужди ресурси. |
| **Denial of Service** (Укравяне на услугата) | Изпращане на огромни JSON заявки или прекалено големи файлове за качване. | Ограничаване на размера на файловете и rate limiting на критичните endpoints. |
| **Elevation of Privilege** (Повишаване на привилегиите) | Студент сменя ролята си в интерфейса, за да получи административни права. | Забрана да се разчита на frontend скриване; сървърът задължително проверява правата. |

---

## 4. Заключение
Този модел гарантира изпълнението на изискванията за сигурност на MVP версията на UniCloud.
---

## 5. Threat Model za nove komponente i Rate Limiting (UC-64)
Dopuna modela pretnji (STRIDE) za **bucket**, **CDN**, **funkciju** i **integracije** (uz napomenu o usaglasavanju detalja sa **UC-58**):

- **Bucket (objektno skladistenje):** zastita pristupa privatnim objektima i ASSIGNMENT / ASSIGNMENT_TESTS fajlovima, kratkorocni potpisani URL-ovi, kontrola velicine i tipa fajla, enkripcija i audit logovi (Spoofing, Tampering, Information Disclosure, Denial of Service i Elevation of Privilege).
- **CDN (kesiranje i isporuka):** Cache-Control pravila da osetljivi ili autentifikovani sadrzaji ne procure u deljeni kes, zastita od cache poisoning-a i Denial of Service ka origin serveru.
- **Funkcija (serverless / edge / pozadinska obrada):** stroga provera identiteta i rola, validacija ulaza, tajne iskljucivo u secrets (bez curenja u logove) i ogranicenja trajanja i resursa protiv DoS.
- **Integracije (Tim 3, Tim 4 i eksterni servisi):** HMAC-SHA256 potpis (X-UniCloud-Event-Id, X-UniCloud-Timestamp, X-UniCloud-Signature nad <timestamp>.<raw body>), vremenski prozor i SERVICE token ogranicen na ugovorene rute (GET /api/v1/integrations/assignments i fajlove zadataka).
- **Rate limiting (HTTP 429):** na osnovu Nginx postavke iz Sedmice 1 (nginx/nginx.conf, nginx/nginx.prod.conf - trenutno bez aktivnog limit_req ili 429), prekomerni zahtevi se ogranicavaju uz povratni kod **429 (Too Many Requests)**, a tacne vrednosti limita i nove rute se dopunjuju po zavrsetku **UC-58**.
