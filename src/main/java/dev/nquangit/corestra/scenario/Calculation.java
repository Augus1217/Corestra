package dev.nquangit.corestra.scenario;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * A text such as {@code {{balance.value}} * 0.1 + 1} that stands for a number. The whole text has to be numbers, {@code {{…}}},
 * {@code + - * /}, parentheses and {@code round(…, digits)}, with at least one {@code {{…}}} and one operator that has a space on
 * both sides: ids, dates and phone numbers such as {@code {{a}}-{{b}}} stay texts. A value that is not clearly one number is never guessed.
 */
final class Calculation {
    /** Before the name of an input: its value is a calculation, made where it is used. No name can start with one of these marks. */
    static final String INPUT = "=";
    /** Before the name of a value: "true" = its dots group thousands, "false" = they start the decimals. */
    static final String DOTS = ".";
    /** Before the name of a value to try: how it was calculated, or why it could not be. */
    static final String HOW = "#", BAD = "!";
    /** Before the name of a value to try: it is sent as a text, but was most likely meant to be calculated. */
    static final String NEAR = "~";
    /** Digits after the dot of a result; a division inside is more exact, or 100 / 3 * 3 would not be 100. */
    private static final int DIGITS = 10, INSIDE = 40;
    /** Inputs calculated from inputs; more than that is a circle. */
    private static final int MAX_DEPTH = 20;

    /** The text is a calculation, but one of its values cannot be calculated with. */
    static final class Bad extends IllegalArgumentException { Bad(String message) { super(message); } }

    private interface Node { BigDecimal value(Function<String, BigDecimal> values); }

    private final String text;
    private int at;
    private boolean template, spaced;

    private Calculation(String text) { this.text = text; }

    static boolean is(String text) { return parse(text) != null; }

    private static Node parse(String text) {
        if (text == null || text.length() > 2_000 || !text.contains("{{") || !SPACED.matcher(text).find()) return null;
        Calculation parser = new Calculation(text);
        try {
            Node node = parser.sum(0);
            parser.blank();
            return parser.at == text.length() && parser.template && parser.spaced ? node : null;
        } catch (NotOne other) { return null; }
    }
    private static final Pattern SPACED = Pattern.compile("\\s[-+*/]\\s");
    private static final class NotOne extends RuntimeException { NotOne() { super(null, null, false, false); } }

    private void blank() { while (at < text.length() && Character.isWhitespace(text.charAt(at))) at++; }
    /** The operator at this place when it is one of {@code any}, else 0. */
    private char operator(String any) {
        blank();
        if (at >= text.length() || any.indexOf(text.charAt(at)) < 0) return 0;
        spaced |= at > 0 && Character.isWhitespace(text.charAt(at - 1)) && at + 1 < text.length() && Character.isWhitespace(text.charAt(at + 1));
        return text.charAt(at++);
    }
    private boolean take(String word) { blank(); boolean there = text.startsWith(word, at); if (there) at += word.length(); return there; }
    private void need(String word) { if (!take(word)) throw new NotOne(); }

    private Node sum(int depth) {
        if (depth > 50) throw new NotOne();
        Node left = product(depth);
        for (char op = operator("+-"); op != 0; op = operator("+-")) {
            Node a = left, b = product(depth); boolean plus = op == '+';
            left = values -> { BigDecimal x = a.value(values), y = b.value(values); return plus ? x.add(y) : x.subtract(y); };
        }
        return left;
    }
    private Node product(int depth) {
        Node left = one(depth);
        for (char op = operator("*/"); op != 0; op = operator("*/")) {
            int from = at; Node a = left, b = one(depth); boolean times = op == '*', fixed = !text.substring(from, at).contains("{{");
            left = values -> {
                BigDecimal x = a.value(values), y = b.value(values);
                if (times) return x.multiply(y);
                if (y.signum() == 0 && values == ANY && !fixed) return x; // only the values of the run can tell
                if (y.signum() == 0) throw new Bad("it divides by 0");
                return x.divide(y, INSIDE, RoundingMode.HALF_UP);
            };
        }
        return left;
    }
    private Node one(int depth) {
        if (depth > 50) throw new NotOne();
        if (take("-")) { Node minus = one(depth + 1); return values -> minus.value(values).negate(); }
        if (take("(")) { Node inside = sum(depth + 1); need(")"); return inside; }
        if (take("round(")) {
            Node inside = sum(depth + 1); need(","); String digits = number(); need(")");
            int scale = ScenarioPlanner.whole(digits);
            if (scale < 0 || scale > DIGITS) throw new NotOne();
            return values -> inside.value(values).setScale(scale, RoundingMode.HALF_UP);
        }
        if (take("{{")) {
            int end = text.indexOf("}}", at); String name = end < 0 ? "" : text.substring(at, end).strip();
            if (name.isEmpty() || name.contains("{") || name.contains("}")) throw new NotOne();
            at = end + 2; template = true;
            return values -> values.apply(name);
        }
        String number = number(); BigDecimal value = new BigDecimal(number);
        return values -> {
            if (ScenarioRunner.ONE_DOT.matcher(number).matches()) throw new Bad(number + " may mean " + number.replace(".", "") + " or " + ScenarioRunner.plain(value) + ". Write " + number.replace(".", "") + ", or " + number + "0 if the dot starts the decimals");
            return value;
        };
    }
    private static final Pattern NUMBER = Pattern.compile("(?:0|[1-9]\\d*)(?:\\.\\d+)?");
    private String number() {
        blank();
        var found = NUMBER.matcher(text).region(at, text.length());
        if (!found.lookingAt()) throw new NotOne();
        at = found.end();
        return found.group();
    }

