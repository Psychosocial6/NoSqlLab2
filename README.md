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

Для Java-обходов адрес WebSocket задаётся отдельно: `graph.projection.traversal-endpoint` (по умолчанию `ws://127.0.0.1:8182/gremlin`), имя traversal source — `graph.projection.traversal-source` (по умолчанию `g`). `graph.projection.endpoint` остаётся HTTP-адресом сверки. Если сервер расположен на другом хосте или порту, настрой оба адреса.

После входа с ролью `ADMIN` вызови сверку из консоли браузера на странице приложения:

```javascript
await fetch('/api/admin/graph/reconcile?dryRun=true', { method: 'POST' }).then(r => r.json())
```

В ответе для вершин и рёбер есть счётчики `added`, `updated`, `removed` и `unchanged`. Чтобы применить изменения, передай `dryRun=false`. Сверка загружает полный снимок нужных полей Firestore и валидирует политику перед записью. Она управляет только элементами с меткой проекции `access-control-v1`. При повторном запуске с теми же исходными данными счётчики изменений будут нулевыми. При изменении роли или удалении пользователя следующая сверка исправит связи.

### Обходы Gremlin и GraphComputer (пункт 5)

API ниже включается тем же `--graph.projection.enabled=true` и доступно только `ADMIN`. Сначала выполни сверку с `dryRun=false`. Примеры для консоли браузера после входа:

```javascript
await fetch('/api/admin/graph/neighbors?externalId=Role%3AADMIN&depth=2&direction=OUT').then(r => r.json())
await fetch('/api/admin/graph/neighbors?externalId=Role%3ATEACHER&depth=2&direction=BOTH&profile=true').then(r => r.json())
await fetch('/api/admin/graph/permissions?userId=' + encodeURIComponent('FIRESTORE_USER_ID')).then(r => r.json())
await fetch('/api/admin/graph/components').then(r => r.json())
```

Обходы и алгоритм реализованы на Java в [GraphQueryService.java](src/main/java/com/example/nosqllab2/graph/query/GraphQueryService.java). [GraphQueryConfiguration.java](src/main/java/com/example/nosqllab2/graph/query/GraphQueryConfiguration.java) создаёт соединение через `gremlin-driver` 3.7.3 и `DriverRemoteConnection`. Java DSL формирует байткод Gremlin, который отправляется по WebSocket с сериализацией GraphBinary. Соединения закрываются при остановке Spring. Схему и traversal source `g` создаёт Java-класс `AccessGraphManager`, сверку выполняет `ProjectionReconciler` через HTTP-маршрут `/reconcile`. Groovy-скрипты в проекте больше не используются.

`neighbors` принимает `depth=1|2` (по умолчанию 2), `direction=OUT|IN|BOTH` (по умолчанию OUT). Возвращает уникальных соседей в пределах заданной глубины; `depth` у каждого соседа — минимальное число переходов. Начальная вершина в результат не включается. Отсутствующая в проекции вершина даёт HTTP 404, неверные параметры — HTTP 400. Java-обход использует `repeat(...).emit().times(depth)` и `simplePath()`. Фильтры на вершинах и рёбрах удерживают обход внутри `access-control-v1`.

`permissions` идёт по `HAS_ROLE`, включает исходную роль через `emit()`, проходит всю цепочку `INHERITS`, затем `GRANTS` и `APPLIES_TO`. Права удаляются из дублей, циклы не зацикливают обход. Это запрос графовой проекции; проверка доступа к CRUD остаётся в Spring Security.

`components` одним удалённым обходом читает вершины и рёбра проекции из JanusGraph; Gremlin Server завершает транзакцию запроса. В Java-приложении данные копируются во временный TinkerGraph и выполняется:

```java
snapshot.traversal().withComputer(TinkerGraphComputer.class).V()
    .connectedComponent().with(ConnectedComponent.propertyName, "component")
    .project("externalId", "component").by("externalId").by("component").toList();
```

Компоненты вычисляет стандартная `ConnectedComponentVertexProgram` TinkerPop через **TinkerGraphComputer**. Для направленного графа вычисляется слабая связность: направление рёбер не разделяет компоненту. `componentId` — минимальный лексикографически внешний ID среди её участников. Результат стабилен при одинаковом составе графа. В JanusGraph вычисленные свойства не записываются. Вычисление выполняется в JVM Spring-приложения; TinkerGraph подключён как обычная Maven-зависимость. По сети передаются строки, числовые значения и коллекции свойств, без внутренних ID JanusGraph.

