package dev.nquangit.corestra.scenario;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A test scenario as stored in its own file: it names the functions it needs ({@code transfer(amount)},
 * {@code balance() -> balance}) and never a host, flow, account or token. A project binds the names to its own flows
 * ({@link ProjectFunction}, {@link ScenarioSetup}), so one file runs on every project.
 *
 * <p>Texts of arguments, counts and limits may hold {@code {{name}}}: an input, the current value of a For each value block,
 * or the result of an earlier call ({@code {{order.orderId}}}).</p>
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
@JsonPropertyOrder({"corestra", "version", "id", "name", "about", "people", "functions", "inputs", "run", "rules"})
public record Scenario(String corestra, int version, String id, String name, String about, List<Fn> functions,
                       List<Input> inputs, List<Block> run, List<Rule> rules, List<Person> people) {
    public static final String KIND = "scenario";
    /** The newest file version this Corestra reads. A file gets the oldest one that knows everything in it ({@link #fileVersion}). */
    public static final int VERSION = 3;

    public Scenario {
        corestra = corestra == null ? "" : corestra; id = text(id); name = text(name); about = text(about);
        functions = list(functions); inputs = list(inputs); run = list(run); rules = list(rules); people = list(people);
    }
    /** A scenario with only me and the other person. */
    public Scenario(String corestra, int version, String id, String name, String about, List<Fn> functions, List<Input> inputs, List<Block> run, List<Rule> rules) {
        this(corestra, version, id, name, about, functions, inputs, run, rules, List.of());
    }

    /** Above 1 when it uses something an older Corestra does not know, which then says so instead of leaving it out. */
    int fileVersion() {
        List<Block> all = ScenarioPlanner.flatten(run);
        if (inputs.stream().anyMatch(input -> LiveList.in(input.value()))
                || all.stream().anyMatch(block -> block.oneCase() || block.vary() != null && (block.varied().size() > 1 || LiveList.in(block.values())))) return 3;
        return people.isEmpty() && all.stream().noneMatch(Block::mustAccept) ? 1 : 2;
    }

    public static Scenario create(String id, String name) {
        return new Scenario(KIND, 1, id, name, "", List.of(), List.of(), List.of(), List.of());
    }
    public Scenario withIdentity(String id, String name) { return new Scenario(corestra, version, id, name, about, functions, inputs, run, rules, people); }
    public Scenario withAbout(String about) { return new Scenario(corestra, version, id, name, about, functions, inputs, run, rules, people); }
    public Scenario withFunctions(List<Fn> functions) { return new Scenario(corestra, version, id, name, about, functions, inputs, run, rules, people); }
    public Scenario withInputs(List<Input> inputs) { return new Scenario(corestra, version, id, name, about, functions, inputs, run, rules, people); }
    public Scenario withRun(List<Block> run) { return new Scenario(corestra, version, id, name, about, functions, inputs, run, rules, people); }
    public Scenario withRules(List<Rule> rules) { return new Scenario(corestra, version, id, name, about, functions, inputs, run, rules, people); }

    public Scenario withPeople(List<Person> people) { return new Scenario(corestra, version, id, name, about, functions, inputs, run, rules, people); }
    Scenario withVersion(int version) { return new Scenario(corestra, version, id, name, about, functions, inputs, run, rules, people); }

    /** The declared function of that name, or null. */
    public Fn function(String name) { return functions.stream().filter(f -> f.name().equals(name)).findFirst().orElse(null); }

    /**
     * A function the scenario needs; {@code params} are filled by calls, {@code returns} are read back from its responses.
     * An {@code optional} one only serves rules: a test may leave it out, and those rules are then not checked.
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Fn(String name, List<String> params, List<String> returns, String about, @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean optional) {
        public Fn(String name, List<String> params, List<String> returns, String about) { this(name, params, returns, about, false); }
        public Fn { name = text(name); params = list(params); returns = list(returns); about = text(about); }
        /** {@code transfer(amount) → id}. */
        public String signature() { return name + "(" + String.join(", ", params) + ")" + (returns.isEmpty() ? "" : " → " + String.join(", ", returns)); }
    }

    /** A value the user sets per project; {@code value} is the default. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Input(String name, String value, String about) {
        public Input { name = text(name); value = text(value); about = text(about); }
    }

    /** A person the scenario names, for example “maker”; the test chooses who that is. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Person(String name, String about) {
        public Person { name = text(name); about = text(about); }
    }

    /** Who sends a request: me, the other person, or one of {@link #people()}. One object per name, so {@code ==} compares people. */
    public static final class Who implements Comparable<Who> {
        private static final Map<String, Who> KNOWN = new java.util.concurrent.ConcurrentHashMap<>();
        public static final Who ME = of("me"), OTHER = of("other");
        private final String name;
        private Who(String name) { this.name = name; }
        @com.fasterxml.jackson.annotation.JsonCreator static Who read(String name) {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("blank");
            return of(name);
        }
        public static Who of(String name) { return KNOWN.computeIfAbsent(text(name).strip(), Who::new); }
        @com.fasterxml.jackson.annotation.JsonValue public String name() { return name; }
        /** Neither me nor the other person, so one of the scenario's own. */
        public boolean named() { return this != ME && this != OTHER; }
        /** In a sentence: "me", "the other person", "maker". */
        public String shown() { return this == OTHER ? "the other person" : name; }
        /** "my", "the other person's", "maker's". */
        public String whose() { return this == ME ? "my" : shown() + "'s"; }
        /** Behind the name of a call: blank for me, " as other", " as maker". */
        public String as() { return this == ME ? "" : " as " + name; }
        /** Me, the other person, then by name. */
        @Override public int compareTo(Who that) { return java.util.Comparator.comparing((Who who) -> who == ME ? 0 : who == OTHER ? 1 : 2).thenComparing(Who::name).compare(this, that); }
        @Override public String toString() { return name; }
    }

    /** Ways to change the bound flow of a Mutate block. */
    public enum Change {
        @JsonProperty("skip") SKIP, @JsonProperty("repeat") REPEAT, @JsonProperty("again-later") AGAIN_LATER,
        @JsonProperty("swap") SWAP, @JsonProperty("borrow") BORROW, @JsonProperty("other-person") OTHER_PERSON
    }

    /**
     * One block; exactly one of {@code call}, {@code repeat}, {@code vary}, {@code mutate}, {@code orders} is set ({@link #kind()}).
     * CALL and MUTATE use {@code as} (null = me) and {@code with}; REPEAT and VARY are followed/filled by {@code blocks}:
     * REPEAT runs its blocks {@code repeat} times, one after the other or, with {@code together}, all at the same moment;
     * with {@code prepareOnce} the steps before the deciding request run once and all calls send what they gave.
     * VARY gives {@code {{vary}}} one value per case for its blocks; "user, password" takes the values two by two ({@link #varied()}),
     * and with {@code oneCase} one case runs its blocks for every value, one after the other. ORDERS makes one case per sequence of 1 to
     * {@code orders} of its blocks, each usable more than once (looks for loops that leave a gain).
     * {@code endRefused} of a CALL: an ended session is the refusal that is tested (a logout), so nobody signs in again.
     * {@code together} sends every call inside at the same moment; {@code allow} on it counts all of them.
     * {@code allow} of a CALL is how many of its calls may be accepted in one case: "0" = it must be refused; null = not judged.
     * {@code mustAccept} of a CALL: it has to be accepted, or the case shows nothing (it prepares the case, or proves that the request works).
     * {@code name} of a CALL: what it gives is read as {@code {{name.result}}} instead of under its function; null = no name.
     * {@code blockedAfter} of a CALL inside a REPEAT: after so many refused tries the server must block (429, 423, or an answer
     * with {@code blockedText}); null = not judged.
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonPropertyOrder({"call", "name", "mutate", "repeat", "together", "prepare-once", "vary", "values", "in-one-case", "orders", "as", "with", "allow", "must-accept", "blocked-after", "blocked-text", "ended-is-refused", "changes", "do"})
    public record Block(@JsonInclude(JsonInclude.Include.NON_NULL) String call, @JsonInclude(JsonInclude.Include.NON_NULL) String mutate,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String repeat, @JsonInclude(JsonInclude.Include.NON_NULL) String vary,
                        String values, Who as, Map<String, String> with,
                        List<Change> changes, @JsonProperty("do") List<Block> blocks,
                        @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean together,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String orders, @JsonInclude(JsonInclude.Include.NON_NULL) String allow,
                        @JsonProperty("prepare-once") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean prepareOnce,
                        @JsonProperty("ended-is-refused") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean endRefused,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String name,
                        @JsonProperty("blocked-after") @JsonInclude(JsonInclude.Include.NON_NULL) String blockedAfter,
                        @JsonProperty("blocked-text") @JsonInclude(JsonInclude.Include.NON_NULL) String blockedText,
                        @JsonProperty("must-accept") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean mustAccept,
                        @JsonProperty("in-one-case") @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean oneCase) {
        public enum Kind { CALL, MUTATE, REPEAT, VARY, ORDERS }

        public Block { values = vary == null ? values : text(values); with = map(with); changes = list(changes); blocks = list(blocks); together &= repeat != null; prepareOnce &= together; endRefused &= call != null; mustAccept &= call != null; oneCase &= vary != null; name = blank(name); blockedAfter = blank(blockedAfter); blockedText = blank(blockedText); }
        private static String blank(String text) { return text == null || text.isBlank() ? null : text.strip(); }

        public static Block call(String fn, Who as, Map<String, String> with) { return new Block(fn, null, null, null, null, as, with, null, null, false, null, null, false, false, null, null, null, false, false); }
        public static Block mutate(String fn, List<Change> changes) { return new Block(null, fn, null, null, null, Who.ME, null, changes, null, false, null, null, false, false, null, null, null, false, false); }
        public static Block repeat(String times, List<Block> blocks) { return new Block(null, null, times, null, null, null, null, null, blocks, false, null, null, false, false, null, null, null, false, false); }
        public static Block vary(String name, String values, List<Block> blocks) { return new Block(null, null, null, name, values, null, null, null, blocks, false, null, null, false, false, null, null, null, false, false); }
        public static Block orders(String longest, List<Block> blocks) { return new Block(null, null, null, null, null, null, null, null, blocks, false, longest, null, false, false, null, null, null, false, false); }

        /** The kind, or null when the block names none or more than one. */
        @JsonIgnore public Kind kind() {
            Kind kind = null;
            Object[] set = {call, mutate, repeat, vary, orders};
            for (int i = 0; i < set.length; i++) if (set[i] != null) { if (kind != null) return null; kind = Kind.values()[i]; }
            return kind;
        }
        /** Function called or mutated, else null. */
        @JsonIgnore public String function() { return call != null ? call : mutate; }
        /** What its results are read under: its name, else its function. */
        @JsonIgnore public String result() { return name != null ? name : function(); }
        /** "create_order (a)", or only the function when the call has no name. */
        @JsonIgnore public String shown() { return name != null ? function() + " (" + name + ")" : function(); }
        /** The names a VARY gives: one, or several for a list whose values belong together ("user, password"). */
        @JsonIgnore public List<String> varied() { return vary == null ? List.of() : java.util.Arrays.stream(vary.split(",", -1)).map(String::strip).toList(); }
        @JsonIgnore public boolean container() { return repeat != null || vary != null || orders != null; }
        public Block withBlocks(List<Block> blocks) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withRepeat(String times) { return new Block(call, mutate, times, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withTogether(boolean together) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, together ? allow : null, together && prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withPrepareOnce(boolean once) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, once, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withAs(Who as) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withArgs(Map<String, String> with) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withAllow(String allow) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withEndRefused(boolean refused) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, refused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withChanges(List<Change> changes) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withName(String name) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withMustAccept(boolean must) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, must, oneCase); }
        public Block withBlocked(String after, String text) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, after, text, mustAccept, oneCase); }
        public Block withVary(String names) { return new Block(call, mutate, repeat, names, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withValues(String values) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, oneCase); }
        public Block withOneCase(boolean one) { return new Block(call, mutate, repeat, vary, values, as, with, changes, blocks, together, orders, allow, prepareOnce, endRefused, name, blockedAfter, blockedText, mustAccept, one); }
    }

    /** One summand of a checked value: result {@code get} of {@code call}, multiplied by {@code times} (blank = 1), read as {@code of} (null = as the rule says). */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Term(String call, String get, String times, Who of) {
        public Term(String call, String get, String times) { this(call, get, times, null); }
        public Term { call = text(call); get = text(get); times = text(times); }
    }

    public enum Measure { @JsonProperty("change") CHANGE, @JsonProperty("end") END }
    public enum Compare {
        @JsonProperty("at-most") AT_MOST("at most"), @JsonProperty("at-least") AT_LEAST("at least"),
        @JsonProperty("exactly") EXACTLY("exactly"), @JsonProperty("not") NOT("anything but"),
        /** The text a value ends as; {@code than} lists what it may, or may not, be. */
        @JsonProperty("is") IS("one of"), @JsonProperty("is-not") IS_NOT("not one of");
        public final String words;
        Compare(String words) { this.words = words; }
        public boolean text() { return this == IS || this == IS_NOT; }
        public boolean holds(java.math.BigDecimal value, java.math.BigDecimal limit) {
            int c = value.compareTo(limit);
            return switch (this) { case AT_MOST -> c <= 0; case AT_LEAST -> c >= 0; case EXACTLY -> c == 0; case NOT -> c != 0; case IS, IS_NOT -> throw new IllegalStateException("A text has no size"); };
        }
    }
    /** When a rule counts: always, only after the last request was accepted (status &lt; 400), or only after it was refused. */
    public enum When { @JsonProperty("always") ALWAYS, @JsonProperty("accepted") ACCEPTED, @JsonProperty("refused") REFUSED }

    /**
     * Something that must always hold. Either {@code refuse} is set (that person must be refused on the other's objects)
     * or the sum of {@code value}, read as {@code of} (null = me) with arguments {@code with}, is compared with {@code than}: a
     * number text or {@link #NORMAL} (the same measure in the unchanged run; needs a Mutate block and measure CHANGE).
     *
     * @param fee what may get lost between two people whose changes are added up; more than that is worth a look. Blank = nothing
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    @JsonPropertyOrder({"value", "of", "with", "measure", "must", "than", "fee", "when", "refuse"})
    public record Rule(List<Term> value, Who of, Map<String, String> with, Measure measure, Compare must, String than, When when, Who refuse, String fee) {
        public static final String NORMAL = "normal";
        public Rule(List<Term> value, Who of, Map<String, String> with, Measure measure, Compare must, String than, When when, Who refuse) {
            this(value, of, with, measure, must, than, when, refuse, "");
        }
        public Rule {
            value = list(value); with = map(with); fee = text(fee);
            if (refuse == null) {
                measure = measure == null ? Measure.CHANGE : measure; must = must == null ? Compare.AT_MOST : must;
                than = than == null ? "0" : than; when = when == null ? When.ALWAYS : when;
            }
        }
        public static Rule change(String fn, String get, Compare must, String than, When when) {
            return new Rule(List.of(new Term(fn, get, "")), Who.ME, null, Measure.CHANGE, must, than, when, null);
        }
        public static Rule refused(Who who) { return new Rule(null, null, null, null, null, null, null, who); }
        @JsonIgnore public boolean againstNormal() { return refuse == null && !must.text() && NORMAL.equals(than); }
        /** Whose value a term of this rule is. */
        public Who person(Term term) { return term.of() != null ? term.of() : of == null ? Who.ME : of; }
        /** Whether it is about what changed since before the case; a text is compared as it is at the end. */
        @JsonIgnore public boolean changes() { return refuse == null && measure == Measure.CHANGE && !must.text(); }
        /** Whether it adds up what two people gain and lose. */
        @JsonIgnore public boolean twoPeople() { return changes() && value.stream().map(this::person).distinct().count() > 1; }
    }

    private static String text(String value) { return value == null ? "" : value; }
    private static <T> List<T> list(List<T> value) { return value == null ? List.of() : List.copyOf(value); }
    private static Map<String, String> map(Map<String, String> value) {
        return value == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(value));
    }
}
