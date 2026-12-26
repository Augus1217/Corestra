package dev.nquangit.corestra.scenario;

import java.util.List;

/** Results as Markdown, to paste into a report or keep after Burp is closed: results themselves live in memory only. */
public final class ScenarioReport {
    /** Longer messages are cut in the report, which says so. */
    static final int MAX_TEXT = 20_000;
    private ScenarioReport() { }

    /** The whole run: outcome, what makes it doubtful, every case in one table, then the evidence of all but the OK ones. */
    public static String run(String scenario, String about, ScenarioRunner.Summary summary, List<ScenarioResult> rows) {
        StringBuilder out = new StringBuilder("# ").append(line(scenario)).append("\n\n");
        if (!about.isBlank()) out.append(line(about)).append("\n\n");
        out.append(switch (summary.end()) {
            case DONE -> "Finished"; case STOPPED -> "Stopped before the end"; case REQUEST_LIMIT -> "Stopped at the request limit, before the end"; case FAILED -> "Not finished";
        }).append(": ").append(summary.cases()).append(" cases, ").append(summary.requests()).append(" requests.");
        if (summary.end() == ScenarioRunner.End.FAILED) out.append(' ').append(line(summary.note()));
        out.append("\n\n");
        for (String warning : summary.warnings()) out.append("> **Warning:** ").append(line(warning)).append("\n\n");
        out.append("| # | Case | Result | What happened |\n|---|---|---|---|\n");
        for (ScenarioResult row : rows) out.append("| ").append(row.number()).append(" | ").append(cell(row.label())).append(" | ").append(row.verdict().words)
                .append(" | ").append(cell(String.join("; ", row.reasons()))).append(" |\n");
        rows.stream().filter(row -> row.verdict() != ScenarioResult.Verdict.OK).sorted(java.util.Comparator.comparing(ScenarioResult::verdict)) // broken rules first
                .forEach(row -> out.append('\n').append(result(row)));
        return out.toString();
    }

    /** One case with its values and every request and response of it. */
    public static String result(ScenarioResult row) {
        StringBuilder out = new StringBuilder("## #").append(row.number()).append(' ').append(line(row.label())).append(": ").append(row.verdict().words).append("\n\n");
        row.reasons().forEach(reason -> out.append("- ").append(line(reason)).append('\n'));
        if (!row.values().isEmpty()) {
            out.append("\n| Value | Before | After |\n|---|---|---|\n");
            row.values().forEach(value -> out.append("| ").append(cell(value.label())).append(" | ").append(cell(value.before())).append(" | ").append(cell(value.after())).append(" |\n"));
        }
        int number = 0;
        for (ScenarioResult.Sent sent : row.sent()) {
            out.append("\n### ").append(++number).append(". ").append(line(sent.step())).append(", as ").append(sent.who()).append(": ").append(sent.status() > 0 ? sent.status() : "no answer").append("\n\n");
            if (!sent.origin().isBlank()) out.append(sent.origin()).append("\n\n");
            if (!sent.problem().isBlank()) out.append(line(sent.problem())).append("\n\n");
            if (sent.dropped()) { out.append("The text of this request was not kept, to save memory.\n"); continue; }
            if (!sent.request().isBlank()) out.append(fenced(sent.request()));
            if (!sent.response().isBlank()) out.append('\n').append(fenced(sent.response()));
        }
        return out.toString();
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
        row.sent().stream().limit(60).forEach(sent -> out.append("<li>").append(html(sent.step())).append(", as ").append(sent.who()).append(": ").append(sent.status() > 0 ? sent.status() : "no answer").append("</li>"));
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
