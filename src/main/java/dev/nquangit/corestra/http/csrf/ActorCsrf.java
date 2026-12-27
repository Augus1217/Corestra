package dev.nquangit.corestra.http.csrf;

import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest;

import java.util.List;
import java.util.Set;

/**
 * CSRF tokens for the requests Corestra itself sends as one Auth Profile (Access Testing, Shadow replay): a captured request
 * holds the token of the user it was captured from, and a server that refuses it has said nothing about the actor's rights.
 */
public interface ActorCsrf {
    /** Knows no tokens and judges nothing. */
    ActorCsrf NONE = new ActorCsrf() {
        @Override public Fit fit(String actorId, long stateUpdatedAt, String host, MutableHttpRequest captured, MutableHttpRequest request) { return Fit.of(request); }
        @Override public String received(Fit fit, int status, List<String> headers, String body) { return ""; }
    };

    /**
     * {@code request}, ready but for signing, with the actor's own newest token in every CSRF field that still has the value it has in
     * {@code captured} (the request as stored); a value a placeholder or a rule wrote stays. Uses up no token.
     * {@code stateUpdatedAt} = of the actor's state that {@code request} was written with: the run may have started before its last login.
     */
    Fit fit(String actorId, long stateUpdatedAt, String host, MutableHttpRequest captured, MutableHttpRequest request);

    /**
     * The answer to a request made by {@link #fit}: its tokens count as sent, those in the answer are remembered for the same login, and so are its cookies.
     * Returns what it did to the actor's session when the user should know; blank = nothing.
     */
    String received(Fit fit, int status, List<String> headers, String body);

    /** The actor's cookie jar as it is now, when {@code held} is what a longer run read when it started; {@code held} after another login. */
    default String cookies(String actorId, long stateUpdatedAt, String held) { return held; }

    /** The login page the answer redirects to, which says that the actor's session is over; blank = it does not. */
    default String loginRedirect(Fit fit, int status, List<String> headers) { return ""; }

    /**
     * @param replaced   what was replaced, for people
     * @param stale      why a refusal of this request does not prove anything about the actor's rights; blank = every CSRF field
     *                   holds a value the actor's session received for this request and has not used here
     * @param doubt      a weaker reason a refusal may still be the CSRF check, for a warning; blank = none
     * @param session    Session profile the tokens belong to; blank = none, the answer is not read
     * @param fields     its CSRF fields, null without a session
     * @param foreign    captured tokens it still carries, which are not this session's even when the answer repeats them
     * @param generation login of that session ({@code epoch} = of its Auth Profile)
     * @param actor      Auth Profile whose cookie jar the answer changes, for its login {@code login}; -1 = the answer changes none
     */
    record Fit(MutableHttpRequest request, List<String> replaced, String stale, String doubt, String session, CsrfFields fields, Set<String> foreign,
               long generation, long epoch, String host, String actor, long login) {
        public static Fit of(MutableHttpRequest request) {
            return new Fit(request, List.of(), "", "", "", null, Set.of(), 0, 0, "", "", -1);
        }

        /** This request, whose answer may change the cookies of {@code actor}'s login {@code login}. */
        public Fit sentBy(String actor, long login, String host) {
            return new Fit(request, replaced, stale, doubt, session, fields, foreign, generation, epoch, host, actor, login);
        }

        /** Whether anything in an answer with these header lines is kept. */
        public boolean teaches(List<String> headers) {
            return !session.isEmpty() || login >= 0 && CookieJar.sets(headers);
        }

        /** This request, sent with a session that another login has replaced since. */
        public Fit outdated() {
            return new Fit(request, replaced, "this user was logged in again while this ran, and its tokens are of the new login; run it again", "", "", null,
                    Set.of(), 0, 0, host, actor, -1);
        }

        /** Whether an answer with these header lines has a body worth reading. */
        public boolean reads(List<String> headers) {
            return teaches(headers) && CsrfTokens.readsBody(headers);
        }
    }

    /** Whether an answer with {@code status} may be a refused CSRF token: 401 asks for a login, 404 and 5xx are no answer to a bad token. */
    static boolean mayRefuseToken(int status) {
        return status != 401 && status != 404 && status < 500;
    }
}
