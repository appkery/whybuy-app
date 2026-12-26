package whybuy

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.LocalDate

/** 여러 계좌를 한 계좌처럼 합쳐 보여준다. 일부 계좌가 실패하면 나머지만 합치고 실패한 계좌를 missing에 남긴다. */
class CombinedAccountSource(private val members: List<Session>) : AccountSource {
    override val markets = Market.entries.filter { market -> members.any { market in it.markets } }

    override suspend fun accountNumber() = ""

    override suspend fun domestic(): DomesticAccount {
        val (loaded, missing) = fetch(Market.KR) { it.domestic() }
        val accounts = loaded.map { it.second }
        return DomesticAccount(
            deposit = accounts.mapNotNull { it.deposit }.sumOrNull(),
            depositD2 = accounts.mapNotNull { it.depositD2 }.sumOrNull(),
            orderable = accounts.mapNotNull { it.orderable }.sumOrNull(),
            invested = accounts.sumOf { it.invested },
            value = accounts.sumOf { it.value },
            profit = accounts.sumOf { it.profit },
            holdings = mergeHoldings(loaded.map { (session, account) -> session to account.holdings }),
            missing = missing,
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val (loaded, missing) = fetch(Market.US) { it.overseas() }
        val accounts = loaded.map { it.second }
        return OverseasAccount(
            cash = accounts.flatMap { it.cash }.groupBy { it.currency }
                .map { (currency, cash) -> ForeignCash(currency, cash.sumOf { it.amount }) },
            investedKrw = accounts.sumOf { it.investedKrw },
            valueUsd = accounts.sumOf { it.valueUsd },
            valueKrw = accounts.sumOf { it.valueKrw },
            profitKrw = accounts.sumOf { it.profitKrw },
            holdings = mergeHoldings(loaded.map { (session, account) -> session to account.holdings }),
            missing = missing,
        )
    }

    override suspend fun crypto(): CryptoAccount {
        val (loaded, missing) = fetch(Market.CRYPTO) { it.crypto() }
        val accounts = loaded.map { it.second }
        return CryptoAccount(
            cash = accounts.sumOf { it.cash },
            orderable = accounts.sumOf { it.orderable },
            invested = accounts.sumOf { it.invested },
            value = accounts.sumOf { it.value },
            profit = accounts.sumOf { it.profit },
            holdings = mergeHoldings(loaded.map { (session, account) -> session to account.holdings }),
            unpriced = accounts.flatMap { it.unpriced }.distinct(),
            missing = missing,
        )
    }

    override suspend fun pension(): PensionBalance {
        val (loaded, missing) = fetch(Market.PENSION) { it.pension() }
        val accounts = loaded.map { it.second }
        return PensionBalance(
            invested = accounts.sumOf { it.invested },
            value = accounts.sumOf { it.value },
            profit = accounts.sumOf { it.profit },
            holdings = mergeHoldings(loaded.map { (session, account) -> session to account.holdings }),
            missing = missing,
        )
    }

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        val (loaded, missing) = fetch(market) { it.trades(market, from, to) }
        return TradePage(
            trades = loaded.flatMap { (session, page) -> page.trades.map { it.copy(account = session) } }
                .sortedByDescending { it.date },
            truncated = loaded.any { it.second.truncated },
            missing = missing,
        )
    }

    /** 요청 제한은 계좌의 키마다 따로 걸리므로 계좌끼리는 동시에 조회한다. */
    private suspend fun <T> fetch(
        market: Market,
        block: suspend (AccountSource) -> T,
    ): Pair<List<Pair<Session, T>>, List<String>> {
        val members = members.filter { market in it.markets }
        val results = coroutineScope {
            members.map { session ->
                async {
                    session to try {
                        Result.success(block(session.source))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                }
            }.awaitAll()
        }
        val missing = results.mapNotNull { (session, result) ->
            result.exceptionOrNull()?.let { "${session.shortName}: ${it.message ?: "불러오지 못했습니다."}" }
        }
        if (missing.size == members.size) error(missing.joinToString("\n"))
        return results.mapNotNull { (session, result) ->
            if (result.isSuccess) session to result.getOrThrow() else null
        } to missing
    }
}

/** 같은 종목은 한 줄로 합치고 평가금액이 큰 순서로 놓는다. */
private fun mergeHoldings(accounts: List<Pair<Session, List<Holding>>>): List<Holding> =
    accounts.flatMap { (session, holdings) -> holdings.map { it.copy(accounts = listOf(session)) } }
        .groupBy { it.stockKey }.values
        .map { rows ->
            val first = rows.first()
            if (rows.size == 1) return@map first
            val quantity = rows.sumOf { it.quantity }
            val invested = rows.sumOf { it.averagePrice * it.quantity }
            val profit = rows.sumOf { it.profit }
            // 입금받은 코인은 산 가격을 모르므로 평균 단가 계산에서 뺀다.
            val bought = rows.filter { it.market != Market.CRYPTO || it.averagePrice > 0 }.sumOf { it.quantity }
            first.copy(
                quantity = quantity,
                averagePrice = if (bought > 0) invested / bought else 0.0,
                value = rows.sumOf { it.value },
                profit = profit,
                profitRate = if (invested > 0) profit / invested * 100 else 0.0,
                valueKrw = rows.sumOf { it.valueKrw },
                lot = "",
                accounts = rows.flatMap { it.accounts }.distinct(),
            )
        }
        .sortedByDescending { it.valueKrw }

/** 아는 값만 더한다. 아무 계좌도 알려주지 않았으면 null이다. */
private fun List<Double>.sumOrNull() = if (isEmpty()) null else sum()
