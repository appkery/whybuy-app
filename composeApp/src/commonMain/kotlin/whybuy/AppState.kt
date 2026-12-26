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

val <T> Load<T>.valueOrNull: T? get() = (this as? Load.Ready)?.value

enum class Period(val label: String, val length: DatePeriod) {
    WEEK("1주", DatePeriod(days = 7)),
    MONTH("1개월", DatePeriod(months = 1)),
    QUARTER("3개월", DatePeriod(months = 3)),
    YEAR("1년", DatePeriod(years = 1)),
}

enum class Tab(val label: String) { HOLDINGS("보유 종목"), TRADES("거래 내역") }

data class Session(val label: String, val account: String, val source: AccountSource, val sample: Boolean)

/** 메모를 적을 대상. 종목 전체 또는 거래 한 건. */
data class MemoTarget(val key: String, val stockKey: String, val title: String, val subtitle: String)

class AppState(
    private val scope: CoroutineScope,
    private val credentialStore: CredentialStore,
    private val memoStore: MemoStore,
    private val connectSource: (Credentials) -> AccountSource,
    private val today: () -> LocalDate = {
        // 키움의 조회 기준일은 한국 시간이다.
        Clock.System.now().toLocalDateTime(TimeZone.of("Asia/Seoul")).date
    },
) {
    var session by mutableStateOf<Session?>(null); private set
    var starting by mutableStateOf(true); private set
    var connecting by mutableStateOf(false); private set
    var connectError by mutableStateOf<String?>(null); private set

    var domestic by mutableStateOf<Load<DomesticAccount>>(Load.Loading); private set
    var overseas by mutableStateOf<Load<OverseasAccount>>(Load.Loading); private set
    var trades by mutableStateOf<Map<Market, Load<TradePage>>>(emptyMap()); private set
    var period by mutableStateOf(Period.MONTH); private set
    var tab by mutableStateOf(Tab.HOLDINGS); private set
    var selected by mutableStateOf<MemoTarget?>(null)

    var memos by mutableStateOf<Map<String, Memo>>(emptyMap()); private set
    var memoError by mutableStateOf<String?>(null); private set

    val persistentKeys get() = credentialStore.persistent
    val refreshing
        get() = domestic is Load.Loading || overseas is Load.Loading || trades.values.any { it is Load.Loading }

    private var accountJob: Job? = null
    private var tradesJob: Job? = null
    private var memoJob: Job? = null
    private var memoWritable = true

    fun start() {
        scope.launch {
            val saved = attempt { credentialStore.load() }
            starting = false
            saved.onSuccess { if (it != null) connect(it, remember = false) }
                .onFailure { connectError = it.message }
        }
    }

    fun connect(credentials: Credentials, remember: Boolean = true) {
        if (connecting) return
        connecting = true
        connectError = null
        scope.launch {
            attempt {
                val source = connectSource(credentials)
                val account = source.accountNumber()
                if (remember) credentialStore.save(credentials)
                Session(credentials.server.label, account, source, sample = false)
            }.onSuccess(::open).onFailure { connectError = it.message }
            connecting = false
        }
    }

    fun openSample() = open(Session("샘플", "0000000000", SampleAccountSource(today()), sample = true))

    /** 저장된 키를 지우고 연결 화면으로 돌아간다. 메모는 그대로 둔다. */
    fun disconnect() {
        val wasSample = session?.sample == true
        flushMemos()
        accountJob?.cancel()
        tradesJob?.cancel()
        session = null
        selected = null
        if (!wasSample) scope.launch {
            attempt { credentialStore.clear() }.onFailure { connectError = it.message }
        }
    }

    private fun open(next: Session) {
        session = next
        selected = null
        tab = Tab.HOLDINGS
        memoError = null
        memoWritable = !next.sample
        memos = if (next.sample) emptyMap() else try {
            memoStore.load().associateBy { it.key }
        } catch (e: Exception) {
            // 읽지 못한 파일을 빈 내용으로 덮어쓰지 않는다.
            memoWritable = false
            memoError = "메모 파일을 읽지 못해 저장을 멈췄습니다. ${e.message.orEmpty()}"
            emptyMap()
        }
        refresh()
    }

    fun refresh() {
        val source = session?.source ?: return
        accountJob?.cancel()
        domestic = Load.Loading
        overseas = Load.Loading
        accountJob = scope.launch {
            domestic = load { source.domestic() }
            overseas = load { source.overseas() }
        }
        loadTrades()
    }

    fun show(next: Tab) {
        tab = next
        selected = null
    }

    fun changePeriod(next: Period) {
        period = next
        loadTrades()
    }

    private fun loadTrades() {
        val source = session?.source ?: return
        tradesJob?.cancel()
        trades = Market.entries.associateWith { Load.Loading }
        val to = today()
        val from = to.minus(period.length)
        tradesJob = scope.launch {
            for (market in Market.entries) {
                val result = load { source.trades(market, from, to) }
                trades = trades + (market to result)
            }
        }
    }

    fun target(holding: Holding) =
        MemoTarget(holding.stockKey, holding.stockKey, holding.name, "${holding.market.label} · ${holding.symbol}")

    fun target(trade: Trade) = MemoTarget(
        // 거래번호는 계좌마다 다시 시작하므로 계좌를 구분하는 값을 함께 넣는다.
        key = "trade:${session?.accountTag}:${trade.key}",
        stockKey = trade.stockKey,
        title = trade.name,
        subtitle = "${formatDate(trade.date)} ${trade.side.label} · ${formatQuantity(trade.quantity)}주",
    )

    private val Session.accountTag get() = "$label:$account".hashCode().toUInt().toString(16)

    fun memoText(key: String) = memos[key]?.text.orEmpty()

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
