# Архитектура AI Remote Control GPT — аудит CODE 114
Дата: 2026-12-05. База: 03224a40363284e3fee98a549d0649026caa2400.
CI merge b1fb3e1d8744a1ee05c05b2d259554976257e792 имеет то же дерево
964e7fae4c35061bd362ece13bd10332aa572928. APK 96 909 168 байт,
SHA-256 3577904cdfbf35bcb134f4e28cd1878bf86f259f37a0c0c199e8d920a65e3dd6,
классы приложения DEX: 534 без вложенных классов.
OneWin*, T043*, UniformUnknownPokerEquity и FrameBoundEquity присутствуют в APK и дереве.
Наличие класса не означает исполняемую интеграцию. Новые изменения находятся после контрольного APK.

## 1. Конвейер
```mermaid
flowchart TD
    C[CaptureService / FrameStore] --> O[OCR + vision]
    O --> V[Verified table / hand / turn]
    V --> M[PokerMath: pot odds, range equity]
    V --> P[Opponent history and model]
    P --> M
    M --> D[GPT JSON / local reserve]
    P --> D
    V --> D
    D --> G[Guard: provenance, legal action, deadline, STOP]
    G --> A[Accessibility gesture]
    A --> E[Independent visual effect]
    E --> V
    E --> H[Post-hand learning and SQLite]
    H --> P
    G --> X[Wait / abort]
    C --> X
```
Стрелка M→D для live screen equity и local reserve обозначает целевой, ещё не полностью подключённый путь.

## 2. Блоки и доказательства
Пути ниже относительны к android/app/src/main/java/com/example/airemote/.
Статус реализации не заменяет тест результата. Базовый CI run 47551482410: PASS
(477 Python, Kotlin/JVM, Gradle unit и instrumentation; отдельный подписанный APK job PASS).
Новые тесты после базового APK: NOT_RUN при составлении документа.

