package dev.nquangit.corestra.session;

import dev.nquangit.corestra.auth.runtime.AuthManager;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.csrf.ActorCsrf;
import dev.nquangit.corestra.http.csrf.CsrfFields;
import dev.nquangit.corestra.http.csrf.CsrfTokens;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** CSRF tokens per Session profile and login: another login starts empty. Runtime only. */
public final class SessionCsrf implements ActorCsrf {
    /** On a request: send its CSRF fields as written, whatever its value (to test a wrong token). Never reaches the target. */
    public static final String KEEP_HEADER = "X-Corestra-Csrf";

    /** {@code generation} = login the Session Handler made or saw, {@code epoch} = session stored in the Auth Profile, whoever asked for it (Access Testing, Shadow). */
    private record Held(long generation, long epoch, CsrfTokens tokens) { }

    /** Whose tokens a request sent as an Auth Profile gets; {@code none} = why it gets none, blank = those of Session profile {@code profileId}. */
    record Actor(String profileId, CsrfFields fields, String none) { }

    private final Function<String, CsrfFields> fields;
    private final ToLongFunction<String> generation, epoch;
    private final Function<String, Actor> actors;
    private final Function<String, String> names;
    private final BiPredicate<String, Long> replaced;
    private final Supplier<AuthManager> auths;
    private final BiFunction<String, MutableHttpRequest, Map<String, String>> jar;
    private final BiConsumer<String, AuthManager.Received> changed;
    private final InjectionService injections = new InjectionService();
    private final Map<String, Held> held = new ConcurrentHashMap<>();

    /** {@code fields}, {@code generation}, {@code epoch} and {@code names} answer per Session profile id, {@code actors} and
     * {@code replaced} (whether another session replaced the state updated then) per Auth Profile id. {@code auths} (may give null) keeps
     * the cookies of answers, {@code jar} = those a Session profile's cookie jar sends with a request, empty without one;
     * {@code changed} hears what an answer did to the cookies of an Auth Profile. */
    SessionCsrf(Function<String, CsrfFields> fields, ToLongFunction<String> generation, ToLongFunction<String> epoch, Function<String, String> names,
                Function<String, Actor> actors, BiPredicate<String, Long> replaced, Supplier<AuthManager> auths,
                BiFunction<String, MutableHttpRequest, Map<String, String>> jar, BiConsumer<String, AuthManager.Received> changed) {
        this.changed = changed;
        this.auths = auths;
        this.jar = jar;
        this.replaced = replaced;
        this.epoch = epoch;
        this.actors = actors;
        this.fields = fields;
        this.generation = generation;
        this.names = names;
    }

    /** The store of login {@code login} or, when that is over, of the newer one. */
    private Held held(String profileId, long login) {
        long actorLogin = epoch.applyAsLong(profileId);
        return held.compute(profileId, (id, old) -> old != null && old.generation() >= login && old.epoch() >= actorLogin ? old
                : new Held(login, actorLogin, new CsrfTokens(injections)));
    }

