# Мониторинг (UC-24): Prometheus + Grafana

Мониторингът следи трите backend инстанции (`backend1`, `backend2`, `backend3`) чрез метриките от `/actuator/prometheus` (UC-42).

## Архитектура

```
backend1:8080 ─┐
backend2:8080 ─┼─►  Prometheus (:9090)  ─►  Grafana (:3001)
backend3:8080 ─┘
```

- Prometheus скрейпва **директно** всеки backend по вътрешната Docker мрежа на всеки 15 s. Не минава през Nginx, за да има отделен етикет `instance` за всяка инстанция.
- Данните се пазят 30 дни (`--storage.tsdb.retention.time=30d`), колкото е прозорецът на error budget.
- Prometheus и Grafana слушат само на `127.0.0.1` на хоста и не са публично достъпни.

## Файлове

| Файл | Предназначение |
|---|---|
| `docker-compose.monitoring.yml` | Prometheus + Grafana; добавя и настройка за хистограми към backend-ите |
| `monitoring/prometheus.yml` | scrape конфигурация |
| `monitoring/grafana/provisioning/` | автоматично свързване на Prometheus като datasource и зареждане на таблото |
| `monitoring/grafana/dashboards/unicloud.json` | таблото „UniCloud - Service Overview“ |

## Стартиране

1. Добавете в `.env`: `GRAFANA_ADMIN_PASSWORD=<силна парола>`
2. Стартирайте заедно с основния compose файл:

```bash
docker compose -f docker-compose.yml -f docker-compose.monitoring.yml up -d
```

3. Проверка: `docker compose ps` трябва да показва `prometheus` и `grafana` като Up.

## Достъп

Портовете са вързани към `127.0.0.1`, затова на VM-а се ползва SSH тунел:

```bash
ssh -L 3001:localhost:3001 -L 9090:localhost:9090 ubuntu@<IP_НА_VM>
```

- Grafana: http://localhost:3001 (потребител `admin`, паролата от `.env`)
- Prometheus: http://localhost:9090 (Status → Targets: трите backend-а трябва да са **UP**)

Локално (без VM) адресите са същите, без тунел.

## Табло: какво показва всеки панел

Всички панели изключват заявките към `/actuator/*` (health проверките на Docker и Nginx), за да не изкривяват статистиката.

| Панел | Какво значи | Метрика |
|---|---|---|
| **Availability** | Дял на заявките без грешка 5xx за избрания период. Цел: 99,5 % | `http_server_requests_seconds_count` |
| **Remaining error budget** | Колко от бюджета за грешки е останал през последните 30 дни | `http_server_requests_seconds_count` |
| **Backend instances** | Дали Prometheus успява да скрейпва всяка инстанция (UP/DOWN) | `up{job="backend"}` |
| **p95 latency** | Време за отговор, под което се вмества 95 % от заявките | `http_server_requests_seconds_bucket` |
| **Errors** | Брой грешки 5xx в секунда | `http_server_requests_seconds_count` |
| **Request distribution** | Заявки в секунда за всяка инстанция; показва как Nginx разпределя натоварването | `http_server_requests_seconds_count` |

## SLO и error budget

- **SLI (availability):** `заявки без 5xx / всички заявки`
- **SLO:** 99,5 % на 30 дни
- **Error budget:** `1 - 0,995 = 0,5 %` от заявките могат да завършат с грешка 5xx

Оставащ бюджет:

```
remaining = 1 - ( (5xx заявки за 30 дни / всички заявки за 30 дни) / 0,005 )
```

| Стойност | Значение |
|---|---|
| 100 % | няма грешки за 30 дни |
| 50 % | изразходвана е половината от бюджета |
| 0 % | бюджетът е изчерпан |
| < 0 % | SLO е нарушено |

Пример: при 100 000 заявки са допустими 500 с грешка. Ако са станали 125, оставащият бюджет е `1 - 125/500 = 75 %`.

Ориентир за латентност (p95): под 500 ms. Стойността е предложение и може да се промени по уговорка с екипа.

## Забележки

- **Хистограми:** p95 изисква хистограмни bucket-и. Те се включват от `docker-compose.monitoring.yml` чрез `JAVA_TOOL_OPTIONS`, без промяна в кода на backend-а. Проверка:
  `docker compose exec backend1 curl -s localhost:8080/actuator/prometheus | grep _bucket | head`
- **Празни панели:** Availability и p95 показват „No data“, докато няма трафик към приложението (различен от `/actuator/*`).
- **Nginx маршрут `/actuator/prometheus`:** Prometheus не го ползва. Ако е публичен, метриките са видими от интернет и се препоръчва да се ограничи с `allow`/`deny`.
- **Нов backend:** добавете го в `targets` в `monitoring/prometheus.yml` и презаредете Prometheus (`docker compose restart prometheus`).