| Блок | Вход → выход | Файл / доказательство | Статус | Тест |
|---|---|---|---|---|
| Захват | MediaProjection → FrameInfo/epoch | CaptureService.kt; FrameStore.kt; CaptureLifecycleGuard.kt | DONE (код) | CaptureLifecycleJvmTest, CapturePreviewRegressionTest; базовый CI PASS |
| Зрение | кадр → карты, текст, позиции | OnDeviceAutomaticOcr.kt; CardVisionCore.kt; OnDeviceCashLobbyTextRecognition.kt | PARTIAL | CardVisionJvmTest, OneWinCashLobbyBrowsingTest, OneWinCashLobbyTablesTest; реальное меню UNKNOWN |
| Лобби/посадка | список, стрелка, диалог → подтверждение HERO | OnDeviceCashLobbySelection.kt; OnDeviceOneWinPreSeatScanner.kt; OneWinMinimumBuyInPolicy.kt | PARTIAL | OneWinPreSeatJoinEvidenceTest, OneWinMinimumBuyInPolicyTest; прежний SCAN_EXHAUSTED подтверждён журналом, последняя сборка на телефоне UNKNOWN |
| Состояние | свежие карты, поля, кнопки → AutonomousObservation | ScreenPokerTurnSource.kt:52–160; два кадра; HandStateTracker.kt; WindowOriginTracker.kt | PARTIAL | VerifiedTurnBinding, AuthenticatedPlayerFrameJoinerTest; живой цикл UNKNOWN |
| Математика | карты, банк, колл → odds, комбинация, границы | PokerMath.kt; VerifiedPokerMathBridge.kt | DONE для чистой математики | PokerMathJvmTest; tools/PokerMathScenarios.kt |
| Equity | карты и явные гипотезы диапазонов → распределение побед/ничьих/доли | UniformUnknownPokerEquity.kt; новый RangeMonteCarloEquity.kt; FrameBoundEquity | PARTIAL: simulation; диагностический результат не выдаётся за externallyVerified, live producer отсутствует в ScreenPokerTurnSource | RangeMonteCarloEquityTest NOT_RUN; старые UniformUnknownEquityScenarios PASS в базовом CI |
| Соперники | события по местам → накопленные метрики | ScreenOpponentHistory.kt; T046TableOpponentMemory.kt; OpponentPopupStatsParser.kt | PARTIAL: неполные наблюдения, веса диапазонов не калиброваны | T046TableOpponentMemoryTest, T047VerifiedOpponentActionBridgeTest, OpponentPopupStatsParserTest |
| GPT | state + карты + частичные метрики → JSON proposal | T043GptDecisionContract.kt; ChatGptCloudBridge.kt; OnDeviceVerifiedGptTurnRequests.kt | PARTIAL: typed proposal, stale guard; фактическая latency UNKNOWN | T043GptDecisionContractTest, T054GptDecisionContextTest, ChatGptMockFlowJvmTest |
| Локальный резерв | проверенное состояние → локальное решение | VerifiedLocalPokerStrategy.kt; ValidatedPlayerStrategy.kt; AutonomousAndroidRuntime.kt:99–102 | PARTIAL: в GPT-only local = null; фиксированные пороги | VerifiedLocalPokerStrategyScenarios, ValidatedPlayerStrategyScenarios |
| Guard | предложение → допуск либо отказ | PlayerModelDecisionGuard.kt; DecisionDeadlineGate.kt; VerifiedDispatchAdmission.kt; LiveTapSafety.kt; OperatorStopStore.kt | DONE для существующих проверок; полнота защиты поверхностей PARTIAL | LiveDispatchFreshnessJvmTest; LiveTapSafetyScenarios; T055ReplayDeadlineAudit |
| Тап | разрешённая команда → Android callback | LiveGestureAccessibilityService.kt; AutonomousActionLoop.kt | PARTIAL: недопустимо считать callback подтверждением результата | tools/test_live_gesture_android_source.py; isolated device lab PASS |
| Эффект | независимые новые кадры → settled/uncertain | OneWinVisualActionEffects.kt; AuthenticatedActionEffects.kt | PARTIAL | tools/test_authenticated_effect_source.py; реальная серия действий UNKNOWN |
| Обучение | подтверждённая раздача → локальная история | PostHandLearning.kt; AndroidHandLearningStore.kt; T043CanonicalSqliteStore.kt; OnDeviceRoundReview.kt | PARTIAL: screen history read-only, не полная история ставок и выплат | PostHandLearningJvmTest; ScreenRoundReviewTest |
| Синхронизация | записи SQLite → T043 packet/receipt | T043SyncCoordinator.kt; T043FtpsTransport.kt | PARTIAL: наличие кода; актуальная проверка реальной сети UNKNOWN | существующие T043 contract scenarios; сеть NOT_RUN |

## 3. Самопроверка по спорным вопросам

### 3.1 Суммы и поверхности
VirtualChipDisplayParser.parseHundredths извлекает цифры, точку/запятую и
необязательный Unicode currency symbol; символ не является признаком типа средств.
Новый parseDisplayAmount читает K/M в hundredths с approximate=true: компактный
лейбл может быть округлён, поэтому не подставляется в точные ставки.
T043 использует нейтральные chip units. Сохранены независимое разрешение сессии,
привязка к package/captureEpoch и STOP (LiveTapSafety.kt:79–114,
OperatorAutomationAuthorization.kt). Удаление этих проверок не выполнено.
RecordedSurfaceGate различает TABLE_LIKE/PANEL_VISIBLE/UNKNOWN по пикселям.
Полный единый классификатор кассы/пополнения/вывода/платежей на всех путях жестов:
MISSING/UNKNOWN; отдельный тест отрицательных поверхностей нужен до любых изменений допуска.

### 3.2 Equity
Старый UniformUnknownPokerEquity.compute: seed, 200..2000 сэмплов, 1..5
оппонентов, ничья делится между равными победителями, нет time budget или явных
взвешенных диапазонов. VerifiedPokerMathBridge.analyze вычисляет hand, odds,
raiseBounds, но не equity. ScreenPokerTurnSource возвращает observation без
equityEvidence (строки 156–160); конструктор FrameBoundEquity не подключён
к этому пути. Новый RangeMonteCarloEquity.compute поддерживает joint rejection
sampling, blockers, explicit weighted combinations, uniform unknown, seed,
soft monotonic time budget/attempt cap, ties, frame+turn key. Метод
asDiagnosticFrameBoundEquity() создаёт запись с externallyVerified=false:
модельное предположение не является независимым доказательством скрытых рук.
Скорость на Samsung и число успевших сэмплов: NOT_RUN. Автоинтеграция: MISSING.