    /**
     * {@code request}, about to be sent, with this session's tokens in its CSRF fields; the same instance when nothing changes.
     * {@code rules} = the injection rules that run next: a field one of them overwrites is theirs. {@code browser} = the browser
     * wrote the request, so a token this session received stays. {@code sending} false = it is only shown: nothing is logged
     * and no token counts as used.
     */
    public CsrfTokens.Applied apply(String profileId, String host, MutableHttpRequest request, List<InjectRule> rules,
                                    boolean browser, boolean sending) {
        CsrfFields config = fields.apply(profileId);
        List<String> headers = request.headers().stream()
                .filter(line -> !line.regionMatches(true, 0, KEEP_HEADER + ":", 0, KEEP_HEADER.length() + 1)).toList();
        BiPredicate<InjectRule.Target, String> ruled = (target, name) -> rules.stream().anyMatch(rule -> rule.writeStrategy() == InjectRule.WriteStrategy.OVERWRITE
                && (rule.target() == target && name.equalsIgnoreCase(rule.targetSelector())
                || target == InjectRule.Target.REQUEST_COOKIE && rule.target() == InjectRule.Target.REQUEST_HEADER
                && "cookie".equalsIgnoreCase(rule.targetSelector())));
        if (headers.size() < request.headers().size()) {
            Map<String, String> written = CsrfTokens.cookies(headers); // the token of a double submit is in a cookie too, which the jar would replace
            written.keySet().retainAll(jar.apply(profileId, request).keySet());
            written.keySet().removeIf(name -> !CsrfFields.pairedCookie(name) || ruled.test(InjectRule.Target.REQUEST_COOKIE, name));
            return new CsrfTokens.Applied(new MutableHttpRequest(request.requestLine(), headers, request.body(), request.defaultAuthority()), List.of(),
                    config.enabled() ? List.of("fields sent as written (" + KEEP_HEADER + ")") : List.of(), List.of(), List.of(), written);
        }
        if (!config.enabled()) return new CsrfTokens.Applied(request, List.of(), List.of(), List.of(), List.of(), Map.of());
        CsrfTokens tokens = held(profileId, generation.applyAsLong(profileId)).tokens();
        Map<String, String> kept = jar.apply(profileId, request);
        tokens.cookies(config, host, target(request), kept);
        CsrfTokens.Applied applied = tokens.apply(config, host, request, ruled, kept, browser, sending);
        if (!sending) return applied;
        String line = request.requestLine();
        if (!applied.replaced().isEmpty()) CorestraLog.info(CorestraLog.Area.SESSION, names.apply(profileId),
                "CSRF token replaced: " + String.join(", ", applied.replaced()), CorestraLog.details("Request", line, "Host", host));
        if (!applied.kept().isEmpty()) CorestraLog.debug(CorestraLog.Area.SESSION, names.apply(profileId),
                "CSRF token " + String.join(", ", applied.kept()), () -> CorestraLog.details("Request", line, "Host", host));
        if (!applied.missing().isEmpty()) CorestraLog.warn(CorestraLog.Area.SESSION, names.apply(profileId),
                "CSRF field sent as written: " + String.join("; ", applied.missing()),
                CorestraLog.details("Request", line, "Host", host));
        return applied;
    }

    private static final String AS_WRITTEN = "sent as written: ";
    private static final java.util.regex.Pattern NOT_REPLACED = java.util.regex.Pattern.compile("(?im)^" + KEEP_HEADER + ":(?:.*\\| | )" + AS_WRITTEN + "([^|\r\n]*)");

    /** The CSRF fields that {@link #shown} says were sent with a token this session never received, read back from a response; blank = none. */
    public static String notReplaced(String rawResponse) {
        var found = NOT_REPLACED.matcher(java.util.Objects.requireNonNullElse(rawResponse, "").split("\r?\n\r?\n", 2)[0]);
        return found.find() ? found.group(1).strip() : "";
    }

    private static final java.util.regex.Pattern SENT_BEFORE = java.util.regex.Pattern.compile("([^\\s,;|]+) (?:from \\S+ \\(|kept: )already sent once");

    /** The CSRF fields that {@link #shown} says were sent with a token this session had sent before, read back from a response; blank = none. */
    public static String sentBefore(String rawResponse) {
        return java.util.Objects.requireNonNullElse(rawResponse, "").split("\r?\n\r?\n", 2)[0].lines()
                .filter(line -> line.regionMatches(true, 0, KEEP_HEADER + ":", 0, KEEP_HEADER.length() + 1))
                .flatMap(line -> SENT_BEFORE.matcher(line).results()).map(found -> found.group(1)).distinct().sorted().collect(java.util.stream.Collectors.joining(", "));
    }

    /** {@code applied} as the value of the {@link #KEEP_HEADER} shown on the response, where the request is shown as typed; blank = nothing to say. */
    public static String shown(CsrfTokens.Applied applied) {
        return Stream.of(applied.replaced().isEmpty() ? "" : "replaced " + String.join(", ", applied.replaced())
                                + "; add the request header " + KEEP_HEADER + ": keep to send your own value",
                        applied.missing().isEmpty() ? "" : AS_WRITTEN + String.join("; ", applied.missing()),
                        String.join("; ", applied.kept()))
                .filter(part -> !part.isEmpty()).collect(Collectors.joining(" | ")).replaceAll("[^ -~]", "?");
    }

    /** The session stored in the Auth Profile now; read it before a request is sent, for {@link #learn}. */
    public long epoch(String profileId) {
        return epoch.applyAsLong(profileId);
    }

