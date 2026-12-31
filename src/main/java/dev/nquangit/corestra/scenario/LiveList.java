package dev.nquangit.corestra.scenario;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A list that is read from a function when the test starts, written as one item of a value list:
 * {@code each(list_orders.ids as other up to 200)}. It stands wherever a list may stand: a For each value, the default of an input,
 * the input of a test, also between typed values.
 *
 * @param function name the scenario gives the function, or the name of a function of the project (a test's own values)
 * @param result   what it gives back; every value of that result is one value of the list
 * @param as       who calls it
 * @param limit    only the first so many values; 0 = all
 */
public record LiveList(String function, String result, Scenario.Who as, int limit) {
    /** A function of the project may be called "list orders 2" or "GET /v1.0/orders (copy)", so only the last dot ends its name. */
    private static final Pattern FORM = Pattern.compile("each\\(\\s*((?:[^()\\n]|\\([^()\\n]*\\))+)\\.([^\\s.()]+)(?:\\s+as\\s+([^()\\n]+?))?(?:\\s+up\\s+to\\s+(\\d{1,5}))?\\s*\\)");

    public LiveList { as = as == null ? Scenario.Who.ME : as; }

    /** The live list one item stands for, or null. */
    public static LiveList of(String item) {
        Matcher form = FORM.matcher(item == null ? "" : item.strip());
        return !form.matches() ? null : new LiveList(form.group(1), form.group(2), form.group(3) == null ? null : Scenario.Who.of(form.group(3)), form.group(4) == null ? 0 : Integer.parseInt(form.group(4)));
    }
    /** Whether a value list has one in it that is not in quotes. */
    public static boolean in(String list) { return !all(list).isEmpty(); }
    /** Every one of a value list, in its order. */
    public static java.util.List<LiveList> all(String list) {
        return list == null || !list.contains("each(") ? java.util.List.of() : ScenarioPlanner.splitValues(list).stream().map(LiveList::of).filter(java.util.Objects::nonNull).toList();
    }
    /** As it is written in a list. */
    public String text() { return "each(" + function + "." + result + (as == Scenario.Who.ME ? "" : " as " + as.name()) + (limit > 0 ? " up to " + limit : "") + ")"; }
    /** "list_orders.ids": how a sentence names it. */
    public String shown() { return function + "." + result; }
}
