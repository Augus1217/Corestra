package dev.nquangit.corestra.manual;

import dev.nquangit.corestra.flow.*;
import dev.nquangit.corestra.flow.execution.StepExecutionProgress;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import dev.nquangit.corestra.flow.execution.StepExecutionProgress.Phase;
import static dev.nquangit.corestra.manual.ManualRunProgress.State.*;

class ManualRunProgressTest {
    private static FlowDefinition flow() {
        var request = new StoredRequestTemplate("GET", "https", "api.test", 443, "/", List.of(), "");
        return new FlowDefinition("parent", "Parent", "", true, List.of(
                new FlowStep("one", "One", true, "", request, List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.CONTINUE_FLOW),
                new FlowStep("two", "Two", true, "", request, List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW),
                new FlowStep("off", "Off", false, "", request, List.of(), List.of(), List.of(), FlowStep.StepErrorStrategy.FAIL_FLOW)), null, null, null);
    }
    private static StepExecutionProgress event(String flow, String step, StepExecutionProgress.Phase phase, int attempt, int code) {
        return new StepExecutionProgress("run", flow, flow, step, step, phase, attempt, code, "");
    }
    @Test void overallPicksTheMostSevereScheduledState() {
        var progress = new ManualRunProgress(flow(), 0, 2, false);
        assertEquals(NOT_RUN, progress.overall());
        progress.accept(event("parent", "one", Phase.STARTED, 1, 0)); assertEquals(RUNNING, progress.overall());
        progress.accept(event("parent", "one", Phase.COMPLETED, 1, 200)); assertEquals(NOT_RUN, progress.overall());
        progress.accept(event("parent", "two", Phase.STARTED, 1, 0)); progress.accept(event("parent", "two", Phase.COMPLETED, 1, 200));
        assertEquals(COMPLETED, progress.overall()); // the disabled step is not scheduled
        var failed = new ManualRunProgress(flow(), 0, 2, false);
        failed.accept(event("parent", "one", Phase.STARTED, 1, 0)); failed.accept(event("parent", "one", Phase.FAILED, 1, 500));
        failed.accept(event("parent", "two", Phase.STARTED, 1, 0)); assertEquals(FAILED, failed.overall());
        var stopped = new ManualRunProgress(flow(), 0, 2, false);
        stopped.accept(event("parent", "one", Phase.STARTED, 1, 0)); stopped.finish(true); assertEquals(STOPPED, stopped.overall());
    }
    @Test void aStepToCheckIsNeitherDoneNorFailedAndCanBeReadAgain() {
        var progress = new ManualRunProgress(flow(), 0, 2, false);
        for (String step : List.of("one", "two")) { progress.accept(event("parent", step, Phase.STARTED, 1, 0)); progress.accept(event("parent", step, Phase.COMPLETED, 1, step.equals("one") ? 200 : 401)); }
        progress.finish(false);
        progress.markCheck(java.util.Map.of("two", "session lost (401)", "off", "never sent"));
        assertEquals(CHECK, progress.overall());
        assertEquals("1✓ 1!", progress.shortSummary());
        assertEquals("2/2 done · 1 to check", progress.summary());
        assertEquals(new ManualRunProgress.Status(CHECK, 1, 401, "session lost (401)"), progress.snapshot().get("two"));
        assertEquals(SKIPPED, progress.snapshot().get("off").state());
        progress.markCheck(java.util.Map.of());
        assertEquals(COMPLETED, progress.overall());
    }
    @Test void progressResetsForEachRunAndCountsRetriesAsOneRequest() {
        var progress = new ManualRunProgress(flow(), 0, 2, false);
        assertEquals(NOT_RUN, progress.snapshot().get("one").state()); assertEquals(SKIPPED, progress.snapshot().get("off").state());
        progress.accept(event("parent", "one", Phase.STARTED, 1, 0)); assertEquals(RUNNING, progress.snapshot().get("one").state());
        progress.accept(event("parent", "one", Phase.FAILED, 1, 0)); progress.accept(event("parent", "one", Phase.STARTED, 2, 0));
        assertEquals(RUNNING, progress.snapshot().get("one").state()); assertEquals(2, progress.snapshot().get("one").attempt());
        progress.accept(event("parent", "one", Phase.COMPLETED, 2, 200)); assertEquals("1/2 done", progress.summary());
        assertEquals(NOT_RUN, new ManualRunProgress(flow(), 0, 2, false).snapshot().get("one").state());
    }
    @Test void cancellationKeepsEarlierCompletedAndFailedRequestsAndLeavesUnstartedGray() {
        var progress = new ManualRunProgress(flow(), 0, 2, false);
        progress.accept(event("parent", "one", Phase.STARTED, 1, 0)); progress.accept(event("parent", "one", Phase.COMPLETED, 1, 200));
        progress.accept(event("parent", "two", Phase.STARTED, 1, 0)); progress.accept(event("parent", "two", Phase.FAILED, 1, 0)); progress.finish(true);
        assertEquals(COMPLETED, progress.snapshot().get("one").state()); assertEquals(STOPPED, progress.snapshot().get("two").state());
        progress.accept(event("parent", "two", Phase.COMPLETED, 1, 200)); assertEquals(STOPPED, progress.snapshot().get("two").state());
        var failed = new ManualRunProgress(flow(), 0, 2, false);
        failed.accept(event("parent", "one", Phase.FAILED, 1, 0)); failed.finish(false);
        assertEquals(FAILED, failed.snapshot().get("one").state()); assertEquals(NOT_RUN, failed.snapshot().get("two").state());
    }
    @Test void childIdsAreIgnoredAndSingleStepCanExplicitlyRunDisabledRequest() {
        var progress = new ManualRunProgress(flow(), 2, 2, true);
        progress.accept(event("child", "off", Phase.STARTED, 1, 0)); assertEquals(NOT_RUN, progress.snapshot().get("off").state());
        progress.accept(event("parent", "one", Phase.STARTED, 1, 0)); assertEquals(SKIPPED, progress.snapshot().get("one").state());
        progress.accept(event("parent", "off", Phase.STARTED, 1, 0)); assertEquals(RUNNING, progress.snapshot().get("off").state());
        progress.finish(false); assertEquals(FAILED, progress.snapshot().get("off").state());
    }
    @Test void restartingFlowClearsLaterColorsAndStopDoesNotMarkUnsentPreparationAsRunning() {
        var progress = new ManualRunProgress(flow(), 0, 2, false);
        progress.accept(event("parent", "one", Phase.STARTED, 1, 0)); progress.accept(event("parent", "one", Phase.COMPLETED, 1, 200));
        progress.accept(event("parent", "two", Phase.STARTED, 1, 0)); progress.accept(event("parent", "two", Phase.COMPLETED, 1, 500));
        progress.accept(event("parent", "one", Phase.STARTED, 2, 0));
        assertEquals(NOT_RUN, progress.snapshot().get("two").state()); assertEquals("0/2 done", progress.summary());
        progress.accept(event("parent", "one", Phase.FAILED, 2, 0), true);
        progress.accept(event("parent", "two", Phase.STARTED, 2, 0), true); progress.accept(event("parent", "two", Phase.FAILED, 2, 0), true);
        progress.finish(true);
        assertEquals(STOPPED, progress.snapshot().get("one").state()); assertEquals(NOT_RUN, progress.snapshot().get("two").state());
    }

