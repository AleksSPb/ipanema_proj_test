# Ipanema Booking MVP

Прототип сервиса аренды залов. Backend на Spring Boot и PostgreSQL, frontend на React и Vite. API-контракт находится в [`api/openapi.yaml`](api/openapi.yaml).

## Требования

- Для запуска через Docker: Docker Desktop с Compose (больше ничего не нужно).
- Для локальной разработки с hot reload: Java 25, Maven 3.6+, Node.js 20+ и npm.

## Быстрый запуск (только Docker)

Из корня проекта:

```sh
docker compose up -d --build
```

Поднимутся PostgreSQL, backend (jar собирается внутри образа из исходников) и frontend (собирается из `frontend/` и отдаётся через nginx). Откройте [http://localhost:8081](http://localhost:8081). На первом запуске Docker скачает базовые образы и зависимости Maven/npm — это займёт несколько минут.

Логи backend доступны на хосте в `logs/booking.log` (консоль + файл с ротацией 10 МБ / 7 дней / 100 МБ):

```sh
tail -f logs/booking.log
# или консольные логи контейнера:
docker compose logs -f backend
```

## Локальный запуск (без Docker для backend и frontend)

Если нужна разработка с перезапуском без пересборки образов, сначала остановите контейнеры `backend` и `frontend` (`docker compose stop backend frontend`), чтобы освободить порты 8080 и 8081.

1. В корне проекта запустите только PostgreSQL:

   ```sh
   docker compose up -d postgres
   ```

2. Запустите backend в отдельном терминале:

   ```sh
   cd backend
   mvn spring-boot:run
   ```

   На первом запуске Liquibase создаст схему. По умолчанию тестовый код входа — `0000`. Для локальной проверки можно переопределить настройки:

   ```sh
   APP_AUTH_TEST_MODE=true APP_AUTH_TEST_CODE=0000 \
   APP_JWT_SECRET='set-a-local-secret-with-at-least-32-characters' \
   mvn spring-boot:run
   ```

3. Установите frontend зависимости и запустите Vite:

   ```sh
   cd frontend
   npm install
   npm run dev
   ```

4. Откройте [http://localhost:5173](http://localhost:5173). В браузере запросы `/api` проксируются на backend `localhost:8080`.

## Демонстрационный сценарий

1. Войдите по телефону в международном формате, например `+79990000001`, и коду `0000`.
2. Создайте бизнес, указав уникальный латинский slug и часовой пояс.
3. Создайте зал. Для MVP бронирование идёт часовыми слотами.
4. В настройках зала включите часы в недельной сетке. Круглосуточный день — все 24 ячейки. Можно включить несколько раздельных интервалов.
5. В «Тарифах» задайте цену за час. Правило можно задать для всех дней или одного дня и промежутка времени.
6. Откройте публичную ссылку `/b/{slug}`, выберите зал, дату и время. В форме можно указать длительность до 72 часов; сервер проверяет расписание и цену для каждого часа.
7. В «Мои брони» клиент видит записи во всех компаниях и может отменять активные.

Публичная запись доступна после входа клиента по тестовому коду. Внешняя отправка SMS отсутствует.

## Проверки

Из `backend/`:

```sh
mvn verify
```

Команда запускает unit-тесты, PostgreSQL integration-тесты через Testcontainers и Checkstyle. Docker Desktop должен быть запущен. В тестах проверяются тарифы, правила времени, переход через полночь, двухсуточная бронь, параллельные запросы, отмена, tenant isolation, подпись webhook и идемпотентность.

Из `frontend/`:

```sh
npm run build
```

## Demo webhook и логирование

Профиль `demo` включён **по умолчанию** и автоматически подключает для каждой компании (новой и уже существующей при старте) локальный webhook `http://localhost:8080/mock-crm/events` с демо-секретом из `application-demo.yml`. При создании, переносе и отмене брони событие попадает в outbox и отправляется приёмнику с `X-Timestamp` и `X-Signature`; приёмник проверяет подпись и логирует полученное событие.

Все события (создание/перенос/отмена брони, постановка в outbox, отправка и приём вебхуков) пишутся в `logs/booking.log` и в консоль backend. Пример строк:

```text
booking.created business=... booking=... room=... 2026-12-31T14:00Z..2026-12-31T15:00Z price=1000.00
outbox.enqueued business=... type=booking.created booking=...
webhook.sent event=... business=... type=booking.created url=http://localhost:8080/mock-crm/events
mock-crm.received outgoing event: {"eventId":...}
```

Чтобы отключить демо-режим, задайте другой профиль, например `SPRING_PROFILES_ACTIVE=prod` (тогда webhook настраивается вручную через `PUT /api/v1/businesses/{bid}/webhook`, а секрет нужно задать через переменные окружения). Настройки демо-вебхука можно переопределить через `APP_DEMO_WEBHOOK_URL` и `APP_DEMO_WEBHOOK_SECRET`.

Для входящего события используйте `POST /mock-crm/send/{bid}` в demo-профиле. Приёмник сам рассчитает подпись и передаст событие во входящий API:

```json
{
  "eventId": "demo-event-1",
  "type": "booking.status_changed",
  "bookingId": "00000000-0000-0000-0000-000000000000",
  "status": "COMPLETED"
}
```

## Переменные окружения

| Переменная | Назначение | Локальное значение по умолчанию |
|---|---|---|
| `APP_AUTH_TEST_MODE` | Включить тестовый вход по коду | `true` |
| `APP_AUTH_TEST_CODE` | Код подтверждения | `0000` |
| `APP_JWT_SECRET` | Секрет подписи JWT, минимум 32 байта | dev-секрет в `application.yml` |
| `APP_JWT_TTL` | Срок жизни токена, ISO-8601 Duration | `PT12H` |
| `SPRING_PROFILES_ACTIVE` | Активный профиль, `demo` включает mock CRM и авто-вебхук | `demo` |
| `APP_DEMO_WEBHOOK_URL` | URL локального приёмника в demo-профиле | `http://localhost:8080/mock-crm/events` |
| `APP_DEMO_WEBHOOK_SECRET` | Секрет подписи демо-вебхука | `demo-webhook-secret-change-me` |

Секреты в production нужно передавать через защищённое хранилище конфигурации, а не хранить в YAML.
