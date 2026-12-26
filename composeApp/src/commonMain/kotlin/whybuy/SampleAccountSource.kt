package whybuy

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

/** 키 없이 화면을 둘러보기 위한 가상 데이터. 실제 시세가 아니다. */
class SampleAccountSource(private val today: LocalDate) : AccountSource {
    private val krHoldings = listOf(
        krw("005930", "삼성전자", 120, 68_400, 81_200),
        krw("035420", "NAVER", 15, 214_000, 187_500),
        krw("069500", "KODEX 200", 80, 41_350, 46_120),
    )
    private val usHoldings = listOf(
        usd("AAPL", "애플", 24, 192.40, 231.15),
        usd("KO", "코카콜라", 60, 63.10, 61.85),
    )

    private val coins = listOf(
        coin("BTC", "비트코인", 0.0425, 98_400_000.0, 131_200_000.0),
        coin("XRP", "리플", 850.0, 3_120.0, 2_875.0),
    )

    private val irp = PensionSource(
        PensionAccount(
            "샘플은행", today,
            listOf(
                PensionProduct("sample-deposit", "정기예금 1년", 10_000_000, 10_240_000),
                PensionProduct("sample-us", "미국 S&P500 인덱스", 6_000_000, 6_870_000),
            ),
        ),
    )

    override val markets = Market.entries

    override suspend fun accountNumber() = "0000000000"

    override suspend fun domestic() = irp.domestic().let { irp -> DomesticAccount(
        deposit = 3_250_000.0,
        depositD2 = 2_840_000.0,
        orderable = 2_840_000.0,
        invested = krHoldings.sumOf { it.averagePrice * it.quantity } + irp.invested,
        value = krHoldings.sumOf { it.value } + irp.value,
        profit = krHoldings.sumOf { it.profit } + irp.profit,
        holdings = krHoldings + irp.holdings,
    ) }

    override suspend fun overseas() = irp.overseas().let { irp -> OverseasAccount(
        cash = listOf(ForeignCash("USD", 1_284.52)),
        investedKrw = usHoldings.sumOf { it.averagePrice * it.quantity } * RATE + irp.investedKrw,
        valueUsd = usHoldings.sumOf { it.value },
        valueKrw = usHoldings.sumOf { it.valueKrw } + irp.valueKrw,
        profitKrw = usHoldings.sumOf { it.profit } * RATE + irp.profitKrw,
        holdings = usHoldings + irp.holdings,
    ) }

    override suspend fun crypto() = CryptoAccount(
        cash = 640_000.0,
        orderable = 640_000.0,
        invested = coins.sumOf { it.averagePrice * it.quantity },
        value = coins.sumOf { it.value },
        profit = coins.sumOf { it.profit },
        holdings = coins,
    )

    override suspend fun trades(market: Market, from: LocalDate, to: LocalDate): TradePage {
        val all = when (market) {
            Market.KR -> listOf(
                trade(market, 4, "005930", "삼성전자", TradeSide.BUY, 20.0, 79_800.0),
                trade(market, 18, "035420", "NAVER", TradeSide.BUY, 15.0, 214_000.0),
                trade(market, 26, "000660", "SK하이닉스", TradeSide.SELL, 5.0, 241_500.0),
                trade(market, 71, "069500", "KODEX 200", TradeSide.BUY, 80.0, 41_350.0),
            )
            Market.US -> listOf(
                trade(market, 6, "AAPL", "애플", TradeSide.BUY, 4.0, 226.30),
                trade(market, 22, "KO", "코카콜라", TradeSide.BUY, 60.0, 63.10),
            )
            Market.CRYPTO -> listOf(
                trade(market, 9, "BTC", "비트코인", TradeSide.BUY, 0.0125, 127_500_000.0),
                trade(market, 33, "XRP", "리플", TradeSide.BUY, 850.0, 3_120.0),
            )
        }
        val range = from.toString().replace("-", "")..to.toString().replace("-", "")
        return TradePage(all.filter { it.date in range }, truncated = false)
    }

    private fun trade(
        market: Market, daysAgo: Int, symbol: String, name: String,
        side: TradeSide, quantity: Double, price: Double,
    ) = Trade(
        market = market,
        date = today.minus(DatePeriod(days = daysAgo)).toString().replace("-", ""),
        number = "$daysAgo", symbol = symbol, name = name, side = side, description = side.label,
        quantity = quantity, price = price, amount = quantity * price, cost = quantity * price * 0.0015,
    )

    private fun krw(symbol: String, name: String, quantity: Int, average: Int, current: Int) =
        holding(Market.KR, symbol, name, quantity.toDouble(), average.toDouble(), current.toDouble(), 1.0)

    private fun usd(symbol: String, name: String, quantity: Int, average: Double, current: Double) =
        holding(Market.US, symbol, name, quantity.toDouble(), average, current, RATE)

    private fun coin(symbol: String, name: String, quantity: Double, average: Double, current: Double) =
        holding(Market.CRYPTO, symbol, name, quantity, average, current, 1.0)

    private fun holding(
        market: Market, symbol: String, name: String, quantity: Double,
        average: Double, current: Double, rate: Double,
    ) = Holding(
        market, symbol, name, quantity, average, current,
        value = current * quantity,
        profit = (current - average) * quantity,
        profitRate = (current / average - 1) * 100,
        valueKrw = current * quantity * rate,
    )

    private companion object { const val RATE = 1_400.0 }
}
