package io.copilotlens.reporter;

import java.util.List;
import java.util.Locale;
import java.util.function.LongFunction;

/** Inline SVG charts for the HTML report. Hover a mark to see its value. */
final class SvgChart {

    /** One legend entry: a value per x position (bars) or a single value (donut). */
    record Series(String name, String color, long[] values) {
        long total() {
            long sum = 0;
            for (long v : values) sum += v;
            return sum;
        }
    }

    private static final int WIDTH = 1000;
    private static final int LEFT = 62;
    private static final int RIGHT = 8;
    private static final int TOP = 24;
    private static final int BOTTOM = 28;

    private SvgChart() {}

    static String legend(List<Series> series) {
        StringBuilder sb = new StringBuilder("<ul class='legend'>");
        for (Series s : series) {
            sb.append("<li><i style='background:").append(s.color()).append("'></i>")
              .append(HtmlReporter.escape(s.name())).append("</li>");
        }
        return sb.append("</ul>").toString();
    }

    /** Stacked bars with a labelled y axis. {@code unit} names what the axis counts. */
    static String stackedBars(List<String> labels, List<Series> series, String unit, int height) {
        int n = labels.size();
        long max = 0;
        for (int i = 0; i < n; i++) {
            long sum = 0;
            for (Series s : series) sum += s.values()[i];
            max = Math.max(max, sum);
        }
        long step = niceStep(max);
        long top = step * Math.max(1, (max + step - 1) / step);
        double plotW = WIDTH - LEFT - RIGHT;
        double plotH = height - TOP - BOTTOM;
        double slot = plotW / Math.max(1, n);
        double barW = Math.max(1, slot * 0.72);

        StringBuilder sb = new StringBuilder();
        sb.append(fmt("<svg viewBox='0 0 %d %d' role='img' aria-label='%s'>",
                WIDTH, height, HtmlReporter.escape(unit)));
        sb.append(fmt("<text class='axis' x='%d' y='12' text-anchor='end'>%s</text>",
                LEFT - 8, HtmlReporter.escape(unit)));
        for (long tick = 0; tick <= top; tick += step) {
            double y = TOP + plotH - plotH * tick / top;
            sb.append(fmt("<line class='grid' x1='%d' y1='%.1f' x2='%d' y2='%.1f'/>",
                    LEFT, y, WIDTH - RIGHT, y));
            sb.append(fmt("<text class='axis' x='%d' y='%.1f' text-anchor='end'>%s</text>",
                    LEFT - 8, y + 4, DashboardReporter.compact(tick)));
        }
        int every = Math.max(1, (int) Math.ceil(n / 14.0));
        for (int i = 0; i < n; i++) {
            double x = LEFT + slot * i + (slot - barW) / 2;
            double y = TOP + plotH;
            for (Series s : series) {
                long v = s.values()[i];
                if (v == 0) continue;
                double h = plotH * v / top;
                y -= h;
                sb.append(fmt("<rect x='%.1f' y='%.1f' width='%.1f' height='%.1f' fill='%s'>",
                        x, y, barW, h, s.color()))
                  .append("<title>").append(HtmlReporter.escape(labels.get(i) + " · " + s.name()
                        + ": " + String.format(Locale.ROOT, "%,d", v) + " " + unit))
                  .append("</title></rect>");
            }
            if (i % every == 0) {
                sb.append(fmt("<text class='axis' x='%.1f' y='%d' text-anchor='middle'>%s</text>",
                        LEFT + slot * i + slot / 2, height - 8, HtmlReporter.escape(labels.get(i))));
            }
        }
        return sb.append("</svg>").toString();
    }

    /** Donut of the series totals with a legend that carries value and share. */
    static String donut(List<Series> series, String unit, LongFunction<String> format) {
        long total = series.stream().mapToLong(Series::total).sum();
        if (total == 0) return "<p class='empty'>No data.</p>";
        double r = 70;
        double circumference = 2 * Math.PI * r;
        double offset = 0;
        StringBuilder ring = new StringBuilder("<svg class='donut' viewBox='0 0 180 180' role='img'>");
        StringBuilder legend = new StringBuilder("<table class='donut-legend'>");
        for (Series s : series) {
            double share = (double) s.total() / total;
            String name = HtmlReporter.escape(s.name());
            String percent = String.format(Locale.ROOT, "%.1f%%", 100 * share);
            ring.append(fmt("<circle cx='90' cy='90' r='%.0f' fill='none' stroke='%s' stroke-width='28' "
                            + "stroke-dasharray='%.2f %.2f' stroke-dashoffset='%.2f' transform='rotate(-90 90 90)'>",
                    r, s.color(), share * circumference, circumference, -offset))
                .append("<title>").append(name).append(": ").append(percent).append("</title></circle>");
            offset += share * circumference;
            legend.append("<tr><td><i style='background:").append(s.color()).append("'></i>")
                  .append(name).append("</td><td>").append(format.apply(s.total()))
                  .append("</td><td>").append(percent).append("</td></tr>");
        }
        ring.append("<text class='donut-value' x='90' y='90' text-anchor='middle'>")
            .append(format.apply(total)).append("</text>")
            .append("<text class='axis' x='90' y='108' text-anchor='middle'>")
            .append(HtmlReporter.escape(unit)).append("</text></svg>");
        return "<div class='donut-row'>" + ring + legend.append("</table></div>");
    }

    /** 1, 2 or 5 times a power of ten, giving about four grid lines. */
    private static long niceStep(long max) {
        double raw = Math.max(1, max / 4.0);
        long magnitude = (long) Math.pow(10, Math.floor(Math.log10(raw)));
        for (long factor : new long[] {1, 2, 5}) {
            if (factor * magnitude >= raw) return factor * magnitude;
        }
        return 10 * magnitude;
    }

    private static String fmt(String format, Object... args) {
        return String.format(Locale.ROOT, format, args);
    }
}
