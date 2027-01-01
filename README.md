# EUR/USD execution in Java

How much does it cost to wait for a tighter spread? This simulator replays the same quotes twice. A buyer pays the ask and a seller receives the bid. Both strategies have the same arrival time, order size and deadline.

## Run it

Use JDK 17 or newer. Open a terminal in the extracted `fx-execution` folder. No dependencies, market feed or API keys are needed.

```sh
java FxSimulator.java
```

The default order buys €10 million. There are ten decisions, one per minute from 09:30 through 09:39. The program prints each quote, the order sizes and the cost breakdown.

Arguments are optional, in order. Supply the side, size in whole euros, full spread limit in pips and a CSV path. For example, try a sale, a flat market and a rising market.

```sh
java FxSimulator.java SELL 10000000 1.0
java FxSimulator.java BUY 10000000 1.0 examples/flat.csv
java FxSimulator.java BUY 10000000 1.0 examples/rising.csv
```

## Follow one decision

**TWAP** stands for time-weighted average price. The baseline sends €1 million at every observation. For quantities that do not divide evenly, the earliest slots each receive one extra euro until the remainder runs out.

**Spread-aware execution** delays the current slice when the full spread is above 1.0 pip. A previous delay always expires at the next observation, even if the spread is still wide. The last observation executes everything due. This limits the backlog to one slice. The threshold controls timing. The next price can still be worse.

| Time | Ask | Spread | TWAP | Spread-aware |
| --- | ---: | ---: | ---: | ---: |
| 09:31 | 1.10017 | 2.4 pips | €1m | €0 |
| 09:32 | 1.10010 | 0.6 pips | €1m | €2m |

Only the €1 million scheduled for 09:31 moved. The new ask was 0.00007 lower, so this delay saved **$70**. At 09:37 the spread also widened. One minute later the spread had narrowed but the ask was unchanged at 1.10018. That delay saved **$0**.

## Measure the cost

The benchmark is the midpoint of the first bid and ask, even when the strategy skips that quote. A positive cost means the trade was worse than that benchmark. A negative cost means the execution beat it.

```text
arrival     = (first bid + first ask) / 2
average     = sum(slice EUR × fill price) / total EUR
buy cost    = (average − arrival) × total EUR
sell cost   = (arrival − average) × total EUR
spread cost = sum(slice EUR × (ask − bid) / 2)
timing cost = order cost − spread cost
pips        = order cost / (total EUR × 0.0001)
basis points = 10,000 × order cost / (total EUR × arrival)
```

For the default buy, the TWAP average is 1.100099 and the arrival midpoint is 1.100000. The difference is 0.99 pip, or $990 on €10 million. The Java code calculates dollar costs from exact cash totals before rounding the displayed average.

## Compare the three synthetic markets

All three buy orders have identical spreads and use the same 1.0 pip limit. Only the path of the midpoint changes.

| Midpoint path | TWAP cost | Spread-aware cost | Spread saved | Extra timing cost | Net savings |
| --- | ---: | ---: | ---: | ---: | ---: |
| Flat | $550 | $330 | $220 | $0 | $220 |
| Built-in example | $990 | $820 | $220 | $50 | $170 |
| Rising 1 pip per minute | $5,050 | $5,130 | $220 | $300 | −$80 |

In the rising market, delaying three €1 million slices by one minute adds $100 each. The lower spread cannot cover that $300 move. The simulator assumes every slice fills immediately in full at the quoted price, including catch-up trades. Market depth, impact, latency and fees are excluded. These examples illustrate the trade-off and do not estimate live trading performance.

## Replay your own quotes

Use UTF-8 CSV with the header below. Each row is one decision. Times must increase at equal intervals within one day. Use positive decimal EUR/USD prices, with the bid at or below the ask.

```csv
time,bid,ask
09:30,1.09997,1.10003
09:31,1.09993,1.10017
09:32,1.10004,1.10010
```

For raw ticks, sample the latest available quote at or before each scheduled time. Using the next tick would give the strategy information from the future.

## Test it and practice explaining it

```sh
javac FxSimulator.java FxSimulatorTest.java
java FxSimulatorTest
```

The tests check prices, buy and sell cost signs, a delayed first trade, deadline completion, integer remainders and invalid inputs. They also exercise every tight/wide pattern over one to eight slots for four order sizes, totaling 2,040 scheduling cases.

1. **Rewrite the two sizing methods from memory.** For €10 over three wide quotes, predict TWAP sizes of 4, 3, 3 and spread-aware sizes of 0, 4, 6. Run the tests to check your rewrite.
2. **Explain the Java types.** A `long` keeps whole euros exact. `BigDecimal` from strings lets a spread of exactly 1.0 pip compare correctly at the boundary. The `Quote` and `Result` records hold the input and output. The `Side` and `Strategy` enums make the choices explicit.
3. **Explain what the strategy knows.** It sees the current spread, the scheduled and deferred sizes, and whether the deadline has arrived. It never checks the next quote. The schedule and cost calculations take linear time. Keeping every slice for printing uses linear space.
4. **Try a boundary case.** Run `java FxSimulator.java BUY 10000000 2.4`. No spread exceeds 2.4 pips, so both schedules and costs should match.
