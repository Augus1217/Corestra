package dev.nquangit.corestra.http.cookie;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CookieJarTest {
    private static final long NOW = 1_800_000_000_000L;

    private static CookieJar jar(String host, String target, String... cookies) {
        return CookieJar.EMPTY.received(host, target, List.of(cookies).stream().map(line -> "Set-Cookie: " + line).toList(), NOW);
    }

    private static List<String> sent(CookieJar jar, String host, String target, String... headers) {
        return jar.apply(host, target, List.of(headers), name -> false, Set.of(), NOW).headers();
    }

    @Test
    void cookiesGoWhereABrowserSendsThem() {
        CookieJar jar = jar("app.test:8443", "/login/form", "own=1", "wide=2; Domain=.test.example; Path=/", "all=3; Domain=app.test; path=/",
                "deep=4; Path=/admin");
        assertEquals(List.of("Cookie: own=1; all=3"), sent(jar, "app.test", "/login?x=/admin"));
        assertEquals(List.of("Cookie: deep=4; all=3"), sent(jar, "APP.test:8443", "/admin/me"));
        assertEquals(List.of("Cookie: all=3"), sent(jar, "app.test", "/administrator"), "a path matches whole segments");
        assertEquals(List.of("Cookie: all=3"), sent(jar, "api.app.test", "/"), "only the Domain cookie reaches a subdomain");
        assertEquals(List.of(), sent(jar, "notapp.test", "/"));
        assertFalse(jar.text().contains("wide"), "another site's domain is refused");
        assertEquals("", jar("app.test", "/", "a=1; Domain=test").text(), "a top-level domain is refused");
    }

    @Test
    void theSessionDecidesTheCookiesItKnowsAndLeavesTheRest() {
        CookieJar jar = jar("app.test", "/", "sid=bob", "gone=x", "admin=y; Path=/admin").received("app.test", "/", List.of("Set-Cookie: gone=; Max-Age=0"), NOW);
        CookieJar.Applied applied = jar.apply("app.test", "/me", List.of("Accept: */*", "Cookie: lang=vi; sid=alice; gone=old; admin=alice", "X: 1"),
                name -> false, Set.of(), NOW);
        assertEquals(List.of("Accept: */*", "Cookie: lang=vi; sid=bob", "X: 1"), applied.headers());
        assertEquals(List.of("gone", "admin"), applied.removed());
        assertEquals(List.of("sid"), applied.written());
        assertEquals(List.of("Cookie: sid=mine"), jar.apply("app.test", "/", List.of("Cookie: sid=mine"), name -> false, Set.of("sid"), NOW).headers());
        assertEquals(List.of("Cookie: x=1; sid=bob; x=2; flag"), jar.apply("app.test", "/", List.of("Cookie: x=1; sid=bob; x=2; sid=alice; flag"),
                name -> false, Set.of(), NOW).headers(), "no second value of a session cookie stays, other cookies stay as they are");
        assertEquals(List.of("Accept: */*"), CookieJar.EMPTY.apply("app.test", "/", List.of("Cookie: old=1", "Accept: */*"), "old"::equals, Set.of(), NOW).headers());
    }

    @Test
    void expiryAndDeletionAsInABrowser() {
        CookieJar jar = jar("app.test", "/", "a=1; Max-Age=60", "b=2; Expires=Wed, 21 Oct 2015 07:28:00 GMT", "c=3; Expires=Sun, 06-Nov-2094 08:49:37 GMT",
                "d=4; Max-Age=60; Expires=Wed, 21 Oct 2015 07:28:00 GMT", "e=5; Expires=nonsense");
        assertEquals(List.of("Cookie: a=1; c=3; d=4; e=5"), sent(jar, "app.test", "/"), "Max-Age wins over Expires");
        assertEquals(List.of("Cookie: c=3; e=5"), jar.apply("app.test", "/", List.of(), name -> false, Set.of(), NOW + 61_000).headers());
        assertTrue(jar.hasCookies(NOW));
        CookieJar out = jar.received("app.test", "/logout", List.of("Set-Cookie: a=; Path=/; Max-Age=0", "set-cookie: c=x; path=/; max-age=-1",
                "Set-Cookie: d=; Path=/; Max-Age=0", "Set-Cookie: e=; Path=/; Max-Age=0"), NOW);
        assertFalse(out.hasCookies(NOW));
        assertFalse(CookieJar.parse(out.text()).hasCookies(NOW));
    }

    @Test
    void theStoredTextReadsBackTheSameAndCanBeWrittenByHand() {
        CookieJar jar = jar("app.test", "/x/y", "a=1=2; Secure; HttpOnly; SameSite=Lax", "b=; Domain=app.test", "c=\"q\"; Max-Age=60; Path=/", "z=1; Max-Age=0");
        assertEquals(jar, CookieJar.parse(jar.text()));
        assertEquals("a=1=2; Domain=app.test; HostOnly; Path=/x", jar.text().lines().findFirst().orElseThrow());
        CookieJar typed = CookieJar.parse("sid=abc\n\nnot a cookie\nx=1; Path=/api");
        assertEquals(List.of("Cookie: x=1; sid=abc"), sent(typed, "any.test", "/api/me"));
        assertEquals(List.of("Cookie: x=1; sid=new"), sent(typed.received("app.test", "/", List.of("Set-Cookie: sid=new"), NOW), "app.test", "/api/me"),
                "the server's answer replaces the typed one");
        assertEquals(CookieJar.EMPTY, CookieJar.parse(null));
    }

    @Test
    void theSessionLastsAsLongAsItsCookies() {
        CookieJar jar = jar("app.test", "/", "sid=1; Max-Age=60", "lang=vi");
        assertEquals(NOW + 60_000, jar.capped(NOW + 900_000, NOW));
        assertEquals(NOW + 30_000, jar.capped(NOW + 30_000, NOW));
        assertEquals(NOW + 900_000, jar("app.test", "/", "sid=1; Max-Age=60", "auth_token=2").capped(NOW + 900_000, NOW), "one session cookie has no end");
        assertEquals(NOW + 60_000, jar("app.test", "/", "SLSID=1; Max-Age=60").capped(NOW + 900_000, NOW), "a name nobody knows");
        CookieJar out = jar.received("app.test", "/", List.of("Set-Cookie: sid=; Path=/; Max-Age=0"), NOW);
        assertTrue(out.lostSession(jar, NOW));
        assertFalse(jar.received("app.test", "/", List.of("Set-Cookie: lang=en"), NOW).changedSession(jar, NOW));
        assertFalse(out.lostSession(out, NOW));
    }

    @Test
    void helpersAndBotProtectionAreNotTheSession() {
        assertEquals(NOW + 900_000, jar("app.test", "/", "__cf_bm=1; Max-Age=60").capped(NOW + 900_000, NOW));
        for (String helper : List.of("login_redirect", "sessionReturnTo", "auth_state", "authState", "session.nonce", "session_flash", "session_csrf", "login_next", "cf_clearance")) {
            CookieJar jar = jar("app.test", "/", "app=REAL", helper + "=1; Max-Age=60");
            CookieJar without = jar.received("app.test", "/", List.of("Set-Cookie: " + helper + "=; Path=/; Max-Age=0"), NOW);
            assertFalse(without.lostSession(jar, NOW), helper);
            assertTrue(without.sameSession(jar), helper);
            assertTrue(jar.received("app.test", "/", List.of("Set-Cookie: app=; Path=/; Max-Age=0"), NOW).lostSession(jar, NOW), helper);
        }
        for (String name : List.of("next-auth.session-token", "__Secure-next-auth.session-token", "laravel_session", "estate_session")) {
            CookieJar jar = jar("app.test", "/", "theme=dark", name + "=1");
            assertTrue(jar.received("app.test", "/", List.of("Set-Cookie: " + name + "=; Path=/; Max-Age=0"), NOW).lostSession(jar, NOW), name);
        }
    }

    @Test
    void anEndIsReadByTheClockOfTheServer() {
        CookieJar behind = CookieJar.EMPTY.received("app.test", "/", List.of("Date: Fri, 15 Jan 2027 06:00:00 GMT",
                "Set-Cookie: sid=1; Expires=Fri, 15 Jan 2027 06:20:00 GMT", "Set-Cookie: old=1; Expires=Fri, 15 Jan 2027 05:59:59 GMT"), NOW); // NOW = 08:00:00
        assertEquals(NOW + 1_200_000, behind.capped(NOW + 9_000_000, NOW));
        assertEquals(List.of("Cookie: sid=1"), sent(behind, "app.test", "/"));
        assertEquals(behind, CookieJar.parse(behind.text()));
        CookieJar unread = CookieJar.EMPTY.received("app.test", "/", List.of("Date: now", "Set-Cookie: sid=1; Expires=Fri, 15 Jan 2027 08:01:00 GMT"), NOW);
        assertEquals(NOW + 60_000, unread.capped(NOW + 900_000, NOW));
    }

    @Test
    void oddDatesDeleteAsInABrowserAndNoValueLeaksToAnotherHost() {
        for (String date : List.of("Thu, 01-Jan-70 00:00:00 GMT", "Thu, 01 Jan 1970 00:00:00 UTC", "Thu, 01 Jan 1970 00:00:00 -0000", "Thu Jan  1 00:00:00 1970",
                "Thu, 01 January 1970 00:00:00 GMT")) {
            assertFalse(jar("app.test", "/", "a=1; Expires=" + date).hasCookies(NOW), date);
        }
        assertFalse(jar("app.test", "/", "a=1; Max-Age=-99999999999999999999").hasCookies(NOW));
        CookieJar jar = CookieJar.parse(jar("app.test", "/", "name=Nguy\u00e1\u00bb\u0085n").text());
        assertEquals(List.of(), sent(jar, "other.test", "/"));
        assertEquals(List.of("Cookie: name=Nguy\u00e1\u00bb\u0085n"), sent(jar, "app.test", "/"));
    }
}