    @Test void breakpointSkipMarksOnlyTheScheduledUnstartedStep() {
        var progress = new ManualRunProgress(flow(), 0, 1, false);
        progress.markSkipped("two");
        progress.markSkipped("off");
        assertEquals(SKIPPED, progress.snapshot().get("two").state());
        assertEquals("Skipped at breakpoint", progress.snapshot().get("two").detail());
        assertEquals(SKIPPED, progress.snapshot().get("off").state(), "outside-range state stays unchanged");
        assertEquals("Disabled or outside the selected range", progress.snapshot().get("off").detail());
    }

    @Test void anAnswerOfAnotherRunIsEarlierOnlyForAStepThisRunWasToSend() {
        var progress = new ManualRunProgress(flow(), 0, 1, false, "run-2", null, null);
        assertFalse(progress.earlier("one", "run-1"), "still running: nothing is known yet");
        progress.finish(false);
        assertFalse(progress.earlier("one", "run-2"));
        assertTrue(progress.earlier("one", "run-1"));
        assertFalse(progress.earlier("three", "run-1"), "outside the range nothing newer was expected");

        var next = new ManualRunProgress(flow(), 0, 0, true, "run-3", null, progress);
        next.finish(false);
        assertTrue(next.earlier("two", "run-1"), "a run of another step does not make the old answer newer");
        assertFalse(next.earlier("two", "run-2"));
        var again = new ManualRunProgress(flow(), 1, 1, true, "run-4", null, next);
        assertFalse(again.earlier("two", "run-4"), "answered now, though the run goes on");
        var render = new ManualRunProgress(flow(), 1, 1, true, "run-5", "two", new ManualRunProgress(flow(), 0, 2, false));
        render.finish(false);
        assertFalse(render.earlier("two", "run-1"), "a render sends nothing, so no answer is due");
    }

    @Test void aLaneThatAStopActionEndedSaysSo() {
        var progress = new ManualRunProgress(flow(), 0, 2, false);
        progress.markEnded("ended at step 1 · one: Flow stopped by action 'Refused'", false);
        assertEquals("ended", progress.shortSummary());
        assertTrue(progress.summary().endsWith(" · ended at step 1 · one: Flow stopped by action 'Refused'"), progress.summary());
        progress.markEnded("ended at step 1 · one: Retry current step limit reached (1)", true);
        assertEquals("failed", progress.shortSummary());
        assertEquals(FAILED, progress.overall());
    }
}
