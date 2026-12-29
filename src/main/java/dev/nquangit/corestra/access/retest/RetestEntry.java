package dev.nquangit.corestra.access.retest;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import dev.nquangit.corestra.access.evaluate.OwnerDiff;
import dev.nquangit.corestra.access.result.Verdict;

import java.util.Objects;

/**
 * One matrix row's outcome kept in a retest baseline: verdict, response status ({@code -1} = no response) and the
 * Vs owner summary ("" when the row has no owner response to compare with). {@code answerRule} = fingerprint of the answer rule that judged it, "" when none did.
 * {@code leftOut} = what the ignore rules kept out of that summary ("3 fields ignored (2 everywhere)"), "" when nothing; shown, never compared.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record RetestEntry(String testCaseId, String rowName, String resultId, Verdict verdict, int status, String ownerSummary,
                          String answerRule, @JsonInclude(JsonInclude.Include.NON_EMPTY) String leftOut) {
    public RetestEntry {
        testCaseId = Objects.requireNonNullElse(testCaseId, "");
        rowName = Objects.requireNonNullElse(rowName, "");
        resultId = Objects.requireNonNullElse(resultId, "");
        verdict = Objects.requireNonNullElse(verdict, Verdict.NOT_RUN);
        ownerSummary = Objects.requireNonNullElse(ownerSummary, "");
        answerRule = Objects.requireNonNullElse(answerRule, "");
        leftOut = Objects.requireNonNullElse(leftOut, "");
    }

    public RetestEntry(String testCaseId, String rowName, String resultId, Verdict verdict, int status, String ownerSummary, String answerRule) {
        this(testCaseId, rowName, resultId, verdict, status, ownerSummary, answerRule, "");
    }

    /** The owner summary as shown: "same as owner* · 1 field ignored". */
    public String owner() { return ownerSummary.isBlank() ? "" : OwnerDiff.shown(ownerSummary, leftOut); }
}
