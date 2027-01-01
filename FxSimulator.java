import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Replay a EUR/USD order against equally spaced quotes. Run with java FxSimulator.java */
public class FxSimulator {
    enum Side { BUY, SELL }
    enum Strategy { TWAP, SPREAD_AWARE }

    static final BigDecimal PIP = new BigDecimal("0.0001");
    static final BigDecimal TWO = BigDecimal.valueOf(2);
    static final MathContext MC = MathContext.DECIMAL128;

    record Quote(LocalTime time, BigDecimal bid, BigDecimal ask) {
        Quote {
            if (bid.signum() <= 0 || ask.compareTo(bid) < 0) {
                throw new IllegalArgumentException("Expected 0 < bid <= ask at " + time);
            }
        }

        BigDecimal mid() { return bid.add(ask).divide(TWO); }
        BigDecimal spreadPips() { return ask.subtract(bid).divide(PIP); }
        BigDecimal price(Side side) { return side == Side.BUY ? ask : bid; }
    }

    record Result(List<Long> slices, BigDecimal averagePrice, BigDecimal spreadUsd,
                  BigDecimal timingUsd, BigDecimal costUsd, BigDecimal pips, BigDecimal bps) {}

    // 1. TWAP. Give one extra euro to each of the first 'remainder' slots.
    static long twapSlice(long total, int slots, int i) {
        long base = total / slots;
        long remainder = total % slots;
        return base + (i < remainder ? 1 : 0);
    }

    // 2. Defer only the current slice. Any volume from the prior slot must trade now.
    static long spreadAwareSlice(long scheduled, long deferred, BigDecimal spreadPips,
                                 BigDecimal limitPips, boolean last) {
        boolean wide = spreadPips.compareTo(limitPips) > 0;
        if (wide && !last) return deferred;
        return scheduled + deferred;
    }

    // 3. Both strategies cross the same quotes. Only the order sizes change.
    static Result simulate(List<Quote> quotes, Side side, long total,
                           Strategy strategy, BigDecimal limitPips) {
        if (total <= 0) throw new IllegalArgumentException("EUR size must be positive");
        if (limitPips.signum() < 0) throw new IllegalArgumentException("Negative spread limit");
        checkTimes(quotes);
        BigDecimal arrival = quotes.get(0).mid();  // fixed even if the first trade is delayed
        BigDecimal tradedUsd = BigDecimal.ZERO;
        BigDecimal spreadUsd = BigDecimal.ZERO;
        List<Long> slices = new ArrayList<>();
        long deferred = 0;
        long filled = 0;

        int slots = quotes.size();
        for (int i = 0; i < slots; i++) {
            Quote quote = quotes.get(i);
            long scheduled = twapSlice(total, slots, i);
            long size = strategy == Strategy.TWAP ? scheduled
                    : spreadAwareSlice(scheduled, deferred, quote.spreadPips(), limitPips, i == slots - 1);
            deferred = deferred + scheduled - size;
            slices.add(size);
            filled += size;

            BigDecimal eur = BigDecimal.valueOf(size);
            BigDecimal price = quote.price(side);
            tradedUsd = tradedUsd.add(eur.multiply(price));
            spreadUsd = spreadUsd.add(eur.multiply(price.subtract(quote.mid()).abs()));
        }
        if (filled != total) throw new IllegalStateException("Incomplete order");

        // 4. Positive shortfall means worse execution for either side.
        BigDecimal quantity = BigDecimal.valueOf(total);
        BigDecimal benchmarkUsd = quantity.multiply(arrival);
        BigDecimal cost = side == Side.BUY ? tradedUsd.subtract(benchmarkUsd)
                                           : benchmarkUsd.subtract(tradedUsd);
        BigDecimal timingUsd = cost.subtract(spreadUsd);
        BigDecimal pips = cost.divide(quantity.multiply(PIP), MC);
        BigDecimal bps = cost.movePointRight(4).divide(benchmarkUsd, MC);
        return new Result(List.copyOf(slices), tradedUsd.divide(quantity, MC),
                          spreadUsd, timingUsd, cost, pips, bps);
    }

    // Input and reporting. No future prices are used in sizing a slice.
    static void checkTimes(List<Quote> quotes) {
        if (quotes.isEmpty()) throw new IllegalArgumentException("Need at least one quote");
        long step = 0;
        for (int i = 1; i < quotes.size(); i++) {
            long gap = quotes.get(i).time().toNanoOfDay() - quotes.get(i - 1).time().toNanoOfDay();
            if (i == 1) step = gap;
            if (gap <= 0 || gap != step) {
                throw new IllegalArgumentException("Times must increase at equal intervals within one day");
            }
        }
    }

