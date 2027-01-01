import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Deterministic tests of decision times, data handling, and paired cost accounting. */
public class FxStudyTest {
    static final LocalDate DEC = LocalDate.of(2023, 12, 4);
    static final LocalDate OCT = LocalDate.of(2026, 10, 26);

    static void check(boolean pass, String message) {
        if (!pass) throw new AssertionError(message);
    }

    static void millisecondClock() {
        var grid = new QuoteGrid(QuoteGrid.Feed.DUKASCOPY);
        grid.accept("20231204 15:29:59.999,1.10001,1.10003,1");
        grid.accept("20231204 15:30:00.000,1.10002,1.10004,1");
        grid.accept("20231204 15:30:00.001,1.10003,1.10005,1");
        var at = grid.days.get(DEC).minutes[15 * 60 + 30];
        check(at.ageMs() == 0 && at.quote().bid().toPlainString().equals("1.10002"), "Millisecond boundary");
        check(at.quote().time().equals(LocalTime.of(8, 30)), "New York time");
        grid.accept("20231204 23:59:59.999,1.1,1.2,1");
        check(grid.days.size() == 1, "No overnight carry");
    }

    static void wholeSecondClock() {
        var grid = new QuoteGrid(QuoteGrid.Feed.HISTDATA);
        grid.accept("20261026 072959000,1.10001,1.10003,0");
        grid.accept("20261026 072959000,1.10002,1.10004,0");
        grid.accept("20261026 072958000,1.10003,1.10005,0");
        grid.accept("20261026 073000000,1.10004,1.10006,0");
        var at = grid.days.get(OCT).minutes[15 * 60 + 30];
        check(at.quote().time().equals(LocalTime.of(8, 30)), "October clock correction");
        check(at.ageMs() == 1000 && at.quote().bid().toPlainString().equals("1.10002"),
                "Latest completed second and last row within it");
        check(grid.inversions == 1 && grid.distinctSeconds() == 3, "Order and duplicate audit");
        check(grid.fxClock("20261024 100000000").getHour() == 17, "Before adjustment");
        check(grid.fxClock("20261025 100000000").getHour() == 18, "Start adjustment");
        check(grid.fxClock("20261101 170000000").toString().equals("2026-11-02T00:00"), "Roll and end adjustment");
    }

    static void coverage() {
        var grid = new QuoteGrid(QuoteGrid.Feed.DUKASCOPY);
        for (int i = 0; i < 10; i++) {
            // Full roll-hour block, then one valid and one expired block.
            for (int m : new int[]{i, i + 60, i + 70}) {
                var stamp = LocalTime.MIDNIGHT.plusMinutes(m).minusSeconds(m == 0 ? 0 : (m == 74 ? 31 : 30));
                grid.accept(String.format(Locale.ROOT, "20231204 %tT.000,1.1,1.2,1", stamp));
            }
        }
        var sample = grid.select(DEC, DEC, 30_000);
        check(sample.candidates() == 138 && sample.missing() == 136 && sample.stale() == 1, "Excluded windows");
        check(sample.windows().size() == 1, "Inclusive age cutoff");
        check(sample.windows().get(0).quotes().get(0).time().equals(LocalTime.of(18, 0)), "Roll excluded");
        check(grid.select(DEC, DEC, 10_000).windows().isEmpty(), "Strict coverage");
    }

    static void limitsAndCash() {
        var quotes = new ArrayList<FxSimulator.Quote>();
        for (int i = 0; i < 10; i++) {
            // Spreads are 0.1 to 1.0 pips. The final quote cannot be deferred.
            quotes.add(new FxSimulator.Quote(LocalTime.NOON.plusMinutes(i),
                    BigDecimal.ONE, BigDecimal.ONE.add(BigDecimal.valueOf(i + 1, 5))));
        }
        var limit = FxStudy.trainingLimit(List.of(new QuoteGrid.Window(DEC, quotes)));
        check(limit.compareTo(new BigDecimal("0.9")) == 0, "Nearest rank p90");
        var side = FxSimulator.Side.BUY;
        var threshold = new BigDecimal("0.6");
        var base = FxSimulator.simulate(quotes, side, FxStudy.TOTAL, FxSimulator.Strategy.TWAP, threshold);
        var aware = FxSimulator.simulate(quotes, side, FxStudy.TOTAL, FxSimulator.Strategy.SPREAD_AWARE, threshold);
        int moved = FxStudy.audit(quotes, side, threshold, base, aware);
        var totals = new FxStudy.Totals();
        totals.observe(base, aware, moved);
        check(moved == 3 && totals.doubleClips == 1, "Consecutive delays make one catch-up");
        check(totals.savings() == -30 && totals.stressedSavings() == -40, "Incremental cost");
        double[] ci = FxStudy.interval(List.of(totals));
        check(ci[0] == -30 && ci[1] == -30, "One-day resampling");
    }

    public static void main(String[] args) {
        millisecondClock();
        wholeSecondClock();
        coverage();
        limitsAndCash();
        System.out.println("Replay tests passed.");
    }
}
