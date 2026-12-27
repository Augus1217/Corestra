package dev.nquangit.corestra.access.runner;

import dev.nquangit.corestra.auth.AuthProfile;
import dev.nquangit.corestra.auth.AuthProvider;
import dev.nquangit.corestra.auth.AuthState;
import dev.nquangit.corestra.access.data.DataProfile;
import dev.nquangit.corestra.access.template.AccessRequestTemplate;
import dev.nquangit.corestra.access.template.AccessRequestTemplateRenderer;
import dev.nquangit.corestra.access.template.AccessScopedVariableStoreFactory;
import dev.nquangit.corestra.access.template.RenderedAccessRequest;
import dev.nquangit.corestra.variable.DefaultRuntimeValueProvider;
import dev.nquangit.corestra.variable.RenderMode;
import dev.nquangit.corestra.variable.ScopedVariableStore;
import dev.nquangit.corestra.variable.TemplateRenderer;
import dev.nquangit.corestra.variable.VariableResolver;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import burp.api.montoya.http.message.responses.HttpResponse;
import dev.nquangit.corestra.http.WireText;
import dev.nquangit.corestra.http.csrf.ActorCsrf;
import dev.nquangit.corestra.http.csrf.CsrfTokens;
import dev.nquangit.corestra.http.inject.InjectionService.MutableHttpRequest;
import dev.nquangit.corestra.integration.HttpMessageSnapshots;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Renders an access target request and applies configured/manual auth without sending HTTP.
 */
public final class AccessTargetRequestPreparer {
    private final AccessRequestTemplateRenderer templateRenderer;
    private final AccessScopedVariableStoreFactory storeFactory;
    private final ManualAuthApplier manualAuthApplier;
    private final AuthProviderRequestApplier providerAuthApplier;
    private final StoredRequestHttpRequestAdapter requestAdapter;
    private volatile ActorCsrf csrf = ActorCsrf.NONE;

    /** A request as the actor sends it, and what its CSRF fields hold. */
    public record Authorized(StoredRequestTemplate request, ActorCsrf.Fit csrf) { }

    /** Sets where the actors' own CSRF tokens come from. */
    public void useCsrf(ActorCsrf tokens) {
        csrf = Objects.requireNonNull(tokens, "tokens");
    }

    /**
     * Creates a target request preparer.
     *
     * @param templateRenderer access template renderer
     * @param storeFactory scoped variable store factory
     * @param manualAuthApplier manual auth applier
     * @param requestAdapter raw request adapter
     */
    public AccessTargetRequestPreparer(
            AccessRequestTemplateRenderer templateRenderer,
            AccessScopedVariableStoreFactory storeFactory,
            ManualAuthApplier manualAuthApplier,
            StoredRequestHttpRequestAdapter requestAdapter) {
        this(
                templateRenderer,
                storeFactory,
                manualAuthApplier,
                new AuthProviderRequestApplier(
                        new TemplateRenderer(new VariableResolver(new DefaultRuntimeValueProvider()))),
                requestAdapter);
    }

    AccessTargetRequestPreparer(
            AccessRequestTemplateRenderer templateRenderer,
            AccessScopedVariableStoreFactory storeFactory,
            ManualAuthApplier manualAuthApplier,
            AuthProviderRequestApplier providerAuthApplier,
            StoredRequestHttpRequestAdapter requestAdapter) {
        this.templateRenderer = Objects.requireNonNull(templateRenderer, "templateRenderer");
        this.storeFactory = Objects.requireNonNull(storeFactory, "storeFactory");
        this.manualAuthApplier = Objects.requireNonNull(manualAuthApplier, "manualAuthApplier");
        this.providerAuthApplier = Objects.requireNonNull(providerAuthApplier, "providerAuthApplier");
        this.requestAdapter = Objects.requireNonNull(requestAdapter, "requestAdapter");
    }

