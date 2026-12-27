package dev.nquangit.corestra.flow.execution;

import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.FlowStepEffective;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.TargetRule;
import dev.nquangit.corestra.flow.control.StepActionType;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.WireText;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.extract.ContentDecoding;
import dev.nquangit.corestra.http.inject.CookieInjector;
import dev.nquangit.corestra.http.inject.IdentityScrubber;
import dev.nquangit.corestra.integration.TransportOptions;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * One run of a flow with a browser's cookies: every response fills the jar, every step sends what the jar holds, and
 * redirects are followed. Bound to the thread that runs the flow (child flows included), so concurrent logins never mix.
 *
 * <p>The steps were captured with somebody's browser, so none of its cookies are sent. Only a captured {@code {{placeholder}}},
 * what an inject rule writes, and the cookies of bot protection (until the server sets its own) join the jar's.</p>
 *
 * <p>A redirect that leads to a later step of the flow is left to that step, which then uses the new address: its captured
 * one-time {@code code} and {@code state} are old. When a step in between sends something, the redirect is followed at once and
 * its answer is the later step's: a one-time address works once. Anything else is followed, only to hosts the flow already
 * names, through the target rule that covers the address.</p>
 *
 * <p>A step's extractors and the provider's success and failure rules read the step's own answer, never the page a redirect
 * was followed to: that is the answer the step shows, and the one its rules were written for without a jar. To read the page,
 * add it to the flow as a step. Only {@link #refusal()}, which stands in for a missing success rule, looks at the followed page.</p>
 */
public final class FlowCookies {
    /** How {@link StepExecutionRecord#target()} names a followed redirect. */
    static final String FOLLOWED = "redirect followed to ";
    private static final ThreadLocal<FlowCookies> CURRENT = new ThreadLocal<>();
    private static final int MAX_REDIRECTS = 20;
    private static final Pattern URL = Pattern.compile("(https?)://(?:[^/?#]*@)?(\\[[^]/?#]*]|[^/?#:]+)(?::(\\d*))?([/?][^#]*)?(?:#.*)?",
            Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    private static final Pattern PASSWORD_FIELD = Pattern.compile("(?i)<input\\b[^<>]*\\btype\\s*=\\s*[\"']?password\\b");
    /** Wider than {@link IdentityScrubber}'s names: CSRF tokens and an app's own key or session headers stay with their host too. */
    private static final Pattern CREDENTIAL_HEADER = Pattern.compile("(?i)auth|token|api-?key|secret|session|csrf|xsrf|^referer$");
    /** Query parameters whose captured value is old in the next run; another one that differs asks for another page. */
    // shortcut: known names, for a step captured without the redirect that led to it; add the app's own when one is missing
    private static final Pattern ONE_TIME = Pattern.compile("(?i)code|state|nonce|ticket|relaystate|saml\\w*|sig|signature|ts|timestamp|hash|login_hint"
            + "|execution|tab_id|client-request-id|[\\w.-]*(token|session|csrf|xsrf|challenge|verifier)[\\w.-]*");
    /** A second factor, or what a single sign-on hands over, as a field of a form, JSON or multipart body; a plain {@code token} only with a short number (else it may be a CSRF token). */
    private static final Pattern CODE_FIELD = Pattern.compile("(?i)(?<![\\w.\\[\\]%=-])(?<!:\\s{0,4}\")(?:[\\w.\\[\\]%-]{0,64}(?:(?:(?<![a-z])|(?<=%5B))t?otp|mfa|2fa)[\\w.\\[\\]%-]{0,64}"
            + "|[\\w.\\[\\]%-]{0,64}(?:code|pin|otp)(?:]|%5D)?|saml\\w*|assertion|ticket|answer|(?:id|access|auth|login|sso)[_-]?token|token(?=\"?\\s*[=:]\\s*\"?\\d{4,8}\\b))(?:\"?\\s*[=:]|\"\\r?\\n)");
    private static final Pattern ERROR = Pattern.compile("(?i)\\b(error|invalid|incorrect|wrong|failed|failure|denied)\\b(?!\"\\s*:\\s*(null|false|\"\"|0|\\[]))");
    private static final IdentityScrubber IDENTITY = new IdentityScrubber();
    private static final CookieInjector COOKIES = new CookieInjector();

    /** A flow that is running: the login flow, and on top of it the child flows its steps trigger. */
    private static final class Frame {
        private final FlowDefinition flow;
        private final List<FlowStep> steps;
        private final CookieJar start;
        private final Map<String, String> redirectedTo = new HashMap<>();
        private final Map<String, Answer> answered = new HashMap<>();
        private String current = "";

        private Frame(FlowDefinition flow, CookieJar start) {
            this.flow = flow;
            this.steps = effective(flow);
            this.start = start;
        }
    }

    /** The cookies the captured answers of {@code flow} set, for their names. */
    public static CookieJar captured(FlowDefinition flow) {
        CookieJar jar = CookieJar.EMPTY;
        for (FlowStep step : flow.steps()) {
            StoredRequestTemplate template = step.requestTemplate();
            jar = jar.received(host(template.headerLines(), template.host()), template.pathAndQuery(), capturedHeaders(step.lastResponseRaw()), 0L);
        }
        return jar;
    }

    /** Ids of the flows the enabled steps of {@code flow} may trigger. */
    public static List<String> triggered(FlowDefinition flow) {
        return effective(flow).stream().flatMap(step -> triggered(step).stream()).distinct().toList();
    }

    /** Ids of the flows {@code step} may trigger, with the rules it runs with. */
    public static List<String> triggered(FlowStep step) {
        return step.conditionActionRules().stream().filter(rule -> rule.enabled())
                .flatMap(rule -> rule.actions().stream()).filter(action -> action.enabled() && action.type() == StepActionType.TRIGGER_FLOW)
                .map(action -> action.parameters().getOrDefault("flowId", "").strip()).distinct().toList();
    }

    /** Header lines of a step's captured answer. */
    public static List<String> capturedHeaders(String base64) {
        try {
            return new String(Base64.getDecoder().decode(Objects.requireNonNullElse(base64, "").strip()), StandardCharsets.ISO_8859_1)
                    .lines().takeWhile(line -> !line.isBlank()).toList();
        } catch (IllegalArgumentException notStoredAsBase64) { return List.of(); }
    }

    /** Whether a step's captured answer is a page with a password field. */
    public static boolean asksPassword(String base64) {
        try {
            String[] answer = new String(Base64.getDecoder().decode(Objects.requireNonNullElse(base64, "").strip()), StandardCharsets.ISO_8859_1).split("\r?\n\r?\n", 2);
            String encoding = capturedHeaders(base64).stream().filter(line -> line.regionMatches(true, 0, "Content-Encoding:", 0, 17))
                    .map(line -> line.substring(17).strip()).findFirst().orElse("");
            return answer.length == 2 && PASSWORD_FIELD.matcher(ContentDecoding.text(answer[1], encoding)).find();
        } catch (IllegalArgumentException notStoredAsBase64) { return false; }
    }

    /** Whether the body of a request has a field for a second factor or a value that works once. */
    public static boolean sendsCode(StoredRequestTemplate request) {
        return CODE_FIELD.matcher(request.body()).find();
    }

    private record Server(boolean secure, String host, int port) {
        private String authority() { return port == (secure ? 443 : 80) ? host : host + ":" + port; }

        @Override public String toString() { return (secure ? "https://" : "http://") + authority(); }
    }

    private record Address(Server server, String target) {
        private String path() { return target.split("\\?", 2)[0]; }

        @Override public String toString() { return server + target; }
    }

    /** Where a request really goes: a target rule may connect elsewhere than the Host header says. */
    private record Route(HttpService service, String host, String sni) { }

    /** {@code endless} = its redirect was not followed any more, there were too many. */
    private record Page(Address address, HttpResponse response, boolean endless) { }

    /** A later step the redirect leads to; {@code now} = nothing is sent before it, so it can ask for the address itself. */
    private record Later(Frame frame, FlowStep step, boolean now) { }

    /** What a followed redirect of step {@code from} already got for a later step; {@code end} = the page its own redirects ended on. */
    record Answer(HttpRequest request, HttpResponse response, String from, Page end) {
        String note() { return FOLLOWED + here(request) + " by step '" + from + "', not sent again"; }
    }

    private final String name;
    private final Clock clock;
    private final BiPredicate<FlowDefinition, FlowStep> sendsCredentials;
    private final Deque<Frame> frames = new ArrayDeque<>();
    /** Steps of every flow of this run, the ones a step may trigger included. */
    private final List<FlowStep> known = new ArrayList<>();
    private final Set<String> knownFlows = new HashSet<>();
    /** Captured cookies that were not sent, with their steps. */
    private final Map<String, Set<String>> leftOut = new TreeMap<>();
    private CookieJar jar;
    private Page lastPage;
    /** The last step that sent the user's credentials, the cookies before the first one, the step that gets its answer's redirect, and the page it ended on. */
    private String credentialStep, judged;
    private CookieJar beforeCredentials;
    private Page credentialPage;
    /** A later step sent the next factor, or got another session for what it sent: the page after the credentials asked for it. */
    private boolean wentOn;

    /** @param sendsCredentials whether a step of a flow sends the user's credentials */
    public FlowCookies(FlowDefinition flow, CookieJar start, Clock clock, BiPredicate<FlowDefinition, FlowStep> sendsCredentials) {
        this.sendsCredentials = Objects.requireNonNull(sendsCredentials);
        this.name = flow.name();
        this.jar = Objects.requireNonNull(start);
        this.clock = Objects.requireNonNull(clock);
    }

    static FlowCookies current() {
        return CURRENT.get();
    }

    public CookieJar jar() {
        return jar;
    }

    public <T> T during(Supplier<T> run) {
        FlowCookies previous = CURRENT.get();
        CURRENT.set(this);
        try { return run.get(); }
        finally {
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
            leftOut.keySet().removeAll(jar.names()); // the server set its own
            if (!leftOut.isEmpty()) CorestraLog.info(CorestraLog.Area.AUTH, name, "Captured cookies not sent: " + String.join(", ", leftOut.keySet()),
                    CorestraLog.details("Why", "They belong to the browser this flow was captured with",
                            "Steps", leftOut.entrySet().stream().map(cookie -> cookie.getKey() + " in " + String.join(", ", cookie.getValue()))
                                    .collect(Collectors.joining("; ")),
                            "If the server needs one", "Add a Cookie inject rule to that step"));
        }
    }

    /**
     * Why the page this run ended on, or the one that answered the user's credentials (redirects followed), shows no session, or
     * null: a public page after a wrong password looks fine, an error of any other step says nothing. Only for a provider without a success
     * rule: any page sets some cookie, so the jar alone proves nothing. An error page may still follow a good login; refusing
     * it says so and a success rule settles it, while taking it for a session would go wrong unseen.
     */
    public String refusal() {
        String reason = credentialPage == lastPage || wentOn ? null : refusal(credentialPage, "The page after the credentials of step '" + credentialStep + "'");
        if (reason == null) reason = refusal(lastPage, "The last page");
        return reason == null ? null : reason + ". If that is normal here, add a success rule to the Auth Provider";
    }

    private static String refusal(Page page, String which) {
        if (page == null) return null;
        if (page.endless()) return "The redirects did not end after " + MAX_REDIRECTS + " addresses: " + page.address();
        int status = page.response().statusCode();
        if (status >= 400) return which + " answered with status " + status + ": " + page.address();
        String type = header(page.response(), "Content-Type");
        if (status >= 300 || !type.isEmpty() && !type.toLowerCase(Locale.ROOT).contains("html")) return null;
        String body = ContentDecoding.text(page.response().bodyToString(), header(page.response(), "Content-Encoding"));
        return PASSWORD_FIELD.matcher(body).find() ? which + " still asks for a password: " + page.address() : null;
    }

    /** What makes a login without a success rule doubtful, or null: no new cookie since the user's credentials were sent, or a JSON answer that names an error. */
    public String doubt() {
        if (beforeCredentials == null) return null;
        if (jar.sameSession(beforeCredentials)) return "set no new cookie after the password";
        String type = credentialPage == null ? "" : header(credentialPage.response(), "Content-Type").toLowerCase(Locale.ROOT);
        return type.contains("json") && ERROR.matcher(ContentDecoding.text(credentialPage.response().bodyToString(),
                header(credentialPage.response(), "Content-Encoding"))).find() ? "was answered with JSON that names an error" : null;
    }

    /** {@code flow} starts, as the login flow or triggered by a step of the flow that runs now. */
    void enter(FlowDefinition flow, FlowDefinitionResolver flows) {
        frames.push(new Frame(flow, jar));
        learn(flow, flows);
    }

    void exit() {
        frames.pop();
    }

    /** "Retry flow from start": the cookies and addresses {@code flow} started with. */
    void restart() {
        jar = frames.getFirst().start;
        frames.getFirst().redirectedTo.clear();
        frames.getFirst().answered.clear();
        beforeCredentials = null;
        wentOn = false;
    }

    // shortcut: a redirect to the first step of a flow this step is about to trigger is followed, and that step then asks for its captured address; ask the engine when a login needs it
    private void learn(FlowDefinition flow, FlowDefinitionResolver flows) {
        if (!knownFlows.add(flow.id())) return;
        known.addAll(effective(flow));
        triggered(flow).forEach(id -> flows.resolve(id).ifPresent(child -> learn(child, flows)));
    }

    private static List<FlowStep> effective(FlowDefinition flow) {
        return flow.steps().stream().filter(FlowStep::enabled).map(step -> FlowStepEffective.of(flow, step)).toList();
    }

    /**
     * What {@code step} asks for before its rules run: the address an earlier redirect gave it, and no captured cookie. Taken
     * out first, so that every cookie found after the rules is one they wrote, also when its value equals the captured one.
     */
    StoredRequestTemplate prepare(FlowStep step, StoredRequestTemplate template) {
        Frame frame = frames.getFirst();
        frame.current = step.id();
        lastPage = null;
        List<String> headers = new ArrayList<>();
        for (String line : template.headerLines()) {
            if (!isCookie(line)) headers.add(line);
            else headers.addAll(cookieLine(CookieJar.pairs(List.of(line)), (name, value) -> value.contains("{{")));
        }
        return template.with(template.method(), template.scheme(), template.host(), template.port(),
                frame.redirectedTo.getOrDefault(step.id(), template.pathAndQuery()), headers, template.body());
    }

    /** The step's headers after its rules, with the jar's cookies; a cookie a rule wrote stays as written. */
    List<String> apply(FlowStep step, StoredRequestTemplate template, String requestLine, List<String> headers) {
        Map<String, String> captured = CookieJar.pairs(step.requestTemplate().headerLines());
        Set<String> written = CookieJar.pairs(headers).keySet(), inJar = jar.names();
        List<String> result = headers;
        for (Map.Entry<String, String> cookie : captured.entrySet()) {
            if (IdentityScrubber.isBotProtection(cookie.getKey()) && !inJar.contains(cookie.getKey()))
                result = COOKIES.inject(result, cookie.getKey(), cookie.getValue(), InjectRule.WriteStrategy.SKIP_IF_PRESENT);
        }
        result = jar.apply(host(result, template.authority()), requestLine.split(" ", 3)[1], result, name -> false, written, clock.millis()).headers();
        Set<String> sent = CookieJar.pairs(result).keySet();
        captured.keySet().stream().filter(name -> !sent.contains(name))
                .forEach(name -> leftOut.computeIfAbsent(name, ignored -> new TreeSet<>()).add(step.name()));
        return result;
    }

    /** The answer a followed redirect already got for {@code step}, or null = send it. */
    Answer answered(FlowStep step) {
        Answer answer = frames.getFirst().answered.remove(step.id());
        if (answer == null) return null;
        lastPage = answer.end();
        CorestraLog.info(CorestraLog.Area.AUTH, step.name(), "Step '" + step.name() + "' not sent again: the redirect of step '" + answer.from() + "' led to it",
                CorestraLog.details("Address", here(answer.request()), "Status", answer.response().statusCode(),
                        "Why", "The address works once; the step's rules read that answer"));
        return answer;
    }

    /**
     * Keeps the cookies of {@code response} and follows its redirects; {@code send} may throw as any step's send.
     *
     * @param sni       the TLS name {@code request} was sent with, or null
     * @param variables for the target rules of an address a redirect leads to
     * @return the followed addresses with their status, or null
     */
    String received(FlowStep step, HttpRequest request, HttpResponse response, String sni, Map<String, String> variables,
                    Function<HttpRequest, HttpResponse> send) {
        CookieJar before = jar;
        boolean credentials = sendsCredentials.test(frames.getFirst().flow, step);
        if (credentials) {
            credentialStep = step.name();
            judged = step.id();
            if (beforeCredentials == null) beforeCredentials = jar;
            wentOn = false;
        }
        String followed = followAll(step, request, response, sni, variables, send);
        if (!credentials && credentialPage != null && !request.method().equalsIgnoreCase("GET") && response.statusCode() < 400
                && here(request).server().host().equals(credentialPage.address().server().host())
                && (sendsCode(step.requestTemplate()) || !jar.sameSession(before))) wentOn = true;
        if (step.id().equals(judged)) credentialPage = lastPage;
        Page end = lastPage;
        frames.forEach(frame -> frame.answered.replaceAll((id, answer) -> answer.end() != null ? answer
                : new Answer(answer.request(), answer.response(), answer.from(), end)));
        return followed;
    }

    private String followAll(FlowStep step, HttpRequest request, HttpResponse response, String sni, Map<String, String> variables,
                             Function<HttpRequest, HttpResponse> send) {
        List<String> followed = new ArrayList<>();
        Route route = new Route(request.httpService(), host(lines(request), request.httpService().host()), sni);
        for (int hop = 0; ; hop++) {
            Address here = here(request);
            jar = jar.received(here.server().host(), request.path(), response.headers().stream()
                    .map(header -> header.name() + ": " + header.value()).toList(), clock.millis());
            lastPage = new Page(here, response, false);
            String done = followed.isEmpty() ? null : FOLLOWED + String.join(", then ", followed);
            int status = response.statusCode();
            String location = status < 301 || status > 308 || status > 303 && status < 307 ? "" : header(response, "Location").strip();
            if (location.isEmpty()) {
                if (hop > 0 && status >= 400) warn(step, "Redirect of step '" + step.name() + "' ended in status " + status, here.toString());
                return done;
            }
            Address to = address(absolute(here, location));
            if (to == null) {
                warn(step, "Redirect of step '" + step.name() + "' not followed: its address cannot be read", location);
                return done;
            }
            boolean repeats = status >= 307 && !request.method().equalsIgnoreCase("GET");
            Later later = laterStep(step, to, repeats ? request.method() : "GET", variables);
            if (later != null) later.frame().redirectedTo.put(later.step().id(), to.target());
            if (later != null && later.now()) {
                later.frame().answered.remove(later.step().id()); // an older redirect got it: this one is new
                leave(step, later.step(), to);
                return done;
            }
            if (!to.server().equals(here.server())) route = route(step, here, to, variables);
            if (route == null) {
                warn(step, "Redirect of step '" + step.name() + "' to " + to.server().host() + " not followed: no step of this flow uses that host",
                        "The cookies that host or a later page sets are missing. Add its request to the flow as a step.");
                return done;
            }
            if (hop == MAX_REDIRECTS) {
                lastPage = new Page(here, response, true);
                warn(step, "Redirect of step '" + step.name() + "' stopped after " + MAX_REDIRECTS + " addresses", to.toString());
                return done;
            }
            stopWhenInterrupted();
            HttpRequest next = follow(request, here, repeats, route, to.target());
            response = TransportOptions.withSni(route.sni(), () -> send.apply(next));
            stopWhenInterrupted(); // during the last one too: the run was stopped, it did not succeed
            if (response == null) throw new IllegalStateException("no response from " + to.server().host() + " after a redirect");
            request = next;
            if (later != null) later.frame().answered.put(later.step().id(), new Answer(request, response, step.name(), null));
            followed.add(to + " (" + response.statusCode() + ")");
            CorestraLog.info(CorestraLog.Area.AUTH, step.name(), "Followed the redirect of step '" + step.name() + "' to " + to.server().host(),
                    CorestraLog.details("Address", to, "Connected to", route.service().host() + ":" + route.service().port(), "Status", response.statusCode(),
                            "Rules", "Extractors and the provider's rules read the answer of the step, not this page; add it as a step to read it"));
        }
    }

    private static void stopWhenInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("Run stopped");
    }

    /**
     * The step still to come that asks for {@code to} itself, or null. After the last step of a child flow come the steps of the
     * flow that triggered it. A step that sends something in between needs what the page behind this redirect sets, so the
     * redirect is then followed now; the later step only counts when its address works once.
     */
    // shortcut: steps skipped by a condition still count as "later", ask the engine when a login flow with conditions needs it
    private Later laterStep(FlowStep from, Address to, String method, Map<String, String> variables) {
        boolean now = true;
        for (Frame frame : frames) {
            boolean later = false;
            for (FlowStep next : frame.steps) {
                if (!later) {
                    later = next.id().equals(frame.current);
                    continue;
                }
                StoredRequestTemplate template = next.requestTemplate();
                if (template.method().equalsIgnoreCase(method) && servers(next, variables).contains(to.server()) && samePage(from, template, to)) {
                    return now || !template.pathAndQuery().equals(to.target()) ? new Later(frame, next, now) : null;
                }
                now &= template.method().equalsIgnoreCase("GET");
            }
        }
        return null;
    }

    /**
     * Whether {@code to} is the address of {@code captured} in this run. The path alone does not say so, an app may have one path
     * for all its pages: the redirect of {@code from} led there when it was captured, or only one-time values differ.
     */
    private boolean samePage(FlowStep from, StoredRequestTemplate captured, Address to) {
        String target = captured.pathAndQuery();
        if (target.equals(to.target())) return true;
        if (!target.split("\\?", 2)[0].equals(to.path())) return false;
        Address base = asked(from.requestTemplate());
        String location = capturedHeaders(from.lastResponseRaw()).stream().filter(line -> line.regionMatches(true, 0, "Location:", 0, 9))
                .findFirst().map(line -> line.substring(9).strip()).orElse("");
        if (base != null && !location.isEmpty() && Objects.equals(address(absolute(base, location)), asked(captured))) return true;
        Map<String, String> old = query(target), now = query(to.target());
        return old.keySet().equals(now.keySet()) && old.entrySet().stream().allMatch(value -> value.getValue().equals(now.get(value.getKey()))
                || value.getValue().contains("{{") || ONE_TIME.matcher(value.getKey()).matches());
    }

    private static Address asked(StoredRequestTemplate captured) {
        return address(captured.scheme() + "://" + host(captured.headerLines(), captured.authority()) + captured.pathAndQuery());
    }

    private static Map<String, String> query(String target) {
        Map<String, String> values = new HashMap<>();
        int at = target.indexOf('?');
        if (at >= 0) for (String pair : target.substring(at + 1).split("&")) values.merge(pair.split("=", 2)[0], pair, (a, b) -> a + "&" + b);
        return values;
    }

    /** {@code next} asks for {@code to}, so the redirect of {@code step} ends there. */
    private void leave(FlowStep step, FlowStep next, Address to) {
        if (step.id().equals(judged)) {
            credentialPage = lastPage; // until that step has its answer
            judged = next.id();
        }
        if (!next.requestTemplate().pathAndQuery().equals(to.target()))
            CorestraLog.info(CorestraLog.Area.AUTH, step.name(), "Left the redirect of step '" + step.name() + "' to step '" + next.name() + "'",
                    CorestraLog.details("Address", to, "As captured", next.requestTemplate().pathAndQuery()));
    }

    /** The servers that mean {@code step}'s: as captured, where its target rule connects, and its Host header. */
    private static List<Server> servers(FlowStep step, Map<String, String> variables) {
        StoredRequestTemplate captured = step.requestTemplate(), sent = captured;
        TargetRule rule = step.targetRule();
        if (rule != null && rule.enabled()) {
            try { sent = rule.resolve(captured, variables).template(); }
            catch (IllegalArgumentException notKnownYet) { /* a later step sets its variable; the step itself says so when it fails */ }
        }
        return Stream.of(captured.scheme() + "://" + captured.authority(), sent.scheme() + "://" + sent.authority(),
                        sent.scheme() + "://" + host(sent.headerLines(), sent.authority()))
                .map(FlowCookies::address).filter(Objects::nonNull).map(Address::server).distinct().toList();
    }

    /** How to reach {@code to}: as the step that uses this server does, else by the flow's target rule for it, else directly; null = a host the flow does not name. */
    private Route route(FlowStep step, Address here, Address to, Map<String, String> variables) {
        Server server = to.server();
        FlowStep like = Stream.concat(Stream.of(step), known.stream()).filter(other -> servers(other, variables).contains(server)).findFirst().orElse(null);
        StoredRequestTemplate sent = like != null ? like.requestTemplate()
                : new StoredRequestTemplate("GET", server.secure() ? "https" : "http", server.host(), server.port(), to.target(), List.of(), "");
        TargetRule rule = like != null ? like.targetRule() : frames.getFirst().flow.rules().targetRuleFor(step.id(), sent);
        String sni = null;
        if (rule != null && rule.enabled()) {
            try {
                TargetRule.Resolved resolved = rule.resolve(sent, variables);
                sent = resolved.template();
                sni = resolved.sni();
            } catch (IllegalArgumentException problem) { // as for a step: never sent to the address the rule replaces
                throw new IllegalStateException("the redirect to " + server.host() + " was not followed: " + problem.getMessage(), problem);
            }
        }
        String connect = sent.host();
        if (like == null && !server.host().equals(here.server().host()) && known.stream().flatMap(other -> servers(other, variables).stream())
                .noneMatch(other -> other.host().equals(server.host()) || other.host().equalsIgnoreCase(connect))) return null;
        return new Route(HttpService.httpService(connect, sent.port(), "https".equalsIgnoreCase(sent.scheme())), host(sent.headerLines(), sent.authority()), sni);
    }

    private HttpRequest follow(HttpRequest from, Address here, boolean repeats, Route to, String target) {
        Address there = address((to.service().secure() ? "https://" : "http://") + to.host());
        boolean sameHost = there != null && there.server().host().equals(here.server().host()), sameServer = sameHost && there.server().equals(here.server());
        Set<String> inJar = jar.names();
        List<String> headers = new ArrayList<>(List.of("Host: " + to.host()));
        for (String line : lines(from)) {
            String name = line.substring(0, line.indexOf(':')).toLowerCase(Locale.ROOT);
            if (name.equals("host") || name.equals("content-length")
                    || !sameHost && name.equals("cookie") || !sameServer && !name.equals("cookie") && (IDENTITY.isIdentityHeader(name) || CREDENTIAL_HEADER.matcher(name).find())
                    || !repeats && (name.startsWith("content-") || name.equals("origin") || name.equals("transfer-encoding"))) continue;
            // what a rule wrote or bot protection set goes on, the jar decides the cookies it knows
            if (name.equals("cookie")) headers.addAll(cookieLine(CookieJar.pairs(List.of(line)), (cookie, value) -> !inJar.contains(cookie)));
            else headers.add(line);
        }
        headers = jar.apply(to.host(), target, headers, name -> false, Set.of(), clock.millis()).headers();
        String head = (repeats ? from.method() : "GET") + " " + target + " " + from.httpVersion() + "\r\n" + String.join("\r\n", headers) + "\r\n\r\n";
        HttpRequest request = HttpRequest.httpRequest(to.service(), WireText.keepBytes(head));
        return repeats ? request.withBody(from.body()) : request;
    }

    /** The address the server believes it was asked for: its Host header, not where a target rule connected. */
    private static Address here(HttpRequest request) {
        HttpService service = request.httpService();
        String scheme = service.secure() ? "https://" : "http://", target = request.path().startsWith("/") ? request.path() : "/";
        Address address = address(scheme + host(lines(request), service.host() + ":" + service.port()) + target);
        return address != null ? address : new Address(new Server(service.secure(), service.host().toLowerCase(Locale.ROOT), service.port()), target);
    }

    /** Reads an absolute http(s) address as a browser does (no user name, default port, no fragment, no dot segments); null = not one. */
    private static Address address(String text) {
        Matcher url = URL.matcher(text);
        if (!url.matches()) return null;
        boolean secure = url.group(1).equalsIgnoreCase("https");
        String port = Objects.requireNonNullElse(url.group(3), "");
        int number = port.isEmpty() ? secure ? 443 : 80 : port.length() > 5 ? 0 : Integer.parseInt(port);
        if (number < 1 || number > 65535) return null;
        String[] target = Objects.requireNonNullElse(url.group(4), "/").replace(" ", "%20").split("\\?", 2);
        return new Address(new Server(secure, url.group(2).toLowerCase(Locale.ROOT), number),
                withoutDots(target[0]) + (target.length == 2 ? "?" + target[1] : ""));
    }

    private static String withoutDots(String path) {
        Deque<String> kept = new ArrayDeque<>();
        String[] parts = path.split("/", -1);
        for (int i = 1; i < parts.length; i++) {
            boolean up = parts[i].equals("..");
            if (up) kept.pollLast();
            if (!up && !parts[i].equals(".")) kept.addLast(parts[i]);
            else if (i == parts.length - 1) kept.addLast(""); // "/a/.." is the folder "/"
        }
        return "/" + String.join("/", kept);
    }

    private static String absolute(Address from, String location) {
        if (location.matches("(?is)[a-z][a-z0-9+.-]*:.*")) return location;
        if (location.startsWith("//")) return (from.server().secure() ? "https:" : "http:") + location;
        if (location.startsWith("/")) return from.server() + location;
        if (location.startsWith("#")) return from.toString();
        if (location.startsWith("?")) return from.server() + from.path() + location;
        return from.server() + from.path().substring(0, from.path().lastIndexOf('/') + 1) + location;
    }

    private static List<String> cookieLine(Map<String, String> pairs, java.util.function.BiPredicate<String, String> keep) {
        String line = pairs.entrySet().stream().filter(pair -> keep.test(pair.getKey(), pair.getValue()))
                .map(pair -> pair.getKey() + "=" + pair.getValue()).collect(Collectors.joining("; "));
        return line.isEmpty() ? List.of() : List.of("Cookie: " + line);
    }

    private static boolean isCookie(String line) {
        return line.regionMatches(true, 0, "Cookie:", 0, 7);
    }

    private static List<String> lines(HttpRequest request) {
        return request.headers().stream().map(header -> header.name() + ": " + header.value()).toList();
    }

    private static String header(HttpResponse response, String name) {
        return response.headers().stream().filter(header -> header.name().equalsIgnoreCase(name)).map(HttpHeader::value).findFirst().orElse("");
    }

    private static String host(List<String> headers, String otherwise) {
        return headers.stream().filter(line -> line.regionMatches(true, 0, "Host:", 0, 5)).findFirst()
                .map(line -> line.substring(5).strip()).orElse(otherwise);
    }

    private static void warn(FlowStep step, String message, String details) {
        CorestraLog.warn(CorestraLog.Area.AUTH, step.name(), message, details);
    }
}
