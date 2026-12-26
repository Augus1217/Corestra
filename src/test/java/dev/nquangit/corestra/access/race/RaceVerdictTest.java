package dev.nquangit.corestra.access.race;

import dev.nquangit.corestra.access.matrix.RunStatus;
import dev.nquangit.corestra.access.result.Verdict;
import dev.nquangit.corestra.http.answer.Answer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ten answers with status 200 are not ten successes when the server says "refused" in the body. */
class RaceVerdictTest {
    private static RaceWorkerResult worker(Answer.Meaning meaning) {
        RaceWorkerResult worker = new RaceWorkerResult(0, 0, RunStatus.COMPLETED, Verdict.OK, 200, "", "", 0, 0, 0, List.of());
        return meaning == null ? worker : worker.withAnswer(new Answer(meaning, "200, x", "answer rule for h", false));
    }

    @Test
    void theLimitCountsWhatTheAnswerRuleCallsAccepted() {
        assertEquals(Verdict.SUSPICIOUS, RaceVerdict.of(List.of(worker(null), worker(null)), 1).verdict(), "by status both went through");
        RaceVerdict kept = RaceVerdict.of(List.of(worker(Answer.Meaning.ACCEPTED), worker(Answer.Meaning.REFUSED)), 1);
        assertEquals(Verdict.OK, kept.verdict());
        assertTrue(kept.reason().startsWith("1 of 2 were accepted (by the answer rule)"), kept.reason());
        assertEquals(Verdict.SUSPICIOUS, RaceVerdict.of(List.of(worker(Answer.Meaning.ACCEPTED), worker(Answer.Meaning.ACCEPTED)), 1).verdict());
        assertEquals(Verdict.REVIEW, RaceVerdict.of(List.of(worker(Answer.Meaning.ACCEPTED), worker(Answer.Meaning.UNCLEAR)), 1).verdict());
    }
}
