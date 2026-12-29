package dev.nquangit.corestra.integration;

import burp.api.montoya.http.message.requests.HttpRequest;
import dev.nquangit.corestra.session.RequestTemplateRenderer;

import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Burp ends the path of a request at the first space, so the rest of {@code GET /x?id={{auth.id | upper}} HTTP/1.1} is out of reach of
 * every reader of the path, and would be sent as it was typed. The spaces that mean nothing are taken out of such placeholders first.
 */
final class RequestLinePlaceholders {
    private static final Pattern ONE = Pattern.compile("(?<!\\\\)\\{\\{([^{}\\r\\n]*)}}");
    private static final Pattern CALL_VALUE = Pattern.compile("\\{\\{\\s*[A-Za-z]\\w*\\..*");

    private RequestLinePlaceholders() { }

    /** @param calls the request calls functions, so {@code {{order.id | upper}}} is a placeholder too */
    static HttpRequest readable(HttpRequest request, boolean calls) {
        String path = request.path();
        if (path == null || !path.contains("{{")) return request; // nearly every request ends here
        String line = firstLine(request);
        Predicate<String> ours = one -> RequestTemplateRenderer.opensPlaceholder(one) || calls && CALL_VALUE.matcher(one).matches();
        String compact = ONE.matcher(line).replaceAll(found -> Matcher.quoteReplacement(ours.test(found.group()) ? compact(found.group(1)) : found.group()));
        return compact.equals(line) ? request : HttpRequest.httpRequest(request.httpService(), compact + request.toString().substring(line.length()));
    }

    static String firstLine(HttpRequest request) {
        String text = request.toString();
        int end = text.indexOf('\n');
        return end < 0 ? text : text.substring(0, end > 0 && text.charAt(end - 1) == '\r' ? end - 1 : end);
    }

    /** As {@link dev.nquangit.corestra.http.transform.PlaceholderPipe} reads it: only the end of an argument keeps its spaces. */
    private static String compact(String inner) {
        String[] parts = inner.split("(?<!\\\\)\\|", -1);
        for (int i = 0; i < parts.length; i++) parts[i] = i > 0 && parts[i].contains(":") ? parts[i].stripLeading() : parts[i].strip();
        return "{{" + String.join("|", parts) + "}}";
    }
}