    /**
     * Prepares one target request for later synchronized sending.
     *
     * @param template access request template
     * @param authProfile target auth profile
     * @param authProvider target auth provider, or null for manual auth
     * @param dataProfile target data profile, or null
     * @param env environment variables
     * @param scenario scenario variables
     * @param legacy legacy variables
     * @param mode render mode
     * @param baseWarnings existing warnings to carry forward
     * @return prepared request
     */
    public PreparedAccessRequest prepare(
            AccessRequestTemplate template,
            AuthProfile authProfile,
            AuthProvider authProvider,
            DataProfile dataProfile,
            Map<String, String> env,
            Map<String, String> scenario,
            Map<String, String> legacy,
            RenderMode mode,
            List<String> baseWarnings) {
        Objects.requireNonNull(template, "template");
        Objects.requireNonNull(authProfile, "authProfile");
        RenderMode renderMode = Objects.requireNonNullElse(mode, RenderMode.STRICT);
        ScopedVariableStore store = storeFactory.from(env, authProfile.state(), dataProfile, scenario, legacy);
        RenderedAccessRequest rendered = templateRenderer.render(
                scrubbed(template, dev.nquangit.corestra.auth.runtime.AuthInjectionRuleRenderer.identityScrubber(authProfile,
                        isManual(authProfile) && !authProfile.anonymous() ? null : authProvider)),
                store,
                renderMode);
        List<String> renderWarnings = warnings(baseWarnings, rendered.warnings());
        if (!rendered.success()) {
            return PreparedAccessRequest.invalid(
                    "Unresolved variables: " + unresolvedSummary(rendered),
                    renderWarnings);
        }

        List<String> preparedWarnings = new ArrayList<>(renderWarnings);
        Authorized authorized = authorize(rendered.renderedRequest(), template.baseRequest(), authProfile, authProvider, store,
                renderMode, preparedWarnings);
        return PreparedAccessRequest.success(authorized.request(), requestAdapter.rawRequest(authorized.request()), preparedWarnings,
                authorized.csrf());
    }

    /**
     * Applies an actor's identity to an already rendered request: the provider's injection rules (configured actors),
     * the actor's own auth state, the actor's own CSRF tokens, then AWS SigV4 signing. Shared by target, flow step, post-check and
     * teardown requests; the answer goes to {@link #received}.
     *
     * @param request rendered request
     * @param captured the same request as stored, before any placeholder or rule: a CSRF field that still has its value is the captured user's
     * @param authProfile actor
     * @param authProvider actor's provider, or null
     * @param store variables for rule values
     * @param mode render mode
     * @param warnings receives rule warnings
     * @return the request as the actor sends it
     */
    public Authorized authorize(
            StoredRequestTemplate request,
            StoredRequestTemplate captured,
            AuthProfile authProfile,
            AuthProvider authProvider,
            ScopedVariableStore store,
            RenderMode mode,
            List<String> warnings) {
        RenderMode renderMode = Objects.requireNonNullElse(mode, RenderMode.STRICT);
        if (authProvider != null && !isManual(authProfile)) {
            AuthProviderApplicationResult providerResult = providerAuthApplier.apply(
                    request,
                    authProvider,
                    store,
                    renderMode,
                    held -> csrf.cookies(authProfile.id(), authProfile.state().lastUpdatedAtEpochMillis(), held));
            request = providerResult.request();
            warnings.addAll(providerResult.warnings());
        }
        AuthState authState = authProfile.state();
        request = manualAuthApplier.apply(request, authState, store, renderMode);
        ActorCsrf.Fit fit = csrf.fit(authProfile.id(), authState.lastUpdatedAtEpochMillis(), CsrfTokens.host(request.host(), request.port()),
                message(dev.nquangit.corestra.auth.runtime.AuthInjectionRuleRenderer.identityScrubber(authProfile, authProvider).scrub(captured)), // what a rule writes is not captured
                message(request));
        request = fitted(request, fit.request());
        AuthProviderApplicationResult signed = providerAuthApplier.sign(
                request, isManual(authProfile) ? null : authProvider, authProfile);
        warnings.addAll(signed.warnings());
        return new Authorized(signed.request(), fit);
    }

