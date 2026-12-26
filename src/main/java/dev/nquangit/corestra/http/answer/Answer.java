package dev.nquangit.corestra.http.answer;

/**
 * What one response means.
 *
 * @param shown    the answer in short, as the server gave it: "409", or "200, E409 Duplicate request"
 * @param why      what decided it: an answer rule, a failure rule of the session, or the status alone
 * @param byStatus no answer rule decided, so only the status was read
 */
public record Answer(Meaning meaning, String shown, String why, boolean byStatus) {
    /** UNCLEAR and SESSION_LOST say nothing about the request itself, so they never prove that it was refused. */
    public enum Meaning { ACCEPTED, REFUSED, SESSION_LOST, UNCLEAR, NO_ANSWER, NOT_SENT }

    public static final Answer NO_ANSWER = new Answer(Meaning.NO_ANSWER, "no answer", "the server did not answer", true);
    public static final Answer NOT_SENT = new Answer(Meaning.NOT_SENT, "not sent", "the request was not sent", true);

    /** Starts {@link #why()} of a refusal that may also be the end of the session. */
    public static final String DOUBT = "this status can also mean a lost session, by failure rule ";

    public boolean is(Meaning other) { return meaning == other; }

    /** Whether an answer rule covers the request and has something to say, if only that it leaves this answer unclear. */
    public boolean ruled() { return !byStatus || meaning == Meaning.UNCLEAR && why.startsWith(AnswerRules.WHY); }

    /** Refused, but only a fresh sign-in can tell that from a session that has ended. */
    public boolean mayBeLost() { return meaning == Meaning.REFUSED && why.startsWith(DOUBT); }

    /** The same answer once the session is known to have ended, or to have worked. */
    public Answer resolved(boolean lost) { return why.startsWith(DOUBT) ? new Answer(lost ? Meaning.SESSION_LOST : Meaning.REFUSED, shown, why, byStatus) : this; }

    /** For lists that already show the status: "accepted", "refused: E409 Duplicate request". */
    public String words() {
        String word = switch (meaning) { case ACCEPTED -> "accepted"; case REFUSED -> "refused"; case SESSION_LOST -> "session lost"; case UNCLEAR -> "unclear"; case NO_ANSWER -> "no answer"; case NOT_SENT -> "not sent"; };
        int said = shown.indexOf(", ");
        return said < 0 ? word : word + ": " + shown.substring(said + 2);
    }

    /** Without an answer rule: 2xx accepted, 401 session lost, 408/425/429 unclear, other 4xx refused, everything else unclear. */
    public static Answer byStatus(int status) {
        if (status <= 0) return NO_ANSWER;
        Meaning meaning = status >= 200 && status < 300 ? Meaning.ACCEPTED : status == 401 ? Meaning.SESSION_LOST
                : status >= 400 && status < 500 && status != 408 && status != 425 && status != 429 ? Meaning.REFUSED : Meaning.UNCLEAR;
        return new Answer(meaning, String.valueOf(status), "by status only", true);
    }
}
