# NoSqlLab2

## Уведомления о заявках

`POST /api/lead` увеличивает счётчик Riak и сохраняет событие `CREATED` в ScyllaDB. Затем приложение отправляет уведомление в открытые WebSocket-сессии пользователя. При сбое сохранения уведомления API всё равно возвращает номер, уже выданный Riak.

Подключение к `/ws/notifications` использует действующую HTTP-сессию (`JSESSIONID`) и origin приложения. Пример сообщения от сервера:

```json
{"type":"NOTIFICATION","notificationId":"6b7b037d-d7a2-4b61-9923-3abd8159badf","attemptId":"4731a6ae-1a69-4cad-ade5-cd1e6dfe21e8","message":"Заявка №42 принята"}
```

Клиент обрабатывает сообщение, затем отправляет подтверждение:

```json
{"type":"ACK","attemptId":"4731a6ae-1a69-4cad-ade5-cd1e6dfe21e8"}
```

Сервер отвечает `ACKNOWLEDGED` после записи `DELIVERED` в ScyllaDB. `ACK_RETRY` означает, что клиент может повторить подтверждение с тем же идентификатором. `INVALID_ACK` означает, что подтверждение в таком виде принять нельзя.

- При отсутствии активной сессии или ошибке отправки сохраняется `FAILED` с причиной.
- Если ACK не пришёл за `notifications.websocket.ack-timeout` (по умолчанию 10 секунд), сохраняется `UNCONFIRMED`. При позднем ACK история дополнится событием `DELIVERED`.
- Ожидающие подтверждения живут в памяти одного экземпляра приложения ещё 10 минут после таймаута. При перезапуске эти попытки больше не принимают ACK. Уже сохранённые события доступны через REST.

### История пользователя

```http
GET /api/notifications?from=2026-10-31T00:00:00Z&to=2026-11-02T00:00:00Z&sort=DESC&size=20
```

Получатель определяется по сессии. Период включает `from` и исключает `to`. Поддерживаются `ASC` и `DESC` по времени события и размер страницы от 1 до 100. Если ответ содержит `nextCursor`, передайте его как `cursor` с теми же параметрами. Курсор привязан к текущей сессии. Страница может содержать меньше запрошенного числа событий при переходе между месяцами, поэтому ориентируйтесь на `nextCursor`.

### Попытки доставки уведомления

```http
GET /api/notifications/6b7b037d-d7a2-4b61-9923-3abd8159badf/attempts?month=2026-11&size=20
```

Запрос читает `attempts_by_notification_month` по идентификатору уведомления и месяцу UTC. Результаты доступны получателю. Для чужого уведомления и для месяца без попыток API возвращает `404`.

### Результаты доставки по каналу и статусу

```http
GET /api/admin/notifications/deliveries?channel=WEBSOCKET&status=UNCONFIRMED&month=2026-11&size=20
```

Маршрут доступен администратору. Он читает `deliveries_by_channel_status_month` по каналу, статусу и месяцу UTC. Оба запроса за месяц возвращают события от новых к старым. Для продолжения передайте `nextCursor` в параметре `cursor` с теми же фильтрами и размером страницы.

## Графовая проекция доступа

JanusGraph 1.1.0 использует три узла ScyllaDB из третьей лабораторной. Граф хранится в keyspace `access_graph`. Пользователи и их роли читаются из коллекции Firestore `users`. Иерархия ролей, разрешения и ресурсы описаны в [access-policy.json](src/main/resources/graph/access-policy.json). Эта политика охватывает маршруты истории уведомлений, заявок, списка пользователей и просмотра результатов доставки. Доступ к существующим маршрутам приложения проверяет Spring Security.

| Вершина | Стабильный `externalId` | Свойства |
|---|---|---|
| `User` | `User:<ID документа Firestore>` | `sourceId`, `displayName` |
| `Role` | Например, `Role:ADMIN` | `displayName` |
| `Permission` | Например, `Permission:create-lead` | `action` (HTTP-метод) |
| `Resource` | Например, `Resource:leads` | `path` (маршрут) |

| Ребро | Направление | Значение |
|---|---|---|
| `HAS_ROLE` | User → Role | Роль пользователя из Firestore |
| `INHERITS` | Role → Role | Роль слева наследует права роли справа |
| `GRANTS` | Role → Permission | Право, выданное роли |
| `APPLIES_TO` | Permission → Resource | Ресурс, на который действует право |

Тип ребра и внешние ID его концов определяют его стабильный `externalId`. У вершин и рёбер есть `origin` с источником и `projection` с областью сверки. У пользователя проецируются только ID, имя и роль. Уникальный composite index `byExternalId` позволяет находить стартовую вершину по внешнему ID. Пример наследования выглядит как `Role:ADMIN → Role:TEACHER → Role:AUTHENTICATED`.

### Запуск и сверка

Из корня проекта в PowerShell:

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\docker\start-scylla.ps1 -RaiseAioLimit
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\docker\start-janusgraph.ps1
```

Скрипт JanusGraph проверяет три узла и `RF=3`, подставляет их адреса во внутренней сети Docker и применяет схему. Gremlin Server доступен локально на `ws://127.0.0.1:8182/gremlin`, имя traversal source — `g`. JanusGraph использует `NetworkTopologyStrategy` и `QUORUM` для чтения и записи. Для трёх реплик это два ответа, поэтому один отказ реплики оставляет кворум. Уровень согласованности задаётся [в настройках JanusGraph](docker/janusgraph/janusgraph.properties).

Для включения сверки запусти Spring с аргументом `--graph.projection.enabled=true`. По умолчанию графовое расширение выключено, поэтому обычный запуск Spring возможен с прежними хранилищами. Адрес Gremlin Server задаётся через `graph.projection.endpoint`, а путь к файлу политики — через `graph.projection.policy`.

После входа с ролью `ADMIN` вызови сверку из консоли браузера на странице приложения:

```javascript
await fetch('/api/admin/graph/reconcile?dryRun=true', { method: 'POST' }).then(r => r.json())
```

В ответе для вершин и рёбер есть счётчики `added`, `updated`, `removed` и `unchanged`. Чтобы применить изменения, передай `dryRun=false`. Сверка загружает полный снимок нужных полей Firestore и валидирует политику перед записью. Она управляет только элементами с меткой проекции `access-control-v1`. При повторном запуске с теми же исходными данными счётчики изменений будут нулевыми. При изменении роли или удалении пользователя следующая сверка исправит связи.
