package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.ScenarioResult;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Stable result ordering and selection independent of table row indexes. */
final class ResultOrder {
    private ResultOrder() { }

    private static final Comparator<ScenarioResult> WORST_FIRST = Comparator.comparingInt((ScenarioResult row) -> row.verdict().ordinal()).thenComparingInt(ScenarioResult::number);

    static List<ScenarioResult> ordered(List<ScenarioResult> rows) { return rows.stream().sorted(WORST_FIRST).toList(); }

    /** By what a column says: numbers by their size and before texts, rows without a value last, equal ones by case number. */
    static List<ScenarioResult> by(List<ScenarioResult> rows, Function<ScenarioResult, String> text, boolean down) {
        record Key(ScenarioResult row, BigDecimal number, String text) { }
        Comparator<Key> order = Comparator.comparing(Key::number, Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(Key::text, String.CASE_INSENSITIVE_ORDER).thenComparing(Key::text);
        return rows.stream().map(row -> { String its = text.apply(row); return new Key(row, number(its), its); })
                .sorted(Comparator.comparing((Key key) -> key.text.isEmpty()).thenComparing(down ? order.reversed() : order).thenComparingInt(key -> key.row.number())).map(Key::row).toList();
    }
    private static final Pattern NUMBER = Pattern.compile("[+-]?\\d{1,40}(?:\\.\\d{1,40})?");
    private static BigDecimal number(String text) { return text.length() < 90 && NUMBER.matcher(text).matches() ? new BigDecimal(text) : null; }

    static Integer selection(List<ScenarioResult> rows, Integer current, boolean userPicked) {
        if (userPicked && current != null && rows.stream().anyMatch(row -> row.number() == current)) return current;
        if (userPicked || rows.isEmpty()) return null;
        return Collections.min(rows, WORST_FIRST).number();
    }
}
