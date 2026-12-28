package dev.nquangit.corestra.access.race;

import dev.nquangit.corestra.access.evaluate.CsrfRefusal;
import dev.nquangit.corestra.access.result.Verdict;
import dev.nquangit.corestra.http.answer.Answer;

import java.util.List;

/**
 * Aggregate verdict of one race and the sentence that explains it.
 *
 * <p>Without a success limit the race takes the worst worker verdict. With a limit ("at most N
 * successes") the limit decides: more accepted requests (2xx, or what the answer rule says) than allowed is suspicious, whatever each
 * worker's own verdict said (ten redemptions of a one-time coupon on an ALLOW row are each "OK").
 *
 * @param verdict aggregate verdict
 * @param reason one-line explanation
 */
record RaceVerdict(Verdict verdict, String reason) {

    static RaceVerdict of(List<RaceWorkerResult> workers, int maxSuccesses) {
        long sent = workers.stream().filter(worker -> worker.statusCode() > 0).count();
        long successes = workers.stream().filter(RaceWorkerResult::accepted).count();
        long errors = workers.stream().filter(worker -> worker.verdict() == Verdict.ERROR).count();
        boolean ruled = workers.stream().anyMatch(worker -> worker.answer().isPresent());
        long unclear = workers.stream().flatMap(worker -> worker.answer().stream())
                .filter(answer -> !answer.is(Answer.Meaning.ACCEPTED) && !answer.is(Answer.Meaning.REFUSED)).count();
        String counts = successes + " of " + workers.size() + (ruled ? " were accepted (by the answer rule)" : " got 2xx")
                + (sent < workers.size() ? ", " + (workers.size() - sent) + " got no response" : "");
        if (maxSuccesses >= 0) {
            if (successes > maxSuccesses) {
                return new RaceVerdict(Verdict.SUSPICIOUS, counts + "; at most " + maxSuccesses
                        + " should succeed - possible race condition.");
            }
            if (errors > 0) {
                return new RaceVerdict(Verdict.ERROR, counts + " (limit " + maxSuccesses + " kept); "
                        + errors + " worker(s) failed.");
            }
            RaceWorkerResult unproven = successes > 0 ? null : workers.stream().filter(worker -> CsrfRefusal.unproven(worker.reason())).findFirst().orElse(null);
            if (unproven != null) return new RaceVerdict(Verdict.REVIEW, counts + ", so the limit of " + maxSuccesses + " was not tested. " + unproven.reason());
            if (unclear > 0) {
                return new RaceVerdict(Verdict.REVIEW, counts + "; " + unclear
                        + " gave no clear answer, so the limit of " + maxSuccesses + " is not proven kept.");
            }
            return new RaceVerdict(Verdict.OK, counts + "; within the limit of " + maxSuccesses + ".");
        }
        Verdict worst = Verdict.NOT_RUN;
        for (RaceWorkerResult worker : workers) {
            worst = worse(worst, worker.verdict());
        }
        return new RaceVerdict(worst == Verdict.NOT_RUN && !workers.isEmpty() ? Verdict.REVIEW : worst,
                counts + "; worst worker verdict " + worst + ".");
    }

    /** Returns the more severe verdict: SUSPICIOUS, then ERROR, REVIEW, OK, NOT_RUN. */
    static Verdict worse(Verdict first, Verdict second) {
        return rank(second) > rank(first) ? second : first;
    }

    private static int rank(Verdict verdict) {
        if (verdict == null) return -1;
        return switch (verdict) {
            case SUSPICIOUS -> 4;
            case ERROR -> 3;
            case REVIEW -> 2;
            case OK -> 1;
            case NOT_RUN -> 0;
        };
    }
}
