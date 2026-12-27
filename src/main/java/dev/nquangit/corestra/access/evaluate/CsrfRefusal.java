package dev.nquangit.corestra.access.evaluate;

import dev.nquangit.corestra.access.matrix.ExpectedResult;
import dev.nquangit.corestra.access.result.Verdict;
import dev.nquangit.corestra.http.csrf.ActorCsrf;

import java.util.List;
import java.util.stream.Stream;

/** Keeps a refused CSRF token from passing as access control: such a denial says nothing about the actor's rights. */
public final class CsrfRefusal {
    private static final String UNPROVEN = "Refused, but not proven: ";

    private CsrfRefusal() { }

    /**
     * {@code evaluation} of a row's answer, or REVIEW with the reason when the server may only have refused the request's CSRF token.
     * A deny indicator of {@code profile} that matches the answer's own content is proof enough.
     */
    public static EvaluationResult checked(EvaluationResult evaluation, ExpectedResult expected, int status, String rawResponse,
                                           EvaluationProfile profile, ActorCsrf.Fit csrf) {
        boolean refused = evaluation.verdict() == Verdict.OK && expected == ExpectedResult.DENY
                || evaluation.verdict() == Verdict.SUSPICIOUS && expected == ExpectedResult.ALLOW
                || evaluation.verdict() == Verdict.REVIEW && status >= 400;
        if (!refused || !ActorCsrf.mayRefuseToken(status) || csrf.stale().isEmpty() && csrf.doubt().isEmpty()
                || new BasicResultEvaluator().saysDenied(profile, status, rawResponse)) return evaluation;
        if (!csrf.stale().isEmpty()) return new EvaluationResult(Verdict.REVIEW, UNPROVEN + "HTTP " + status
                + " may be the CSRF check, because " + csrf.stale() + " (" + evaluation.reason()
                + "). A deny indicator for the text of a real access refusal also settles it", evaluation.warnings());
        return new EvaluationResult(evaluation.verdict(), evaluation.reason(),
                Stream.concat(evaluation.warnings().stream(), Stream.of("HTTP " + status + " may be the CSRF check: " + csrf.doubt())).toList());
    }

    /** Why a post-check that got {@code status} proves nothing, or blank. */
    public static String unproven(int status, ActorCsrf.Fit csrf) {
        return status < 400 || !ActorCsrf.mayRefuseToken(status) || csrf.stale().isEmpty() ? "" : UNPROVEN + "HTTP " + status
                + " may be the CSRF check, because " + csrf.stale();
    }

    /** The weaker reason, for a warning, or blank. */
    public static String doubt(int status, ActorCsrf.Fit csrf) {
        return status < 400 || !ActorCsrf.mayRefuseToken(status) || csrf.doubt().isEmpty() ? "" : "HTTP " + status + " may be the CSRF check: " + csrf.doubt();
    }

    /** Whether {@code reason} was written by {@link #checked}. */
    public static boolean unproven(String reason) {
        return reason != null && reason.startsWith(UNPROVEN);
    }
}