    /**
     * Remembers the tokens of a response to the request {@code sent} of login {@code login}, made while {@code actorLogin}
     * was the {@link #epoch}; one of an older login is ignored.
     */
    public void learn(String profileId, long login, long actorLogin, String host, String target, MutableHttpRequest sent, List<String> headers, String body) {
        CsrfFields config = fields.apply(profileId);
        if (!config.enabled() || generation.applyAsLong(profileId) != login) return;
        Held held = held(profileId, login);
        if (held.generation() != login || held.epoch() != actorLogin) return;
        learn(profileId, held.tokens(), config, host, target, sent, Set.of(), CsrfTokens.carried(config.names(), sent), headers, body);
    }

    private void learn(String profileId, CsrfTokens tokens, CsrfFields config, String host, String target, MutableHttpRequest sent,
                       Set<String> foreign, Set<String> carried, List<String> headers, String body) {
        Set<String> found = tokens.learn(config, host, target, sent.headers(), foreign, carried, headers, body);
        if (!found.isEmpty()) CorestraLog.debug(CorestraLog.Area.SESSION, names.apply(profileId), "CSRF token received: "
                + String.join(", ", found), () -> CorestraLog.details("Page", target, "Host", host));
    }

    @Override
    public Fit fit(String actorId, long stateUpdatedAt, String host, MutableHttpRequest captured, MutableHttpRequest request) {
        Fit fit = fit(actorId, host, captured, request);
        if (!fit.session().isEmpty() && replaced.test(actorId, stateUpdatedAt)) fit = fit.outdated();
        AuthManager auth = auths.get();
        return auth == null ? fit : fit.sentBy(actorId, auth.cookieLogin(actorId, stateUpdatedAt), host);
    }

    @Override
    public String cookies(String actorId, long stateUpdatedAt, String held) {
        AuthManager auth = auths.get();
        return auth == null ? held : auth.cookies(actorId, stateUpdatedAt, held);
    }

    @Override
    public String loginRedirect(Fit fit, int status, List<String> headers) {
        AuthManager auth = auths.get();
        return auth == null || fit.login() < 0 ? "" : auth.loginRedirect(fit.actor(), hostNamed(fit), target(fit.request()), status, raw(status, headers, "")).orElse("");
    }

    private static String target(MutableHttpRequest request) {
        String[] line = request.requestLine().split(" ", 3);
        return line.length > 1 ? line[1] : "/";
    }

    private static String hostNamed(Fit fit) {
        return fit.request().headers().stream().filter(line -> line.regionMatches(true, 0, "Host:", 0, 5)).findFirst()
                .map(line -> line.substring(5).strip()).orElse(fit.host());
    }

    private static String raw(int status, List<String> headers, String body) {
        return "HTTP/1.1 " + status + "\r\n" + String.join("\r\n", headers) + "\r\n\r\n" + body;
    }

