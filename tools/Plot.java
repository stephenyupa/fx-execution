import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Render the primary out-of-sample estimates from FxStudy's CSV, using only the JDK. */
class Plot {
    static final StringBuilder svg = new StringBuilder();
    static final String INK = "#142c43", GRAY = "#52677a";

    static void draw(String pattern, Object... values) {
        svg.append(String.format(Locale.ROOT, pattern, values)).append('\n');
    }

    static void label(int x, int y, int size, String fill, String anchor, String text) {
        draw("<text x='%d' y='%d' font-size='%d' fill='%s' text-anchor='%s'>%s</text>", x,y,size,fill,anchor,text);
    }

    static void line(int x1, int y1, int x2, int y2, int width, String color) {
        draw("<path d='M%d %d L%d %d' stroke='%s' stroke-width='%d'/>", x1,y1,x2,y2,color,width);
    }

    static int position(double x) { return 462 + (int) Math.round(x * 14); }
    static String amount(double x) { return String.format(Locale.ROOT, "%+.2f", x).replace('-', '−'); }

    public static void main(String[] args) throws IOException {
        Path dir = Path.of(args.length == 0 ? "results" : args[0]);
        List<String> lines = Files.readAllLines(dir.resolve("summary.csv"));
        List<String> header = List.of(lines.get(0).split(","));
        var rows = new ArrayList<String[]>();
        for (String line : lines) {
            String[] r = line.split(",");
            if (r[1].equals("30") && !r[0].startsWith("calibration")) rows.add(r);
        }
        if (rows.size() != 8) throw new IllegalArgumentException("Expected eight estimates");
        draw("<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 980 475' width='980' height='475' font-family='DejaVu Sans, sans-serif'>");
        draw("<title>Mean savings against TWAP in USD per ten million euros, with 95%% bootstrap intervals</title>");
        draw("<rect width='980' height='475' fill='#ffffff'/>");
        label(24,36,24,INK,"start","Savings relative to TWAP");
        label(24,64,15,GRAY,"start","USD per €10 million order  ·  Positive values favor the spread-aware schedule");
        label(24,105,14,GRAY,"start","Sample");
        label(119,105,14,GRAY,"start","Side");
        label(181,105,14,GRAY,"start","Pips");
        label(771,105,14,GRAY,"end","Mean");
        label(874,105,14,GRAY,"middle","95% interval");
        line(24,118,956,118,1,"#cbd5df");
        line(24,268,956,268,1,"#cbd5df");
        for (int x = -15; x <= 15; x += 5) {
            int pos = position(x);
            label(pos,105,14,GRAY,"middle",x == 0 ? "0" : String.format(Locale.ROOT,"%+d",x).replace('-', '−'));
            line(pos,119,pos,417,x == 0 ? 2 : 1,x == 0 ? "#8294a4" : "#e5edf2");
        }
        for (int i = 0; i < rows.size(); i++) {
            String[] r = rows.get(i);
            int y = 141 + i * 36 + (i >= 4 ? 6 : 0);
            boolean fixed = r[2].equals("fixed");
            String color = fixed ? "#3d5eaa" : "#007663";
            double lo = Double.parseDouble(r[header.indexOf("ci_low_usd")]);
            double hi = Double.parseDouble(r[header.indexOf("ci_high_usd")]);
            double mean = Double.parseDouble(r[header.indexOf("mean_saved_usd")]);
            if (lo < -16 || hi > 16) throw new IllegalArgumentException("Expand plot range");
            if (i % 4 == 0) label(24,y+5,16,INK,"start",r[0].substring(r[0].length()-4));
            label(119,y+5,15,INK,"start",r[4].equals("BUY") ? "Buy" : "Sell");
            label(182,y+5,15,color,"start",fixed ? "1.0" : r[3]);
            line(position(lo),y,position(hi),y,3,color);
            for (int x : new int[]{position(lo),position(hi)}) line(x,y-5,x,y+5,2,color);
            draw("<circle cx='%d' cy='%d' r='6' fill='%s' stroke='white' stroke-width='1.5'/>", position(mean),y,color);
            label(771,y+5,15,INK,"end",amount(mean));
            label(874,y+5,14,GRAY,"middle",amount(lo)+" to "+amount(hi));
        }
        line(24,420,956,420,1,"#cbd5df");
        label(24,452,14,GRAY,"start","Intervals resample FX days. Each side uses 1,281 test windows in 2023 and 4,102 in 2026.");
        draw("</svg>");
        Files.writeString(dir.resolve("savings.svg"), svg);
    }
}
