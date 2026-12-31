package dev.nquangit.corestra.flow.execution;

import burp.api.montoya.core.ByteArray;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.ManualRequestTemplate;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.flow.TargetRule;
import dev.nquangit.corestra.flow.rule.ExtractRule;
import dev.nquangit.corestra.flow.rule.InjectRule;
import dev.nquangit.corestra.http.extract.ExtractionResult;
import dev.nquangit.corestra.http.extract.ExtractionService;
import dev.nquangit.corestra.http.extract.HttpMessageSnapshot;
import dev.nquangit.corestra.http.WireText;
import dev.nquangit.corestra.integration.HttpBodyBytes;
import dev.nquangit.corestra.integration.HttpMessageSnapshots;
import dev.nquangit.corestra.http.inject.IdentityScrubber;
import dev.nquangit.corestra.http.inject.InjectionService;
import dev.nquangit.corestra.interaction.InteractionAbortedException;
import dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest;
import dev.nquangit.corestra.http.inject.RequestMutationResult;
import dev.nquangit.corestra.http.transform.PkceValues;
import dev.nquangit.corestra.http.transform.ProfileValues;
import dev.nquangit.corestra.integration.HttpClient;
import dev.nquangit.corestra.integration.HttpTransportException;
import dev.nquangit.corestra.integration.NamedPerson;
import dev.nquangit.corestra.integration.TransportOptions;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Executes a single flow step by applying injection rules, sending the request, and
 * extracting variables from the response.
 *
 * <p>Execution proceeds as follows:
 * <ol>
 *   <li>The step's stored request template is used to build a {@link MutableHttpRequest}.</li>
 *   <li>Inject rules are applied via {@link InjectionService}.</li>
 *   <li>The mutated request is converted to a Montoya {@link HttpRequest} and sent via
 *       {@link HttpClient}.</li>
 *   <li>The response is captured and converted to an {@link HttpMessageSnapshot}.</li>
 *   <li>Extract rules are applied via {@link ExtractionService} and results are stored in
 *       the supplied {@link ExecutionContext}.</li>
 *   <li>A {@link StepExecutionRecord} describing the outcome is returned.</li>
 * </ol>
 *
 * <p>Any exception thrown during sending is caught and converted to a failed
 * {@link StepExecutionRecord}.
 *
 * <p>The {@link #buildMontoyaRequest} method is package-private to allow subclasses in tests
 * to substitute an alternative bridge without requiring the full Montoya runtime.
 */
public class StepExecutor {
    /** Context metadata: id of the step to prepare fully and record without sending (render-only runs). */
    public static final String RENDER_ONLY_STEP = "corestra.renderOnlyStep";
    /**
     * Context metadata: id of the step whose request is replaced by {@link #REQUEST_OVERRIDE} (a raw HTTP request edited
     * at a Manual Testing breakpoint). That step skips template rendering, inject rules (AWS SigV4 rules excepted: they
     * re-sign the edited request) and session preparation, and is sent with {@link #SEND_EXACT} metadata.
     */
    public static final String REQUEST_OVERRIDE_STEP = "corestra.requestOverrideStep";
    /** Context metadata: the raw request for {@link #REQUEST_OVERRIDE_STEP}. */
    public static final String REQUEST_OVERRIDE = "corestra.requestOverride";
    /** Send-context metadata "true": the request is user-edited; transports must not validate or re-inject sessions. */
    public static final String SEND_EXACT = "corestra.sendExact";
    /** Error message of a render-only record. */
    public static final String RENDERED_MESSAGE = "Rendered, not sent";

    private final ExtractionService extractionService;
    private static final dev.nquangit.corestra.http.transform.DynamicValues RUNTIME_VALUES = new dev.nquangit.corestra.http.transform.DynamicValues();
    private final InjectionService injectionService;
    private volatile boolean profileVariables;

    /** Lets this executor's steps read {@code {{profile.*}}}; off, a step that uses one fails before sending. */
    void setProfileVariables(boolean enabled) {
        profileVariables = enabled;
    }

    private volatile dev.nquangit.corestra.diagnostics.CorestraLog.Area logArea = dev.nquangit.corestra.diagnostics.CorestraLog.Area.FLOWISE;

    /** The Log area of the step notes; set by {@link FlowEngine#setLogArea}. */
    void setLogArea(dev.nquangit.corestra.diagnostics.CorestraLog.Area area) { logArea = area; }

    /**
     * Creates a {@code StepExecutor}.
     *
     * @param extractionService the extraction service used to apply extract rules; must not be {@code null}
     * @param injectionService  the injection service used to apply inject rules; must not be {@code null}
     */
    public StepExecutor(ExtractionService extractionService, InjectionService injectionService) {
        this.extractionService = Objects.requireNonNull(extractionService, "extractionService");
        this.injectionService = Objects.requireNonNull(injectionService, "injectionService");
    }

    /**
     * Executes the supplied step, updating the context with any extracted variables.
     *
     * @param step       the flow step to execute; must not be {@code null}
     * @param context    the current execution context providing variables for injection; must not be {@code null}
     * @param httpClient the HTTP client used to send the request; must not be {@code null}
     * @return a {@link StepExecutionRecord} describing the step outcome
     */
    public StepExecutionRecord execute(FlowStep step, ExecutionContext context, HttpClient httpClient) {
        Objects.requireNonNull(step, "step");
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(httpClient, "httpClient");
        if (step.id().equals(context.metadata().get(RENDER_ONLY_STEP)))
            return dev.nquangit.corestra.http.transform.TotpReplayGuard.unguarded(() -> executeChecked(step, context, httpClient));
        return executeChecked(step, context, httpClient);
    }

    private StepExecutionRecord executeChecked(FlowStep step, ExecutionContext context, HttpClient httpClient) {

        long startedAt = System.currentTimeMillis();
        // This gate is local to Manual Testing, including child flows. Keep the saved rules intact.
        if ("true".equals(context.metadata().get(ManualRequestTemplate.ENABLED))
                && !step.manualInjectRulesEnabled()) {
            step = step.withInjectRules(List.of());
        }
        if ("true".equals(context.metadata().get(ManualRequestTemplate.ENABLED)) && Thread.currentThread().isInterrupted())
            return injectionFailure(step, startedAt, new dev.nquangit.corestra.interaction.InteractionAbortedException("Manual run cancelled").getMessage());
        boolean exact = step.id().equals(context.metadata().get(REQUEST_OVERRIDE_STEP));
        boolean requireInputs = !exact && "true".equals(context.metadata().get(FlowInputValidator.REQUIRE_INPUTS));
        if (exact) step = step.withInjectRules(step.injectRules().stream().filter(r -> r.target() == InjectRule.Target.REQUEST_AWS_SIGV4).toList());
        // {{profile.*}} never goes out unresolved, strict run or not: a half-filled request would use the wrong user.
        Map<String, String> stored = context.variables();
        List<String> profileKeys = FlowInputValidator.profileKeys(step, !exact && "true".equals(context.metadata().get(ManualRequestTemplate.ENABLED)))
                .stream().filter(key -> !context.variables().containsKey(key)).toList();
        if (!profileKeys.isEmpty()) {
            if (!profileVariables) {
                return injectionFailure(step, startedAt, "'" + profileKeys.getFirst()
                        + "': profile variables are not available in login flows and Access Testing");
            }
            String stepName = step.name();
            try {
                stored = ProfileValues.require(profileKeys, stored, note -> dev.nquangit.corestra.diagnostics.CorestraLog.warn(
                        logArea, stepName, note, ""));
            } catch (IllegalArgumentException missing) {
                return injectionFailure(step, startedAt, missing.getMessage());
            }
        }
        // One runtime overlay per send: the Manual template and the inject rules see the same {{runtime.*}} values.
        Map<String, String> variables = RUNTIME_VALUES.overlay(PkceValues.overlay(stored, context.runId()));
        if (requireInputs) {
            List<String> missing = FlowInputValidator.missingStepVariables(step, context.variables());
            if (!missing.isEmpty()) {
                return injectionFailure(step, startedAt, "missing variables: " + String.join(", ", missing));
            }
        }

        FlowCookies cookies = FlowCookies.current();
        // 1. Build MutableHttpRequest from template
        StoredRequestTemplate template = step.requestTemplate();
        if (!exact && "true".equals(context.metadata().get(ManualRequestTemplate.ENABLED))) {
            try {
                StoredRequestTemplate rendered = ManualRequestTemplate.render(template, variables);
                // Keep the captured HTTP version, and the raw body bytes while rendering left the body alone.
                template = template.with(rendered.method(), rendered.scheme(), rendered.host(), rendered.port(),
                        rendered.pathAndQuery(), rendered.headerLines(), rendered.body());
            }
            catch (IllegalArgumentException exception) { return injectionFailure(step, startedAt, exception.getMessage()); }
        }
        // Target rules never apply in Manual Testing: its explicit target origin is the destination there.
        String sni = null;
        String target = null;
        TargetRule targetRule = step.targetRule();
        if (!exact && targetRule != null && targetRule.enabled()
                && !"true".equals(context.metadata().get(ManualRequestTemplate.ENABLED))) {
            try {
                TargetRule.Resolved resolved = targetRule.resolve(template, variables);
                template = resolved.template();
                sni = resolved.sni();
                target = describe(targetRule, resolved);
            } catch (IllegalArgumentException exception) {
                return injectionFailure(step, startedAt, ruleLabel(targetRule) + " " + exception.getMessage()
                        + "; request was not sent");
            }
        }
        if (cookies != null) template = cookies.prepare(step, template);
        MutableHttpRequest mutableRequest;
        if (exact) {
            mutableRequest = parseRaw(context.metadata().getOrDefault(REQUEST_OVERRIDE, ""), template.authority());
            if (mutableRequest == null) return injectionFailure(step, startedAt, "the edited request has no request line");
        } else {
            String requestLine = template.method() + " " + template.pathAndQuery() + " " + template.httpVersion();
            mutableRequest = new MutableHttpRequest(requestLine, template.headerLines(), template.wireBody(), template.authority());
        }

        // 2. Apply inject rules
        RequestMutationResult mutationResult;
        try {
            mutationResult = requireInputs
                    ? injectionService.applyRequired(step.injectRules(), variables, mutableRequest)
                    : injectionService.apply(step.injectRules(), variables, mutableRequest);
        } catch (InteractionAbortedException exception) {
            return injectionFailure(step, startedAt, exception.getMessage());
        } catch (IllegalArgumentException exception) {
            if (!requireInputs) throw exception;
            return injectionFailure(step, startedAt, exception.getMessage());
        }

        List<String> problems = mutationResult.problems();
        if (!problems.isEmpty()) {
            dev.nquangit.corestra.diagnostics.CorestraLog.warn(logArea, step.name(),
                    problems.size() + " inject rule(s) did not apply; the request was sent without them",
                    String.join("\n", problems));
        }
        String renderedRequestLine = mutationResult.requestLine();
        List<String> renderedHeaders = cookies == null ? mutationResult.headers()
                : cookies.apply(step, template, renderedRequestLine, mutationResult.headers());
        String renderedBody = mutationResult.body();

        // Build rendered request text for recording
        String renderedRequest = buildRenderedRequest(renderedRequestLine, renderedHeaders, renderedBody);

        // 3. Convert to Montoya HttpRequest and send
        HttpResponse response;
        HttpRequest montoyaRequest;
        String receivedResponse;
        int statusCode;
        boolean sending = false;
        TransportOptions.About about = new TransportOptions.About(exact ? null : own(step, renderedRequestLine, renderedHeaders, problems));

        try {
            montoyaRequest = exact // a breakpoint edit is sent verbatim: no Host added, Content-Length kept as typed
                    ? HttpRequest.httpRequest(HttpService.httpService(template.host(), template.port(),
                            "https".equalsIgnoreCase(template.scheme())), WireText.keepBytes(renderedRequest))
                    : buildMontoyaRequest(template, renderedRequestLine, renderedHeaders, renderedBody);
            if (!exact) {
                HttpRequest built = montoyaRequest;
                montoyaRequest = TransportOptions.capturingSent(about, () -> httpClient.prepareForExecution(built, context)).value();
            }
            if (step.id().equals(context.metadata().get(RENDER_ONLY_STEP))) {
                long completedAt = System.currentTimeMillis();
                List<String> notes = new ArrayList<>(problems);
                notes.addAll(about.notes());
                notes.addAll(aboutNamed(step, context, about, false));
                return new StepExecutionRecord(step.id(), montoyaRequest.toString(), "", 0, false, RENDERED_MESSAGE,
                        startedAt, Math.max(completedAt, startedAt), Map.of(), ExecutionFailureType.RENDERED, target).withSkippedRules(notes);
            }
            // Record and extract from the prepared native message, including its updated framing.
            renderedRequest = montoyaRequest.toString();
            renderedRequestLine = montoyaRequest.method() + " " + montoyaRequest.path() + " " + montoyaRequest.httpVersion();
            renderedHeaders = montoyaRequest.headers().stream().map(h -> h.name() + ": " + h.value()).toList();
            renderedBody = montoyaRequest.bodyToString();
            sending = true;
            HttpRequest toSend = montoyaRequest;
            ExecutionContext sendContext = exact ? sendExact(context) : context;
            var mode = step.sendModeOverride();
            String sendSni = sni;
            FlowCookies.Answer answered = cookies == null ? null : cookies.answered(step);
            var sent = answered != null ? new TransportOptions.Sent<>(answered.response(), answered.request(), Set.of())
                    : TransportOptions.capturingSent(about, () ->
                    TransportOptions.withSni(sendSni, () -> httpClient.send(toSend, mode, sendContext)));
            response = sent.value();
            if (sent.request() != null && sent.request() != montoyaRequest) {
                // Session injection on unbound runs and Burp's session rules change the request after rendering:
                // the Flow Log and request-side extractors must show what was actually sent.
                montoyaRequest = sent.request();
                renderedRequest = montoyaRequest.toString();
                renderedRequestLine = montoyaRequest.method() + " " + montoyaRequest.path() + " " + montoyaRequest.httpVersion();
                renderedHeaders = montoyaRequest.headers().stream().map(h -> h.name() + ": " + h.value()).toList();
                renderedBody = montoyaRequest.bodyToString();
            }
            if (response == null) throw new HttpTransportException(ExecutionFailureType.NO_RESPONSE, "No HTTP response received", null);
            receivedResponse = response.toString();
            statusCode = response.statusCode();
            if (statusCode <= 0) throw new HttpTransportException(ExecutionFailureType.NO_RESPONSE, "No valid HTTP response status received", null);
            OrganizerLog.sent(context, montoyaRequest, response);
            if (cookies != null) {
                String followed = answered != null ? answered.note() : cookies.received(step, montoyaRequest, response, sni, variables, request -> httpClient.send(request, mode, sendContext));
                if (followed != null) target = target == null ? followed : target + " · " + followed;
            }
        } catch (Exception e) {
            long completedAt = System.currentTimeMillis();
            boolean interrupted = Thread.currentThread().isInterrupted() || HttpTransportException.wasInterrupted(e);
            ExecutionFailureType type = interrupted || InteractionAbortedException.isAborted(e.getMessage())
                    ? ExecutionFailureType.CANCELLED
                    : dev.nquangit.corestra.session.SessionBindingException.isAborted(e.getMessage())
                    ? ExecutionFailureType.SESSION_BINDING
                    : sending ? HttpTransportException.classify(e) : ExecutionFailureType.REQUEST_PREPARATION;
            if (interrupted) Thread.currentThread().interrupt();
            List<String> notes = new ArrayList<>(problems);
            notes.addAll(about.notes());
            if (sending) notes.addAll(aboutNamed(step, context, about, true));
            return new StepExecutionRecord(
                    step.id(),
                    renderedRequest,
                    "",
                    0,
                    false,
                    "Request failed: [" + type + "] " + e.getMessage(),
                    startedAt,
                    Math.max(completedAt, startedAt),
                    Map.of(), type, target).withSkippedRules(notes);
        }

        // 4. Build request snapshot for extraction
        HttpMessageSnapshot requestSnapshot = new HttpMessageSnapshot(
                renderedRequestLine,
                renderedHeaders,
                renderedBody, HttpBodyBytes.readForExtraction(montoyaRequest, step.extractRules(), ExtractRule.SourceSide.REQUEST));

        // 5. Build response snapshot
        HttpMessageSnapshot responseSnapshot = HttpMessageSnapshots.response(response, step.extractRules());

        // 6. Apply extract rules and collect extracted variables
        Map<String, String> extractedVariables = new LinkedHashMap<>();
        List<String> skipped = new java.util.ArrayList<>(problems);
        skipped.addAll(about.notes());
        skipped.addAll(aboutNamed(step, context, about, true));
        for (ExtractRule rule : step.extractRules()) {
            if (!rule.enabled()) continue;
            ExtractionResult result = extractionService.extract(rule, requestSnapshot, responseSnapshot);
            if (result.isSuccess()) {
                extractedVariables.put(result.targetVariable(), result.value());
                gotBy.put(got(result.targetVariable(), result.value()), about.named());
            } else {
                skipped.add("Extractor '" + rule.name() + "' did not set {{" + result.targetVariable() + "}}: " + result.failureReason());
                // Without this the next step silently uses an empty or stale variable.
                dev.nquangit.corestra.diagnostics.CorestraLog.info(logArea, step.name(),
                        "Extractor '" + rule.name() + "' did not set {{" + result.targetVariable() + "}}",
                        result.failureReason());
            }
        }

        long completedAt = System.currentTimeMillis();

        return new StepExecutionRecord(
                step.id(),
                renderedRequest,
                receivedResponse,
                statusCode,
                true,
                "",
                startedAt,
                Math.max(completedAt, startedAt),
                extractedVariables, ExecutionFailureType.NONE, target).withSkippedRules(skipped);
    }

    /** The person whose step obtained a value, also in an earlier run (after a breakpoint, step by step); blank = a step that names nobody. */
    private final Map<String, String> gotBy = java.util.Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, String> eldest) { return size() > 2_000; }
    });
    private static String got(String variable, String value) { return variable + " " + value.length() + " " + value.hashCode(); }

    /** The values of {@link IdentityScrubber#fields} this step wrote itself: they differ from its template, or a rule wrote the value that was there. */
    private static Map<String, Set<String>> own(FlowStep step, String line, List<String> headers, List<String> problems) {
        StoredRequestTemplate captured = step.requestTemplate();
        Map<String, List<String>> before = IdentityScrubber.fields(captured.method() + " " + captured.pathAndQuery() + " " + captured.httpVersion(), captured.headerLines());
        Map<String, Set<String>> own = new java.util.TreeMap<>(IdentityScrubber.BY_NAME);
        IdentityScrubber.fields(line, headers).forEach((field, values) -> {
            Set<String> written = new java.util.HashSet<>(values);
            if (step.injectRules().stream().noneMatch(rule -> rule.enabled() && NamedPerson.writes(rule, field)
                    && problems.stream().noneMatch(problem -> problem.startsWith("Rule '" + rule.name() + "':")))) before.getOrDefault(field, List.of()).forEach(written::remove);
            if (!written.isEmpty()) own.put(field, written);
        });
        return own;
    }

    /** What goes out beside the session of the person {@code step} names: the Log says what was taken out, the step what stays and what became of its own. */
    private List<String> aboutNamed(FlowStep step, ExecutionContext context, TransportOptions.About about, boolean sent) {
        if (about.named().isEmpty()) return List.of();
        boolean manual = "true".equals(context.metadata().get(ManualRequestTemplate.ENABLED));
        List<String> notes = new ArrayList<>();
        if (!about.removed().isEmpty()) {
            String removed = about.removed().stream().map(field -> about.kept().contains(field) ? "the other " + field : field).collect(java.util.stream.Collectors.joining(", "));
            if (sent) dev.nquangit.corestra.diagnostics.CorestraLog.info(logArea, step.name(), Character.toUpperCase(removed.charAt(0)) + removed.substring(1)
                    + " left out: captured with the request, and this step names " + about.named(), null);
            // A request of Manual Testing can be typed by hand, so it may be a value the user wants to try.
            if (manual) notes.add("Not sent: " + removed + ". It is written in this request, but this step names " + about.named() + ". To send it too, "
                    + (about.strips() ? "turn off \"" + NamedPerson.STRIP + "\" in the provider, " : "") + "put it in a variable and write {{name}} there");
        }
        for (String field : about.stays()) notes.add(NamedPerson.staysNote(field, about.named(), false));
        Map<String, List<String>> template = manual
                ? IdentityScrubber.fields("GET " + step.requestTemplate().pathAndQuery() + " HTTP/1.1", step.requestTemplate().headerLines()) : Map.of();
        List<String> written = new ArrayList<>(about.stripped());
        written.addAll(about.kept());
        for (String field : written) {
            List<InjectRule> rules = step.injectRules().stream().filter(rule -> rule.enabled() && NamedPerson.aimsAt(rule, field)).toList();
            List<String> typed = rules.isEmpty() ? variableKeys(String.join(" ", template.getOrDefault(field, List.of()))) : List.of();
            if (rules.isEmpty() && typed.isEmpty())
                rules = step.injectRules().stream().filter(rule -> rule.enabled() && rule.target() == InjectRule.Target.REQUEST_FULL_REGEX_REPLACEMENT).toList();
            String own = "its own " + (typed.isEmpty() ? "rule" : "{{" + typed.getFirst() + "}}");
            if (about.stripped().contains(field)) {
                boolean signature = rules.stream().anyMatch(rule -> rule.target() == InjectRule.Target.REQUEST_AWS_SIGV4);
                notes.add("Not sent: " + (signature ? "the AWS signature" : field) + ". This step names " + about.named() + ", but " + own + " writes it, and \"" + NamedPerson.STRIP
                        + "\" in the provider takes it out. Turn that off to send it");
                continue;
            }
            Set<String> keys = new java.util.LinkedHashSet<>(typed);
            for (InjectRule rule : rules) {
                keys.addAll(rule.referencedVariableKeys());
                keys.addAll(rule.profileVariableKeys());
                rule.transformChain().forEach(transform -> keys.addAll(variableKeys(transform)));
            }
            String theirs = "profile." + ProfileValues.slug(about.named()) + ".";
            if (!keys.isEmpty() && keys.stream().allMatch(key -> {
                String value = context.variables().get(key);
                return key.startsWith(theirs) || value != null && about.named().equalsIgnoreCase(gotBy.get(got(key, value)));
            })) continue;
            notes.add("This step names " + about.named() + ", but " + own + " writes " + field
                    + ". Check that it is " + about.named() + "'s: a server may go by it instead of the session");
        }
        return notes;
    }

    private static List<String> variableKeys(String text) {
        try { return dev.nquangit.corestra.flow.rule.InjectValueTemplate.variableKeys(text); }
        catch (IllegalArgumentException malformed) { return List.of(); }
    }

    private static String ruleLabel(TargetRule rule) {
        return rule.name().isBlank() ? "Target rule" : "Target rule \"" + rule.name() + "\"";
    }

    /** "Target rule "X": https://host:443 · Host h · SNI s · path from URL" for logs and the Flow Log. */
    static String describe(TargetRule rule, TargetRule.Resolved resolved) {
        StoredRequestTemplate t = resolved.template();
        String host = t.authority();
        for (String line : t.headerLines())
            if (line.regionMatches(true, 0, "Host:", 0, 5)) { host = line.substring(5).strip(); break; }
        return ruleLabel(rule) + ": " + t.scheme() + "://" + t.host() + ":" + t.port() + " · Host " + host
                + (resolved.sni() == null ? "" : " · SNI " + resolved.sni())
                + (rule.pathFromUrl() && !rule.connectTo().isEmpty() ? " · path from URL" : "");
    }

    /**
     * Builds a Montoya {@link HttpRequest} from the mutated request parts and the original
     * stored template (which supplies the host and port for the HTTP service).
     * Captured Content-Length headers are replaced using Montoya's body API so the
     * length reflects the final encoded bytes after injection or template rendering.
     *
     * @param template        the original stored request template supplying connection details
     * @param requestLine     the mutated request line
     * @param headers         the mutated headers
     * @param body            the mutated body
     * @return a Montoya {@code HttpRequest} ready to send
     */
    HttpRequest buildMontoyaRequest(
            StoredRequestTemplate template,
            String requestLine,
            List<String> headers,
            String body) {

        // Reconstruct HTTP/1.1 headers and create the request using HttpService for routing.
        // Host is stored separately in StoredRequestTemplate and stripped at capture time, so it
        // must be explicitly added here as the first header before the stored header lines.
        StringBuilder rawBuilder = new StringBuilder();
        rawBuilder.append(requestLine).append("\r\n");
        String hostValue = template.authority();
        if (headers.stream().noneMatch(h -> h.regionMatches(true, 0, "Host:", 0, 5)))
            rawBuilder.append("Host: ").append(hostValue).append("\r\n");
        boolean hadContentLength = false;
        for (String header : headers) {
            int colon = header.indexOf(':');
            if (colon >= 0 && "Content-Length".equalsIgnoreCase(header.substring(0, colon).trim())) {
                hadContentLength = true;
            } else {
                rawBuilder.append(header).append("\r\n");
            }
        }
        rawBuilder.append("\r\n");

        boolean secure = "https".equalsIgnoreCase(template.scheme());
        HttpService service = HttpService.httpService(template.host(), template.port(), secure);
        HttpRequest request = HttpRequest.httpRequest(service, WireText.keepBytes(rawBuilder.toString()));
        // Captured binary bytes go out unchanged while no rule edited the body.
        byte[] raw = template.rawBody();
        if (raw != null && Objects.equals(body, template.body())) return request.withBody(ByteArray.byteArray(raw));
        // Burp writes one byte per char, so the text is made UTF-8 first; Burp then calculates the byte length.
        // Preserve the absence of Content-Length on originally unframed empty requests.
        return hadContentLength || (body != null && !body.isEmpty())
                ? request.withBody(WireText.edited(template.wireBody(), Objects.requireNonNullElse(body, ""))) : request;
    }

    // -----------------------------------------------------------------------
    // Private helpers
    // -----------------------------------------------------------------------

    /** Splits a raw request (CRLF or LF) into request line, headers and body; null when there is no request line. */
    static MutableHttpRequest parseRaw(String raw, String authority) {
        String text = raw == null ? "" : raw;
        int split = text.indexOf("\r\n\r\n"), gap = 4;
        int lf = text.indexOf("\n\n");
        if (split < 0 || (lf >= 0 && lf < split)) { split = lf; gap = 2; }
        String head = split < 0 ? text : text.substring(0, split), body = split < 0 ? "" : text.substring(split + gap);
        List<String> lines = new ArrayList<>(head.lines().filter(line -> !line.isBlank()).toList());
        if (lines.isEmpty() || lines.getFirst().isBlank()) return null;
        String requestLine = lines.removeFirst().strip();
        return new MutableHttpRequest(requestLine, lines, body, authority);
    }

    private static ExecutionContext sendExact(ExecutionContext context) {
        Map<String, String> metadata = new LinkedHashMap<>(context.metadata());
        metadata.remove(REQUEST_OVERRIDE); metadata.put(SEND_EXACT, "true");
        return new ExecutionContext(context.runId(), context.flowId(), metadata, context.variables(), context.aggregationBuffer(),
                context.stepHistory(), context.startedAtEpochMillis(), context.completedAtEpochMillis());
    }

    /** A step held back before anything was prepared; If/Then and the error strategy treat it as any failed step. */
    static StepExecutionRecord notSent(FlowStep step, String reason, boolean requireInputs) {
        long now = System.currentTimeMillis();
        return new StepExecutionRecord(step.id(), "", "", 0, false, (requireInputs ? FlowInputValidator.FAILURE_PREFIX : "") + reason, now, now, Map.of(),
                requireInputs ? ExecutionFailureType.INPUT_ERROR : ExecutionFailureType.REQUEST_PREPARATION);
    }

    private StepExecutionRecord injectionFailure(FlowStep step, long startedAt, String reason) {
        return new StepExecutionRecord(step.id(), "", "", 0, false,
                FlowInputValidator.FAILURE_PREFIX + reason, startedAt,
                Math.max(startedAt, System.currentTimeMillis()), Map.of(),
                InteractionAbortedException.isAborted(reason) ? ExecutionFailureType.CANCELLED : ExecutionFailureType.INPUT_ERROR);
    }

    private String buildRenderedRequest(String requestLine, List<String> headers, String body) {
        StringBuilder sb = new StringBuilder();
        sb.append(requestLine).append("\r\n");
        for (String header : headers) {
            sb.append(header).append("\r\n");
        }
        sb.append("\r\n");
        if (body != null && !body.isEmpty()) {
            sb.append(body);
        }
        return sb.toString();
    }
}
