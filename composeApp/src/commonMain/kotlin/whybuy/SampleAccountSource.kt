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

    override suspend fun accountNumber() = "0000000000"

    override suspend fun domestic() = DomesticAccount(
        deposit = 3_250_000.0,
        depositD2 = 2_840_000.0,
        orderable = 2_840_000.0,
        invested = krHoldings.sumOf { it.averagePrice * it.quantity },
        value = krHoldings.sumOf { it.value },
        profit = krHoldings.sumOf { it.profit },
        holdings = krHoldings,
    )

    override suspend fun overseas() = OverseasAccount(
        cash = listOf(ForeignCash("USD", 1_284.52)),
        investedKrw = usHoldings.sumOf { it.averagePrice * it.quantity } * RATE,
        valueUsd = usHoldings.sumOf { it.value },
        valueKrw = usHoldings.sumOf { it.valueKrw },
        profitKrw = usHoldings.sumOf { it.profit } * RATE,
        holdings = usHoldings,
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
        holding(Market.KR, symbol, name, quantity, average.toDouble(), current.toDouble(), 1.0)

    private fun usd(symbol: String, name: String, quantity: Int, average: Double, current: Double) =
        holding(Market.US, symbol, name, quantity, average, current, RATE)

    private fun holding(
        market: Market, symbol: String, name: String, quantity: Int,
        average: Double, current: Double, rate: Double,
    ) = Holding(
        market, symbol, name, quantity.toDouble(), average, current,
        value = current * quantity,
        profit = (current - average) * quantity,
        profitRate = (current / average - 1) * 100,
        valueKrw = current * quantity * rate,
    )

    private companion object { const val RATE = 1_400.0 }
}