    /** Remembers the CSRF tokens and cookies in the answer to a request this class prepared; returns what it did to the user's session, for a warning (blank = nothing). */
    public String received(ActorCsrf.Fit fit, HttpResponse response) {
        if (response == null || fit.session().isEmpty() && fit.login() < 0) return "";
        List<String> headers = response.headers().stream().map(header -> header.name() + ": " + header.value()).toList();
        try {
            return csrf.received(fit, response.statusCode(), headers, fit.reads(headers) ? HttpMessageSnapshots.response(response, List.of()).body() : "");
        } catch (RuntimeException failure) { // the answer itself still counts
            CorestraLog.warn(CorestraLog.Area.ACCESS, fit.host(), "CSRF tokens and cookies of the answer not read: " + failure, "");
            return "";
        }
    }

    /** The login page the answer to a request this class prepared redirects to; blank = none. */
    public String loginRedirect(ActorCsrf.Fit fit, HttpResponse response) {
        return csrf.loginRedirect(fit, response.statusCode(), response.headers().stream().map(header -> header.name() + ": " + header.value()).toList());
    }

    private static MutableHttpRequest message(StoredRequestTemplate request) {
        return new MutableHttpRequest(request.method() + " " + requestTarget(request) + " HTTP/1.1", request.headerLines(), request.wireBody(), request.authority());
    }

    /** A path may be written with spaces, which end the target of a request line. */
    private static String requestTarget(StoredRequestTemplate request) {
        return request.pathAndQuery().replace(" ", "%20");
    }

    /** {@code request} with the parts {@code after} changed. */
    private static StoredRequestTemplate fitted(StoredRequestTemplate request, MutableHttpRequest after) {
        String body = after.body().equals(request.wireBody()) ? request.body()
                : request.rawBody() == null ? WireText.readable(after.body()) : after.body();
        String target = after.requestLine().split(" ", 3)[1], path = target.equals(requestTarget(request)) ? request.pathAndQuery() : target;
        return path.equals(request.pathAndQuery()) && body.equals(request.body()) && after.headers().equals(request.headerLines()) ? request
                : request.with(request.method(), request.scheme(), request.host(), request.port(), path, after.headers(), body);
    }

    private static String unresolvedSummary(RenderedAccessRequest rendered) {
        return rendered.issues().stream()
                .map(issue -> issue.location() + " " + issue.unresolvedVariable().placeholder()
                        + " " + issue.unresolvedVariable().errorType())
                .collect(Collectors.joining("; "));
    }

    @SafeVarargs
    private static List<String> warnings(List<String>... groups) {
        ArrayList<String> values = new ArrayList<>();
        for (List<String> group : groups) {
            if (group != null) {
                values.addAll(group);
            }
        }
        return List.copyOf(values);
    }

    /** {@code template} whose base request no longer carries captured identity (the same instance when nothing was removed). */
    private static AccessRequestTemplate scrubbed(AccessRequestTemplate template,
                                                  dev.nquangit.corestra.http.inject.IdentityScrubber scrubber) {
        dev.nquangit.corestra.flow.StoredRequestTemplate scrubbed = scrubber.scrub(template.baseRequest());
        if (scrubbed == template.baseRequest()) return template;
        return new AccessRequestTemplate(template.id(), template.name(), scrubbed, template.placeholders(),
                template.operationMetadata(), template.sourceFlowId(), template.sourceStepId(),
                template.sourceRequestHash(), template.enabled());
    }

    private static boolean isManual(AuthProfile authProfile) {
        return authProfile.manualAuth(); // manual and Anonymous profiles never log in
    }

    /** The text of {@code actor}'s cookie jar as it is now, or as {@code actor} has it after another login. */
    String cookies(AuthProfile actor) {
        return csrf.cookies(actor.id(), actor.state().lastUpdatedAtEpochMillis(), actor.state().variables().get(dev.nquangit.corestra.http.cookie.CookieJar.KEY));
    }
}