    private Fit fit(String actorId, String host, MutableHttpRequest captured, MutableHttpRequest request) {
        List<String> headers = request.headers().stream()
                .filter(line -> !line.regionMatches(true, 0, KEEP_HEADER + ":", 0, KEEP_HEADER.length() + 1)).toList();
        if (headers.size() < request.headers().size()) return Fit.of(new MutableHttpRequest(request.requestLine(), headers, request.body(), request.defaultAuthority()));
        Actor actor = actors.apply(actorId);
        List<String> names = actor.fields().names();
        List<CsrfTokens.Field> old = CsrfTokens.captured(names, captured, request);
        if (!actor.none().isEmpty()) return new Fit(request, List.of(), stale(old, request, List.of(actor.none())), read(old, request), "", null, Set.of(), 0, 0, host, actorId, -1);
        long login = generation.applyAsLong(actor.profileId());
        Held held = held(actor.profileId(), login);
        CsrfTokens tokens = held.tokens();
        Map<String, String> kept = jar.apply(actor.profileId(), request);
        tokens.cookies(actor.fields(), host, target(request), kept);
        MutableHttpRequest fitted = request;
        List<String> replaced = List.of(), notes = List.of(), doubts = List.of();
        Map<String, String> oldCookies = CsrfTokens.cookies(captured.headers()), cookies = CsrfTokens.cookies(request.headers());
        if (!old.isEmpty()) {
            CsrfTokens.Applied applied = tokens.apply(new CsrfFields(true, old.stream().map(CsrfTokens.Field::name).toList()), host, request,
                    (where, selector) -> where == InjectRule.Target.REQUEST_COOKIE ? cookies.containsKey(selector)
                            && !cookies.get(selector).equals(oldCookies.get(selector)) && !cookies.get(selector).equals(kept.get(selector)) : old.stream().noneMatch(field -> field.where() == where
                            && field.selector().equals(selector)), false, false);
            fitted = applied.request();
            replaced = applied.replaced();
            doubts = applied.doubts();
            notes = Stream.concat(applied.missing().stream(), applied.kept().stream()).toList();
        }
        MutableHttpRequest sent = fitted;
        List<CsrfTokens.Field> left = Stream.concat(CsrfTokens.captured(names, captured, sent).stream().filter(field -> !tokens.received(field.value())),
                CsrfTokens.fields(names, sent).stream().filter(field -> tokens.echoed(field.value()))).distinct().toList();
        String stale = stale(left, sent, notes);
        if (stale.isEmpty() && old.stream().anyMatch(field -> field.checked(sent))) stale = String.join("; ", doubts);
        if (stale.isEmpty()) stale = CsrfTokens.fields(names, sent).stream().filter(field -> field.checked(sent) && tokens.usedUp(field.value(), sent)).findFirst()
                .map(field -> "this path already took this user's " + field.name() + " once, and some apps take a token only once; open the page that has it "
                        + "again and rerun").orElse("");
        String spent = CsrfTokens.fields(names, sent).stream().filter(field -> field.checked(sent) && tokens.spent(field.value())).findFirst()
                .map(field -> "this user's " + field.name() + " was already sent once, and some apps take a token only once; open the page that has it "
                        + "again and rerun").orElse("");
        return new Fit(sent, replaced, stale, spent.isEmpty() ? read(left, sent) : spent, actor.profileId(), actor.fields(),
                tokens.foreign(names, captured, sent), held.generation(), held.epoch(), host, actorId, -1);
    }

    /** {@code why} = what is known about the fields; a line that starts with the field's name is the best answer. */
    private static String stale(List<CsrfTokens.Field> fields, MutableHttpRequest request, List<String> why) {
        return fields.stream().filter(field -> field.checked(request)).findFirst()
                .map(field -> "the request still has the captured " + field.name() + "; " + why.stream()
                        .filter(note -> note.startsWith(field.name() + ": ")).map(note -> note.substring(field.name().length() + 2)).findFirst().or(() -> why.stream().findFirst())
                        .orElse("no token of this user is known")).orElse("");
    }

    /** What to say of the captured fields of a request that only reads. */
    private static String read(List<CsrfTokens.Field> fields, MutableHttpRequest request) {
        return fields.stream().filter(field -> !field.checked(request)).findFirst().map(field -> "the " + request.requestLine().split(" ", 2)[0]
                + " still has the captured " + field.name() + ", which some apps check on reads too").orElse("");
    }

    @Override
    public String received(Fit fit, int status, List<String> headers, String body) {
        AuthManager auth = auths.get();
        String[] line = fit.request().requestLine().split(" ", 3);
        String note = "";
        if (auth != null && fit.login() >= 0) {
            AuthManager.Received received = auth.receivedCookies(fit.actor(), fit.login(), line[0], auth.cookieHost(fit.actor(), hostNamed(fit), fit.host()),
                    target(fit.request()), status, headers, () -> raw(status, headers, body), late -> changed.accept(fit.actor(), late));
            changed.accept(fit.actor(), received);
            note = received.note();
        }
        if (fit.session().isEmpty()) return note;
        if (!fit.replaced().isEmpty()) CorestraLog.info(CorestraLog.Area.SESSION, names.apply(fit.session()),
                "CSRF token replaced: " + String.join(", ", fit.replaced()),
                CorestraLog.details("Request", fit.request().requestLine(), "Host", fit.host()));
        Held held = held(fit.session(), generation.applyAsLong(fit.session()));
        if (held.generation() != fit.generation() || held.epoch() != fit.epoch()) return note;
        held.tokens().sent(fit.fields().names(), fit.request(), status);
        learn(fit.session(), held.tokens(), fit.fields(), fit.host(), line.length > 1 ? line[1] : "/", fit.request(), fit.foreign(), Set.of(), headers, body);
        return note;
    }

    /** Whether the profile's Auth Provider replaces CSRF tokens. */
    public boolean enabled(String profileId) {
        return fields.apply(profileId).enabled();
    }
}
