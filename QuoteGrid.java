import java.io.BufferedReader;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;

/** Sampling rules for the two EUR/USD files used by the FX spread study. */
final class QuoteGrid {
    enum Feed { DUKASCOPY, HISTDATA }
    static final int SLOTS = 10;
    static final int FIRST_MINUTE = 60;  // skip the 17:00 New York roll hour
    static final int WINDOWS_PER_DAY = (1440 - FIRST_MINUTE) / SLOTS;
    static final LocalDate CLOCK_START = LocalDate.of(2026, 10, 25);
    static final LocalDate CLOCK_END = LocalDate.of(2026, 11, 1);
    static final DateTimeFormatter DUKA = DateTimeFormatter.ofPattern("uuuuMMdd HH:mm:ss.SSS")
            .withResolverStyle(ResolverStyle.STRICT);
    static final DateTimeFormatter HIST = DateTimeFormatter.ofPattern("uuuuMMdd HHmmss")
            .withResolverStyle(ResolverStyle.STRICT);

    record Sample(int ageMs, FxSimulator.Quote quote) {}
    record Window(LocalDate fxDay, List<FxSimulator.Quote> quotes) {}
    record Coverage(int days, int candidates, int missing, int stale, List<Window> windows) {}

    static final class Day {
        final BitSet seconds = new BitSet(86400);
        final Sample[] minutes = new Sample[1440];
    }

    final Feed feed;
    final NavigableMap<LocalDate, Day> days = new TreeMap<>();
    long rows;
    long inversions;
    private LocalDateTime previous;

    QuoteGrid(Feed feed) { this.feed = feed; }

    // Use a clock on which midnight is 17:00 New York of the prior calendar date.
    LocalDateTime fxClock(String stamp) {
        if (feed == Feed.DUKASCOPY) return LocalDateTime.parse(stamp, DUKA);
        if (stamp.length() != 18 || !stamp.endsWith("000")) {
            throw new IllegalArgumentException("Expected whole-second HistData timestamps");
        }
        LocalDateTime ny = LocalDateTime.parse(stamp.substring(0, 15), HIST);
        LocalDate date = ny.toLocalDate();
        if (!date.isBefore(CLOCK_START) && date.isBefore(CLOCK_END)) ny = ny.plusHours(1);
        return ny.plusHours(7);
    }

    void read(Path file) throws IOException {
        try (BufferedReader in = Files.newBufferedReader(file)) {
            int lineNo = 0;
            if (feed == Feed.DUKASCOPY) {
                if (!"DateTime,Bid,Ask,Volume".equals(in.readLine())) {
                    throw new IOException("Unexpected Dukascopy header in " + file);
                }
                lineNo++;
            }
            String line;
            while ((line = in.readLine()) != null) {
                lineNo++;
                try {
                    accept(line);
                } catch (RuntimeException e) {
                    throw new IOException(file + " line " + lineNo + " - " + e.getMessage(), e);
                }
            }
        }
    }

    void accept(String line) {
        int a = line.indexOf(',');
        int b = line.indexOf(',', a + 1);
        int c = line.indexOf(',', b + 1);
        if (a < 1 || b <= a || c <= b) throw new IllegalArgumentException("Malformed tick");
        LocalDateTime time = fxClock(line.substring(0, a));
        BigDecimal bid = new BigDecimal(line.substring(a + 1, b));
        BigDecimal ask = new BigDecimal(line.substring(b + 1, c));
        if (bid.signum() <= 0 || ask.compareTo(bid) < 0) {
            throw new IllegalArgumentException("Invalid bid or ask");
        }
        rows++;
        if (previous != null && time.isBefore(previous)) inversions++;
        previous = time;
        Day day = days.computeIfAbsent(time.toLocalDate(), ignored -> new Day());
        int ms = (int) (time.toLocalTime().toNanoOfDay() / 1_000_000);
        day.seconds.set(ms / 1000);

        // A tick can serve at most one minute because the allowed age is below 60s.
        // Millisecond quotes can be used at t. A whole-second stamp at t might include
        // events later in that second, so its first possible decision is t + 1 minute.
        int minute = ms / 60_000;
        if (feed == Feed.HISTDATA || ms % 60_000 != 0) minute++;
        if (minute >= 1440) return;
        int age = minute * 60_000 - ms;
        Sample prior = day.minutes[minute];
        // Lowest age wins even when rows arrive out of order. Last row breaks a tie.
        if (prior == null || age <= prior.ageMs()) {
            LocalTime ny = LocalTime.of(minute / 60, minute % 60).minusHours(7);
            day.minutes[minute] = new Sample(age, new FxSimulator.Quote(ny, bid, ask));
        }
    }

    int distinctSeconds() {
        return days.values().stream().mapToInt(day -> day.seconds.cardinality()).sum();
    }

    Coverage select(LocalDate from, LocalDate to, int maxAgeMs) {
        if (maxAgeMs < 0 || maxAgeMs >= 60_000) throw new IllegalArgumentException("Bad quote age");
        var period = days.subMap(from, true, to, true);
        int missing = 0, stale = 0;
        var windows = new ArrayList<Window>();
        for (var entry : period.entrySet()) {
            Sample[] grid = entry.getValue().minutes;
            for (int start = FIRST_MINUTE; start < 1440; start += SLOTS) {
                var quotes = new ArrayList<FxSimulator.Quote>(SLOTS);
                boolean expired = false;
                for (int i = start; i < start + SLOTS; i++) {
                    Sample sample = grid[i];
                    if (sample == null) break;
                    if (sample.ageMs() > maxAgeMs) expired = true;
                    quotes.add(sample.quote());
                }
                if (quotes.size() < SLOTS) missing++;
                else if (expired) stale++;
                else windows.add(new Window(entry.getKey(), List.copyOf(quotes)));
            }
        }
        return new Coverage(period.size(), period.size() * WINDOWS_PER_DAY,
                            missing, stale, List.copyOf(windows));
    }
}