Это локальное вычисление на снимке в памяти Java-приложения; размер проекции ограничен памятью приложения и сервера при выгрузке, а также размером сообщения GraphBinary (4 МиБ в настройках драйвера). Это не распределённый Spark job и не чтение ScyllaDB через Hadoop InputFormat. Для графа, не помещающегося в память, нужен отдельный HadoopGraph/SparkGraphComputer. JanusGraph/ScyllaDB остаётся постоянным хранилищем графа. Подходы описаны в документации [TinkerPop connectedComponent](https://tinkerpop.apache.org/docs/3.7.3/reference/#connectedcomponent-step), [Java-драйвера JanusGraph](https://docs.janusgraph.org/v1.1/basics/connecting/java/) и [JanusGraph Hadoop/Spark](https://docs.janusgraph.org/v1.1/advanced-topics/hadoop/).

В ответе `components` есть `vertexCount`, `edgeCount`, список компонент, `snapshotMs`, `computeMs`, `elapsedMs`. Счётчики обозначают число уникальных входных элементов снимка, а не суммарное число посещений по всем итерациям VertexProgram. Времена измеряются в JVM приложения в миллисекундах; `snapshotMs` включает сетевой запрос и построение снимка, `computeMs` — GraphComputer, `elapsedMs` — также подготовку результата. `elapsedMs` у соседей и прав тоже включает обращения к Gremlin Server.

При `profile=true` API соседей выполняет дополнительный вызов `profile()` того же Gremlin-обхода и возвращает текст метрик. В нём можно исследовать стартовый поиск через composite index `byExternalId` и последующие переходы. Профилирование добавляет накладные расходы, поэтому для нагрузочных замеров его следует отключать. Полученный профиль необходимо сохранить после запуска на реальном JanusGraph.

### Как провести эксперимент пункта 8

JMeter подходит для повторяемых HTTP-запросов и HTML-отчёта, но запросы должны выполнять именно **глубокий обход разреженного графа**. Текущий `neighbors` специально ограничен глубиной 1–2, а `components` выполняет другой алгоритм; их нагрузочное тестирование само по себе пункт 8 не закрывает. Глубокий экспериментальный обход и генератор его набора данных пока не реализованы.

Для эксперимента подготовь воспроизводимый набор данных: например, цепочки наследования ролей с небольшим ветвлением, размеры 1 000 / 5 000 / 10 000 вершин и глубины 10 / 50 / 100. Это пример параметров, а не предписанные заданием значения. Зафиксируй seed, фактические `V`, `E` и среднюю исходящую степень `E/V`; у разреженного графа число рёбер растёт примерно линейно с числом вершин. Используй отдельную экспериментальную проекцию/keyspace, чтобы сверка рабочей проекции не удаляла тестовые данные.

Далее нужен отдельный Gremlin-обход с настраиваемой глубиной и защитой от циклов. За один и тот же замер он должен возвращать/логировать `runId`, начальную вершину, направление, глубину, время на сервере, количество обработанных вершин и рёбер. Заранее определи смысл счётчиков: уникальные посещённые вершины/рёбра и, при необходимости, общее число посещений с повторами. Размер всего графа, число строк в ответе и `profile()` Count/Traversers не равны автоматически числу обработанных элементов. Рёбра нужно считать в самом обходе; JMeter эту информацию о сервере не знает.

Рекомендуемый порядок: прогрев (например, 10 запросов), затем 50–100 измерений каждой комбинации размера и глубины одним потоком; отдельной серией можно увеличить число потоков. Зафиксируй политику кэша, аппаратные ресурсы, версии, RF=3 и QUORUM, число потоков и ошибок. Для каждой комбинации сохрани среднее/медиану/p95 полного времени HTTP, серверное время и счётчики вершин/рёбер. При проверке HTTP обязательно проверяй успешный статус и содержимое ответа; вход ADMIN и cookie-сессия должны быть настроены до измерений.

В JMeter добавь извлечение графовых метрик из JSON (JSON Extractor или JSR223 PostProcessor). Их можно сохранить как пользовательские переменные в CSV/JTL через `sample_variables`; обычный HTML-dashboard не строит статистику вершин/рёбер автоматически. Логи JanusGraph полезны для диагностики, но отдельные файлы логов не обязательны, если метрики обхода уже сохранены в CSV/JSON.

Пример запуска после создания плана `deep-traversal.jmx` и реализации экспериментального API:

```powershell
jmeter -n -t deep-traversal.jmx -l results.jtl -e -o report
```

Папка `report` должна отсутствовать или быть пустой. В отчёт лабораторной включи описание графа и запроса, таблицу `V | E | глубина | обработано V | обработано E | медиана | p95 | ошибки` и вывод о росте времени с глубиной и объёмом обхода. HTML-отчёт JMeter и CSV с графовыми метриками будут приложениями к этому выводу. См. [генерацию dashboard JMeter](https://jmeter.apache.org/usermanual/generating-dashboard.html).
