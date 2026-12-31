package dev.nquangit.corestra.scenario;

import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.http.csrf.CsrfFields;
import dev.nquangit.corestra.http.extract.HttpMessageSnapshot;
import dev.nquangit.corestra.intel.RawHttpMessages;
import dev.nquangit.corestra.intel.flow.OneTimeValues;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.ToIntFunction;
import java.util.regex.Pattern;

/**
 * The places a new function is likely about, by plain rules over their names: what is worth changing in a call, and what it gives back.
 * Everything else stays in {@link FunctionSlots}. Who sends it, and which steps are left out, is never suggested.
 */
public final class SuggestedPlaces {
    private static final int SHOWN = 6, TICKED = 3, LISTED = 8, NEVER = 9;
    private static final Set<String> MONEY = Set.of("amount", "amt", "total", "sum", "price", "cost", "quantity", "qty"), CODE = Set.of("code", "coupon", "voucher", "promo"),
            OTHER_CODE = Set.of("country", "postal", "post", "zip", "language", "lang", "currency", "area", "device", "error", "status", "response", "result"),
            RECIPIENT = Set.of("recipient", "receiver", "beneficiary", "payee"), ROLE = Set.of("role", "roles", "permission", "permissions", "admin"), ID = Set.of("id", "uuid", "guid"),
            OF_A_PERSON = Set.of("user", "account", "customer", "member", "owner", "profile", "tenant", "person"),
            LEFT = Set.of("balance", "balances", "credit", "credits", "points", "stock", "remaining", "available"), TOKEN = Set.of("token", "code"), STATE = Set.of("status", "state");
    private static final Pattern TRACKING = Pattern.compile("(?i)(.*[./])?(utm_.*|gclid|fbclid|msclkid|_ga.*|_|ts|timestamp|(x[-_])?(trace|span|correlation|request|session|client|device|visitor|tracking|event)[-_]?(id|uuid))");

    private SuggestedPlaces() { }

    /**
     * @param name   a short name for the parameter or result, used once in the list
     * @param ticked chosen without asking: at most three
     */
    public record Place(FunctionSlots.Choice choice, String name, boolean ticked) { }

    /** The first places for parameters. @param needs variables nothing gives a value: without them the flow cannot be sent */
    public static List<Place> params(FlowDefinition source, List<FunctionSlots.Choice> choices, List<String> needs) {
        FlowDefinition flow = FlowStepEffective.materialize(source);
        Set<String> once = new HashSet<>();
        OneTimeValues.find(flow).forEach(field -> field.stepIds().forEach(step -> once.add(step + " " + field.target() + " " + field.selector().toLowerCase(Locale.ROOT))));
        List<String> answers = flow.steps().stream().map(step -> !step.enabled() ? "" : RawHttpMessages.responseFromBase64(step.lastResponseRaw()).map(SuggestedPlaces::text).orElse("")).toList();
        return first(flow, choices, 5, choice -> {
            ProjectFunction.Slot slot = choice.slot();
            if (slot.isVariable() && needs.contains(slot.selector())) return 0;
            List<String> words = words(choice.name());
            boolean money = words.stream().anyMatch(MONEY::contains);
            if (!slot.isVariable()) {
                int at = ProjectFunction.at(flow, slot.stepId());
                String value = at < 0 ? null : FunctionSlots.value(flow.steps().get(at), slot);
                if (value == null || value.contains("{{") || slot.kind().equals("REQUEST_HEADER") || slot.kind().equals("REQUEST_COOKIE") || choice.word() || once.contains(slot.stepId() + " " + slot.kind() + " " + slot.selector().toLowerCase(Locale.ROOT))
                        || flow.steps().get(at).injectRules().stream().anyMatch(rule -> rule.enabled() && rule.target().name().equals(slot.kind()) && rule.targetSelector().equalsIgnoreCase(slot.selector()))) return NEVER;
                // An amount that a page showed before is still what a test changes; another value of an earlier answer belongs to it.
                if (!money && value.length() > 3 && answers.subList(0, at).stream().anyMatch(answer -> answer.contains(value))) return NEVER;
            }
            if (noise(choice.name())) return NEVER;
            if (money) return 1;
            if (!words.isEmpty() && CODE.contains(words.getLast()) && words.stream().noneMatch(OTHER_CODE::contains)) return 2;
            if (words.stream().anyMatch(RECIPIENT::contains) || !words.isEmpty() && words.getFirst().equals("to")) return 3;
            if (words.stream().anyMatch(ROLE::contains)) return 4;
            return !id(words) ? LISTED : words.stream().anyMatch(OF_A_PERSON::contains) ? 6 : 5;
        });
    }

