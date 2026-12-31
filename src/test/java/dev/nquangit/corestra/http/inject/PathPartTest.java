package dev.nquangit.corestra.http.inject;

import dev.nquangit.corestra.flow.rule.InjectRule;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PathPartTest {
    private static final String PAY = "/api/orders/88214/pay?next=/a/b";

    @Test void aPartIsNamedByThePathAroundIt() {
        assertEquals(List.of("", "api", "orders", "88214", "pay"), PathPart.parts(PAY));
        String selector = PathPart.selector(PAY, 3);
        assertEquals("/api/orders/*/pay", selector);
        assertEquals(3, PathPart.number(selector));
        assertEquals("88214", PathPart.value(PAY, selector));
        assertEquals("a b+c", PathPart.value("/files/a%20b+c", "/files/*"));
        assertEquals("/x%2A/*", PathPart.selector("/x*/7", 2));
        assertEquals("7", PathPart.value("/x*/7", "/x%2A/*"));
        assertEquals(List.of(), PathPart.parts("*"));
    }

    @Test void anotherPathNoLongerHasThePart() {
        String selector = "/api/orders/*/pay";
        assertEquals("9", PathPart.value("/api/orders/9/pay", selector));
        assertEquals("9", PathPart.value("/v2/orders/9/pay", selector), "only what stands beside it counts");
        assertNull(PathPart.value("/api/orders", selector));
        assertNull(PathPart.value("/api/carts/9/pay", selector));
        assertNull(PathPart.value("/api/orders/9/refund", selector));
        assertNull(PathPart.value("/api/orders/9", selector));
        assertNull(PathPart.value("/api/orders/9/pay", "/api/orders/*"));
        assertEquals("9", PathPart.value("/users/43/9", "/users/42/*"), "an id beside it changes with every capture");
        assertEquals("9", PathPart.value("/users/{{user|replaceRegex:a=>/}}/9", "/users/42/*"), "a slash in a placeholder is no part");
    }

    @Test void onlyThatPartIsWrittenPercentEncoded() {
        assertEquals("/api/orders/..%2Fa%20b%3Fx%C4%91/pay?next=/a/b", PathPart.write(PAY, "/api/orders/*/pay", "../a b?xđ"));
        assertEquals("/api/orders//pay?next=/a/b", PathPart.write(PAY, "/api/orders/*/pay", ""));
        assertNull(PathPart.write("/api", "/api/orders/*/pay", "1"));
    }

    @Test void aRuleWritesItAndTheSignatureCoversIt() {
        InjectRule path = new InjectRule("p", "order", true, InjectRule.Target.REQUEST_PATH_PART, "/orders/*", InjectRule.ValueSourceType.VARIABLE, "id", "", InjectRule.WriteStrategy.OVERWRITE);
        InjectRule sign = new InjectRule("s", "sign", true, InjectRule.Target.REQUEST_AWS_SIGV4, "", InjectRule.ValueSourceType.STATIC, "", "accessKey=A\nsecretKey=B\nregion=eu-west-1\nservice=execute-api", InjectRule.WriteStrategy.OVERWRITE);
        var service = new InjectionService((name, config) -> { throw new AssertionError(); }, java.time.Clock.fixed(java.time.Instant.EPOCH, java.time.ZoneOffset.UTC));
        var signedFirst = service.apply(List.of(sign, path), Map.of("id", "7"), new InjectionService.MutableHttpRequest("GET /orders/1 HTTP/1.1", List.of("Host: a.test"), ""));
        var signed = service.apply(List.of(sign), Map.of(), new InjectionService.MutableHttpRequest("GET /orders/7 HTTP/1.1", List.of("Host: a.test"), ""));
        assertEquals("GET /orders/7 HTTP/1.1", signedFirst.requestLine());
        assertEquals(signed.headers(), signedFirst.headers());
        assertEquals(List.of(), signedFirst.problems());

        var gone = new InjectionService.MutableHttpRequest("GET /orders HTTP/1.1", List.of("Host: a.test"), "");
        assertEquals("GET /orders HTTP/1.1", service.apply(List.of(path), Map.of("id", "7"), gone).requestLine());
        assertEquals(List.of("Rule 'order': the path has no part for /orders/*"), service.apply(List.of(path), Map.of("id", "7"), gone).problems());
        assertThrows(IllegalArgumentException.class, () -> service.applyRequired(List.of(path), Map.of("id", "7"), gone));
    }
}