### 3.3 Стратегия и sizing
VerifiedLocalPokerStrategy.kt: equity >= 0.80 и pot odds + 0.06 зашиты.
T054ReadOnlyHandContext содержит position/effectiveStack/SPR/activeOpponents,
но ScreenPokerTurnSource не передаёт эти поля в local reserve, а
ChatGptCloudBridge:838 принимает turnContext=null по умолчанию.
ScreenPokerTurnSource:158–159 устанавливает selected=min=max=прочитанному amount.
T043 prompt требует already selected amount; PlayerModelDecisionGuard и
AutonomousActionLoop требуют equality с selectedBetChips. Слайдер не стратегия.
Отдельный расчёт размеров и вероятностей в учебном движке: MISSING.
Рандомизация выбора действия в VerifiedLocalPokerStrategy: MISSING; RNG equity
не является RNG смешанной стратегии. Не делегировать случайность языковой модели.

### 3.4 Время и GPT
T043GptDecisionContract: MAX_FRAME_AGE_MS=1000 (построение запроса).
ModelDecisionFrameContext: SCREEN_REPLY_MAX_AGE_MS=5000.
PlayerModelDecisionGuard: proposal TTL<=1200, текущий frame<=1200,
остаток >=1600. AutonomousActionLoop: повторная проверка после strategy.
ScreenPokerTurnSource: исходный кадр<=1000 и display<=500; timer=(seconds-1)*1000.
T043.review допускает screen reply на более поздний совпадающий кадр (fresh
frame, неизменные идентификаторы, cards/actions/pot/call/amount/fingerprint).
Поэтому ответы 1–5 секунд НЕ всегда теряются. Signed/provider path с 1000ms
порогом теряет более долгие ответы. 5s считается от исходного кадра, а не
только от начала HTTP. TTL, OCR и очереди могут помешать даже в пределах 5s.
ChatGptCloudBridge.requestModelText: connectTimeoutMs 12000/readTimeoutMs 35000,
60s cache списка моделей; повторов после отправки POST нет; операции могут
оставаться занятыми дольше одного хода. OnDeviceVerifiedGptTurnRequests:
один запрос на turn, отказ старта снимает ключ, результат ошибки — без повтора.
T043.review: точные 3 JSON-поля, schema/action/integer amount, 1024 char, legal
actions, текущий context; строгая граница. Дубли JSON-ключей и строгий парсер
всего потока отдельно проверить. Incident/Operator trace намеренно не хранит
raw prompt/response; существующие timing (session/model/answer/total), status
и коды есть. Данные для P50/P95 реальной сети: UNKNOWN; замеры на телефоне NOT_RUN.
Схема измерения: monotonic tCapture/tOCR/tVerified/tRequest/tFirstByte/tResponse/
tReview/tFreshFrame/tDispatch/tEffect, причина rejected, процент истёкших.
Учебный режим: precompute math вне UI thread, явный deadline и отмена stale
request, модель по измеренной P95; резервную стратегию проверять сначала в lab.

### 3.5 OCR и края
PokerCard.parse уже нормализует 10→T, дополнено чтение явных Unicode мастей;
это не устраняет ошибки зрения при похожих глифах. Суммы comma/dot поддержаны;
K/M только read-only. PokerMath содержит side-pot/showdown settlement с
chip-conservation, ScreenRoundReview считывает отдельные суммы/ALL_IN badges,
но live ScreenTablePause.SIDE_POTS блокирует цикл, T043.review не разрешает
ALL_IN как отдельный жест, нет полного расчёта фактических выплат с экрана.
ScreenTablePause.detect: reconnecting, sit-out, reseating, no chips/rebuy,
side pots, missed turn, between hands; recovery требует два свежих кадра.
Не доказаны: реклама, произвольные popup, весь таймбанк и связь с UI, реальные
сценарии reconnect/rebuy. Стратегия не должна повторять неизвестный тап;
AutonomousActionLoop сохраняет использованный ход до отправки. Смена стола
сбрасывает контекст и память мест; телефонная регрессия UNKNOWN.

