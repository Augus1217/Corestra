package dev.nquangit.corestra.scenario;

import java.util.List;

/** Results as Markdown, to paste into a report or keep after Burp is closed: results themselves live in memory only. */
public final class ScenarioReport {
    /** Longer messages are cut in the report, which says so. */
    static final int MAX_TEXT = 20_000;
    private ScenarioReport() { }

    private static final java.time.format.DateTimeFormatter TIME = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS xxx", java.util.Locale.ROOT);
    /** With the offset from UTC: a server's log is often in another time zone. */
    public static String time(long at) { return TIME.format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault())); }

    /** The whole run: outcome, what makes it doubtful, every case in one table, then the evidence of all but the OK ones; allowed findings come last. */
    public static String run(String scenario, String about, ScenarioRunner.Summary summary, List<ScenarioResult> rows) {
        StringBuilder out = new StringBuilder("# ").append(line(scenario)).append("\n\n");
        if (!about.isBlank()) out.append(line(about)).append("\n\n");
        out.append(switch (summary.end()) {
            case DONE -> "Finished" + (summary.note().isBlank() ? "" : " (" + line(summary.note()) + ")"); case STOPPED -> "Stopped before the end"; case REQUEST_LIMIT -> "Stopped before the end (" + line(summary.note()) + ")"; case FAILED -> "Not finished";
        }).append(": ").append(summary.cases()).append(summary.cases() == 1 ? " case, " : " cases, ").append(summary.requests()).append(summary.requests() == 1 ? " request." : " requests.");
        if (summary.end() == ScenarioRunner.End.FAILED) out.append(' ').append(line(summary.note()));
        out.append("\n\n");
        for (String warning : summary.warnings()) out.append("> **Warning:** ").append(line(warning)).append("\n\n");
        long allowed = rows.stream().filter(Allowed::is).count();
        if (allowed > 0) out.append(allowed).append(allowed == 1 ? " finding is" : " findings are").append(" allowed by the tester, and marked so below.\n\n");
        List<ScenarioResult> observed = rows.stream().filter(row -> row.verdict() == ScenarioResult.Verdict.OBSERVED).toList();
        if (!observed.isEmpty()) out.append("No rule says what must hold in the cases marked Observed: they show what happened, not whether it is right.\n\n");
        out.append("| # | Case | Result | What happened |\n|---|---|---|---|\n");
        for (ScenarioResult row : rows) out.append("| ").append(row.number()).append(" | ").append(cell(row.label())).append(" | ").append(words(row))
                .append(" | ").append(cell(String.join("; ", row.reasons()))).append(" |\n");
        java.util.Set<ScenarioResult> left = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()); left.addAll(observed.stream().skip(OBSERVED).toList());
        rows.stream().filter(row -> (row.verdict() != ScenarioResult.Verdict.OK || Allowed.is(row)) && !left.contains(row)).sorted(java.util.Comparator.comparing(ScenarioResult::verdict)) // broken rules first
                .forEach(row -> out.append('\n').append(result(row)));
        if (!left.isEmpty()) out.append("\nThe requests of ").append(left.size()).append(left.size() == 1 ? " more observed case are" : " more observed cases are").append(" not in this report.\n");
        return out.toString();
    }

    /** So many observed cases are reported with their requests: a list may have thousands. */
    private static final int OBSERVED = 50;

    /** "OK · allowed" for a finding the user accepts, so that it never reads as a case that found nothing. */
    public static String words(ScenarioResult row) { return row.verdict().words + (Allowed.is(row) ? " · allowed" : ""); }

    /** One case with its values and every request and response of it. */
    public static String result(ScenarioResult row) {
        StringBuilder out = new StringBuilder("## #").append(row.number()).append(' ').append(line(row.label())).append(": ").append(words(row)).append("\n\n");
        row.reasons().forEach(reason -> out.append("- ").append(line(reason)).append('\n'));
        if (!row.values().isEmpty()) {
            out.append("\n| Value | Before | After |\n|---|---|---|\n");
            row.values().forEach(value -> out.append("| ").append(cell(value.label())).append(" | ").append(cell(value.before())).append(" | ").append(cell(value.after())).append(" |\n"));
        }
        out.append(repeat(row));
        int number = 0;
        for (ScenarioResult.Sent sent : row.sent()) {
            out.append("\n### ").append(++number).append(". ").append(line(sent.step())).append(", as ").append(line(sent.whom())).append(": ").append(sent.status() > 0 ? sent.status() : "no answer").append("\n\n");
            String when = sent.at() > 0 ? time(sent.at()) + ", " + sent.millis() + " ms" : "";
            if (!sent.origin().isBlank() || !when.isEmpty()) out.append(sent.origin()).append(sent.origin().isBlank() || when.isEmpty() ? "" : " · ").append(when).append("\n\n");
            if (!sent.problem().isBlank()) out.append(line(sent.problem())).append("\n\n");
            if (sent.dropped()) { out.append("The text of this request was not kept, to save memory.\n"); continue; }
            if (!sent.request().isBlank()) out.append(fenced(sent.request()));
            if (!sent.response().isBlank()) out.append('\n').append(fenced(sent.response()));
        }
        return out.toString();
    }

    /** Three lines somebody without Corestra can follow. */
    private static String repeat(ScenarioResult row) {
        List<String> who = row.sent().stream().map(sent -> line(sent.whom())).distinct().sorted().toList();
        if (who.isEmpty()) return "";
        long together = row.sent().stream().filter(sent -> sent.step().contains(" · at once ")).count();
        return "\n**How to repeat**\n\n1. Sign in as " + String.join(" and as ", who) + (row.values().isEmpty() ? "." : ", and note " + line(String.join("; ", row.values().stream().map(ScenarioResult.Value::label).distinct().toList())) + ".")
                + "\n2. Send the " + (row.sent().size() == 1 ? "request" : row.sent().size() + " requests") + " below in this order" + (together > 1 ? "; the " + together + " marked “at once” leave at the same moment" : "") + ". Take ids and tokens from the answers before, not from this text."
                + "\n3. " + (row.values().isEmpty() ? "Compare the answers" : "Read the values again and compare them") + " with the result above.\n";
    }

    /** Detail of a Burp issue made from one case, in the small HTML Burp shows. */
    public static String issueDetail(String scenario, String about, ScenarioResult row) {
        StringBuilder out = new StringBuilder("<p><b>Scenario:</b> ").append(html(scenario)).append("<br>");
        if (!about.isBlank()) out.append(html(about)).append("<br>");
        out.append("<b>Case:</b> #").append(row.number()).append(' ').append(html(row.label())).append("<br><b>Result:</b> ").append(row.verdict().words).append("</p><ul>");
        row.reasons().forEach(reason -> out.append("<li>").append(html(reason)).append("</li>"));
        out.append("</ul>");
        if (!row.values().isEmpty()) {
            out.append("<p><b>Values before and after:</b></p><ul>");
            row.values().forEach(value -> out.append("<li>").append(html(value.label())).append(": ").append(html(value.before())).append(" &rarr; ").append(html(value.after())).append("</li>"));
            out.append("</ul>");
        }
        out.append("<p><b>Requests of this case, in order:</b></p><ol>");
        row.sent().stream().limit(60).forEach(sent -> out.append("<li>").append(html(sent.step())).append(", as ").append(html(sent.whom())).append(": ").append(sent.status() > 0 ? sent.status() : "no answer").append(sent.at() > 0 ? ", " + time(sent.at()) : "").append("</li>"));
        if (row.sent().size() > 60) out.append("<li>… and ").append(row.sent().size() - 60).append(" more</li>");
        return out.append("</ol><p>Created by hand from Corestra Scenarios; Corestra never raises issues on its own.</p>").toString();
    }

    private static String html(String text) { return line(text).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }

    /** A code block whose fence is longer than any run of backticks in the text, so a response cannot end it. */
    private static String fenced(String text) {
        String shown = text.length() <= MAX_TEXT ? text : text.substring(0, MAX_TEXT) + "\n… cut, " + text.length() + " characters in all";
        String fence = "```";
        while (shown.contains(fence)) fence += "`";
        return fence + "http\n" + shown.replace("\r\n", "\n").stripTrailing() + "\n" + fence + "\n";
    }
    private static String line(String text) { return text.replaceAll("\\s+", " ").strip(); }
    private static String cell(String text) { return line(text).replace("\\", "\\\\").replace("|", "\\|"); }
}
