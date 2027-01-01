# Replaying historical EUR/USD quotes

The question is whether delaying a €1 million slice for one minute, when the spread is wide, reduces the cost of completing a €10 million order. The orders and fills are simulated. The bid and ask come from the [original FX study](https://github.com/stephenyupa/options-pricer/tree/de4733faac95663e5f9275ee40b194cf313dd6c0/fx).

## Quote files

The repository contains code and aggregate statistics. Keep the tick files local. If you already have the FX study, pass its `fx/data` directory to the runner. Otherwise obtain the same files under the providers’ terms.

| Original source | File in the data directory | Rows |
| --- | --- | ---: |
| [Dukascopy, archived CSV](https://github.com/TsePinDF/EURUSD-Spread-Analysis/tree/c807c1c637916502715b79d770fbc41264789bd3/assets) | `eurusd_ticks_raw.csv` | 2,318,597 |
| [HistData, October archive](https://github.com/YOUSSEF-prg/efx-signals/blob/23f20faad44cddeb7265cac97a725e7752839a26/downloads/histdata/HISTDATA_COM_ASCII_EURUSD_T202610.zip) | `2026/DAT_ASCII_EURUSD_T_202610.csv` | 1,805,682 |
| [HistData, November archive](https://github.com/YOUSSEF-prg/efx-signals/blob/23f20faad44cddeb7265cac97a725e7752839a26/downloads/histdata/HISTDATA_COM_ASCII_EURUSD_T202611.zip) | `2026/DAT_ASCII_EURUSD_T_202611.csv` | 920,616 |

Rename the 2023 CSV in the linked assets directory to `eurusd_ticks_raw.csv`. Extract the two 2026 CSVs into the `2026` subdirectory. The November file ends on November 13. The hashes in [inputs.sha256](inputs.sha256) identify the exact CSV bytes used here.

## Reproduction

Run from the repository root with JDK 17 or newer. Adjust the data directory if your projects are in different locations. The final command compares all regenerated files with the committed results.

```sh
DATA=../options-pricer/fx/data
(cd "$DATA" && shasum -a 256 -c -) < inputs.sha256
javac *.java
java FxSimulatorTest
java FxStudyTest
java -Xmx384m FxStudy "$DATA" replay-output
java tools/Plot.java replay-output
diff -r results replay-output
```

The CSV checksums change if line endings change. The Java runner independently checks the tick count and number of distinct occupied seconds for each feed. The chart reads the summary CSV. Neither program makes network requests.

## Which quotes could an order use?

[QuoteGrid.java](QuoteGrid.java) reads the files once and keeps a candidate for each minute, so memory usage grows with elapsed days. The observations are indexed by FX day. Each day begins at 17:00 New York time on the previous calendar date.

- **2023.** The millisecond stamps are UTC+2, seven hours ahead of New York throughout the sample. Use the most recent quote at or before the decision.
- **2026.** Follow the [study’s clock correction](https://github.com/stephenyupa/options-pricer/blob/de4733faac95663e5f9275ee40b194cf313dd6c0/fx/py/pair_data.py). Read timestamps as New York local time, adding one hour from October 25 through October 31. For each decision, use only completed seconds. For instance, at 08:30:00 the latest permitted stamp is 08:29:59. A tick stamped 08:30:00 could have arrived later in that second.
- **Duplicates and gaps.** Choose the latest eligible timestamp even if ticks arrive out of order. On a tie, take the last record in the file. The 2026 feed had 166 backwards timestamp transitions. A bid must be positive and the ask must be at least the bid. The loader stops on invalid prices.
- **Coverage.** Skip the 17:00–17:59 roll hour, leaving 138 possible ten-minute windows per observed FX day. Start on ten-minute boundaries. Require a quote at most 30 seconds old for all ten scheduled decisions, even if one strategy would skip a trade. A missing minute excludes the window first. A quote older than the cap excludes any remaining incomplete window. This retrospective coverage filter can favor active periods. A live strategy would need a fallback for gaps.

| FX days | Role | Possible | Missing | Stale | Eligible |
| --- | --- | ---: | ---: | ---: | ---: |
| Nov 15–Dec 1, 2023 | Calibration | 1,794 | 43 | 154 | 1,597 |
| Dec 4–15, 2023 | Test | 1,380 | 20 | 79 | 1,281 |
| Oct 1–Nov 13, 2026 | Validation | 4,416 | 71 | 243 | 4,102 |

There are **5,383 distinct evaluation windows** after calibration. Each is reused for both sides and both rules. Treating those runs as independent observations would overstate the sample size.

## How the comparison works

[FxStudy.java](FxStudy.java) calls the same [simulator](FxSimulator.java) as the short examples. The arrival benchmark is the midpoint at the first decision, including when the first trade is delayed. Each side has a separate TWAP baseline on the same prices. The schedules always complete the full €10 million. The only decision is whether to postpone the current €1 million by one minute. Previously delayed volume always executes now. The tenth decision clears the balance.

1. Keep the original 1.0 pip full-spread threshold as a benchmark.
2. For a second rule, use the nearest-rank 90th percentile of the 15,970 scheduled spreads from the calibration period. This gives **0.4 pip**. The decision uses a strict greater-than comparison. Ties at 0.4 pip execute immediately, so the deferred fraction can be far below 10%. No profit estimate enters the threshold.
3. Freeze both limits. Repeat with a ten-second quote-age cap, retaining the same 0.4 pip limit. This changes which windows qualify.
4. Calculate savings as TWAP cost minus spread-aware cost. Include ties and unchanged orders. A second calculation verifies every paired difference directly from the price change on each delayed slice. For buys it sums the old ask minus the next ask, times €1 million. For sells it uses the next bid minus the old bid. The next quote enters this audit only after execution.
5. Resample whole FX days with replacement 10,000 times using Java Random with seed 42. For each draw divide total savings by total orders in the sampled days. Report the 2.5th and 97.5th percentiles. These pointwise intervals preserve within-day dependence and assume days are independent. They hold the threshold fixed and omit uncertainty about available liquidity. The 2023 test spans just ten days.

## What drives the result?

On the 2026 sample, the 0.4 pip rule changed 1,585 of 4,102 schedules. Buys cost less on 902 windows, more on 614 and the same on 2,586. Sales cost less on 839, more on 656 and the same on 2,607. All windows are in the denominator.

Each schedule saved $6.82 per order on spread. Timing contributed +$3.04 for buys and −$3.04 for sells. Averaging opposite sides on identical paths cancels timing mechanically, so the results stay separate. The 0.4 pip rule changed 6.2% of test orders in 2023 and 38.6% of validation orders in 2026. The periods also use different vendors, so this difference cannot be attributed to the passage of time alone.

| Sensitivity in 2026, 0.4 pip rule | Windows | Mean buy saving | Mean sell saving |
| --- | ---: | ---: | ---: |
| Quotes up to 30 seconds old | 4,102 | $9.86 | $3.78 |
| Quotes up to 10 seconds old | 2,807 | $11.86 | About $0 (−$0.0036) |
| 30 seconds plus $10 per €2 million trade | 4,102 | $4.41 | −$1.67 |

There were 2,937 delayed slices and 2,236 double-size trades. Consecutive delays can occur before a single catch-up. Paying an extra 0.1 pip on just the second €1 million costs $10 per double-size trade. The break-even penalty was **$18.09 per double-size trade for buys and $6.94 for sells**. The penalty is a scenario. There is no order book here to estimate depth, impact or actual execution probability.

## Output files

- [feeds.csv](results/feeds.csv) counts ticks, occupied seconds and backwards timestamps.
- [coverage.csv](results/coverage.csv) reconciles scheduled and eligible windows.
- [summary.csv](results/summary.csv) includes each side, rule, period and age cap. Costs and savings are means per €10 million order in USD. The intervals refer to the base case.
- [daily.csv](results/daily.csv) gives daily counts and dollar sums for independent checks. Divide the sum across days by the total order count for a per-order estimate.
- [savings.svg](results/savings.svg) shows both test periods at the primary age cap.
