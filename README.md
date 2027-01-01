# FX execution simulator

Does it pay to wait for a tighter spread? This Java program works a EUR/USD order two ways on the same quotes and measures the cost of each.

- **TWAP** splits the order evenly across the time slots.
- **Spread-aware** starts from the same schedule but delays a slice by one slot when the spread is wider than a limit.

Both start at the same time, trade the same size and finish by the same deadline.

## Results on historical EUR/USD quotes

The original 1.0 pip limit rarely changed execution. In 2026 it delayed a slice in just **35 of 4,102 orders**. A lower limit of **0.4 pip**, the 90th percentile of full spreads in the 2023 calibration period, changed 1,585 orders on the same paths.

The Java replay reads 5,044,895 bid and ask updates from the [FX spread study](https://github.com/stephenyupa/options-pricer/tree/de4733faac95663e5f9275ee40b194cf313dd6c0/fx). Each window has ten one-minute decisions for a simulated €10 million order. The table shows mean costs in USD per order at the 0.4 pip limit, including windows in which both strategies did the same thing.

| Test period | Side | Windows | TWAP | Spread-aware | Saved vs TWAP | With larger trades costing extra |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Dec 4–15, 2023 | Buy | 1,281 | $103.15 | $105.18 | −$2.03 | −$2.86 |
| Dec 4–15, 2023 | Sell | 1,281 | $164.32 | $159.99 | $4.33 | $3.50 |
| Oct 1–Nov 13, 2026 | Buy | 4,102 | $91.74 | $81.88 | $9.86 | $4.41 |
| Oct 1–Nov 13, 2026 | Sell | 4,102 | $197.13 | $193.34 | $3.78 | −$1.67 |

**Why the two sides differ.** On the 2026 paths, waiting saved $6.82 in spread per order. The midpoint moved in the buyer's favor by another $3.04. The same move cost the seller $3.04. Only the 2026 buy estimate had a 95% interval entirely above zero.

![Mean savings relative to TWAP with intervals from resampling FX days. Only 2026 buys with a 0.4 pip limit have an interval entirely above zero.](results/savings.svg)

**What could erase the saving?** Some delayed orders trade €2 million at once. The last column charges an illustrative $10 on the extra €1 million in each such trade. That alone reverses the 2026 sell result. The feeds contain no evidence that the full size was available at the displayed price.

See the [replay method and reproduction steps](REPLAY.md), [all results](results/summary.csv) and [daily totals](results/daily.csv). The two feeds cover different periods, and neither records actual fills for these orders.

## Three synthetic examples

Each test buys €10 million over ten one-minute slots with a 1.0 pip spread limit. The quotes are made up, and the three cases differ only in how the midpoint moves.

| Midpoint | TWAP cost | Spread-aware cost | Saved on spread | Lost to timing | Net saving |
| --- | ---: | ---: | ---: | ---: | ---: |
| Flat | $550 | $330 | $220 | $0 | $220 |
| Mixed (default) | $990 | $820 | $220 | $50 | $170 |
| Rising 1 pip a minute | $5,050 | $5,130 | $220 | $300 | -$80 |

Waiting always saved $220 in spread here. Whether that was worth it depended on how far the price moved in the meantime. In the rising market, three delayed slices of €1 million each cost $100 more, which outweighed the saving.

## How cost is measured

The benchmark is the midpoint of the first quote, known as the arrival price. Buys fill at the ask and sells at the bid. A positive cost means the order did worse than the arrival price.

```text
buy cost    = (average price - arrival) x EUR
sell cost   = (arrival - average price) x EUR
spread cost = sum of (slice EUR x half the spread)
timing cost = total cost - spread cost
```

## Run it

Requires JDK 17 or newer. There are no other dependencies.

To reproduce the historical study, use the [three local quote files](REPLAY.md#quote-files). The first argument points to the original study’s data directory and the second selects the output directory.

```sh
javac FxSimulator.java QuoteGrid.java FxStudy.java
java -Xmx384m FxStudy ../options-pricer/fx/data results
java tools/Plot.java results
```

For the small examples, run the simulator directly.

```sh
java FxSimulator.java
java FxSimulator.java SELL 10000000 1.0
java FxSimulator.java BUY 10000000 1.0 examples/rising.csv
```

The optional arguments are the side, size in euros, spread limit in pips and a CSV of quotes, in that order. The CSV needs a `time,bid,ask` header and evenly spaced times within one day.

```csv
time,bid,ask
09:30,1.09997,1.10003
09:31,1.09993,1.10017
```

When sampling raw ticks, use the latest quote at or before each time. Using the next one would give the strategy information from the future.

## Design choices

- **One-slot delay.** A delayed slice always trades at the next slot, even if the spread is still wide, so the backlog never exceeds one slice. The last slot trades everything left.
- **No look-ahead.** Each decision uses only the current spread, the scheduled size, the delayed size and whether it is the last slot.
- **Exact arithmetic.** Order sizes are whole euros stored as `long`. Prices use `BigDecimal`, so a spread of exactly 1.0 pip compares correctly with the limit.

## Tests

```sh
javac *.java
java FxSimulatorTest
java FxStudyTest
```

The tests cover prices, cost signs for buys and sells, a delayed first slice, uneven order sizes and invalid input. They also run every pattern of wide and tight spreads over one to eight slots for four order sizes, which is 2,040 schedules.

The replay tests cover clock changes, simultaneous and out-of-order updates, stale prices, the roll hour, calibration and the cost of larger trades.

## Limitations

- The historical replay uses observed quotes and hypothetical orders. The three short examples use synthetic quotes.
- Every slice fills immediately and in full at the quoted price.
- The base case omits market depth, price impact, latency and fees. The extra $10 scenario tests sensitivity to larger trades.
