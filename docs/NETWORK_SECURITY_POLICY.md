# Политика за мрежна защита, Rate Limiting, CORS и Security Headers

Този документ описва правилата и конфигурациите за защита на мрежово ниво, ограничаване на заявките (Rate Limiting), CORS политики и сигурни HTTP хедъри за UniCloud.

---

## 1. Rate Limiting (Ограничаване на заявките)
За да се предотврати злоупотреба с критични ресурси (DDoS, brute-force на login, изтощаване на търсачката или upload), се прилага rate limiting на ниво Nginx / Cloudflare:
* **Login Endpoint (`/api/auth/login`):** Ограничение до максимум 5 заявки в минута от един IP адрес (предпазва от брутално отгатване на пароли).
* **Upload Endpoint (`/api/materials/upload`):** Ограничение до 10 заявки на минута за качване на файлове.
* **Търсене и общи заявки:** Ограничение до 60-100 заявки в минута.
* **Критерий за приемане:** При прекомерни заявки, надвишаващи лимита, сървърът автоматично отговаря със статус **429 Too Many Requests**.

---

## 2. CORS Политика (Cross-Origin Resource Sharing)
* CORS е строго ограничен само до официалните и известни Frontend домейни на UniCloud (напр. нашия публичен уеб домейн).
* **Забрана:** Никога не се използва wildcard (`Access-Control-Allow-Origin: *`) едновременно с позволени credentials (`Access-Control-Allow-Credentials: true`), за да се предотвратят CSRF уязвимости и кражба на сесии.

---

## 3. Сигурни HTTP хедъри (Security Headers)
Nginx и Cloudflare конфигурацията задължително включва следните хедъри за защита на браузъра:
* `X-Content-Type-Options: nosniff` (забранява на браузъра да „погађа“ MIME типот).
* `X-Frame-Options: DENY` или `SAMEORIGIN` (предотвратява Clickjacking атаки).
* `X-XSS-Protection: 1; mode=block` (допълнителна XSS защита).
* `Strict-Transport-Security (HSTS): max-age=31536000; includeSubDomains` (налага използването на HTTPS).
* `Content-Security-Policy (CSP): default-src 'self'` (ограничава откъде могат да се зареждат скриптове и ресурси).
---

## 4. Партньорски тайни и подписи (UC-63)
- **Само в secrets:** Всички тайни, споделени ключове и служебни токени се съхраняват единствено в secrets / променливи на средата (GitHub Actions secrets или конфигурация на средата) и никога не се записват в Git хранилището, код, документация или общи чатове. Автоматичното сканиране с Gitleaks в .github/workflows/security-ci.yml проверява за изтекли тайни.
- **Екип 4 (HMAC подпис и обмен на тайна):** Обменът на HMAC тайната (поне 32 случайни байта, напр. чрез openssl rand -hex 32) се извършва по защитен канал (лично или с еднократна връзка). Webhook заявките към Екип 4 носят хедърите X-UniCloud-Event-Id, X-UniCloud-Timestamp и X-UniCloud-Signature (sha256= + hex HMAC-SHA256 върху <timestamp>.<сурово тяло>), като при ротация на тайната за кратко се приемат старата и новата.
- **Екип 3 (служебен токен):** Достъпът на Екип 3 използва токен за услуга с роля SERVICE и е ограничен само до договорените интеграционни маршрути за задания (GET /api/v1/integrations/assignments) и файловете на условия (ASSIGNMENT и скритите тестови материали ASSIGNMENT_TESTS по API_CONTRACTS.md).
