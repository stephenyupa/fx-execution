# FX execution simulator

Does it pay to wait for a tighter spread? This Java program works a EUR/USD order two ways on the same quotes and measures the cost of each.

- **TWAP** splits the order evenly across the time slots.
- **Spread-aware** starts from the same schedule but delays a slice by one slot when the spread is wider than a limit.

Both start at the same time, trade the same size and finish by the same deadline.

## Result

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

```sh
java FxSimulator.java
java FxSimulator.java SELL 10000000 1.0
java FxSimulator.java BUY 10000000 1.0 examples/rising.csv
```

The optional arguments are, in order: side, size in euros, spread limit in pips and a CSV of quotes. The CSV needs a `time,bid,ask` header and evenly spaced times within one day:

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
javac FxSimulator.java FxSimulatorTest.java
java FxSimulatorTest
```

The tests cover prices, cost signs for buys and sells, a delayed first slice, uneven order sizes and invalid input. They also run every pattern of wide and tight spreads over one to eight slots for four order sizes, which is 2,040 schedules.

## Limitations

- The quotes are synthetic, so the results show the trade-off and do not estimate real savings.
- Every slice fills immediately and in full at the quoted price.
- Market depth, price impact, latency and fees are left out.
