package dev.nquangit.corestra.integration;

import dev.nquangit.corestra.access.data.DataProfile;
import dev.nquangit.corestra.auth.AuthProfile;
import dev.nquangit.corestra.auth.AuthState;
import dev.nquangit.corestra.http.transform.ProfileValues;
import dev.nquangit.corestra.session.SessionProfile;
import dev.nquangit.corestra.session.SessionState;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProfileVariableSourceTest {
    @Test
    void listsEveryStoreUnderItsOrdinaryKeys() {
        AuthProfile alice = new AuthProfile("a", "Alice", "user", "p", Map.of("password", "pw"),
                new AuthState(Map.of("token", "t"), Map.of("X-Csrf", "c"), Map.of("sid", "s"), 5, 1), true);
        SessionProfile standalone = SessionProfile.general().withState(new SessionState(Map.of("jwt", "j"), 1, 9, 1));

        List<ProfileValues.Profile> all = ProfileVariableSource.of(List.of(alice),
                List.of(new DataProfile("d", "Alice card", "a", Map.of("cardId", "42"), false)), List.of(standalone), profile -> false);

        assertEquals(Map.of("auth.token", "t", "auth.header.X-Csrf", "c", "auth.cookie.sid", "s", "credentials.password", "pw"),
                all.getFirst().values());
        ProfileValues.Profile data = all.getLast();
        assertEquals("profile.alice-card.data.cardId", data.keyOf("data.cardId"));
        assertFalse(data.enabled());
        if (standalone.linkedMode()) assertEquals(2, all.size());
        else assertEquals(Map.of("session.jwt", "j"), all.get(1).values());
    }

    @Test
    void theCookiesOfASessionAreNoValue() {
        AuthProfile bob = new AuthProfile("b", "Bob", "user", "p", Map.of(), new AuthState(Map.of("t", "1", "cookieJar", "sid=1; Path=/"),
                Map.of(), Map.of(), 0, 1), true);
        assertEquals(Map.of("auth.t", "1"), ProfileVariableSource.of(List.of(bob), List.of(), List.of(), profile -> false).getFirst().values());
    }
}