    /** Stands for the values of a run. */
    private static final Function<String, BigDecimal> ANY = name -> BigDecimal.ONE;

    /** What is wrong with the calculation whatever its values are, or blank. */
    static String problem(String text) {
        Node node = parse(text);
        if (node == null) return "";
        try { node.value(ANY); return ""; }
        catch (Bad bad) { return not(text, bad); }
    }

    private static String not(String text, Bad bad) { return "“" + text.strip() + "” cannot be calculated: " + bad.getMessage(); }

    /** The number, and "{{a}} + 1 (100 + 1)" to show where it comes from. */
    record Made(BigDecimal value, String how) { }

    /** @throws Bad when a value is not clearly one number; @throws IllegalArgumentException when one is missing */
    static Made of(String text, Map<String, String> context) { return of(text, context, 0); }
    private static Made of(String text, Map<String, String> context, int depth) {
        if (depth > MAX_DEPTH) throw new Bad("it needs its own result");
        Map<String, String> read = new LinkedHashMap<>(), odd = new LinkedHashMap<>();
        try {
            BigDecimal value = parse(text).value(name -> {
                BigDecimal one = value(name, context, depth);
                String plain = ScenarioRunner.plain(one), raw = context.get(name).strip(); BigDecimal same = ScenarioRunner.decimal(raw);
                read.put(name, one.signum() < 0 ? "(" + plain + ")" : plain);
                if (!context.containsKey(INPUT + name) && (same == null || same.compareTo(one) != 0)) odd.put(raw, plain);
                return one;
            });
            if (depth == 0 && value.scale() > DIGITS) value = value.setScale(DIGITS, RoundingMode.HALF_UP);
            StringBuilder how = new StringBuilder(text.strip()).append(" (").append(ScenarioPlanner.fill(text.strip(), read));
            odd.forEach((raw, plain) -> how.append("; “").append(raw).append("” read as ").append(plain));
            return new Made(value, how.append(")").toString());
        } catch (Bad bad) { throw depth > 0 ? bad : new Bad(not(text, bad)); }
    }

    private static BigDecimal value(String name, Map<String, String> context, int depth) {
        if (!context.containsKey(name)) throw new IllegalArgumentException("{{" + name + "}} has no value");
        String raw = context.get(name);
        if (context.containsKey(INPUT + name)) return of(raw, context, depth + 1).value();
        String dots = context.get(DOTS + name), text = raw.strip();
        if (text.isEmpty()) throw new Bad("{{" + name + "}} is blank");
        String short_ = text.length() <= 60 ? text : text.substring(0, 59) + "…";
        BigDecimal value = clear(text, dots == null ? null : Boolean.valueOf(dots));
        if (value != null) return value;
        BigDecimal other = clear(text, true);
        throw new Bad("{{" + name + "}} is “" + short_ + "”, " + (other != null ? "and its dot may group thousands or start the decimals. " + (name.contains(".") ? "Let the function read a plain number" : "Write it without that dot, or with another number of decimals") : "which is not clearly one number"));
    }

    private static final String UNIT = "(?:\\p{Sc}|[A-Z]{3}|(?iu:đ|đồng|vnđ|rp\\.?))?", GAP = "[\\s\\u00a0\\u202f]*";
    /** Money and nothing else: "Order 12" and "12 of 30" hold numbers too. */
    private static final Pattern MONEY = Pattern.compile(GAP + "[-+\\u2212]?" + GAP + UNIT + GAP + "[-+\\u2212]?" + GAP + "\\d[\\d.,'\\u2019\\s\\u00a0\\u202f]*(?:[eE][+-]?\\d+)?" + GAP + UNIT + GAP);

    /** The number, or null while more than one reading is possible: "950.000" without a unit, "1,234", or "007", which is an id. */
    private static BigDecimal clear(String text, Boolean dots) {
        if (Boolean.FALSE.equals(dots) && text.matches("-?\\d+(\\.\\d+)?")) return ScenarioRunner.decimal(text);
        if (text.length() > 200 || !MONEY.matcher(text).matches() || text.matches("[-+]?0\\d.*") || text.matches("[-+]?\\d{1,3},\\d{3}") || dots == null && ScenarioRunner.ONE_DOT.matcher(text).matches()) return null;
        return ScenarioRunner.number(text, dots);
    }

    /** Whether a text holds a value that a {@link CaseFlow.Recorder} gave in place of an answer: there is no number to calculate with. */
    static boolean recorded(String text) { return text.contains(CaseFlow.MARK); }

    /** The numbers of a text whose own calculation this is, or that is one calculated input or value: its dot starts the decimals. */
    static boolean made(String text, Map<String, String> context) {
        if (is(text)) return true;
        String whole = text == null ? "" : text.strip();
        if (!whole.startsWith("{{") || whole.indexOf("}}") != whole.length() - 2) return false;
        String name = whole.substring(2, whole.length() - 2).strip();
        return context.containsKey(INPUT + name) || "false".equals(context.get(DOTS + name));
    }
}
