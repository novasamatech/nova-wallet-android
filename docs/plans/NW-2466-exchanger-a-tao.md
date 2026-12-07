# NW-2466 — ChangeNOW в Android Swaps

Актуальный план на 7 декабря 2026 для ветки `feature/NW-2503-swap-execution`. Проверка сумм созданного ордера относительно допуска с Review реализована. Confirm прямого обмена подписывает депозит на проверенный адрес. Execution отслеживает депозит и результат обмена. Следующим отдельным инкрементом NW-2504 подключает историю к сохранённым операциям. Каждый инкремент оставляем на ревью до коммита.

## Границы релизов и состояние задач

Первый Android-релиз — покупка **нативного TAO** из доступного по каталогу актива Polkadot Asset Hub, с редактируемыми Pay и Receive. Платящий кошелёк получает TAO на свой Bittensor-адрес. Список платёжных токенов приходит с бэка. Бэкенд также поддерживает ETH, а сеть Bittensor включена более поздним продуктовым решением. Свопы subnet alpha в этот план не входят. [Android NW-2466](https://novasama-technologies.atlassian.net/browse/NW-2466) · [Решение по набору активов](https://novasama-technologies.atlassian.net/browse/NW-2463?focusedCommentId=31890)

| Задача | Что есть в рабочей ветке | Что остаётся |
| --- | --- | --- |
| [NW-2500 · Клиент и выбор пары](https://novasama-technologies.atlassian.net/browse/NW-2500) | Attestation, каталог, quote/create/status, общий граф и Token select. Прямой путь в TAO и путь с on-chain шагами до ChangeNOW доступны для котировки. Региональный отказ закрывает направления провайдера. | Проверка dev-бэка и 451 на устройстве. Во втором релизе — другие пары, полный Unavailable и согласование выбора при двух доступных путях. |
| [NW-2501 · Форма](https://novasama-technologies.atlassian.net/browse/NW-2501) | Pay/Receive, знак ≈, лимиты под Pay, точность ввода, Max с сетевой комиссией, курс, маршрут, длительность и комиссии. Существующие шторки подключены вместе с NW-2502. | Проверить Max, лимиты и обычный on-chain своп на устройстве. Сверить предупреждение провайдера при его наличии и полные макеты шторок. До утверждения иконки оставляем название ChangeNOW текстом. |
| [NW-2502 · Review](https://novasama-technologies.atlassian.net/browse/NW-2502) | Та же пара, выбранный путь и исходная сумма при повторной котировке. Адрес получателя только для чтения. Шторка условий при первом Confirm. Ручная проверка Review выполнена. | Зафиксировать расхождение по Slippage перед общей приёмкой. Согласие сохраняется после локальной записи пригодного к оплате ордера. |
| [NW-2503 · Исполнение](https://novasama-technologies.atlassian.net/browse/NW-2503) | Для прямой пары Confirm создаёт один ордер на Pay из Review. Миграция Room 76 → 77 добавляет таблицу ордеров с условиями, реквизитами и состоянием отправки депозита. Если условия вышли за допуск, Review показывает суммы из ордера. До отправки сохраняется подписанный хеш. Execution читает стадии, выплату и возврат из Room. При запуске приложение восстанавливает незавершённые ордера. | Сквозной обмен на устройстве с реальной подписью и выплатой. |
| [NW-2504 · История](https://novasama-technologies.atlassian.net/browse/NW-2504) | Сохраняется ордер провайдера. Общей записи всего обмена и экранов History/Operation пока нет. | В первом релизе — одна запись прямого обмена, индикатор и возврат из истории. Полная задача включает **все** свопы, в том числе on-chain, фильтры, детали и связь с Continue. |
| [NW-2505 · Аккаунты](https://novasama-technologies.atlassian.net/browse/NW-2505) | Для создания ордера используются адреса одного кошелька в обеих сетях. Watch-only и отсутствие адреса останавливают создание. | До депозита проверить возможность немедленной подписи, ограничения кошелька и минимальную сумму для нового аккаунта получателя. Во втором релизе — Add account с обеих сторон, возврат к паре и сообщения Ledger, Polkadot Vault и watch-only по макету. |
| [NW-2529 · Смешанные маршруты Android](https://novasama-technologies.atlassian.net/browse/NW-2529) | Граф и Review уже поддерживают on-chain шаги **до** ChangeNOW. Создание ордера в исполнителе пока принимает только прямой путь. | Первый инкремент расширения — исполнить путь с ChangeNOW в конце. Затем — провайдер в начале или середине, предупреждение перед стартом и Continue из Execution или History после перезапуска. [Общая задача NW-2523](https://novasama-technologies.atlassian.net/browse/NW-2523) |

Такое разбиение позволяет выпустить прямую покупку TAO раньше. Полная итерация по Jira требует единой локальной истории всех свопов приложения. Следующие направления, включая продажу TAO и Ethereum, расширяют тот же граф. Для Ethereum дополнительно учесть [NW-2485 · монитор отправленных транзакций](https://novasama-technologies.atlassian.net/browse/NW-2485).

### Где заканчивается маршрут

Для прямой покупки `DOT (Asset Hub) → ChangeNOW → TAO` пользователь подписывает депозит. Поступление TAO в Bittensor завершает обмен.

Смешанный маршрут сочетает ChangeNOW с on-chain свапом или межсетевым переводом. В NW-2529 два случая с разным поведением.

- **On-chain шаги до ChangeNOW.** Например, `Hydration → Asset Hub → ChangeNOW → TAO`. После поступления средств на Asset Hub уточняем сумму депозита. После выплаты TAO дополнительных шагов нет.
- **On-chain шаги после ChangeNOW.** Например, если цель — получить актив на Hydration, провайдер может выплатить его на Asset Hub, а дальше понадобится межсетевой перевод. Когда выплата пришла, в Execution и History появляется **Continue** для подписи оставшегося шага. Это сценарий расширения набора направлений во втором релизе. [NW-2529](https://novasama-technologies.atlassian.net/browse/NW-2529)

## Что хранить для одной строки истории

Пример: **Asset Hub → Hydration → Asset Hub → ChangeNOW → TAO**. В History это один обмен с начальным Pay и конечным Receive. Перевод на Asset Hub, депозит и выплата имеют собственные результаты. Если ордер создать не удалось после успешного свопа на Hydration, в истории по-прежнему видны выполненные шаги и актив, до которого дошли средства. [Макеты History и Operation](https://www.figma.com/design/9wwOteUaAfE2Tod0ySMXuB/DeFi?node-id=352-10291&m=dev)

| Данные | Когда и где их фиксируем |
| --- | --- |
| **Операция целиком** | Локальный идентификатор одного подтверждения, кошелёк, время, исходная пара и сторона ввода, подтверждённые суммы, курс и комиссии, оценка в фиате на момент обмена, если она известна. Сохраняем согласованный порядок шагов через устойчивые идентификаторы, уже представленные `SwapRouteEdgeId`. Это позволяет открыть детали при недоступном провайдере или исчезнувшем пуле. |
| **Исполненные шаги** | Привязываем к операции по мере исполнения. Для отправленной транзакции сохраняем сеть и хеш, для подтверждённого шага — известный результат и фактическую сумму. Несколько рёбер графа могут исполняться одной транзакцией. Для XCM учитываем поступление в целевой сети отдельно от принятия транзакции в исходной. |
| **Ордер ChangeNOW** | `ExchangerAOrderLocal` остаётся записью попытки и ордера одного шага. `(metaId, reviewId)` защищает создание от повтора и позволяет восстановить конкретный Review. `orderId` выдаёт провайдер для чтения статуса. После создания привязываем ордер к операции и нужному шагу. Поддерживаем чтение уже сохранённых прямых ордеров и исключаем дубли при появлении общей истории. |
| **Факты провайдера** | По `orderId` сохраняем последний известный статус, доступные времена стадий, фактическую выплату или возврат и соответствующие хеши. Transaction ID депозита приходит из кошелька; Exchange ID, payout и refund имеют отдельные поля в деталях. Секретный ID доступен владельцу для копирования и поддержки. В логи и аналитику его не передаём. |

До первого возможного перемещения средств сохраняем идентичность операции и связь с подтверждением. Для прямого обмена известный ордер и видимая запись истории должны появиться к моменту его создания, **до подписи**. Открытие формы или выдача котировки историю не пополняют. Для on-chain пути строка становится видимой при отправке первой транзакции. Для смешанного пути сохраняем контекст до первого шага и обновляем ту же запись, когда позднее появится ордер. Повторное подтверждение того же действия и Continue используют прежнюю операцию; «Повторить обмен» открывает новую форму. [Спецификация истории](https://github.com/novasamatech/nova-team-hub/blob/HEAD/specs/swaps/history.md) · [Спецификация деталей](https://github.com/novasamatech/nova-team-hub/blob/HEAD/specs/swaps/operation.md)

**Ответственность в коде.** Существующие `SwapService`, граф и `AtomicSwapOperation` продолжают строить, оценивать и исполнять маршрут. Запись фактов привязываем к исполнению в обоих путях — `RealSwapService.swap()` и `submitFirstSwapStep()`. Переиспользуем `SwapProgress.TransactionTracked`, результат отправки, `SwapExecutionCorrection.actualReceivedAmount` и `SendUseCase` для перевода депозита. Обычная история токена уже может содержать сам перевод. Её хеш связывает детали с транзакцией, но всей операции нужен собственный ID. Execution, History и Operation читают одни и те же локальные данные. Для просмотра истории не требуется заново собирать маршрут по живому каталогу. [Существующий исполнитель](../../feature-swap-impl/src/main/java/io/novafoundation/nova/feature_swap_impl/domain/swap/RealSwapService.kt) · [Текущая модель ордера](../../core-db/src/main/java/io/novafoundation/nova/core_db/model/ExchangerAOrderLocal.kt)

## NW-2503 · Архитектура исполнения прямого обмена

**Граница ответственности.** Review инициирует финансовую операцию ровно по явному Confirm. После подписи Execution наблюдает существующий ордер. Открытие экрана, восстановление процесса и обновление в фоне навигации не могут вызвать подпись. Для поиска локальной операции везде используется `OrderAttemptKey(metaAccountId, attemptId)`. Бэкенду передаётся его собственный Exchange ID.

| Владелец | Контракт и данные |
|---|---|
| Существующий `ExternalSwapOrderInteractor` | Создаёт ордер и отправляет проверенный Pay. Callback записывает хеш до RPC. После попытки отправки Review передаёт Execution идентификатор и исходные данные Review. |
| `ExchangerASource`, `ExchangerAOrderRepository`, `ExchangerAOrderDao` | Source запрашивает статус по Exchange ID. Репозиторий преобразует ответ в доменные значения и сохраняет их в отдельной таблице Room, связанной с локальным ордером по Exchange ID. Депозит привязан к кошельку и попытке. Статус отправки подписанного депозита и статус обмена у ChangeNOW сохраняются раздельно. |
| Доменная модель `ExternalSwapExecution` | Данные для наблюдения уже созданной операции: стадия, активы, исходная оценка, фактические суммы, хеши, адреса и время по мере появления. `ExternalSwapOrder` остаётся контрактом создания и допуска к подписи. Room entity и Retrofit DTO остаются в data. |
| `ExternalSwapDepositReconciler` | По сохранённым сети и хешу ищет доказательство результата перевода. Ненайденная транзакция сохраняет неизвестный исход. Достоверная ошибка перевода относится к депозиту, а возврат или отказ обмена приходит от провайдера. Обновление касается той же подписанной транзакции. |
| `ExternalSwapExecutionTracker` | На событие foreground запрашивает незавершённые операции всех локальных кошельков. Для видимой операции координирует повторные запросы и объединяет совпадающие обновления по ключу. Источник состояния для подписчиков — Room. Жизненный цикл приложения определяет, когда разрешён опрос; жизненный цикл экрана — за какими ключами наблюдать периодически. |
| `SwapExecutionPayload`, `SwapExecutionViewModel`, существующий Fragment | Один payload с вариантами `OnChain(operation)` и `External(operation, orderAttemptId)`, через `PayloadCreator`. Внешняя ветка использует `observeVisible(key)`, форматтер преобразует доменную стадию в строки, доступные действия и детали. Исходная котировка — из Review, выплата и возврат — из сохранённой операции. On-chain ветка сохраняет свой checkpoint. |

**Нормальный ход.** Confirm → сохранённый ордер → подпись → сохранённый hash → RPC. После попытки RPC Review открывает Execution. Tracker обновляет Room, а экран показывает стадии ожидания, подтверждения и выплаты. При завершении полученный актив становится видимым именно в кошельке операции.

**Потеря ответа и восстановление.** Если RPC не ответил, хеш уже есть. После открытия приложения tracker найдёт операцию по локальному ключу и продолжит сверку. Временный сбой одного источника оставляет доступным результат другого. Переходы `on_hold` и `unknown` сохраняют возможность обновления. Финальные состояния останавливают опрос. Удаление кошелька удаляет его операции каскадно; поздний ответ не восстанавливает строку.

**Интервал.** Jira описывает опрос примерно раз в десять секунд. Контракт сервера задаёт интервал для каждой стадии, включая 300 секунд для `on_hold`. Видимый экран соблюдает `pollAfterSeconds`; резервный интервал применяется, только если подходящий положительный интервал отсутствует у незавершённой операции.

## NW-2503 · Реализация прямого обмена

1. **Состояние ордера и депозит.** Сопоставить ответ статуса с сохранённым Exchange ID, сохранить стадии и появившиеся суммы и хеши выплаты, депозита или возврата. При неопределённом результате отправки искать подписанную транзакцию в исходной сети по её хешу. Потеря ответа, отсутствие записи в индексаторе и единичный 404 оставляют операцию доступной для следующей проверки. Автоматические обновления никогда не создают ордер и не отправляют депозит. Проверить конечные статусы, удержание, задержку индексации и потерю ответа.
2. **Review → Execution.** Открывать существующий экран по сохранённой попытке после подписи. Показывать три стадии и общий экран результата, включая фактический Receive, возврат, ошибку депозита, истечение срока и помощь по Exchange ID. Close появляется с Waiting for confirmation, после депозита таймер скрыт. Проверить переход, пересоздание экрана, все исходы, доступные действия и прежний on-chain сценарий.
3. **Восстановление и опрос.** При запуске и каждом возврате на передний план однократно обновлять известные незавершённые ордера всех кошельков на устройстве. Открытый Execution наблюдает тот же ордер и обновляет его с интервалом `pollAfterSeconds` из API. Опрос прекращается в фоне и при конечном результате. Проверить одновременное открытие экрана и запуск, переключение видимости, восстановление и отсутствие дублирующих запросов. Общая история и маршруты с Continue остаются в NW-2504 и NW-2529.

[Задача Android](https://novasama-technologies.atlassian.net/browse/NW-2503) · [Поведение Execution](https://github.com/novasamatech/nova-team-hub/blob/HEAD/specs/swaps/execution.md)

## Очерёдность реализации

1. **NW-2503 · Проверка ордера перед подписью реализована.** Для Pay проверяем минимальный Receive, для Receive — максимальный Pay и курс. Повторная котировка и ответ на создание ордера проходят одну и ту же проверку допуска. POST использует Pay с Review, и реквизиты сохраняются только при точном совпадении этой суммы с ответом. Если условия вышли за допуск, сохраняем ID и обе суммы ордера. Review показывает их и после перезапуска. За новой котировкой пользователь возвращается на форму.
2. **NW-2503 + основа NW-2504 · Отправка прямого депозита реализована.** Confirm резервирует одну отправку для сохранённого ордера и подписывает точный Pay с Review. Room хранит выбранную сторону и сумму, предел допуска, комиссию, время и связь с ордером. Перед вызовом RPC сохраняется хеш подписанной транзакции. При отмене до передачи в сеть Confirm повторно использует тот же ордер после проверки его статуса. Если нода вернула ожидаемый хеш, депозит помечаем как отправленный. При ошибке после записи хеша исход остаётся неизвестным, повторная отправка заблокирована. Execution сверяет результат по сохранённой сети, хешу и статусу провайдера. Общие пути `swap()` и `submitFirstSwapStep()` получают только котировку и комиссию, поэтому отправка внешнего депозита доступна через Confirm с ID попытки.
3. **NW-2503 · Отслеживание депозита и выплаты.** Execution показывает ход обмена. Close доступен со стадии Waiting for confirmation. При запуске и возврате на передний план приложение один раз обновляет незавершённые ордера всех кошельков. Для видимого Execution оно повторяет запрос через `pollAfterSeconds`. Номер блока ищем по подписанному хешу и адресам через индексатор исходной сети. Кошелёк по каноническому финализированному блоку проверяет хеш, отправителя, получателя, актив, сумму и исход вызова. В фоне опрос остановлен. Если ответ на создание потерян и ID неизвестен, новый ордер можно создать явным нажатием Confirm. При известном ID используем сохранённый ордер. При региональном отказе Confirm блокируется до нового входа в обмен. Сетевой сбой или единичный 404 сохраняют последний известный результат.
4. **NW-2504 · Открыть и восстановить операцию.** Для первого релиза дать возврат к прямому ордеру с одной кнопки History с точкой у активного свопа. Для полного объёма подключить записи новых on-chain свопов в том же списке, группировку по дням, фильтры статуса и типа маршрута, пустое состояние, экран деталей и действия по результату. Хранение локальное, список доступен при 451. Для завершения показывать фактический Receive и payout tx; для возврата — сумму и refund tx; для Failed/On hold — Exchange ID и поддержку ChangeNOW. Для on-chain записи доступны реквизиты и транзакция своего маршрута. [Макет](https://www.figma.com/design/9wwOteUaAfE2Tod0ySMXuB/DeFi?node-id=352-10291&m=dev)
5. **NW-2529 · Исполнить on-chain шаги перед ChangeNOW.** Создавать ордер, когда на Asset Hub известен результат именно этого маршрута. Учесть сетевую комиссию в фактическом активе её уплаты, округлить доступный депозит вниз до точности провайдера и запросить свежую котировку. При сумме ниже минимума или отказе на POST показать, где остались средства. Повторную попытку предлагать с последнего подтверждённого актива. Во время обычных on-chain шагов сохраняется существующее поведение при прерывании; автоматическое возобновление подписи после перезапуска в ТЗ для них не предусмотрено.

   **Рефакторинг Confirm при подключении первого смешанного маршрута.** Оставить в обработчике нажатия только `SHOW_TERMS` и `CREATE_SWAP_OPERATION`. Первое действие открывает шторку, второе вызывает `validateSwap(::createSwapOperation)`. Недоступность маршрута выражать состоянием кнопки. После валидации подготовить операцию и открыть для неё Swap Execution. Для прямого ChangeNOW сохранить ордер до перехода. Если перед ChangeNOW есть on-chain шаги, исполнитель создаёт ордер после уточнения депозита на Asset Hub.

6. **NW-2529 · Продолжить после ChangeNOW.** Для маршрута с последующими шагами до старта объяснить необходимость ещё одного подтверждения. При подтверждённой выплате сохранить доступный остаток маршрута и перевести операцию в Continue. Одна карточка на Execution и вход из Operation в History открывают продолжение той же операции, в том числе после перезапуска. Заново оценить оставшиеся шаги, проверить баланс исходного кошелька и запросить подпись. Отмена оставляет Continue доступным, новый ордер ChangeNOW при этом не создаётся. Для терминального ChangeNOW успешная выплата завершает обмен. [Черновик спецификации смешанных маршрутов](https://github.com/novasamatech/nova-team-hub/pull/3)
7. **NW-2505 и завершение эпика.** Подключить существующие экраны добавления аккаунта к Token select, восстановить сторону и пару после возврата. Проверить ограничения Ledger/Vault для выбранной сети и способа подписи. При пересборке Review сохранить исходный путь и сумму. Запланированный рефакторинг — оставить преобразование снимка в `SwapOperationPayloadMapper`, а загрузку из `fromPayload()` перенести в `SwapOperationLoader`. Проверить повтор загрузки после ошибки и убрать временные `TODO(NW-2503)` в реально подключённых путях.

## Контракт и решения для приёмки

- **Прямой депозит и кошелёк.** Бэкенд принимает строго один параметр суммы при котировке, до 15 целых и `min(precision, 8)` дробных знаков. Форма сохраняет введённое значение; для on-chain первого шага сохраняется точность его актива. Max использует обычный расчёт комиссий. Провайдерские комиссии уже внутри оценки, сетевой перевод оплачивается отдельно. До POST проверить возможность подписать сразу, адреса платящего кошелька и достаточную выплату для ещё не созданного аккаунта с учётом правил сети. [Spike, BR-5–13](https://novasama-technologies.atlassian.net/browse/NW-2464)
- **Статусы.** `awaiting_deposit`, `confirming`, `exchanging`, `on_hold` и `unknown` продолжаем отслеживать. `completed`, `refunded`, `failed`, `expired` завершают отслеживание **ордера**. Для полного маршрута при успешной выплате возможен Continue. Ошибка локального депозита отображается отдельно от ошибки обмена у провайдера. Jira указывает около 10 секунд на открытом экране; API возвращает `pollAfterSeconds` (30/15/300/60 секунд в зависимости от статуса). Предложение для согласования — при открытом экране соблюдать интервал сервера. [Контракт статусов](https://github.com/novasamatech/nova-infrastructure/blob/77e1bed186d0236ac16f9ac4096d8574330449be/exchanger-a/docs/contracts/client-api.md#L203-L223)
- **Маршрут и стоимость.** NW-2500 и проект спецификации дают приоритет существующему on-chain пути. В Android уже загруженные кандидаты участвуют в общем поиске. Перед расширением пар зафиксировать поведение при рабочем on-chain пути, нехватке ликвидности и ошибке RPC. Достаточно правила выбора в общем поиске. Для смешанного маршрута сохранить существующее однократное списание комиссии Nova на последнем подходящем on-chain свопе. Проверить случай, когда до провайдера есть только переводы. Условия и показ комиссии в смешанном маршруте в проекте спецификации всё ещё требуют согласования.
- **Review и Continue.** По договорённости Android показывает Slippage и для прямого обмена; NW-2502 просит скрыть строку. Это допуск на изменение оценки, курс выплаты плавающий. На Android прямой POST использует Pay из показанного Review. Согласовать с iOS выбор Pay при повторной оценке Receive. Для Continue предложено использовать фактическую выплату, относящуюся к ордеру, и перепроверять доступный баланс. Порядок действий при отсутствии маршрута, изменившейся цене или неподтверждённой выплате остаётся открытым. [Обсуждение спецификации](https://github.com/novasamatech/nova-team-hub/pull/3)
- **Регион и окружение.** Проверять доступность на новом входе в поток; явный отказ на котировке или Confirm закрывает все направления провайдера. Токен с альтернативным доступным путём остаётся доступен. Эндпоинт статуса можно читать при региональном отказе. На 4 декабря сервис и симулятор — Ready To Release, проверка региона — Done, правила Cloudflare — To Do. Проверить dev-окружение, attestation и реальный отказ после настройки Cloudflare. [NW-2463](https://novasama-technologies.atlassian.net/browse/NW-2463) · [NW-2524](https://novasama-technologies.atlassian.net/browse/NW-2524) · [NW-2525](https://novasama-technologies.atlassian.net/browse/NW-2525)

## Проверки по мере реализации

**NW-2503, 7 декабря.** Собраны debug APK и instrumentation APK. Прошли ktlint и 367 модульных тестов (308 для свопов, 59 для кошелька). На чистом эмуляторе прошли три проверки восстановления Review и Execution и 27 тестов DAO ордеров и миграций экспортированных схем. В полном наборе Room прошли 54 из 55 тестов. В прежнем тесте `BetterChainDiffingTest_8_9` фикстура записывает `chains.additional`, которого нет в схеме 8. Сквозной обмен с реальным депозитом и выплатой ещё предстоит проверить.

- **Предыдущая проверка отправки депозита.** Review ранее проверен вручную. Для прямого депозита прошли debug-сборка, ktlint, 278 модульных тестов `feature-swap-impl`, 2 теста разбора ответа RPC и тест сохранения результата при сбое записи истории переводов. На эмуляторе прошли 28 тестов Room: 21 путь миграции до версии 77 и 7 тестов DAO. На базе с кошельком версии 76 проверили переход на 77, сохранение условий и восстановление хеша депозита после повторного открытия. Для проверки живой подписи, депозита и выплаты потребуется отдельный обмен.
- **Прямой маршрут.** Проверить Pay, Receive и Max для нативного и ненативного ассета Asset Hub, недостаток DOT на комиссию, повторную котировку, изменение условий в ордере, отсутствие адреса или возможности подписи, запрет региона на Confirm. Через симулятор проверить отмену подписи, перезапуск после записи хеша до отправки и потерю ответа после отправки. В истории при этом одна операция и один депозит.
- **Отслеживание.** Проверить запуск без открытого Review и нескольких кошельков с незавершёнными ордерами. Экран и история видят согласованный статус; запоздалый ответ не откатывает финальное состояние. После смены региона или ошибки сервиса доступны ранее сохранённые данные. Сверить события согласованной аналитики quote/create/deposit/result с этапами, исключить дубли при восстановлении и утечку идентификаторов. [Spike, BR-14–17 и BR-24–27](https://novasama-technologies.atlassian.net/browse/NW-2464)
- **Смешанный маршрут.** Проверить меньшую фактическую сумму, округление и остаток на Asset Hub, комиссию в другом активе, неизвестный исход XCM и отказ после успешного префикса. Для продолжения — изменение баланса посторонним переводом, перезапуск, отменённую подпись, повторный тап, недоступный путь и финал всей операции. Исполненные шаги повторно не отправляются.
- **История.** Один смешанный своп занимает одну строку. Прямой ChangeNOW и обычный on-chain своп одного дня отображаются в одном списке. Проверить Pending → Completed/Refunded, фактические суммы, фильтры и возврат к Continue. Удаление приложения удаляет локальную историю; синхронизация между устройствами — отдельная задача.

## Журнал ранее проверенных инкрементов

Записи ниже относятся к конкретным сборкам ноября и сохраняют контекст прежних решений. Текущий объём и незавершённые шаги приведены выше.

### First implementation increment

Added ExchangerAApi, typed transport models and ExchangerAQuoteSource for assets
and quotes. Swap DI provides the source through the existing attested
NetworkApiCreator and InfrastructureUrls. Each request resolves the current
configured origin. Amount factories send exactly one edited side.

The transport preserves decimal strings, optional fees/duration, limit
responses, HTTP failures and cancellation. Domain validation and UI consumption
are subsequent increments. Order creation will be added with durable storage.

Verification on 2026-11-24 passed for feature-swap-impl compilation, all 10
ExchangerAQuoteSourceTest cases, root ktlint and instruction routing checks.
The tests exercise Retrofit serialization through an in-process HTTP fixture.
Live attestation, dev service availability, device flows and real exchanges
remain unverified. Independent review remains pending.

### Second implementation increment

Added ExchangerAQuoteRepository and typed quote/out-of-range domain results.
Request mapping reuses SwapQuoteArgs, keeps the edited side and wallet identity,
and converts integer balances to exact decimal strings. Invalid amounts fail
before HTTP. Response mapping validates required fields, precision, positive
amounts, pay limits and duration ranges. A Pay quote must preserve the requested
payment. A Receive quote retains the backend's estimated output.

Provider fees carry their respective pay/receive assets and are not deducted
again. Absent fees stay absent, distinct from zero. Transport failures and
cancellation propagate. Catalogue, form and on-chain deposit fee calculation
remain subsequent increments.

ExchangerAAmountConstraints owns the request's integer digit limit and per-asset
fraction digit limit, for reuse by the amount fields. Request mapping checks
numeric precision and range before serialization; response format validation
remains at the remote boundary. Input-field wiring is still pending.

Verification on 2026-11-24 passed for feature-swap-impl compilation, all 27
Exchanger A tests (17 repository/mapping and 10 transport), and root ktlint.
No device or live-service verification was performed.

### Third implementation increment

Added ExchangerAAssetsRepository to resolve backend identifiers through the
existing ChainRegistry. It preserves send/receive flags, excludes unknown
assets and disabled chains, and propagates failures and cancellation.
Required numeric/boolean DTO fields are boxed so missing JSON fields cannot
silently become asset ID zero or false. No cache is added to the repository.
The source unwraps the assets response and filters null entries, returning a
non-null list of remote assets. A missing assets list remains an error.

ExchangerATaoCatalogue selects candidate Asset Hub → native TAO pairs by chain
identity and backend direction flags, without a paying-token allowlist.
New Asset Hub tokens become candidates when both the backend and the wallet
chain configuration include them. The general catalogue
retains other known assets for later releases. A candidate pair still requires
a successful quote; it does not establish wallet eligibility or region access.
The catalogue and interactor are wired through feature DI. UI consumption,
account checks and access-check remain pending.

Verification on 2026-11-24 passed for feature-swap-impl compilation, all 40
Exchanger A tests (11 catalogue, 17 quotes and 12 transport), and root ktlint.
Tests cover direction flags, release scope, unknown/disabled assets, refreshed
availability, malformed fields, failures and cancellation. Initial test runs
needed nullable-field assertions and a Mockito fixture fix; the final run passed.
Device and live-service verification remain pending.

### Fourth implementation increment — configurable amount input limits (NW-2501)

SwapAmountInputView accepts a sealed DecimalInputConstraints model with Unlimited,
FractionOnly and Bounded modes; nullable numbers do not encode validation modes.
Exchanger A resolves Bounded limits per asset, capping token precision at its own
8-digit request limit. Quote validation consumes these same limits. Slippage
settings carry their percent precision through navigation to both the edit
filter and the saved-value formatter. The shared DecimalInputFilter in common
checks typing, pastes, replacements and separator deletion,
and changing constraints replaces the prior swap filter while retaining other
filters. Setting limits does not rewrite an existing amount; corrective edits
can reduce excess digits after a limit change. Existing on-chain amount fields
retain their current unrestricted configuration.

Tests exercise ExchangerAAmountConstraints for assets with 6, 9 and 18 decimals,
the 15-digit integer boundary, malformed input, leading zeros, correction and
changing/resetting filters. Verification on 2026-11-25 passed for feature-swap-impl
compilation, 69 targeted tests covering input filters, slippage and Exchanger A, and root ktlint.
This prepares the shared widget; applying Exchanger A limits to a live form is
still pending. The calculated opposite field must preserve the backend estimate,
which can use more fractional digits than allowed for user requests. Max rounding
and validation when changing a selected asset also remain part of form integration.
No device or live-service verification was performed. Changes remain uncommitted.

### Jira scope check — 2026-11-25

NW-2500 remains In Progress. Its full scope includes create/status transport,
general Token select/router integration, service-failure behavior and region
restrictions. Assets/quote transport and the release-1 catalogue are implemented.
Support for additional pairs in the general router and the full Unavailable group remain release 2;
therefore the full Jira task cannot be closed with the release-1 subset alone.
NW-2524 (access-check) and NW-2525 (Cloudflare) are still To Do in Jira. Input
constraints in the fourth increment belong to NW-2501, not completion of NW-2500.

### Fifth implementation increment — shared token selection (NW-2500)

Swaps passes the selected asset, opposite asset, edited side and wallet to the
existing token picker. SwapTokenSelectionCatalogue combines on-chain availability
with directed Exchanger A pairs. The picker applies wallet balances, sections,
network filters and search to the resulting list. When the optional service is
slow or unavailable, on-chain rows remain available. Selecting either side
rechecks the ordered pair before deciding whether to clear the opposite asset.

Exchanger A currently contributes only Asset Hub → native TAO pairs. Quoting
the selected pair on the native form, country access checks and live verification
remain pending.

Verification on 2026-11-25 passed for the debug app build, root ktlint, all
28 feature-assets unit tests and the 42 targeted Exchanger A unit tests.

### Superseded prototype — separate quote routing (NW-2500)

The previous prototype requested an on-chain quote first. The shared graph integration above replaces this approach. Only an explicit
NoRoute result triggers an Exchanger A catalogue check and, for an eligible
ordered pair, a provider quote. Pay and Receive requests preserve the wallet,
edited side and entered amount. The form fills the opposite amount field and reports provider limits. Provider service errors offer
manual retry. On-chain errors and insufficient liquidity keep their original
meaning. Provider quotes cannot enter on-chain fee estimation or confirmation.

Provider-specific input filters, Max with the deposit fee, access-check,
Review and order execution remain pending. Device and live-service verification
are separate from the debug build and JVM checks.