## 4. Видео (смотрел выборочные кадры пяти оригиналов, не каждый кадр)
| Запись | Наблюдения |
|---|---|
| 20261017_011959 (766.6с) | 30–45с: главное меню/лобби; 90с: боковое меню со вставанием, выходом, добавлением, кассой; 120с: сортировка; 360с: свободное место; 720с: popup профиля с метриками и настройками |
| 20261017_023653 (252.0с) | 15–30с: ривер, подсветка комбинации, вскрытие, открытие карт; 96/120с: Fold/Check/Bet либо Fold/Call/Raise и таймер; 150–180с: ALL-IN бейдж и малый остаток |
| 20261017_024504 (469.4с) | 30с: пять community cards; 45/60с: анимация раздачи; 90с: открытие карт; 300/360с: свободное место, 420с: новый игрок |
| 20261017_025551 (24.6с) | 8с: боковая панель; 12с: статистика стола, времена префлоп/постфлоп и таймбанк; 20с: список ожидания; 23с: история раздач и суммы |
| 20261113_030422 (156.1с) | 1/15с: preaction; 30/45с: активные кнопки; 60с: ALL-IN/банк; 96с: редактор (Мин, 1/2, Банк, Макс, Подтвердить); 105с: вскрытие и кнопки показа карт; 120с: новая раздача |
Вывод: portrait 6 мест, HERO внизу, банк/борд в центре, dealer/blind/action
badges возле игроков; активный ход отличается от preaction. Анимации требуют
временной согласованности. Снимки 5 декабря: сортировка и бай-ин 0.80/2.00,
SCAN_EXHAUSTED в журнале — отдельные сбои навигации.
Пробелы выборочного просмотра: точная последовательность нескольких side pots,
ничья/odd chip, размер таймбанка в действии, reconnect, missed turn/sit-out,
реклама, ребай, изменение размеров/ориентации и STOP в момент pending action.
Нужны учебные или обезличенные записи этих состояний без персональных данных,
паролей, платёжных реквизитов; видео не подтверждает network latency.

## 5. Приоритеты мелких патчей и тесты
| Приоритет | Патч | Тест/критерий |
|---|---|---|
| P0 | Источник сборки, архив, единый документ | Git blob SHA до/после, tree и APK hash; CI compile |
| P0 | Классификация поверхностей для исключения ошибочных касаний | Отрицательные replay fixtures: касса, пополнение, вывод, платёж, реклама, unknown; STOP / no gesture |
| P1 | Новый диапазонный estimator (read-only) | RangeMonteCarloEquityTest: seed, blockers, ties, multiseat, bounded clock |
| P1 | Суммы и glyph canonicalization | ChipDisplayMagnitudeTest; прежние тесты exact amount без изменений |
| P1 | Сквозной учебный replay sort→seat→buy-in→turn→effect | Независимые исходные видео, отказ на неполном меню, задержки, отмена, журнал причин |
| P2 | Учебная телеметрия и строгий JSON | T055 replay 1/2/3/4/5s, смена hand/turn/epoch, запрет старого ответа; P50/P95 на устройстве NOT_RUN |
| P2 | Диапазоны и позиции в учебном движке | Синтетические известные карты, oracle; статистика малых выборок не должна выдаваться за точные ranges |
| P3 | Учебный sizing / локальный резерв / seeded mixed strategy | unit bounds, min/max/total/additional, повторяемость seed, распределение частот, режим lab без касаний внешней игры |
| P3 | all-in / side pots / split / reconnect | PokerMath chip conservation, terminal dedup, replay unknown result, lab |
Новые тесты не заменяют и не удаляют существующие. Не помечать живой сценарий
PASS до прогона именно этого сценария. Новая сборка после изменений — NOT_RUN
до опубликованного результата CI.
