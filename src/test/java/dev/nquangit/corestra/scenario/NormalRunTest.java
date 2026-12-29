package dev.nquangit.corestra.scenario;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NormalRunTest {
    private static ScenarioResult.Sent sent(String step, String who, String response) {
        return new ScenarioResult.Sent("1 " + step, who, 200, "GET / HTTP/1.1\r\n\r\n", response, "", false, "https://a.test", "", 1, 1, "", step);
    }
    private static ScenarioResult row(int number, String label, String cell, ScenarioResult.Sent... sent) {
        return new ScenarioResult(number, label, cell, ScenarioResult.Verdict.OK, List.of("x"), List.of(), List.of(sent), 0);
    }

    @Test void theSameStepOfTheSamePersonIsFoundAlsoWhenItWasSentMoreThanOnce() {
        var normal = row(1, "Normal run", "", sent("read", "me", "before"), sent("read", "other", "theirs"), sent("pay", "me", "paid"), sent("read", "me", "after"));
        var repeat = row(2, "Repeat 2 Pay", "REPEAT:pay", sent("read", "me", "a"), sent("pay", "me", "b"), sent("pay", "me", "c"), sent("read", "me", "d"));
        List<ScenarioResult> all = List.of(normal, repeat);
        assertEquals(List.of("before", "paid", "paid", "after"), repeat.sent().stream().map(each -> NormalRun.of(repeat, each, all).sent().response()).toList());
    }

    @Test void aStepSentAsTheOtherPersonIsComparedWithTheOneOfMine() {
        var normal = row(1, "Normal run", "", sent("read", "me", "mine"), sent("pay", "me", "paid"));
        var other = row(2, "1 read as other person", "OTHER_PERSON:read", sent("read", "other", "theirs"), sent("pay", "me", "paid"));
        assertEquals("mine", NormalRun.of(other, other.sent().getFirst(), List.of(normal, other)).sent().response());
    }

    @Test void everyCaseIsComparedWithTheNormalRunOfItsOwnValuesAndTheOneBeforeIt() {
        var one = row(1, "n = 1, Normal run", "", sent("pay", "me", "one"));
        var ten = row(3, "n = 10, Normal run", "", sent("pay", "me", "ten"));
        var end = row(5, "At the end: n = 10, Normal run", "", sent("pay", "me", "end"));
        var again = row(6, "Again: n = 10, Normal run", "", sent("pay", "me", "ten again"));
        var before = row(4, "n = 10, Skip Buy", "SKIP:buy", sent("pay", "me", "x"));
        var after = row(7, "Again: n = 10, Skip Buy", "SKIP:buy", sent("pay", "me", "y"));
        List<ScenarioResult> all = List.of(one, ten, before, end, again, after);
        assertEquals(3, NormalRun.of(before, before.sent().getFirst(), all).row().number());
        assertEquals(6, NormalRun.of(after, after.sent().getFirst(), all).row().number());
        assertEquals(3, NormalRun.of(end, end.sent().getFirst(), all).row().number());
    }

    @Test void whenThereIsNothingToCompareTheReasonIsSaid() {
        var normal = row(1, "Normal run", "", sent("pay", "me", "paid"));
        var skip = row(2, "Skip Buy", "SKIP:buy", sent("pay", "me", "x"), sent("new", "me", "x"));
        assertTrue(why(normal, 0, normal, skip).startsWith("This is the normal run itself"));
        assertTrue(why(skip, 0, skip).startsWith("There is no normal run"));
        assertTrue(why(skip, 1, normal, skip).startsWith("The normal run did not send this step"));
        assertTrue(why(skip, 0, normal.withSent(List.of(normal.sent().getFirst().bare())), skip).startsWith("The answers of the normal run were not kept"));
        assertTrue(why(skip, 0, normal.withSent(List.of()), skip).startsWith("The requests of the normal run were not kept"));
        var old = row(2, "Skip Buy", "SKIP:buy", new ScenarioResult.Sent("1 Pay", "me", 200, "GET", "x", "", false, ""));
        assertTrue(why(old, 0, normal, old).contains("older version"));
        // An earlier one that still has its text is better than none.
        var later = row(3, "Again: Normal run", "", normal.sent().getFirst().bare());
        var again = row(4, "Again: Skip Buy", "SKIP:buy", sent("pay", "me", "x"));
        assertEquals(1, NormalRun.of(again, again.sent().getFirst(), List.of(normal, later, again)).row().number());
    }
    private static String why(ScenarioResult row, int index, ScenarioResult... all) { return NormalRun.of(row, row.sent().get(index), List.of(all)).why(); }
}
