package dev.nquangit.corestra.auth.runtime;

import dev.nquangit.corestra.auth.AuthProfile;
import dev.nquangit.corestra.auth.AuthProvider;
import dev.nquangit.corestra.auth.AuthStore;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.flow.execution.FlowCookies;
import dev.nquangit.corestra.http.cookie.CookieJar;
import dev.nquangit.corestra.http.inject.IdentityScrubber;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * The cookies that are the session of a provider's user on a host, whatever they are called: those in the jar of any of them, and those the
 * captured answers of its login flow set. A request captured with one must not carry it as another user of that provider or Anonymous.
 */
public final class SessionCookieNames implements BiFunction<String, String, Set<String>> {
    private record Captured(FlowDefinition flow, CookieJar jar) { }

    private final AuthStore store;
    private final Supplier<List<FlowDefinition>> flows;
    private final Map<String, Captured> captured = new ConcurrentHashMap<>();

    public SessionCookieNames(AuthStore store, Supplier<List<FlowDefinition>> flows) {
        this.store = Objects.requireNonNull(store);
        this.flows = Objects.requireNonNull(flows);
    }

    @Override public Set<String> apply(String providerId, String host) {
        Set<String> names = new HashSet<>(), loginFlows = new HashSet<>();
        for (AuthProfile profile : store.authProfiles()) {
            AuthProvider provider = store.authProvider(profile.anonymous() ? profile.anonymousOf() : profile.providerId()).orElse(null);
            if (provider == null || !provider.keepsCookies()
                    || !providerId.equals(IdentityScrubber.ANY_PROVIDER) && !providerId.equals(provider.id())) continue;
            names.addAll(CookieJar.parse(profile.state().variables().get(CookieJar.KEY)).names(host));
            loginFlows.add(provider.loginFlowId());
        }
        if (loginFlows.isEmpty()) return Set.of();
        for (FlowDefinition flow : flows.get()) {
            if (loginFlows.contains(flow.id())) names.addAll(captured.compute(flow.id(), (id, old) -> old != null && old.flow() == flow ? old
                    : new Captured(flow, FlowCookies.captured(flow))).jar().names(host));
        }
        names.removeIf(name -> IdentityScrubber.isBotProtection(name) || name.toLowerCase(Locale.ROOT).matches(".*(csrf|xsrf).*"));
        return names;
    }
}
