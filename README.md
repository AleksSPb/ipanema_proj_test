# Ipanema Booking MVP

Прототип сервиса аренды залов. Backend на Spring Boot и PostgreSQL, frontend на React и Vite. API-контракт находится в [`api/openapi.yaml`](api/openapi.yaml).

## Требования

- Java 25 и Maven 3.6+
- Docker Desktop с Compose
- Node.js 20 или новее и npm

## Локальный запуск

1. В корне проекта запустите PostgreSQL:

   ```sh
   docker compose up -d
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

## Demo webhook

Для локальной имитации CRM запустите backend с профилем `demo`:

```sh
SPRING_PROFILES_ACTIVE=demo mvn spring-boot:run
```

Задайте webhook компании через `PUT /api/v1/businesses/{bid}/webhook`, например URL `http://localhost:8080/mock-crm/events` и секрет не короче 16 символов. При создании, переносе и отмене записи событие попадёт в outbox и будет отправлено с `X-Timestamp` и `X-Signature`.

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
| `SPRING_PROFILES_ACTIVE` | Активный профиль, `demo` включает mock CRM | не задан |

Секреты в production нужно передавать через защищённое хранилище конфигурации, а не хранить в YAML.