    /** The first places for results: what is left, a new id, a token, a state. */
    public static List<Place> returns(FlowDefinition source, List<FunctionSlots.Choice> choices) {
        FlowDefinition flow = FlowStepEffective.materialize(source);
        List<String> sent = flow.steps().stream().map(step -> step.requestTemplate().pathAndQuery() + "\n" + step.requestTemplate().body()).toList();
        List<Place> found = first(flow, choices, 4, choice -> {
            ProjectFunction.Slot slot = choice.slot();
            List<String> words = words(choice.name());
            if (slot.kind().equals("HEADER") || slot.kind().equals("COOKIE") || noise(choice.name())) return NEVER;
            if (slot.kind().equals("STATUS_CODE")) return LISTED;
            if (FunctionSlots.every(slot)) return id(words(slot.selector())) ? 5 : 6;
            if (slot.selector().matches(".*/\\d+(/.*)?")) return 7; // one of many: which one is no rule's guess
            if (words.stream().anyMatch(LEFT::contains)) return 1;
            int at = slot.isVariable() ? -1 : ProjectFunction.at(flow, slot.stepId());
            if (id(words)) return at >= 0 && ScenarioPlanner.changesState(flow.steps().get(at)) && !choice.preview().isBlank() && sent.subList(0, at + 1).stream().noneMatch(text -> text.contains(choice.preview())) ? 2 : 6;
            return words.stream().anyMatch(TOKEN::contains) ? 3 : words.stream().anyMatch(STATE::contains) ? 4 : LISTED;
        });
        if (found.isEmpty() || found.stream().anyMatch(Place::ticked) || !FunctionSlots.every(found.getFirst().choice.slot()) || !id(words(found.getFirst().choice.slot().selector()))) return found;
        List<Place> ids = new ArrayList<>(found); ids.set(0, new Place(ids.getFirst().choice, ids.getFirst().name, true)); // a flow that only lists things is asked for their ids
        return List.copyOf(ids);
    }

    private static List<Place> first(FlowDefinition flow, List<FunctionSlots.Choice> choices, int surely, ToIntFunction<FunctionSlots.Choice> rank) {
        FlowStep decides = ScenarioPlanner.decider(flow.steps().stream().filter(FlowStep::enabled).toList());
        record Ranked(FunctionSlots.Choice choice, int rank) { }
        List<Ranked> ranked = choices.stream().map(choice -> new Ranked(choice, rank.applyAsInt(choice))).filter(each -> each.rank < NEVER)
                .sorted(Comparator.comparingInt(Ranked::rank).thenComparing(each -> decides == null || !decides.id().equals(each.choice.slot().stepId()))).toList();
        List<Place> out = new ArrayList<>(); Set<String> names = new HashSet<>(), said = new HashSet<>();
        int ticked = 0;
        for (Ranked each : ranked) {
            String name = shortName(each.choice.name());
            if (out.size() == SHOWN || !said.add(name.toLowerCase(Locale.ROOT) + "=" + each.choice.preview())) continue; // the same value in another step: among the others
            boolean tick = each.rank <= surely && ticked < TICKED && !names.contains(name);
            out.add(new Place(each.choice, free(name, names), tick));
            if (tick) ticked++;
        }
        return List.copyOf(out);
    }

    /** "price" for "items.0.price". */
    public static String shortName(String selector) {
        String[] parts = selector.split("[./\\[\\]'\"]+");
        for (int i = parts.length - 1; i >= 0; i--) if (!parts[i].isBlank() && !parts[i].matches("\\d+|\\*")) return parts[i];
        return selector.isBlank() ? "value" : selector;
    }
    /** {@code name}, or with the first number that makes it another one than those of {@code used}; it is added there. */
    public static String free(String name, Set<String> used) {
        String free = name;
        for (int i = 2; !used.add(free); i++) free = name + i;
        return free;
    }

    private static boolean id(List<String> words) { return !words.isEmpty() && ID.contains(words.getLast()); }
    private static boolean noise(String name) { return TRACKING.matcher(name).matches() || CsrfFields.COMMON.stream().anyMatch(shortName(name)::equalsIgnoreCase); }
    private static List<String> words(String name) {
        return java.util.Arrays.stream(shortName(name).replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT).split("[^\\p{L}\\d]+")).filter(word -> !word.isEmpty()).toList();
    }
    private static String text(HttpMessageSnapshot answer) { return String.join("\n", answer.headers()) + "\n" + answer.body(); }
}
