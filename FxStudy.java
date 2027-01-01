import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.TreeMap;

/** Replay the same parent order under two schedules, one observed market path at a time. */
public class FxStudy {
    static final long TOTAL = 10_000_000L;
    static final long CLIP = TOTAL / QuoteGrid.SLOTS;
    // Sensitivity only. Charge 0.1 pip on the extra EUR 1m of each EUR 2m execution.
    static final double PENALTY_USD = CLIP * 0.00001;
    static final int DRAWS = 10_000;
    static final long SEED = 42;
    static final int PRIMARY_AGE_MS = 30_000;

    record Period(String name, QuoteGrid grid, LocalDate from, LocalDate to) {
        QuoteGrid.Coverage select(int ageMs) { return grid.select(from, to, ageMs); }
    }

    static BigDecimal trainingLimit(List<QuoteGrid.Window> training) {
        // Nearest-rank 90th percentile of scheduled full spreads. No returns or fills.
        var spreads = training.stream().flatMap(w -> w.quotes().stream())
                .map(FxSimulator.Quote::spreadPips).sorted().toList();
        if (spreads.isEmpty()) throw new IllegalArgumentException("Empty calibration period");
        int rank = (9 * spreads.size() + 9) / 10;
        return spreads.get(rank - 1).stripTrailingZeros();
    }

    static final class Totals {
        int orders, changed, deferred, doubleClips, wins, losses;
        double twap, aware, spreadSaved, extraTiming;

        double savings() { return twap - aware; }
        double stressedSavings() { return savings() - doubleClips * PENALTY_USD; }

        void observe(FxSimulator.Result base, FxSimulator.Result adaptive, int delayed) {
            orders++;
            if (delayed > 0) changed++;
            deferred += delayed;
            for (long size : adaptive.slices()) {
                if (size == 2 * CLIP) doubleClips++;
            }
            int cmp = base.costUsd().compareTo(adaptive.costUsd());
            if (cmp > 0) wins++;
            if (cmp < 0) losses++;
            twap += base.costUsd().doubleValue();
            aware += adaptive.costUsd().doubleValue();
            spreadSaved += base.spreadUsd().subtract(adaptive.spreadUsd()).doubleValue();
            extraTiming += adaptive.timingUsd().subtract(base.timingUsd()).doubleValue();
        }
    }

    // Independent check. Each delayed EUR 1m buys or sells at the next price instead.
    // This uses the next price only AFTER both complete schedules have been simulated.
    static int audit(List<FxSimulator.Quote> quotes, FxSimulator.Side side, BigDecimal limit,
                     FxSimulator.Result base, FxSimulator.Result adaptive) {
        BigDecimal saved = BigDecimal.ZERO;
        int count = 0;
        for (int i = 0; i < quotes.size() - 1; i++) {
            var now = quotes.get(i);
            if (now.ask().subtract(now.bid()).movePointRight(4).compareTo(limit) <= 0) continue;
            var next = quotes.get(i + 1);
            BigDecimal improvement = side == FxSimulator.Side.BUY
                    ? now.ask().subtract(next.ask()) : next.bid().subtract(now.bid());
            saved = saved.add(improvement.multiply(BigDecimal.valueOf(CLIP)));
            count++;
        }
        if (saved.compareTo(base.costUsd().subtract(adaptive.costUsd())) != 0) {
            throw new IllegalStateException("Paired cost audit failed");
        }
        return count;
    }

    // Sample whole FX days with replacement. Keep all paired orders in each selected day.
    static double[] interval(List<Totals> days) {
        if (days.isEmpty()) throw new IllegalArgumentException("No days to resample");
        Random random = new Random(SEED);
        double[] samples = new double[DRAWS];
        for (int i = 0; i < DRAWS; i++) {
            double saved = 0;
            int count = 0;
            for (int j = 0; j < days.size(); j++) {
                Totals pick = days.get(random.nextInt(days.size()));
                saved += pick.savings();
                count += pick.orders;
            }
            samples[i] = saved / count;
        }
        Arrays.sort(samples);
        return new double[]{samples[DRAWS / 40 - 1], samples[39 * DRAWS / 40 - 1]};
    }

    final StringBuilder coverage = new StringBuilder(
            "period,max_age_s,fx_days,candidates,missing,stale,eligible,eligible_minutes\n");
    final StringBuilder summary = new StringBuilder(
            "period,max_age_s,rule,limit_pips,side,days,orders,changed_orders,deferred_slices,"
            + "wins,losses,ties,mean_twap_usd,mean_aware_usd,mean_spread_saved_usd,"
            + "mean_extra_timing_usd,mean_saved_usd,double_clips,mean_stressed_saved_usd,ci_low_usd,ci_high_usd\n");
    final StringBuilder daily = new StringBuilder(
            "period,max_age_s,rule,limit_pips,side,fx_day,orders,changed_orders,deferred_slices,"
            + "wins,losses,ties,sum_twap_usd,sum_aware_usd,sum_spread_saved_usd,sum_extra_timing_usd,"
            + "sum_saved_usd,double_clips,sum_stressed_saved_usd\n");

