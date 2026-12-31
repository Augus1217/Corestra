package dev.nquangit.corestra.http.inject;

import dev.nquangit.corestra.http.WireText;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * One part of a request path as a place for a value. Its selector is the path with {@code *} instead of that part, such as
 * {@code /api/orders/*&#47;pay}: it says which part it is and what stands beside it.
 */
public final class PathPart {
    /** A slash or question mark inside a {{…}} of Manual Testing belongs to the placeholder. */
    private static final Pattern SLASH = Pattern.compile("/(?![^{}]*}})"), QUERY = Pattern.compile("\\?(?![^{}]*}})");

    private PathPart() { }

    /** The parts of a path as they are written, the first one at 1; at 0 stands what is before the first slash. Empty = not a path. */
    public static List<String> parts(String target) {
        return target.startsWith("/") ? List.of(SLASH.split(QUERY.split(target, 2)[0], -1)) : List.of();
    }

    /** The selector of part {@code number} of {@code target}. */
    public static String selector(String target, int number) {
        List<String> parts = new ArrayList<>(parts(target));
        parts.replaceAll(part -> part.replace("*", "%2A"));
        parts.set(number, "*");
        return String.join("/", parts);
    }

    /** Which part a selector means, or -1. */
    public static int number(String selector) { return parts(selector).indexOf("*"); }

    /** Where the part stands in {@code target}, whatever is beside it now: start and end, or null when the path has fewer parts. */
    public static int[] span(String target, String selector) {
        List<String> parts = parts(target);
        int number = number(selector), start = number;
        if (number < 0 || number >= parts.size()) return null;
        for (String before : parts.subList(0, number)) start += before.length();
        return new int[]{start, start + parts.get(number).length()};
    }

    /** The part, decoded, or null when the path is another one now: it has fewer parts, or something else stands beside this one. */
    public static String value(String target, String selector) {
        int[] span = span(target, selector);
        if (span == null) return null;
        List<String> now = parts(target), then = parts(selector);
        int number = number(selector);
        for (int beside : new int[]{number - 1, number + 1}) if (!same(beside < now.size() ? now.get(beside) : null, beside < then.size() ? then.get(beside) : null)) return null;
        return decode(target.substring(span[0], span[1]));
    }

    /** {@code target} with {@code value} as that part, percent-encoded, or null when it has fewer parts. */
    public static String write(String target, String selector, String value) {
        int[] span = span(target, selector);
        return span == null ? null : target.substring(0, span[0]) + URLEncoder.encode(WireText.readable(value), StandardCharsets.UTF_8).replace("+", "%20") + target.substring(span[1]);
    }

    /** Ids change from one capture to the next, words do not. */
    private static boolean same(String now, String then) {
        return now == null || then == null ? now == then : now.replace("*", "%2A").equals(then) || changes(now) && changes(then);
    }
    private static boolean changes(String part) { return part.contains("{{") || part.chars().anyMatch(Character::isDigit); }

    private static String decode(String part) {
        try { return URLDecoder.decode(part.replace("+", "%2B"), StandardCharsets.UTF_8); } catch (IllegalArgumentException odd) { return part; }
    }
}
