import java.math.BigDecimal;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/** Run with javac FxSimulator.java FxSimulatorTest.java && java FxSimulatorTest */
public class FxSimulatorTest {
    static final FxSimulator.Side BUY = FxSimulator.Side.BUY;
    static final FxSimulator.Side SELL = FxSimulator.Side.SELL;
    static final FxSimulator.Strategy TWAP = FxSimulator.Strategy.TWAP;
    static final FxSimulator.Strategy AWARE = FxSimulator.Strategy.SPREAD_AWARE;
    static final BigDecimal LIMIT = BigDecimal.ONE;

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    static void expect(BigDecimal actual, String expected) {
        check(actual.compareTo(new BigDecimal(expected)) == 0, "Expected " + expected + ", got " + actual);
    }

    static void rejects(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected invalid input to be rejected");
    }

    static void sampleOrder() {
        var quotes = FxSimulator.parseQuotes(FxSimulator.SAMPLE);
        var base = FxSimulator.simulate(quotes, BUY, 10_000_000, TWAP, LIMIT);
        var aware = FxSimulator.simulate(quotes, BUY, 10_000_000, AWARE, LIMIT);
        check(base.slices().stream().allMatch(q -> q == 1_000_000), "Unequal TWAP slices");
        check(aware.slices().equals(List.of(1_000_000L, 0L, 2_000_000L, 1_000_000L, 0L,
                2_000_000L, 1_000_000L, 0L, 2_000_000L, 1_000_000L)), "Spread schedule");
        expect(base.averagePrice(), "1.100099");
        expect(base.costUsd(), "990");
        expect(base.pips(), "0.99");
        expect(base.bps(), "0.9");
        expect(aware.averagePrice(), "1.100082");
        expect(aware.spreadUsd(), "330");
        expect(aware.timingUsd(), "490");
        expect(aware.costUsd(), "820");
        var highLimit = FxSimulator.simulate(quotes, BUY, 10_000_000, AWARE, new BigDecimal("2.4"));
        check(base.equals(highLimit), "An inclusive limit should reproduce TWAP");
    }

    static void delayedFirstTrade() {
        // The midpoint rises 3 pips. Waiting for the tighter quote hurts the buyer.
        var quotes = FxSimulator.parseQuotes("""
                time,bid,ask
                10:00,1.09990,1.10010
                10:01,1.10025,1.10035
                """);
        var buy = FxSimulator.simulate(quotes, BUY, 2_000_000, AWARE, LIMIT);
        var sell = FxSimulator.simulate(quotes, SELL, 2_000_000, AWARE, LIMIT);
        check(buy.slices().equals(List.of(0L, 2_000_000L)), "Skipped first quote");
        expect(buy.costUsd(), "700");
        expect(buy.timingUsd(), "600");
        expect(sell.costUsd(), "-500");
        expect(sell.spreadUsd(), "100");
        expect(sell.timingUsd(), "-600");
        expect(sell.pips(), "-2.5");
        expect(FxSimulator.simulate(quotes, BUY, 2_000_000, TWAP, LIMIT).costUsd(), "450");
    }

    static void deadlineAndRemainders() {
        var wide = FxSimulator.parseQuotes("""
                time,bid,ask
                10:00,1.09990,1.10010
                10:01,1.09990,1.10010
                10:02,1.09990,1.10010
                """);
        var base = FxSimulator.simulate(wide, BUY, 10, TWAP, LIMIT);
        var aware = FxSimulator.simulate(wide, BUY, 10, AWARE, LIMIT);
        check(base.slices().equals(List.of(4L, 3L, 3L)), "Integer remainder");
        check(aware.slices().equals(List.of(0L, 4L, 6L)), "One-slot limit and forced finish");
        expect(aware.costUsd(), "0.001");
        expect(aware.timingUsd(), "0");
        var single = FxSimulator.simulate(wide.subList(0, 1), SELL, 1_000_000, AWARE, LIMIT);
        expect(single.costUsd(), "100");
        var zero = FxSimulator.parseQuotes("time,bid,ask\n12:00,1.1,1.1");
        expect(FxSimulator.simulate(zero, BUY, 50, TWAP, LIMIT).costUsd(), "0");
    }

    static void badInputs() {
        var quotes = FxSimulator.parseQuotes(FxSimulator.SAMPLE);
        rejects(() -> FxSimulator.simulate(List.of(), BUY, 1, TWAP, LIMIT));
        rejects(() -> FxSimulator.simulate(quotes, BUY, 0, TWAP, LIMIT));
        rejects(() -> FxSimulator.simulate(quotes, SELL, 1, AWARE, LIMIT.negate()));
        rejects(() -> FxSimulator.parseQuotes("time,bid,ask\n10:00,1.1,1.0"));
        rejects(() -> FxSimulator.parseQuotes("time,bid,ask\n10:00,0,1"));
        rejects(() -> FxSimulator.parseQuotes("time,bid,ask\n10:00,1.1"));
        rejects(() -> FxSimulator.checkTimes(List.of(quotes.get(0), quotes.get(0))));
        rejects(() -> FxSimulator.checkTimes(List.of(quotes.get(0), quotes.get(1), quotes.get(3))));
    }

    // Enumerate every tight/wide sequence of length 1 to 8, including consecutive wide quotes.
    static int checkAllSchedules() {
        int cases = 0;
        for (int n = 1; n <= 8; n++) {
            for (int mask = 0; mask < (1 << n); mask++) {
                var quotes = new ArrayList<FxSimulator.Quote>();
                for (int i = 0; i < n; i++) {
                    boolean wide = (mask & (1 << i)) != 0;
                    var ask = new BigDecimal(wide ? "1.1002" : "1.1001");
                    quotes.add(new FxSimulator.Quote(LocalTime.NOON.plusMinutes(i), new BigDecimal("1.1"), ask));
                }
                for (long total : new long[]{1, 7, 10_000_003, Long.MAX_VALUE}) {
                    var result = FxSimulator.simulate(quotes, BUY, total, AWARE, LIMIT);
                    long filled = 0;
                    long due = 0;
                    for (int i = 0; i < n; i++) {
                        long size = result.slices().get(i);
                        long previousTarget = due;
                        due += FxSimulator.twapSlice(total, n, i);
                        filled = Math.addExact(filled, size);
                        check(size >= 0 && filled >= previousTarget && filled <= due, "Illegal position");
                        boolean defer = (mask & (1 << i)) != 0 && i < n - 1;
                        check(filled == (defer ? previousTarget : due), "Incorrect cumulative fill");
                    }
                    check(filled == total, "Did not finish");
                    cases++;
                }
            }
        }
        return cases;
    }

    public static void main(String[] args) {
        sampleOrder();
        delayedFirstTrade();
        deadlineAndRemainders();
        badInputs();
        int cases = checkAllSchedules();
        System.out.println("All tests passed, including " + cases + " schedule cases.");
    }
}