    static List<Quote> parseQuotes(String csv) {
        String[] lines = csv.strip().split("\\R");
        if (!lines[0].equals("time,bid,ask")) throw new IllegalArgumentException("Expected time,bid,ask");
        List<Quote> quotes = new ArrayList<>();
        for (int i = 1; i < lines.length; i++) {
            String[] row = lines[i].split(",", -1);
            if (row.length != 3) throw new IllegalArgumentException("Bad CSV row " + (i + 1));
            try {
                quotes.add(new Quote(LocalTime.parse(row[0].strip()),
                        new BigDecimal(row[1].strip()), new BigDecimal(row[2].strip())));
            } catch (DateTimeParseException | NumberFormatException e) {
                throw new IllegalArgumentException("Bad time or price at CSV row " + (i + 1), e);
            }
        }
        return List.copyOf(quotes);
    }

    // Keep fractional cents visible for small orders and uneven splits.
    static String usd(BigDecimal amount) {
        BigDecimal exact = amount.stripTrailingZeros();
        return exact.scale() > 2 ? exact.toPlainString() : String.format(Locale.US, "%,.2f", amount);
    }

    static void printResult(String name, Result r) {
        System.out.printf(Locale.US, "%-13s %11.7f %12s %12s %12s %9.3f %9.3f%n",
                name, r.averagePrice(), usd(r.spreadUsd()), usd(r.timingUsd()), usd(r.costUsd()),
                r.pips(), r.bps());
    }

    static void compare(List<Quote> quotes, Side side, long total, BigDecimal limit) {
        Result twap = simulate(quotes, side, total, Strategy.TWAP, limit);
        Result aware = simulate(quotes, side, total, Strategy.SPREAD_AWARE, limit);
        System.out.printf(Locale.US, "%s %,d EUR against USD | arrival mid %s | spread limit (pips) %s%n%n",
                side, total, quotes.get(0).mid().toPlainString(), limit.toPlainString());
        System.out.printf("%-12s %10s %10s %13s %15s %15s%n",
                "Time", "Bid", "Ask", "Spread (pips)", "TWAP EUR", "Aware EUR");
        for (int i = 0; i < quotes.size(); i++) {
            Quote q = quotes.get(i);
            System.out.printf(Locale.US, "%-12s %10s %10s %13s %,15d %,15d%n",
                    q.time(), q.bid().toPlainString(), q.ask().toPlainString(),
                    q.spreadPips().toPlainString(), twap.slices().get(i), aware.slices().get(i));
        }
        System.out.printf("%n%-13s %11s %12s %12s %12s %9s %9s%n",
                "Strategy", "Avg price", "Spread USD", "Timing USD", "Cost USD", "Pips", "Bps");
        printResult("TWAP", twap);
        printResult("Spread-aware", aware);
        BigDecimal savings = twap.costUsd().subtract(aware.costUsd());
        if (savings.signum() == 0) {
            System.out.println("\nBoth strategies had the same cost.");
        } else {
            System.out.printf("%nSpread-aware cost %s USD %s than TWAP.%n",
                    usd(savings.abs()), savings.signum() > 0 ? "less" : "more");
        }
    }

    static final String SAMPLE = """
            time,bid,ask
            09:30,1.09997,1.10003
            09:31,1.09993,1.10017
            09:32,1.10004,1.10010
            09:33,1.09999,1.10007
            09:34,1.09990,1.10008
            09:35,1.09994,1.09998
            09:36,1.09997,1.10007
            09:37,1.09998,1.10018
            09:38,1.10010,1.10018
            09:39,1.10007,1.10013
            """;

    static final String USAGE = "Usage: java FxSimulator.java [BUY|SELL] [EUR] [limitPips] [quotes.csv]";

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--help")) {
            System.out.println(USAGE);
            System.out.println("Defaults: BUY 10000000 1.0 with ten synthetic EUR/USD quotes");
            return;
        }
        try {
            if (args.length > 4) throw new IllegalArgumentException("Too many arguments");
            Side side = args.length > 0 ? Side.valueOf(args[0].toUpperCase(Locale.ROOT)) : Side.BUY;
            long total = args.length > 1 ? Long.parseLong(args[1]) : 10_000_000L;
            BigDecimal limit = new BigDecimal(args.length > 2 ? args[2] : "1.0");
            String csv = args.length > 3 ? Files.readString(Path.of(args[3])) : SAMPLE;
            if (args.length <= 3) System.out.println("Synthetic EUR/USD example");
            compare(parseQuotes(csv), side, total, limit);
        } catch (IllegalArgumentException | IOException e) {
            System.err.println("Error: " + e.getMessage());
            System.err.println(USAGE);
            System.exit(1);
        }
    }
}