    static String stats(Totals t, int divisor) {
        return String.format(Locale.ROOT, "%d,%d,%d,%d,%d,%d,%.4f,%.4f,%.4f,%.4f,%.4f,%d,%.4f",
                t.orders, t.changed, t.deferred, t.wins, t.losses, t.orders - t.wins - t.losses,
                t.twap / divisor, t.aware / divisor, t.spreadSaved / divisor,
                t.extraTiming / divisor, t.savings() / divisor, t.doubleClips, t.stressedSavings() / divisor);
    }

    void compare(List<QuoteGrid.Window> windows, String label, BigDecimal limit, FxSimulator.Side side) {
        var byDay = new TreeMap<LocalDate, Totals>();
        Totals all = new Totals();
        for (var window : windows) {
            var quotes = window.quotes();
            var base = FxSimulator.simulate(quotes, side, TOTAL, FxSimulator.Strategy.TWAP, limit);
            var adaptive = FxSimulator.simulate(quotes, side, TOTAL, FxSimulator.Strategy.SPREAD_AWARE, limit);
            int delayed = audit(quotes, side, limit, base, adaptive);
            byDay.computeIfAbsent(window.fxDay(), ignored -> new Totals()).observe(base, adaptive, delayed);
            all.observe(base, adaptive, delayed);
        }
        String prefix = label + "," + limit.toPlainString() + "," + side + ",";
        byDay.forEach((day, totals) -> daily.append(prefix).append(day).append(',')
                .append(stats(totals, 1)).append('\n'));
        double[] ci = interval(List.copyOf(byDay.values()));
        summary.append(prefix).append(byDay.size()).append(',').append(stats(all, all.orders))
                .append(String.format(Locale.ROOT, ",%.4f,%.4f\n", ci[0], ci[1]));
    }

    void evaluate(Period period, int maxAgeMs, BigDecimal calibrated) {
        var data = period.select(maxAgeMs);
        String label = period.name() + "," + maxAgeMs / 1000;
        coverage.append(label).append(',').append(data.days()).append(',').append(data.candidates())
                .append(',').append(data.missing()).append(',').append(data.stale()).append(',')
                .append(data.windows().size()).append(',').append(data.windows().size() * QuoteGrid.SLOTS)
                .append('\n');
        for (var side : FxSimulator.Side.values()) {
            compare(data.windows(), label + ",fixed", BigDecimal.ONE, side);
            compare(data.windows(), label + ",train_p90", calibrated, side);
        }
    }

    static String auditFeed(QuoteGrid grid, long expectedTicks, int expectedSeconds) {
        int seconds = grid.distinctSeconds();
        if (grid.rows != expectedTicks || seconds != expectedSeconds) {
            throw new IllegalArgumentException("Unexpected sample for " + grid.feed + " - "
                    + grid.rows + " ticks, " + seconds + " occupied seconds. Check data files.");
        }
        return grid.feed + "," + grid.days.firstKey() + "," + grid.days.lastKey() + ","
                + grid.rows + "," + seconds + "," + grid.inversions + "\n";
    }

    public static void main(String[] args) throws IOException {
        if (args.length > 2) throw new IllegalArgumentException("Use java FxStudy [data_dir] [output_dir]");
        Path source = Path.of(args.length > 0 ? args[0] : "data");
        Path out = Path.of(args.length > 1 ? args[1] : "results");
        var duka = new QuoteGrid(QuoteGrid.Feed.DUKASCOPY);
        duka.read(source.resolve("eurusd_ticks_raw.csv"));
        var training = new Period("calibration_2023", duka, LocalDate.of(2023, 11, 15), LocalDate.of(2023, 12, 1));
        BigDecimal calibrated = trainingLimit(training.select(PRIMARY_AGE_MS).windows());
        var hist = new QuoteGrid(QuoteGrid.Feed.HISTDATA);
        for (int month : new int[]{10, 11}) {
            hist.read(source.resolve("2026/DAT_ASCII_EURUSD_T_2026" + month + ".csv"));
        }

        String feeds = "feed,first_fx_day,last_fx_day,ticks,distinct_seconds,out_of_order_rows\n"
                + auditFeed(duka, 2_318_597, 908_029) + auditFeed(hist, 2_726_298, 1_180_559);
        var test = new Period("test_2023", duka, LocalDate.of(2023, 12, 4), LocalDate.of(2023, 12, 15));
        var validation = new Period("validation_2026", hist, LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 13));

        FxStudy study = new FxStudy();
        for (var period : List.of(training, test, validation)) {
            study.evaluate(period, PRIMARY_AGE_MS, calibrated);
            study.evaluate(period, 10_000, calibrated); // shorter quote lifetime, same limits
        }
        Files.createDirectories(out);
        Files.writeString(out.resolve("feeds.csv"), feeds);
        Files.writeString(out.resolve("coverage.csv"), study.coverage);
        Files.writeString(out.resolve("daily.csv"), study.daily);
        Files.writeString(out.resolve("summary.csv"), study.summary);
        System.out.print(feeds);
        System.out.print(study.coverage);
        System.out.print(study.summary);
    }
}
