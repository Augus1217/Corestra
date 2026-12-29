package dev.nquangit.corestra.scenario;

import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;

/**
 * The same request in the normal run a case is compared with.
 *
 * @param row  the normal run; null = there is none
 * @param sent the request there, with its answer; null = none to compare with
 * @param why  why there is none; blank = there is one
 */
public record NormalRun(ScenarioResult row, ScenarioResult.Sent sent, String why) {
    private static NormalRun none(String why) { return new NormalRun(null, null, why); }

    /** @param rows all rows of the run, in any order */
    public static NormalRun of(ScenarioResult row, ScenarioResult.Sent sent, List<ScenarioResult> rows) {
        String label = name(row);
        List<ScenarioResult> all = rows.stream().filter(each -> each.number() != row.number() && normal(each) && label.startsWith(values(each))).toList();
        // "n = 1, m = 2, " is closer than "n = 1, "; then the newest one before the case, which it was judged against.
        List<ScenarioResult> near = all.stream().sorted(Comparator.comparing((ScenarioResult each) -> -values(each).length())
                .thenComparing(each -> each.number() > row.number()).thenComparing(each -> Math.abs(each.number() - row.number()))).toList();
        if (near.isEmpty()) return none(normal(row) ? "This is the normal run itself: the other cases are compared with it." : "There is no normal run to compare with: only a test that changes a flow sends the unchanged flow as well.");
        if (sent.dropped()) return none("The text of this answer was not kept, to save memory. Run the case again to compare it.");
        if (sent.response().isBlank()) return none("There was no answer to compare.");
        if (sent.stepId().isBlank()) return none("This result is from an older version, which did not note the step. Run the case again to compare it.");
        Predicate<ScenarioResult.Sent> step = each -> each.stepId().equals(sent.stepId()), mine = step.and(each -> each.who().equals(sent.who()));
        // A step that only this case sent as this person: with the answer the normal run's own person got.
        Predicate<ScenarioResult.Sent> same = near.stream().flatMap(each -> each.sent().stream()).anyMatch(mine) ? mine : step;
        int nth = (int) row.sent().subList(0, Math.max(0, identity(row.sent(), sent))).stream().filter(same).count();
        NormalRun first = null;
        for (ScenarioResult each : near) {
            if (!values(each).equals(values(near.getFirst()))) break; // other values
            List<ScenarioResult.Sent> there = each.sent().stream().filter(same).toList();
            ScenarioResult.Sent found = there.isEmpty() ? null : there.get(Math.min(nth, there.size() - 1)); // a repeated step: with the last one
            NormalRun answer = new NormalRun(each, null, found == null ? each.sent().isEmpty() ? "The requests of the normal run were not kept, to save space. Run this case again: the normal run is then sent again too." : "The normal run did not send this step."
                    : found.dropped() ? "The answers of the normal run were not kept, to save memory. Run this case again: the normal run is then sent again too."
                    : found.response().isBlank() ? "The normal run got no answer to this step." : "");
            if (answer.why.isEmpty()) return new NormalRun(each, found, "");
            if (first == null) first = answer;
        }
        return first;
    }

    private static int identity(List<ScenarioResult.Sent> all, ScenarioResult.Sent one) { for (int i = 0; i < all.size(); i++) if (all.get(i) == one) return i; return 0; }
    private static String name(ScenarioResult row) { String label = ScenarioRun.label(row); return label.startsWith(ScenarioRunner.AT_END) ? label.substring(ScenarioRunner.AT_END.length()) : label; }
    /** Not the one at the end: by then what the flow needs may be used up. */
    private static boolean normal(ScenarioResult row) { String label = ScenarioRun.label(row); return row.cell().isBlank() && !label.startsWith(ScenarioRunner.AT_END) && (label.equals(ScenarioRunner.NORMAL) || label.endsWith(", " + ScenarioRunner.NORMAL)); }
    /** "n = 1, " of "n = 1, Normal run". */
    private static String values(ScenarioResult normal) { String label = ScenarioRun.label(normal); return label.substring(0, label.length() - ScenarioRunner.NORMAL.length()); }
}
