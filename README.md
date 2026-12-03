# NoSqlLab2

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

Скрипт JanusGraph проверяет три узла и `RF=3`, подставляет их адреса во внутренней сети Docker и собирает Java-расширение с помощью Maven Wrapper. Расширение применяет схему при запуске контейнера и регистрирует traversal source `g`. Gremlin Server доступен локально на `ws://127.0.0.1:8182/gremlin`. Для текстовых Gremlin-запросов указывай `language: gremlin-lang`. JanusGraph использует `NetworkTopologyStrategy` и `QUORUM` для чтения и записи. Для трёх реплик это два ответа, поэтому один отказ реплики оставляет кворум. Уровень согласованности задаётся [в настройках JanusGraph](docker/janusgraph/janusgraph.properties).

Для включения сверки запусти Spring с аргументом `--graph.projection.enabled=true`. По умолчанию графовое расширение выключено, поэтому обычный запуск Spring возможен с прежними хранилищами. Базовый адрес Gremlin Server задаётся через `graph.projection.endpoint`, а путь к файлу политики — через `graph.projection.policy`. Spring отправляет снимок на внутренний HTTP-маршрут `/reconcile`. Java-расширение выполняет сверку в одной транзакции JanusGraph.

После входа с ролью `ADMIN` вызови сверку из консоли браузера на странице приложения:

```javascript
await fetch('/api/admin/graph/reconcile?dryRun=true', { method: 'POST' }).then(r => r.json())
```

В ответе для вершин и рёбер есть счётчики `added`, `updated`, `removed` и `unchanged`. Чтобы применить изменения, передай `dryRun=false`. Сверка загружает полный снимок нужных полей Firestore и валидирует политику перед записью. Она управляет только элементами с меткой проекции `access-control-v1`. При повторном запуске с теми же исходными данными счётчики изменений будут нулевыми. При изменении роли или удалении пользователя следующая сверка исправит связи.
