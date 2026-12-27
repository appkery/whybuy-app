package whybuy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

/** 화면 한 구역의 상태. 국내와 미국 중 한쪽이 실패해도 다른 쪽은 보여준다. */
sealed interface Load<out T> {
    data object Loading : Load<Nothing>
    data class Ready<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

val <T> Load<T>?.valueOrNull: T? get() = (this as? Load.Ready)?.value

enum class Period(val label: String, val length: DatePeriod) {
    WEEK("1주", DatePeriod(days = 7)),
    MONTH("1개월", DatePeriod(months = 1)),
    QUARTER("3개월", DatePeriod(months = 3)),
    YEAR("1년", DatePeriod(years = 1)),
}

enum class Tab(val label: String) { HOLDINGS("보유 종목"), TRADES("거래 내역") }

/** 연결한 계좌 하나. [pension]이 있으면 직접 적은 IRP, [members]가 있으면 그 계좌들을 합친 것이고, 모두 없으면 샘플이다. */
data class Session(
    val label: String,
    val account: String,
    val source: AccountSource,
    val credentials: Credentials?,
    val members: List<Session> = emptyList(),
    val pension: PensionAccount? = null,
) {
    val combined get() = members.isNotEmpty()
    val sample get() = credentials == null && pension == null && !combined
    val broker get() = credentials?.broker
    val markets get() = source.markets
    /** 거래 내역을 조회할 시장. 직접 적은 IRP에는 거래 내역이 없다. */
    val tradeMarkets: List<Market>
        get() = when {
            pension != null -> emptyList()
            combined -> markets.filter { market -> members.any { market in it.tradeMarkets } }
            else -> markets
        }
    val maskedNumber: String
        get() {
            if (broker?.exchange == true || pension != null) return ""
            // 한국투자증권은 앞 8자리가 같고 끝 2자리(상품 코드)만 다른 계좌를 함께 쓸 수 있다.
            val product = if (broker == Broker.KIS) "-" + account.takeLast(2) else ""
            return maskAccount(account) + product
        }
    val shortName get() = pension?.let { "${it.institution} IRP" } ?: "${broker?.label.orEmpty()} $maskedNumber".trim()
    fun sameAccount(other: Session) = broker == other.broker && label == other.label && account == other.account
}

/** 메모를 적을 대상. 종목 전체 또는 거래 한 건. 종목 전체면 [trade]가 없다. */
data class MemoTarget(
    val key: String,
    val stockKey: String,
    val title: String,
    val subtitle: String,
    val trade: Trade? = null,
)

class AppState(
    private val scope: CoroutineScope,
    private val credentialStore: CredentialStore,
    private val memoStore: MemoStore,
    private val connectSource: (Credentials) -> AccountSource,
    private val today: () -> LocalDate = {
        // 증권사의 조회 기준일은 한국 시간이다.
        Clock.System.now().toLocalDateTime(TimeZone.of("Asia/Seoul")).date
    },
    private val webUrl: String = WEB_URL,
    private val pensionStore: PensionStore = SessionPensionStore(),
    /** 이 컴퓨터에서 스크린샷을 읽을 수 없으면 null이다. */
    val screenshotReader: ScreenshotReader? = null,
    /** 없으면 백업과 복원을 보여주지 않는다. */
    val backupFiles: BackupFiles? = null,
) {
    /** 키로 연결한 계좌. */
    private var connected by mutableStateOf<List<Session>>(emptyList())
    /** 직접 적은 IRP. */
    private var pensions by mutableStateOf<List<Session>>(emptyList())
    val accounts get() = connected + pensions
    /** 합쳐 볼 수 있는 계좌. 모의투자의 가상 금액은 실제 자산과 더하지 않는다. */
    val combinable get() = accounts.filter { it.credentials?.server == Server.REAL || it.pension != null }
    /** 지금 보고 있는 계좌. */
    var session by mutableStateOf<Session?>(null); private set
    /** 계좌를 보다가 추가 화면을 연 상태. */
    var adding by mutableStateOf(false); private set
    /** 이름이나 금액을 고치고 있는 IRP. */
    var editing by mutableStateOf<Session?>(null); private set
    /** 열어 둔 백업 창의 탭. 닫혀 있으면 null이다. */
    var backupTab by mutableStateOf<BackupTab?>(null); private set
    var starting by mutableStateOf(true); private set
    var connecting by mutableStateOf(false); private set
    var connectError by mutableStateOf<String?>(null); private set

    // 보고 있는 계좌가 거래하지 않는 시장은 null이다.
    var domestic by mutableStateOf<Load<DomesticAccount>?>(null); private set
    var overseas by mutableStateOf<Load<OverseasAccount>?>(null); private set
    var crypto by mutableStateOf<Load<CryptoAccount>?>(null); private set
    var trades by mutableStateOf<Map<Market, Load<TradePage>>>(emptyMap()); private set
    var period by mutableStateOf(Period.MONTH); private set
    var tab by mutableStateOf(Tab.HOLDINGS); private set
    var selected by mutableStateOf<MemoTarget?>(null)
    /** 직접 접거나(true) 펼친(false) 시장. 보유 종목과 거래 내역, 모든 계좌가 함께 쓴다. */
    private var folds by mutableStateOf<Map<Market, Boolean>>(emptyMap())
    /** 보유 종목의 정렬. null이면 증권사가 준 순서다. */
    var sort by mutableStateOf<HoldingSort?>(null); private set

    var memos by mutableStateOf<Map<String, Memo>>(emptyMap()); private set
    var memoError by mutableStateOf<String?>(null); private set

    val keyLocation get() = credentialStore.location
    val refreshing
        get() = domestic is Load.Loading || overseas is Load.Loading || crypto is Load.Loading ||
            trades.values.any { it is Load.Loading }

    private val accountsLock = Mutex()
    private var accountsLoaded = false
    private var accountJob: Job? = null
    private var tradesJob: Job? = null
    private var memoJob: Job? = null
    private var memoWritable = true
    private var pensionsLoaded = false

    fun start() {
        scope.launch {
            attempt { accountsLock.withLock { loadAccounts() } }.onFailure { connectError = it.message }
            attempt { loadPensions() }.onFailure { connectError = it.message }
            openDefault()
            starting = false
        }
    }

    /** 계좌를 추가하고 연다. 이미 있는 계좌면 키만 새것으로 바꾼다. */
    fun connect(credentials: Credentials) {
        if (connecting) return
        connecting = true
        connectError = null
        scope.launch {
            attempt {
                val source = connectSource(credentials)
                val added = Session(credentials.server.label, source.accountNumber(), source, credentials)
                updateAccounts { current ->
                    if (current.any { it.sameAccount(added) }) current.map { if (it.sameAccount(added)) added else it }
                    else current + added
                }
                added
            }.onSuccess {
                connectError = null
                adding = false
                open(it)
            }.onFailure { connectError = it.message }
            connecting = false
        }
    }

    val currentDate get() = today()

    /** 직접 적은 IRP를 저장하고 연다. [replacing]이 있으면 그 IRP를 고친 것이다. */
    fun savePension(account: PensionAccount, replacing: Session? = null) {
        connectError = null
        scope.launch {
            attempt {
                val added = pensionSession(account)
                updatePensions { current ->
                    val others = current.filterNot { replacing != null && it.sameAccount(replacing) }
                    if (others.any { it.sameAccount(added) }) error("${account.institution} IRP는 이미 있습니다. 계좌 목록에서 골라 고치세요.")
                    if (others.size == current.size) current + added
                    else current.map { if (it.sameAccount(replacing!!)) added else it }
                }
                added
            }.onSuccess {
                adding = false
                editing = null
                open(it)
            }.onFailure { connectError = it.message }
        }
    }

    fun startEditing() {
        connectError = null
        editing = session?.takeIf { it.pension != null }
    }

    fun cancelEditing() {
        connectError = null
        editing = null
    }

    private fun pensionSession(account: PensionAccount) =
        Session("IRP", account.institution, PensionSource(account), credentials = null, pension = account)

    /** 읽지 못한 파일을 덮어쓰지 않도록, 저장하기 전에 반드시 한 번은 읽는다. */
    private fun loadPensions() {
        if (pensionsLoaded) return
        pensions = try {
            pensionStore.load().map(::pensionSession)
        } catch (e: Exception) {
            throw IllegalStateException("IRP 파일을 읽지 못했습니다. ${e.message.orEmpty()}", e)
        }
        pensionsLoaded = true
    }

    private fun updatePensions(change: (List<Session>) -> List<Session>) {
        loadPensions()
        val next = change(pensions)
        try {
            pensionStore.save(next.mapNotNull { it.pension })
        } catch (e: Exception) {
            throw IllegalStateException("IRP를 저장하지 못했습니다. ${e.message.orEmpty()}", e)
        }
        pensions = next
    }

    fun startAdding() {
        connectError = null
        adding = true
    }

    fun cancelAdding() {
        if (connecting) return
        connectError = null
        adding = false
    }

    fun switchTo(account: Session) {
        if (session?.sameAccount(account) != true) open(account)
    }

    /** 실전투자 계좌와 IRP를 모두 합쳐서 연다. */
    fun showCombined() {
        val members = combinable
        if (members.size < 2 || session?.members == members) return
        open(Session("모든 계좌", "", CombinedAccountSource(members), credentials = null, members = members))
    }

    /** 합칠 계좌가 둘 이상이면 모든 계좌를, 아니면 첫 계좌를 연다. */
    private fun openDefault() {
        if (combinable.size >= 2) showCombined() else accounts.firstOrNull()?.let(::open) ?: close()
    }

    fun openSample() = open(Session("샘플", "0000000000", SampleAccountSource(today()), credentials = null))

    /** 보고 있는 계좌의 키나 직접 적은 IRP를 지우고 남은 계좌를 연다. 메모는 그대로 둔다. */
    fun disconnect() {
        val target = session ?: return
        if (target.combined) return
        flushMemos()
        if (target.sample) return close()
        connectError = null
        scope.launch {
            attempt {
                if (target.pension != null) updatePensions { current -> current.filterNot { it.sameAccount(target) } }
                else updateAccounts { current -> current.filterNot { it.sameAccount(target) } }
            }
                .onSuccess {
                    // 지우는 동안 다른 계좌로 옮겨 갔으면 그 화면을 유지한다.
                    val current = session ?: return@onSuccess
                    // 합쳐 보던 계좌가 빠졌으면 남은 계좌로 다시 합친다.
                    if (current.sameAccount(target) || current.members.any { it.sameAccount(target) }) openDefault()
                }
                .onFailure { connectError = it.message }
        }
    }

    /**
     * 저장된 계좌를 한 번 읽는다. 키체인 접근이 거부되면 다음에 다시 읽는다.
     * 읽지 못한 채 저장하면 다른 계좌의 키까지 지워지기 때문이다.
     */
    private suspend fun loadAccounts() {
        if (accountsLoaded) return
        val saved = try {
            credentialStore.load()
        } catch (e: CorruptCredentialsException) {
            accountsLoaded = true
            throw e
        }
        connected = saved.mapNotNull { (credentials, number) ->
            val source = connectSource(credentials)
            val known = if (number.isNotBlank()) number else attempt { source.accountNumber() }
                .onFailure { connectError = it.message }.getOrNull()
            known?.let { Session(credentials.server.label, it, source, credentials) }
        }
        accountsLoaded = true
        if (connected.size == saved.size && saved.any { it.number.isBlank() }) saveAccounts(connected)
    }

    private suspend fun updateAccounts(change: (List<Session>) -> List<Session>) = accountsLock.withLock {
        loadAccounts()
        val next = change(connected)
        saveAccounts(next)
        connected = next
    }

    private suspend fun saveAccounts(list: List<Session>) =
        credentialStore.save(list.mapNotNull { session -> session.credentials?.let { SavedAccount(it, session.account) } })

    private fun close() {
        accountJob?.cancel()
        tradesJob?.cancel()
        session = null
        selected = null
    }

    private fun open(next: Session) {
        flushMemos()
        val previous = session
        session = next
        selected = null
        // 메모는 모든 계좌가 함께 쓰므로 계좌를 바꿀 때는 다시 읽지 않는다.
        if (previous == null || previous.sample || next.sample) {
            tab = Tab.HOLDINGS
            openMemos(next.sample)
        }
        if (next.pension != null) tab = Tab.HOLDINGS
        refresh()
    }

    private fun openMemos(sample: Boolean) {
        memoError = null
        memoWritable = !sample
        memos = if (sample) emptyMap() else try {
            memoStore.load().associateBy { it.key }
        } catch (e: Exception) {
            // 읽지 못한 파일을 빈 내용으로 덮어쓰지 않는다.
            memoWritable = false
            memoError = "메모 파일을 읽지 못해 저장을 멈췄습니다. ${e.message.orEmpty()}"
            emptyMap()
        }
    }

    fun refresh() {
        val source = session?.source ?: return
        accountJob?.cancel()
        fun loading(market: Market) = if (market in source.markets) Load.Loading else null
        domestic = loading(Market.KR)
        overseas = loading(Market.US)
        crypto = loading(Market.CRYPTO)
        accountJob = scope.launch {
            if (domestic != null) domestic = load { source.domestic() }
            if (overseas != null) overseas = load { source.overseas() }
            if (crypto != null) crypto = load { source.crypto() }
        }
        loadTrades()
    }

    fun show(next: Tab) {
        tab = next
        selected = null
    }

    /** 같은 열을 다시 누르면 방향을 뒤집고, 한 번 더 누르면 원래 순서로 돌린다. 이름은 가나다순, 숫자는 큰 순서부터다. */
    fun sortBy(column: HoldingColumn) {
        val current = sort?.takeIf { it.column == column }
        val descendingFirst = column != HoldingColumn.NAME
        sort = when (current?.descending) {
            null -> HoldingSort(column, descendingFirst)
            descendingFirst -> HoldingSort(column, !descendingFirst)
            else -> null
        }
    }

    /** 직접 접거나 펼치지 않았으면 보여줄 내용이 없는([empty]) 시장만 접는다. */
    fun isCollapsed(market: Market, empty: Boolean) = folds[market] ?: empty

    fun toggle(market: Market, empty: Boolean) {
        val next = !isCollapsed(market, empty)
        // 기본 상태로 돌아오면 기록을 지워, 나중에 내용이 생기거나 없어질 때 다시 따라가게 한다.
        folds = if (next == empty) folds - market else folds + (market to next)
    }

    fun changePeriod(next: Period) {
        period = next
        loadTrades()
    }

    private fun loadTrades() {
        val session = session ?: return
        val source = session.source
        tradesJob?.cancel()
        val markets = session.tradeMarkets
        trades = markets.associateWith { Load.Loading }
        val to = today()
        val from = to.minus(period.length)
        tradesJob = scope.launch {
            for (market in markets) {
                val result = load { source.trades(market, from, to) }
                trades = trades + (market to result)
            }
        }
    }

    fun target(holding: Holding) =
        MemoTarget(holding.stockKey, holding.stockKey, holding.name, "${holding.group.label} · ${holding.caption}")

    fun target(trade: Trade) = MemoTarget(
        // 거래번호는 계좌마다 다시 시작하므로 계좌를 구분하는 값을 함께 넣는다.
        key = "trade:${(trade.account ?: session)?.accountTag}:${trade.key}",
        stockKey = trade.stockKey,
        title = trade.name,
        subtitle = "${formatDate(trade.date)} ${trade.side.label} · ${formatQuantity(trade.quantity)}${trade.market.unit}",
        trade = trade,
    )

    private val Session.accountTag: String
        get() {
            // 이미 저장된 메모와 이어지도록 키움은 증권사 이름을 넣지 않던 형식을 유지한다.
            val prefix = when (broker) {
                Broker.KIWOOM, null -> ""
                else -> "$broker:"
            }
            return "$prefix$label:$account".hashCode().toUInt().toString(16)
        }

    fun memoText(key: String) = memos[key]?.text.orEmpty()

    /** 웹에는 모의투자 표시가 없어 실전투자 거래만 보낸다. */
    fun journalLink(target: MemoTarget): String? {
        val trade = target.trade ?: return null
        // 웹은 코인 가격을 원화로만 적는다. BTC나 USDT로 거래한 가격을 보내면 원화로 읽힌다.
        if (trade.market == Market.CRYPTO && trade.currency != "KRW") return null
        if ((trade.account ?: session)?.credentials?.server != Server.REAL || trade.side == TradeSide.OTHER) return null
        if (trade.price <= 0 || trade.quantity <= 0) return null
        // 웹의 매도에는 이유를 적는 칸이 없다.
        val reason = if (trade.side == TradeSide.SELL) "" else memoText(target.key).ifBlank { memoText(target.stockKey) }
        return journalLink(webUrl, trade, reason)
    }

    fun tradeMemos(stockKey: String) =
        memos.values.filter { it.stockKey == stockKey && it.key != stockKey }.sortedByDescending { it.title }

    fun editMemo(target: MemoTarget, text: String) {
        memos = if (text.isBlank()) memos - target.key
        else memos + (target.key to Memo(target.key, target.stockKey, target.subtitle, text))
        if (!memoWritable) return
        memoJob?.cancel()
        memoJob = scope.launch {
            delay(400.milliseconds)
            writeMemos()
        }
    }

    /** 아직 저장하지 않은 메모가 있으면 바로 저장한다. 앱을 닫기 전에 부른다. */
    fun flushMemos() {
        if (memoJob?.isActive == true) {
            memoJob?.cancel()
            writeMemos()
        }
    }

    private fun writeMemos() {
        memoError = try {
            memoStore.save(memos.values.toList())
            null
        } catch (e: Exception) {
            "메모를 저장하지 못했습니다. ${e.message.orEmpty()}"
        }
    }

    fun openBackup(tab: BackupTab) { backupTab = tab }

    fun closeBackup() { backupTab = null }

    /** 저장된 메모. 계좌를 보고 있지 않으면 [memos]가 비어 있거나 샘플의 메모라 파일에서 읽는다. */
    private fun savedMemos(): Map<String, Memo> {
        flushMemos()
        if (session?.sample == false) {
            check(memoWritable) { memoError.orEmpty() }
            return memos
        }
        return try {
            memoStore.load().associateBy { it.key }
        } catch (e: Exception) {
            throw IllegalStateException("메모 파일을 읽지 못했습니다. ${e.message.orEmpty()}", e)
        }
    }

    /** 읽지 못한 파일이 있으면 일부만 담지 않고 예외를 던진다. */
    fun createBackup(): Backup {
        loadPensions()
        val backup = Backup(today(), savedMemos().values.toList(), pensions.mapNotNull { it.pension })
        check(backup.memos.isNotEmpty() || backup.pensions.isNotEmpty()) { "백업할 메모나 IRP가 없습니다." }
        return backup
    }

    fun compareBackup(backup: Backup): BackupDifference {
        loadPensions()
        return backup.compareWith(savedMemos(), pensions.mapNotNull { it.pension })
    }

    /** 백업에만 있는 것을 더한다. 양쪽의 내용이 다르면 [replace]일 때만 백업의 것으로 바꾼다. */
    fun restore(backup: Backup, replace: Boolean) {
        val difference = compareBackup(backup)
        val newMemos = difference.newMemos + if (replace) difference.changedMemos else emptyList()
        if (newMemos.isNotEmpty()) {
            val next = savedMemos() + newMemos.associateBy { it.key }
            try {
                memoStore.save(next.values.toList())
            } catch (e: Exception) {
                throw IllegalStateException("메모를 저장하지 못했습니다. ${e.message.orEmpty()}", e)
            }
            if (session?.sample == false) {
                memos = next
                memoError = null
            }
        }
        val newPensions = (difference.newPensions + if (replace) difference.changedPensions else emptyList()).map(::pensionSession)
        if (newPensions.isEmpty()) return
        updatePensions { current ->
            current.map { old -> newPensions.find { it.sameAccount(old) } ?: old } +
                newPensions.filter { new -> current.none { it.sameAccount(new) } }
        }
        // 보고 있던 화면에 복원한 IRP가 나오게 다시 연다.
        val current = session
        when {
            current == null -> openDefault()
            current.combined -> showCombined()
            else -> newPensions.find { it.sameAccount(current) }?.let(::open)
        }
    }

    private suspend fun <T> load(block: suspend () -> T): Load<T> =
        attempt(block).fold({ Load.Ready(it) }, { Load.Failed(it.message ?: "불러오지 못했습니다.") })

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
