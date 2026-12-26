package whybuy

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.LocalDate

/** 여러 계좌를 한 계좌처럼 합쳐 보여준다. 일부 계좌가 실패하면 나머지만 합치고 실패한 계좌를 missing에 남긴다. */
class CombinedAccountSource(private val members: List<Session>) : AccountSource {
    override suspend fun accountNumber() = ""

    override suspend fun domestic(): DomesticAccount {
        val (loaded, missing) = fetch { it.domestic() }
        val accounts = loaded.map { it.second }
        return DomesticAccount(
            deposit = accounts.sumOf { it.deposit },
            depositD2 = accounts.sumOf { it.depositD2 },
            orderable = accounts.sumOf { it.orderable },
            invested = accounts.sumOf { it.invested },
            value = accounts.sumOf { it.value },
            profit = accounts.sumOf { it.profit },
            holdings = mergeHoldings(loaded.map { (session, account) -> session to account.holdings }),
            missing = missing,
        )
    }

    override suspend fun overseas(): OverseasAccount {
        val (loaded, missing) = fetch { it.overseas() }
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

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        val (loaded, missing) = fetch { it.trades(market, from, to) }
        return TradePage(
            trades = loaded.flatMap { (session, page) -> page.trades.map { it.copy(account = session) } }
                .sortedByDescending { it.date },
            truncated = loaded.any { it.second.truncated },
            missing = missing,
        )
    }

    /** 요청 제한은 계좌의 키마다 따로 걸리므로 계좌끼리는 동시에 조회한다. */
    private suspend fun <T> fetch(block: suspend (AccountSource) -> T): Pair<List<Pair<Session, T>>, List<String>> {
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
            first.copy(
                quantity = quantity,
                averagePrice = if (quantity > 0) invested / quantity else 0.0,
                value = rows.sumOf { it.value },
                profit = profit,
                profitRate = if (invested > 0) profit / invested * 100 else 0.0,
                valueKrw = rows.sumOf { it.valueKrw },
                lot = "",
                accounts = rows.flatMap { it.accounts }.distinct(),
            )
        }
        .sortedByDescending { it.valueKrw }
