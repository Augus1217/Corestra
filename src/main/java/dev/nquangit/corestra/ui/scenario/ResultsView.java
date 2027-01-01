package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.core.BurpSuiteEdition;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.scanner.audit.issues.AuditIssue;
import burp.api.montoya.scanner.audit.issues.AuditIssueConfidence;
import burp.api.montoya.scanner.audit.issues.AuditIssueSeverity;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.execution.OrganizerLog;
import dev.nquangit.corestra.scenario.Allowed;
import dev.nquangit.corestra.scenario.LiveList;
import dev.nquangit.corestra.scenario.ScenarioReport;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRun;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.scenario.TriedValues;
import dev.nquangit.corestra.ui.access.AccessTables;
import dev.nquangit.corestra.ui.component.BurpIssueForm;
import dev.nquangit.corestra.ui.component.ChipField;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.FilterField;
import dev.nquangit.corestra.ui.component.InlineMessage;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.RowSorter;
import javax.swing.SortOrder;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableColumn;
import javax.swing.table.TableModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Live scenario results list and the selected case's evidence. */
final class ResultsView extends JPanel {
    private static final String EMPTY = "empty";
    private static final String RESULTS = "results";

    private final CardLayout cards = new CardLayout();
    private final JPanel card = new JPanel(cards);
    private final List<ScenarioResult> all = new ArrayList<>();
    /** Number of a case → where it is in {@link #all}. */
    private final Map<Integer, Integer> places = new HashMap<>();
    private final ResultModel model = new ResultModel();
    final JTable table = EmptyHint.table(model, () -> this.summary == null && this.all.isEmpty() ? "Running. Each case appears here once it is judged." : "No matching results.");
    final RowActions actions = RowActions.on(table);
    private enum Show { ALL, FINDINGS, CHANGED, ALLOWED }
    private final SegmentedControl<Show> filter = new SegmentedControl<Show>()
            .addSegment(Show.ALL, "All", "Every case")
            .addSegment(Show.FINDINGS, "Findings", "Every case that is not OK, and not only observed")
            .addSegment(Show.CHANGED, "Changed", "Cases whose result is not the one they had before this run, or not what you allowed")
            .addSegment(Show.ALLOWED, "Allowed", "Cases that are OK because you allow what they found");
    /** From {@link FilterField#FROM} rows on, like the answers below it. */
    final FilterField find = new FilterField("Filter cases", card, text -> refreshRows(false));
    private final JPanel answerRow = new JPanel(new BorderLayout(6, 0));
    private Map<String, Integer> answers = Map.of();
    /** One chip per answer; a new one when another answer comes up. */
    ChipField answerChips = ChipField.toggle(List.of());
    private final CardLayout rowCards = new CardLayout();
    private final JPanel rowArea = new JPanel(rowCards);
    private final JLabel filteredOut = new JLabel();
    /** What the run read from functions. */
    final JPanel lists = new JPanel();
    private final JLabel chosen = new JLabel();
    private final JLabel when = new JLabel();
    private String ran = "";
    private Map<String, ScenarioResult.Verdict> before = Map.of();
    private final JLabel detailTitle = new JLabel("Result");
    private final StatusPill detailPill = new StatusPill("", UiPalette.Tone.MUTED);
    private final WrappedText reasons = new WrappedText("", 380);
    private final ValuesModel valuesModel = new ValuesModel();
    private final JTable values = new JTable(valuesModel);
    final SentView sent;
    /** The case shown, and every case chosen in the table. */
    private Integer selectedNumber;
    private Set<Integer> selectedNumbers = Set.of();
    private boolean userPicked;
    private boolean refreshing;
    private ScenarioRunner.Summary summary;
    private String scenarioName = "Scenario";
    private String scenarioAbout = "";

    /** Below this width the evidence goes under the table. */
    private static final int STACK_BELOW = 900;

    private final WrappedText warnings = new WrappedText("", 700);
    private final JLabel plannedTitle = new JLabel();
    private final DefaultListModel<String> planned = new DefaultListModel<>();
    private final MontoyaApi api;
    private final javax.swing.JButton save = StyledButton.ghost("Save report…");

    /** The test these results belong to. Rows are passed as the run gave them. */
    interface Host {
        /** With what the user says about single cases. */
        ScenarioSetup setup();
        /** Runs the cases with these labels once more. */
        void again(List<String> labels);
        void mustRefuse(List<ScenarioResult> rows, boolean on);
        /** Asks why, then takes what these cases found as right. */
        void allow(List<ScenarioResult> rows);
        void noLongerAllowed(List<ScenarioResult> rows);
        /** Writes the rows on screen to a file. */
        void saveReport();
        void openInManual(ScenarioResult row);
        /** Makes a test like this one on nothing but the values of these cases. */
        void newTest(List<ScenarioResult> rows);
        /** Writes a table to a file. */
        void saveCsv(String csv, int rows);
        /** Whether the test would read this list ({@link LiveList#text()}) again. */
        boolean reads(String list);
        /** Puts the values a list gave into the test, in place of the list. */
        void keep(String list, List<String> values);
    }
    private final Host host;

    ResultsView(MontoyaApi api, Host host) {
        super(new BorderLayout());
        this.host = host;
        this.api = api;
        save.setToolTipText("Every case, and the requests of all but the OK ones, as a Markdown file. The Burp project keeps the last run of each scenario, with requests for findings only.");
        save.addActionListener(event -> host.saveReport());
        sent = new SentView(api, () -> selected() == null ? scenarioName : selected().label());
        sent.compareWith(one -> dev.nquangit.corestra.scenario.NormalRun.of(detail, one, all));
        card.add(empty(), EMPTY);
        card.add(results(), RESULTS);
        add(card, BorderLayout.CENTER);
        cards.show(card, EMPTY);
    }

    /** As the run gave them. */
    List<ScenarioResult> rows() { return List.copyOf(all); }

    /** As the user judges them: what is allowed is OK. */
    List<ScenarioResult> judged() {
        List<Allowed> now = host.setup().allowed();
        if (judgedRows == null || judgedBy != now) { judgedRows = now.isEmpty() ? rows() : all.stream().map(this::judged).toList(); judgedBy = now; }
        return judgedRows;
    }
    /** Asked for several times after every block of rows; null = the rows changed. */
    private List<ScenarioResult> judgedRows;
    private List<Allowed> judgedBy;
    private ScenarioResult judged(ScenarioResult row) { return Allowed.judged(row, allowedFor(row)); }

    private List<Allowed> indexed = List.of();
    private Map<String, List<Allowed>> allowedByKey = Map.of();
    /** What the user allowed for this case: thousands of rows ask on every change. */
    private List<Allowed> allowedFor(ScenarioResult row) {
        List<Allowed> now = host.setup().allowed();
        if (now.isEmpty()) return now;
        if (now != indexed) { indexed = now; allowedByKey = Allowed.byKey(now); }
        return allowedByKey.getOrDefault(Allowed.key(row), List.of());
    }

    /** What the user says about single cases has changed. */
    void judgeAgain() {
        showAllowed();
        refreshRows(false);
        showDetail();
    }

    /** The number of allowed findings stays in sight whatever the filter shows. */
    private void showAllowed() {
        long allowed = judged().stream().filter(Allowed::is).count();
        when.setText(ran + (allowed == 0 ? "" : (ran.isEmpty() ? "" : " · ") + allowed + " allowed"));
        filter.setSegmentEnabled(Show.ALLOWED, allowed > 0);
        long changed = summary == null ? 0 : changed();
        filter.setSegmentEnabled(Show.CHANGED, changed > 0);
        filter.setSegmentLabel(Show.ALL, counted("All", all.size()));
        filter.setSegmentLabel(Show.FINDINGS, all.isEmpty() ? "Findings" : String.format(Locale.ENGLISH, "Findings %,d", judged().stream().filter(ResultsView::unsettled).count()));
        filter.setSegmentLabel(Show.CHANGED, counted("Changed", changed));
        filter.setSegmentLabel(Show.ALLOWED, counted("Allowed", allowed));
        if (allowed == 0 && filter.getSelected() == Show.ALLOWED) filter.setSelected(Show.ALL);
    }

    private static String counted(String name, long rows) { return rows == 0 ? name : String.format(Locale.ENGLISH, "%s %,d", name, rows); }
    /** A finding, or a case without a verdict; what was only observed is neither. */
    private static boolean unsettled(ScenarioResult row) { return row.verdict() != ScenarioResult.Verdict.OK && row.verdict() != ScenarioResult.Verdict.OBSERVED; }

    /** @param before what was known of each case before this run, by label */
    void begin(String scenarioName, String about, Map<String, ScenarioResult.Verdict> before) {
        clear();
        this.before = before;
        this.scenarioName = scenarioName;
        scenarioAbout = about;
        cards.show(card, RESULTS);
    }

    void clear() {
        setRows(List.of());
        model.order = null;
        clearFilters();
        showLists(Map.of(), null);
        selectedNumber = null;
        selectedNumbers = Set.of();
        userPicked = false;
        summary = null;
        before = Map.of();
        ran = "";
        showAllowed();
        save.setEnabled(false);
        warn(List.of());
        refreshRows(false);
        showDetail();
        cards.show(card, EMPTY);
    }

    void add(List<ScenarioResult> rows) {
        if (rows.isEmpty()) return;
        boolean again = false; // a case that was judged once more replaces its row
        for (ScenarioResult row : rows) {
            Integer at = places.get(row.number());
            if (at == null) { places.put(row.number(), all.size()); all.add(row); } else { all.set(at, row); again |= Objects.equals(selectedNumber, row.number()); }
            model.learn(row);
        }
        judgedRows = null;
        Integer previous = selectedNumber;
        selectedNumber = ResultOrder.selection(judged(), selectedNumber, userPicked);
        if (!Objects.equals(previous, selectedNumber)) selectedNumbers = Set.of();
        showAllowed();
        refreshRows(false);
        if (again || !Objects.equals(previous, selectedNumber)) showDetail();
    }

    ScenarioRunner.Summary summary() { return summary; }

    /** The rows of a run that ended early, with those of the run before it for the cases it did not reach. */
    void replaceRows(List<ScenarioResult> rows) {
        setRows(rows);
        showAllowed();
        refreshRows(false);
        showDetail();
    }
    private void setRows(List<ScenarioResult> rows) {
        all.clear(); places.clear(); model.names.clear(); model.more = model.answered = false; judgedRows = null;
        for (ScenarioResult row : rows) { places.put(row.number(), all.size()); all.add(row); model.learn(row); }
    }

    /** Shows the rows of an earlier run again. */
    void restore(String scenarioName, String about, ScenarioRun run) {
        begin(scenarioName, about, run.before());
        add(run.rows());
        finish(run.summary(), run.at());
        showLists(run.lists(), run.listsBefore());
    }

    private Map<String, List<String>> read = Map.of();
    private ScenarioRun.Lists readBefore;
    /** The lists the test still reads. */
    private List<String> keepable;
    /** One line per list this run read from a function, with what changed since the run before; {@code before} may be null. */
    void showLists(Map<String, List<String>> read, ScenarioRun.Lists before) {
        this.read = read; readBefore = before; keepable = null;
        refreshLists();
    }

    /** Also when the test changed: what it reads no more cannot be put in its place. */
    void refreshLists() {
        List<String> now = read.keySet().stream().filter(text -> !read.get(text).isEmpty() && host.reads(text)).toList();
        if (now.equals(keepable)) return; // a button keeps the focus
        keepable = now;
        lists.removeAll();
        read.forEach((text, values) -> {
            StyledButton show = StyledButton.neutral("Show list"), keep = StyledButton.neutral("Keep these values");
            show.addActionListener(event -> chooseValue(show, text, values));
            keep.addActionListener(event -> host.keep(text, values));
            keep.setToolTipText("Writes these " + values.size() + " values into the test, which then does not read the list again");
            JPanel line = new JPanel(new BorderLayout());
            line.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
            line.add(now.contains(text) ? new InlineMessage(UiPalette.Tone.MUTED, listLine(text, values, readBefore), show, keep) : new InlineMessage(UiPalette.Tone.MUTED, listLine(text, values, readBefore), show));
            lists.add(line);
        });
        lists.setVisible(!read.isEmpty());
        lists.revalidate(); lists.repaint();
    }

    /** "list_orders.ids: 14 values · 3 new · 1 gone since 30 Dec". */
    static String listLine(String text, List<String> values, ScenarioRun.Lists before) {
        LiveList list = LiveList.of(text);
        List<String> was = before == null ? null : before.lists().get(text);
        String line = (list == null ? text : list.shown() + (list.as() == dev.nquangit.corestra.scenario.Scenario.Who.ME ? "" : " as " + list.as().name())) + ": "
                + (list != null && list.limit() > 0 && values.size() >= list.limit() ? "the first " : "") + String.format(Locale.ENGLISH, "%,d", values.size()) + (values.size() == 1 ? " value" : " values");
        if (was == null) return line;
        int fresh = without(values, was).size(), gone = without(was, values).size();
        return line + (fresh + gone == 0 ? " · nothing new or gone" : (fresh == 0 ? "" : String.format(Locale.ENGLISH, " · %,d new", fresh)) + (gone == 0 ? "" : String.format(Locale.ENGLISH, " · %,d gone", gone))) + " since " + TestsPage.when(before.at());
    }
    private static List<String> without(List<String> values, List<String> others) { Set<String> left = new LinkedHashSet<>(values); left.removeAll(new java.util.HashSet<>(others)); return List.copyOf(left); }

    private void chooseValue(Component anchor, String text, List<String> values) {
        List<String> was = readBefore == null || readBefore.lists().get(text) == null ? null : readBefore.lists().get(text);
        Set<String> fresh = was == null ? Set.of() : Set.copyOf(without(values, was));
        List<ChooserPopup.Option> options = new ArrayList<>();
        for (String value : values) options.add(new ChooserPopup.Option(oneLine(value), fresh.contains(value) ? "new" : "", false, false, () -> showCaseOf(value)));
        if (was != null) for (String value : without(was, values)) options.add(new ChooserPopup.Option(oneLine(value), "gone since " + TestsPage.when(readBefore.at()), false, false, null));
        ChooserPopup.show(anchor, LiveList.of(text) == null ? text : LiveList.of(text).shown(), "Choose a value to see its case", options);
    }
    private void showCaseOf(String value) {
        all.stream().filter(row -> row.tried().containsValue(value)).findFirst().ifPresentOrElse(row -> selectResult(row.number()), () -> Toast.info(table, "No case tried “" + ChooserPopup.clip(oneLine(value), 60) + "” in this run"));
    }

    Map<String, ScenarioResult.Verdict> before() { return before; }

    /** Cases whose result is not the one known before this run. */
    long changed() { return all.stream().filter(this::isChanged).count(); }
    private boolean isChanged(ScenarioResult row) { return was(row) != null || Allowed.differs(row, allowedFor(row)); }

    /** The earlier verdict of the case when it was another one, else null; a row this run did not reach has nothing to compare. */
    private ScenarioResult.Verdict was(ScenarioResult row) {
        if (ScenarioRun.earlier(row)) return null;
        ScenarioResult.Verdict earlier = before.get(label(row));
        return earlier == row.verdict() ? null : earlier;
    }

    void finish(ScenarioRunner.Summary summary, long at) {
        this.summary = summary;
        ran = "Run " + java.time.format.DateTimeFormatter.ofPattern(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).getYear() == java.time.Year.now().getValue() ? "d MMM, HH:mm" : "d MMM yyyy, HH:mm", Locale.ENGLISH).format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()));
        showAllowed();
        save.setEnabled(!all.isEmpty());
        List<String> lines = new ArrayList<>(summary.warnings());
        if (summary.end() == ScenarioRunner.End.DONE && !summary.note().isBlank()) lines.addFirst(summary.note());
        if (summary.end() == ScenarioRunner.End.FAILED) lines.addFirst((summary.note().startsWith("Nothing was tested") ? "" : "Not finished: ") + summary.note());
        if (summary.end() == ScenarioRunner.End.REQUEST_LIMIT) lines.addFirst("Not finished: " + (summary.note().isBlank() ? "Request limit reached" : summary.note()) + ". This run tested " + summary.cases() + (summary.cases() == 1 ? " case" : " cases") + "; raise the limit to run the others.");
        warn(lines);
        refreshRows(false);
    }

    void selectResult(int number) {
        selectedNumber = number;
        selectedNumbers = Set.of();
        userPicked = true;
        clearFilters();
        refreshRows(true);
        showDetail();
    }

    private void clearFilters() {
        if (!find.getText().isEmpty()) find.setText("");
        if (!answerChips.getValues().isEmpty()) answerChips.setValues(List.of());
        filter.setSelected(Show.ALL);
    }

    /** Reloads the rows and keeps the selection; the detail (and the request being read) is left alone. */
    private void refreshRows(boolean scroll) {
        if (refreshing) return;
        refreshing = true;
        try {
            int y = table.getVisibleRect().y, first = table.rowAtPoint(new java.awt.Point(0, y));
            ScenarioResult top = y > 0 ? model.row(first) : null;
            int above = top == null ? 0 : y - table.getCellRect(first, 0, true).y;
            model.refresh();
            selectNumber(selectedNumber, scroll);
            if (!scroll && top != null) model.find(top.number()).ifPresent(row -> scrollTo(row, above)); // rows that came in above it do not move what is read
            boolean many = all.size() >= FilterField.FROM;
            find.setVisible(many);
            find.setCount(model.getRowCount(), all.size());
            filteredOut.setText(String.format(Locale.ENGLISH, "%,d hidden by the filter", all.size()));
            rowCards.show(rowArea, model.getRowCount() == 0 && !all.isEmpty() ? "filteredOut" : "rows");
            showAnswers(many);
        } finally {
            refreshing = false;
        }
    }
    private void scrollTo(int row, int above) {
        if (table.getParent() instanceof javax.swing.JViewport view) { table.setSize(table.getWidth(), table.getPreferredSize().height); view.setViewPosition(new java.awt.Point(view.getViewPosition().x, table.getCellRect(row, 0, true).y + above)); }
    }

    /** The answers of the rows the segment shows. */
    private void showAnswers(boolean many) {
        boolean shown = many && (answers.size() > 1 || !answerChips.getValues().isEmpty());
        answerRow.setVisible(shown);
        if (!shown) return;
        if (!answerNames.equals(List.copyOf(answers.keySet()))) {
            answerNames = List.copyOf(answers.keySet());
            List<String> on = answerChips.getValues();
            answerRow.remove(answerChips);
            answerChips = ChipField.toggle(answerNames);
            answerChips.setValues(on);
            answerChips.addChangeListener(ignored -> refreshRows(false));
            answerRow.add(answerChips, BorderLayout.CENTER);
        }
        answerChips.labels(answer -> answer + " · " + String.format(Locale.ENGLISH, "%,d", answers.getOrDefault(answer, 0)));
    }
    private List<String> answerNames = List.of();

    /** What Test is about to run, shown until there are results; {@code total} may be more than the names. */
    void plan(List<String> names, long total) {
        planned.clear();
        planned.addAll(names);
        if (total > names.size()) planned.addElement("… and " + (total - names.size()) + " more");
        plannedTitle.setText(names.isEmpty() ? "Not run yet. The cases appear here once the scenario is ready." : "Not run yet. Test will run "
                + (total == 1 ? "this case:" : "these " + total + " cases, one after another:"));
    }

    private void warn(List<String> lines) {
        warnings.setText(String.join("\n", lines));
        warnings.setForeground(UiPalette.Tone.WARN.foreground());
        warnings.setVisible(!lines.isEmpty());
        revalidate();
    }

    private JComponent empty() {
        JPanel empty = new JPanel(new BorderLayout());
        plannedTitle.setBorder(BorderFactory.createEmptyBorder(8, 8, 6, 8));
        plan(List.of(), 0);
        JList<String> list = new JList<>(planned);
        list.setBorder(BorderFactory.createEmptyBorder(0, 8, 0, 8));
        list.setPrototypeCellValue("Repeat 2 Apply coupon"); // thousands of rows need no measuring
        JScrollPane scroll = new JScrollPane(list);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        empty.add(plannedTitle, BorderLayout.NORTH);
        empty.add(scroll, BorderLayout.CENTER);
        return empty;
    }

    void runAgain() {
        if (!selection().isEmpty()) host.again(selection().stream().map(ResultsView::label).distinct().toList());
    }

    /** Most requests put into one Burp issue, the deciding ones first; the detail lists all of them. */
    private static final int ISSUE_REQUESTS = 40;

    /** Asks for name, severity and confidence, then adds one issue to Burp's site map. Never automatic. */
    private void createIssue() {
        ScenarioResult row = selected();
        if (row == null || api == null) return;
        if (api.burpSuite().version().edition() == BurpSuiteEdition.COMMUNITY_EDITION) {
            Toast.info(table, "Burp Community has no issue list; use “Copy as report (Markdown)” instead");
            return;
        }
        List<ScenarioResult.Sent> kept = issueRequests(row);
        if (kept.isEmpty()) { Toast.warn(table, "The requests of this case were not kept, so there is nothing to attach; run the case again"); return; }
        boolean proven = row.verdict() == ScenarioResult.Verdict.PROVEN;
        BurpIssueForm asked = BurpIssueForm.ask(table, new BurpIssueForm("Business logic: " + scenarioName + (all.size() == 1 ? "" : " (" + label(row) + ")"),
                AuditIssueSeverity.MEDIUM, proven ? AuditIssueConfidence.FIRM : AuditIssueConfidence.TENTATIVE)).orElse(null);
        if (asked == null) return;
        String detail = ScenarioReport.issueDetail(scenarioName, scenarioAbout, row), scenario = scenarioName;
        new javax.swing.SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() {
                List<HttpRequestResponse> messages = new ArrayList<>();
                for (ScenarioResult.Sent one : kept) messages.add(HttpRequestResponse.httpRequestResponse(
                        HttpRequest.httpRequest(HttpService.httpService(one.origin()), one.request()),
                        one.response().isBlank() ? null : HttpResponse.httpResponse(one.response())));
                api.siteMap().add(AuditIssue.auditIssue(asked.name(), detail, "", messages.getFirst().request().url(),
                        asked.severity(), asked.confidence(), null, null, asked.severity(), messages));
                return null;
            }
            @Override protected void done() {
                try {
                    get();
                    Toast.success(table, "Burp issue created (Target > Site map)" + (kept.size() < row.sent().size() ? " with " + kept.size() + " of " + row.sent().size() + " requests" : ""));
                    CorestraLog.info(CorestraLog.Area.SCENARIOS, scenario, "Created Burp issue \"" + asked.name() + "\"", "");
                } catch (Exception failed) {
                    String why = String.valueOf(failed.getCause() == null ? failed.getMessage() : failed.getCause().getMessage());
                    Toast.error(table, "Burp did not accept the issue: " + why);
                    CorestraLog.report(CorestraLog.Area.SCENARIOS, scenario, "Burp did not accept the issue: " + why);
                }
            }
        }.execute();
    }

    /** What an issue shows: from the deciding request on, then the ones before it. */
    static List<ScenarioResult.Sent> issueRequests(ScenarioResult row) {
        int focus = Math.clamp(row.focus(), 0, row.sent().size());
        return java.util.stream.Stream.concat(row.sent().stream().skip(focus), row.sent().stream().limit(focus))
                .filter(one -> !one.request().isBlank() && !one.origin().isBlank()).limit(ISSUE_REQUESTS).toList();
    }

    /** Copies the requests of the selected cases that were answered and kept; off this thread, Burp stores each one. */
    private void addToOrganizer() {
        List<ScenarioResult> rows = selection().stream().map(this::judged).toList();
        record Copy(ScenarioResult row, ScenarioResult.Sent one) { }
        List<Copy> kept = rows.stream().flatMap(row -> row.sent().stream().filter(one -> !one.request().isBlank() && !one.response().isBlank() && !one.origin().isBlank()).map(one -> new Copy(row, one))).toList();
        if (kept.isEmpty()) { Toast.warn(table, (rows.size() == 1 ? "This case has" : "These cases have") + " no answered request to add"); return; }
        int sentInAll = rows.stream().mapToInt(row -> row.sent().size()).sum();
        new javax.swing.SwingWorker<Integer, Void>() {
            @Override protected Integer doInBackground() {
                int copied = 0;
                for (Copy each : kept) if (OrganizerLog.copy(HttpRequest.httpRequest(HttpService.httpService(each.one.origin()), each.one.request()), HttpResponse.httpResponse(each.one.response()),
                        "[Corestra Scenarios] " + scenarioName + " · #" + each.row.number() + " " + each.row.label() + " · " + ScenarioReport.words(each.row) + "\n" + each.one.step() + " as " + each.one.whom()
                                + (each.row.reasons().isEmpty() ? "" : "\n" + String.join("\n", each.row.reasons())))) copied++;
                return copied;
            }
            @Override protected void done() {
                try {
                    int copied = get(), left = sentInAll - copied;
                    if (copied == 0) Toast.warn(table, "Burp Organizer is not available");
                    else Toast.success(table, "Added " + copied + " of " + sentInAll + (sentInAll == 1 ? " request" : " requests") + (rows.size() == 1 ? "" : " of " + rows.size() + " cases") + " to Organizer (Inbox)" + (left > 0 ? "; the others had no answer or were not kept" : ""));
                } catch (Exception failed) {
                    String why = String.valueOf(failed.getCause() == null ? failed.getMessage() : failed.getCause().getMessage());
                    Toast.error(table, "Could not add to Organizer: " + why);
                    CorestraLog.report(CorestraLog.Area.SCENARIOS, scenarioName, "Could not add to Organizer: " + why);
                }
            }
        }.execute();
    }

    private static String label(ScenarioResult row) { return ScenarioRun.label(row); }

    private JComponent results() {
        filter.setSelected(Show.ALL);
        filter.setSegmentEnabled(Show.CHANGED, false);
        filter.setSegmentEnabled(Show.ALLOWED, false);
        when.setForeground(UiPalette.muted());
        filter.addChangeListener(ignored -> {
            refreshRows(false);
        });
        JPanel filters = new JPanel(new WrapLayout());
        filters.add(filter);
        find.setToolTipText("Looks in values, answers and reasons");
        filters.add(find);
        chosen.setVisible(false);
        filters.add(chosen);
        filters.add(when);
        filters.add(save);
        table.setAutoCreateRowSorter(false);
        table.setRowSorter(new HeaderOrder());
        sizeTable();
        table.addPropertyChangeListener("font", event -> sizeTable());
        table.getSelectionModel().addListSelectionListener(event -> {
            if (event.getValueIsAdjusting() || refreshing) return;
            Integer previous = selectedNumber;
            ScenarioResult selected = selected();
            if (selected != null) {
                selectedNumber = selected.number();
                userPicked = true;
            }
            selectedNumbers = selection().stream().map(ScenarioResult::number).collect(java.util.stream.Collectors.toSet());
            countChosen();
            if (!Objects.equals(previous, selectedNumber) || selected == null) showDetail(); // more rows leave the request being read alone
        });
        actions.item("Run this case again", this::runAgain).group(MenuGroup.RUN).shownAs(() -> selection().size() == 1 ? "Run this case again" : "Run " + selection().size() + " selected cases again")
                .item("New test with these values…", () -> host.newTest(byNumber(tried()))).group(MenuGroup.RUN)
                .shownAs(() -> TriedValues.count(tried()) == 1 ? "New test with this value…" : String.format(Locale.ENGLISH, "New test with these %,d values…", TriedValues.count(tried()))).hiddenWhen(() -> tried().isEmpty())
                .item("This must be refused", () -> host.mustRefuse(changes(), !mustRefuse())).group(MenuGroup.EDIT)
                .shownAs(() -> mustRefuse() ? several(changes(), "This need", "These %d need") + " not be refused" : several(changes(), "This", "These %d") + " must be refused")
                .hiddenWhen(() -> changes().isEmpty())
                .item("Allowed here…", () -> host.allow(notAllowed())).group(MenuGroup.EDIT)
                .shownAs(() -> several(notAllowed(), "Allowed here…", "Allow %d findings here…")).hiddenWhen(() -> notAllowed().isEmpty())
                .blockedBy(() -> notAllowed().stream().allMatch(Allowed::possible) ? null : several(notAllowed().stream().filter(row -> !Allowed.possible(row)).toList(), "run this case again first", "run %d of them again first"))
                .item("No longer allowed", () -> host.noLongerAllowed(allowed())).group(MenuGroup.EDIT)
                .shownAs(() -> several(allowed(), "No longer allowed", "%d no longer allowed")).hiddenWhen(() -> allowed().isEmpty())
                .item("Open in Manual Testing…", () -> host.openInManual(raw(selected()))).group(MenuGroup.RUN).blockedBy(this::onlyOne).hiddenWhen(() -> selected() == null)
                .item("Send to Repeater", sent::sendToRepeater).group(MenuGroup.RUN).blockedBy(this::onlyOne)
                .item("Add to Organizer", this::addToOrganizer).group(MenuGroup.RUN)
                .item("Create Burp issue…", this::createIssue).group(MenuGroup.RUN).blockedBy(this::onlyOne).hiddenWhen(() -> selected() == null || !finding(judged(selected())))
                .copy("Copy summary", row -> summary(model.row(row)))
                .copyValue("Copy as report (Markdown)", row -> model.row(row) == null ? "" : ScenarioReport.result(model.row(row)))
                .item("Copy values", this::copyValues).group(MenuGroup.CLIPBOARD).shownAs(() -> tried().size() == 1 ? "Copy value" : "Copy values").hiddenWhen(() -> tried().isEmpty())
                .add("Save as CSV…", () -> host.saveCsv(csv(), model.getRowCount())).group(MenuGroup.CLIPBOARD)
                .shownAs(() -> model.getRowCount() == all.size() ? "Save as CSV…" : String.format(Locale.ENGLISH, "Save the %,d shown rows as CSV…", model.getRowCount())).hiddenWhen(() -> model.getRowCount() == 0)
                .install();
        JPanel left = new JPanel(new BorderLayout());
        JLabel answer = new JLabel("Answer");
        answer.setForeground(UiPalette.muted());
        answer.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        answerRow.add(answer, BorderLayout.WEST);
        answerRow.add(answerChips, BorderLayout.CENTER);
        answerRow.setVisible(false);
        JPanel bars = new JPanel(new BorderLayout());
        bars.add(filters, BorderLayout.NORTH);
        bars.add(answerRow, BorderLayout.SOUTH);
        left.add(bars, BorderLayout.NORTH);
        rowArea.add(new JScrollPane(table), "rows");
        javax.swing.JButton showAll = StyledButton.neutral("Show all");
        showAll.addActionListener(event -> { clearFilters(); refreshRows(false); });
        JPanel none = new JPanel(new WrapLayout(java.awt.FlowLayout.CENTER, 8, 12));
        none.add(filteredOut);
        none.add(showAll);
        rowArea.add(none, "filteredOut");
        left.add(rowArea, BorderLayout.CENTER);

        reasons.setEditable(false);
        reasons.setOpaque(false);
        triedText.setEditable(false);
        triedText.setOpaque(false);
        values.setFillsViewportHeight(false);
        values.setRowHeight(values.getFontMetrics(values.getFont()).getHeight() + 7);
        JPanel right = new JPanel(new BorderLayout());
        JPanel header = new JPanel(new BorderLayout(6, 0));
        detailTitle.setFont(detailTitle.getFont().deriveFont(Font.BOLD));
        header.add(detailTitle, BorderLayout.CENTER);
        header.add(detailPill, BorderLayout.EAST);
        header.setBorder(BorderFactory.createEmptyBorder(5, 7, 5, 7));
        right.add(header, BorderLayout.NORTH);

        // The requests take the free height; everything above keeps its own.
        JPanel evidencePage = new FitWidthPanel();
        evidencePage.setLayout(new BorderLayout());
        JPanel evidence = new JPanel();
        evidencePage.add(evidence, BorderLayout.NORTH);
        evidence.setLayout(new javax.swing.BoxLayout(evidence, javax.swing.BoxLayout.Y_AXIS));
        evidencePage.setBorder(BorderFactory.createEmptyBorder(5, 7, 5, 7));
        evidence.add(section("What happened"));
        evidence.add(reasons);
        wayText.setForeground(UiPalette.muted());
        evidence.add(wayTitle);
        evidence.add(wayText);
        evidence.add(triedTitle);
        evidence.add(triedText);
        evidence.add(section("Values"));
        JScrollPane valueScroll = new JScrollPane(values);
        valueScroll.setPreferredSize(new Dimension(250, values.getRowHeight() * 4)); // the header and three values
        valueScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        evidence.add(valueScroll);
        evidence.add(section("Requests"));
        JScrollPane requestList = new JScrollPane(sent.list);
        requestList.setPreferredSize(new Dimension(250, 105));
        requestList.setAlignmentX(Component.LEFT_ALIGNMENT);
        evidencePage.add(requestList, BorderLayout.CENTER);

        JSplitPane detail = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(evidencePage), sent.messages);
        detail.setResizeWeight(0.4);
        ScenariosPanel.placeOnFirstLayout(detail, 0.42);
        right.add(detail, BorderLayout.CENTER);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.4);
        for (java.awt.Component side : new java.awt.Component[]{left, right, detail.getLeftComponent(), detail.getRightComponent()})
            side.setMinimumSize(new java.awt.Dimension(0, 0)); // a wide table may not push the evidence off the screen
        split.addComponentListener(new java.awt.event.ComponentAdapter() {
            private Boolean stacked;
            @Override public void componentResized(java.awt.event.ComponentEvent event) {
                if (split.getWidth() <= 0 || split.getHeight() <= 0) return;
                boolean narrow = split.getWidth() < STACK_BELOW;
                if (stacked != null && stacked == narrow) return; // keep the place the user dragged the divider to
                stacked = narrow;
                split.setOrientation(narrow ? JSplitPane.VERTICAL_SPLIT : JSplitPane.HORIZONTAL_SPLIT);
                double needed = 43.0 * table.getFontMetrics(table.getFont()).charWidth('0') / split.getWidth(); // the row of segments at a bigger font
                split.setDividerLocation(narrow ? 0.4 : Math.clamp(needed, 0.4, 0.5));
            }
        });
        warnings.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        warnings.setVisible(false);
        JPanel page = new JPanel(new BorderLayout());
        JPanel top = new JPanel(new BorderLayout());
        lists.setLayout(new javax.swing.BoxLayout(lists, javax.swing.BoxLayout.Y_AXIS));
        lists.setVisible(false);
        top.add(warnings, BorderLayout.NORTH);
        top.add(lists, BorderLayout.CENTER);
        page.add(top, BorderLayout.NORTH);
        page.add(split, BorderLayout.CENTER);
        return page;
    }

    /** Widths and looks of the columns there are now. */
    private void sizeTable() {
        java.awt.FontMetrics metrics = table.getFontMetrics(table.getFont());
        table.setRowHeight(metrics.getHeight() + 8);
        int digit = metrics.charWidth('0'), pill = 0; // never cut
        for (String words : List.of(verdict(ScenarioResult.Verdict.PROVEN), verdict(ScenarioResult.Verdict.OK) + " · allowed")) {
            StatusPill longest = new StatusPill(words, UiPalette.Tone.BAD);
            longest.setFont(table.getFont());
            pill = Math.max(pill, longest.getPreferredSize().width + 16);
        }
        for (int i = 0; i < model.columns.size(); i++) {
            Column its = model.columns.get(i);
            TableColumn column = table.getColumnModel().getColumn(i);
            switch (its.kind) {
                case NUMBER -> { int digits = digit * model.digits + 14; column.setMaxWidth(digits + 2 * digit); column.setPreferredWidth(digits); column.setMinWidth(digits); column.setCellRenderer(numbers); }
                case VALUE -> { column.setMinWidth(digit * 7 + 14); column.setPreferredWidth(digit * (model.names.size() > 1 ? 9 : 14) + 14); column.setCellRenderer(cut); }
                case CASE -> { column.setMinWidth(digit * (model.names.isEmpty() ? 14 : 8)); column.setPreferredWidth(model.names.isEmpty() ? digit * 24 : digit * 16); column.setCellRenderer(cut); }
                case ANSWER -> { int words = metrics.stringWidth("no answer") + 8; column.setMinWidth(words); column.setPreferredWidth(words); column.setMaxWidth(words * 2); }
                case RESULT -> {
                    column.setMaxWidth(pill + 40); column.setMinWidth(pill); column.setPreferredWidth(pill);
                    column.setCellRenderer(StatusPill.renderer(value -> tone(((ScenarioResult) value).verdict()), value -> ScenarioReport.words((ScenarioResult) value)));
                }
                case WHAT -> { column.setMinWidth(digit * 5); column.setPreferredWidth(digit * 42); }
            }
        }
    }
    private final DefaultTableCellRenderer cut = AccessTables.cutText(true), numbers = new DefaultTableCellRenderer();
    { numbers.setHorizontalAlignment(javax.swing.SwingConstants.RIGHT); }

    /** Selects the cases chosen before, the one shown last. */
    private void selectNumber(Integer number, boolean scroll) {
        table.clearSelection();
        int shown = -1, from = -1;
        for (int row = 0, rows = model.getRowCount(); row <= rows; row++) {
            int its = row == rows ? 0 : model.row(row).number();
            boolean last = row < rows && number != null && its == number;
            if (last) shown = row;
            if (row < rows && !last && selectedNumbers.contains(its)) { if (from < 0) from = row; }
            else if (from >= 0) { table.addRowSelectionInterval(from, row - 1); from = -1; }
        }
        if (shown >= 0) table.addRowSelectionInterval(shown, shown);
        if (shown >= 0 && scroll) table.scrollRectToVisible(table.getCellRect(shown, 0, true));
        countChosen();
    }

    /** The case shown: the one chosen last. */
    private ScenarioResult selected() {
        int lead = table.getSelectionModel().getLeadSelectionIndex(), row = table.isRowSelected(lead) ? lead : table.getSelectedRow();
        return row < 0 || row >= model.getRowCount() ? null : raw(model.row(row));
    }

    /** Every chosen case, as the run gave it. */
    private List<ScenarioResult> selection() { return java.util.Arrays.stream(table.getSelectedRows()).mapToObj(model::row).filter(Objects::nonNull).map(this::raw).toList(); }
    private ScenarioResult raw(ScenarioResult shown) { Integer at = places.get(shown.number()); return at == null ? shown : all.get(at); }
    /** The chosen cases that tried values of a list. */
    private List<ScenarioResult> tried() { return selection().stream().filter(row -> !row.tried().isEmpty()).toList(); }
    private static List<ScenarioResult> byNumber(List<ScenarioResult> rows) { return rows.stream().sorted(java.util.Comparator.comparingInt(ScenarioResult::number)).toList(); }

    /** One line per case, several values of a case with a tab between them; as they were sent. */
    private void copyValues() {
        List<String> lines = tried().stream().map(row -> String.join("\t", row.tried().values())).distinct().toList();
        java.awt.Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(String.join("\n", lines)), null);
        Toast.success(table, lines.size() == 1 ? "Copied the value" : "Copied the values of " + lines.size() + " cases, one per line");
    }

    /** The rows and columns shown, nothing cut (RFC 4180). */
    String csv() {
        StringBuilder out = new StringBuilder();
        out.append(model.columns.stream().map(column -> quoted(column.name)).collect(java.util.stream.Collectors.joining(","))).append("\r\n");
        for (ScenarioResult row : model.shown) out.append(model.columns.stream().map(column -> quoted(text(row, column))).collect(java.util.stream.Collectors.joining(","))).append("\r\n");
        return out.toString();
    }
    private static String quoted(String field) { return field.chars().noneMatch(c -> c == ',' || c == '"' || c == '\n' || c == '\r') ? field : '"' + field.replace("\"", "\"\"") + '"'; }

    /** Those of them that change something: what the normal run does is what the others are compared with. */
    private List<ScenarioResult> changes() { return selection().stream().filter(row -> !label(row).endsWith(ScenarioRunner.NORMAL)).toList(); }
    private boolean mustRefuse() { return !changes().isEmpty() && changes().stream().allMatch(row -> host.setup().mustRefuse().contains(Allowed.key(row))); }
    private List<ScenarioResult> notAllowed() { return selection().stream().filter(row -> finding(row) && Allowed.of(row, allowedFor(row)).isEmpty()).toList(); }
    private List<ScenarioResult> allowed() { return selection().stream().filter(row -> !allowedFor(row).isEmpty()).toList(); }
    private static boolean finding(ScenarioResult row) { return row.verdict() == ScenarioResult.Verdict.PROVEN || row.verdict() == ScenarioResult.Verdict.CHECK; }
    private String onlyOne() { return table.getSelectedRowCount() > 1 ? "one case at a time" : null; }
    private static String several(List<ScenarioResult> rows, String one, String many) { return rows.size() == 1 ? one : String.format(many, rows.size()); }
    private void countChosen() { int rows = table.getSelectedRowCount(); chosen.setText(rows > 1 ? String.format(Locale.ENGLISH, "%,d selected", rows) : ""); chosen.setVisible(rows > 1); }

    /** The case below the list, as the run gave it. */
    private ScenarioResult detail;

    private static final String NOTHING = "Nothing broke a check.";
    private final JLabel wayTitle = section("The way it took");
    private final WrappedText wayText = new WrappedText("", 380);
    private final JLabel triedTitle = section("Values tried");
    private final WrappedText triedText = new WrappedText("", 380);
    /** Characters of one value the detail shows; “Copy values” takes all of it. */
    private static final int VALUE_SHOWN = 4_000;
    /** The values the title has only in part. */
    private static String longValues(ScenarioResult row) {
        return row.tried().entrySet().stream().filter(tried -> tried.getValue().length() > 60 || tried.getValue().contains("\n"))
                .map(tried -> tried.getKey() + " = " + (tried.getValue().length() <= VALUE_SHOWN ? tried.getValue() : tried.getValue().substring(0, VALUE_SHOWN) + String.format(Locale.ENGLISH, "… (%,d characters; “Copy value” copies all)", tried.getValue().length())))
                .collect(java.util.stream.Collectors.joining("\n"));
    }

    private void showDetail() {
        ScenarioResult row = selected();
        if (row == null && selectedNumber != null) row = places.containsKey(selectedNumber) ? all.get(places.get(selectedNumber)) : null;
        ScenarioResult.Verdict was = row == null ? null : was(row);
        detail = row == null ? null : raw(row);
        if (row != null) row = judged(row);
        detailTitle.setText(row == null ? "Result" : row.label());
        detailPill.setText(row == null ? "" : ScenarioReport.words(row));
        detailPill.setTone(row == null ? UiPalette.Tone.MUTED : tone(row.verdict()));
        reasons.setText(row == null ? "" : (was == null ? "" : "Before this run: " + verdict(was) + "\n") + (row.reasons().isEmpty() ? NOTHING : String.join("\n", row.reasons())));
        String values = row == null ? "" : longValues(row);
        List<ScenarioResult.Turn> way = row == null ? List.of() : row.path();
        wayText.setText(TryOnce.way(way)); wayTitle.setVisible(!way.isEmpty()); wayText.setVisible(!way.isEmpty());
        triedText.setText(values);
        triedTitle.setVisible(!values.isEmpty()); triedText.setVisible(!values.isEmpty());
        reasons.setCaretPosition(0);
        valuesModel.set(row == null ? List.of() : row.values());
        sent.show(row == null ? List.of() : row.sent(), row == null ? 0 : row.focus());
    }

    private static String summary(ScenarioResult result) {
        if (result == null) return "";
        return "#" + result.number() + " " + result.label() + " — " + ScenarioReport.words(result)
                + (result.reasons().isEmpty() ? "" : "\n" + String.join("\n", result.reasons()));
    }

    private static JLabel section(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setBorder(BorderFactory.createEmptyBorder(6, 0, 3, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    static String verdict(ScenarioResult.Verdict verdict) {
        return verdict.words;
    }

    static UiPalette.Tone tone(ScenarioResult.Verdict verdict) {
        return switch (verdict) { case PROVEN -> UiPalette.Tone.BAD; case CHECK, NO_ANSWER -> UiPalette.Tone.WARN; case OK -> UiPalette.Tone.OK; case OBSERVED -> UiPalette.Tone.MUTED; };
    }

    /** The status the case is about, that of its deciding request; empty when nothing was sent. */
    static String answer(ScenarioResult row) {
        ScenarioResult.Sent about = about(row);
        return about == null ? "" : about.status() > 0 ? String.valueOf(about.status()) : "no answer";
    }
    /** The deciding request, or the last one of a case that has none. */
    static ScenarioResult.Sent about(ScenarioResult row) { return row.sent().isEmpty() ? null : row.sent().get(row.focus() < 0 || row.focus() >= row.sent().size() ? row.sent().size() - 1 : row.focus()); }

    private String what(ScenarioResult row) {
        ScenarioResult.Verdict was = was(raw(row));
        String rest = model.names.isEmpty() || model.more ? "" : TriedValues.rest(row); // no column says it
        return (rest.isEmpty() ? "" : rest + ". ") + (ScenarioRun.earlier(row) ? "Earlier run. " : "") + (was == null ? "" : "Was " + verdict(was) + ". ")
                + (row.reasons().isEmpty() ? "Nothing broke a check" : unsettled(row) ? row.reasons().getFirst() : String.join("; ", row.reasons()));
    }

    private enum Kind { NUMBER, VALUE, CASE, ANSWER, RESULT, WHAT }
    private record Column(Kind kind, String name) { }

    /** Everything a cell says. */
    private String text(ScenarioResult row, Column column) {
        return switch (column.kind) {
            case NUMBER -> String.valueOf(row.number());
            case VALUE -> TriedValues.shown(row, column.name);
            case CASE -> TriedValues.rest(row);
            case ANSWER -> answer(row);
            case RESULT -> ScenarioReport.words(row);
            case WHAT -> { String what = what(row); yield row.reasons().size() < 2 || !unsettled(row) ? what : what + "; " + String.join("; ", row.reasons().subList(1, row.reasons().size())); }
        };
    }
    /** One line without the middle of a very long text: a cell has no room for it, and measuring it takes long. */
    private static String oneLine(String text) {
        String cut = text.length() <= 400 ? text : text.substring(0, 200) + "…" + text.substring(text.length() - 200);
        return cut.replace("\r\n", "⏎").replace('\n', '⏎').replace('\r', '⏎');
    }

    private final class ResultModel extends AbstractTableModel {
        private List<ScenarioResult> shown = List.of();
        private List<Column> columns = List.of(new Column(Kind.NUMBER, "#"), new Column(Kind.CASE, "Case"), new Column(Kind.RESULT, "Result"), new Column(Kind.WHAT, "What happened"));
        /** The most digits a number has: 10,000 cases need five. */
        private int digits = 4;
        /** The lists the cases took values from; whether the labels name more than values, a change of the flow; whether something was sent. */
        private final Set<String> names = new LinkedHashSet<>();
        private boolean more, answered;
        /** The column the user sorts by; null = findings first. */
        private Column order;
        private boolean down;

        /** What a label may say beside its values without being about another change. */
        private static final Set<String> AGAIN = Set.of("", ScenarioRun.AGAIN.replace(": ", ""), ScenarioRunner.AT_END.replace(": ", ""), ScenarioRun.AGAIN + ScenarioRunner.AT_END.replace(": ", ""));

        void learn(ScenarioResult row) {
            names.addAll(row.tried().keySet());
            more = more || !row.tried().isEmpty() && !AGAIN.contains(TriedValues.rest(row));
            answered = answered || !row.sent().isEmpty();
        }

        void refresh() {
            List<Column> next = new ArrayList<>(List.of(new Column(Kind.NUMBER, "#")));
            names.forEach(name -> next.add(new Column(Kind.VALUE, name)));
            if (more || names.isEmpty()) next.add(new Column(Kind.CASE, "Case"));
            if (answered) next.add(new Column(Kind.ANSWER, "Answer"));
            next.add(new Column(Kind.RESULT, "Result")); next.add(new Column(Kind.WHAT, "What happened"));
            Show show = filter.getSelected();
            String text = find.filter();
            List<ScenarioResult> judged = judged(), rows = new ArrayList<>();
            Map<String, Integer> counts = new TreeMap<>();
            for (int i = 0; i < judged.size(); i++) {
                ScenarioResult row = judged.get(i);
                if (!switch (show) { case ALL -> true; case FINDINGS -> unsettled(row); case CHANGED -> isChanged(all.get(i)); case ALLOWED -> Allowed.is(row); }) continue;
                String answer = answer(row);
                if (!answer.isEmpty()) counts.merge(answer, 1, Integer::sum);
                if (!text.isEmpty() && !contains(row, text)) continue;
                rows.add(row);
            }
            answers = counts;
            List<String> only = answerChips.getValues();
            if (!only.isEmpty()) {
                if (!counts.keySet().containsAll(only)) answerChips.setValues(only = only.stream().filter(counts::containsKey).toList()); // nothing on screen would say why the rows are gone
                Set<String> chosen = Set.copyOf(only);
                if (!chosen.isEmpty()) rows.removeIf(row -> !chosen.contains(answer(row)));
            }
            if (order != null && !next.contains(order)) order = null;
            shown = order == null ? ResultOrder.ordered(rows) : ResultOrder.by(rows, row -> order.kind == Kind.RESULT ? String.valueOf(row.verdict().ordinal()) : text(row, order), down);
            int longest = Math.max(4, String.valueOf(all.size()).length());
            boolean same = next.equals(columns);
            columns = List.copyOf(next);
            if (same) fireTableDataChanged(); else fireTableStructureChanged();
            if (!same || longest != digits) { digits = longest; sizeTable(); }
        }
        private boolean contains(ScenarioResult row, String text) {
            return has(row.label(), text) || row.tried().values().stream().anyMatch(value -> has(value, text)) || has(answer(row), text) || about(row) != null && has(about(row).answer(), text) || row.reasons().stream().anyMatch(reason -> has(reason, text));
        }
        private static boolean has(String where, String text) { return where.toLowerCase(Locale.ROOT).contains(text); }

        java.util.OptionalInt find(int number) { return java.util.stream.IntStream.range(0, shown.size()).filter(row -> shown.get(row).number() == number).findFirst(); }
        ScenarioResult row(int row) { return row < 0 || row >= shown.size() ? null : shown.get(row); }
        @Override public int getRowCount() { return shown.size(); }
        @Override public int getColumnCount() { return columns.size(); }
        @Override public String getColumnName(int column) { return columns.get(column).name; }
        @Override public Class<?> getColumnClass(int column) { return columns.get(column).kind == Kind.RESULT ? ScenarioResult.class : Object.class; }
        @Override public Object getValueAt(int row, int column) {
            ScenarioResult result = shown.get(row);
            return switch (columns.get(column).kind) {
                case NUMBER -> result.number();
                case RESULT -> result;
                case WHAT -> what(result);
                default -> oneLine(text(result, columns.get(column)));
            };
        }
    }

    /** A click on a header sorts, another one the other way, a third one brings the findings to the top again. The rows are sorted by the model: this only draws the arrow and hears the click. */
    private final class HeaderOrder extends RowSorter<TableModel> {
        @Override public TableModel getModel() { return model; }
        @Override public void toggleSortOrder(int column) {
            Column its = model.columns.get(column);
            if (!its.equals(model.order)) { model.order = its; model.down = false; } else if (!model.down) model.down = true; else model.order = null;
            refreshRows(false);
            fireSortOrderChanged();
        }
        @Override public List<? extends SortKey> getSortKeys() { return model.order == null ? List.of() : List.of(new SortKey(model.columns.indexOf(model.order), model.down ? SortOrder.DESCENDING : SortOrder.ASCENDING)); }
        @Override public void setSortKeys(List<? extends SortKey> keys) { }
        @Override public int convertRowIndexToModel(int row) { return row; }
        @Override public int convertRowIndexToView(int row) { return row; }
        @Override public int getViewRowCount() { return model.getRowCount(); }
        @Override public int getModelRowCount() { return model.getRowCount(); }
        @Override public void modelStructureChanged() { }
        @Override public void allRowsChanged() { }
        @Override public void rowsInserted(int first, int last) { }
        @Override public void rowsDeleted(int first, int last) { }
        @Override public void rowsUpdated(int first, int last) { }
        @Override public void rowsUpdated(int first, int last, int column) { }
    }

    private static final class ValuesModel extends AbstractTableModel {
        private List<ScenarioResult.Value> values = List.of();
        void set(List<ScenarioResult.Value> next) { values = List.copyOf(next); fireTableDataChanged(); }
        @Override public int getRowCount() { return values.size(); }
        @Override public int getColumnCount() { return 3; }
        @Override public String getColumnName(int column) { return new String[]{"Value", "Before", "After"}[column]; }
        @Override public Object getValueAt(int row, int column) {
            ScenarioResult.Value value = values.get(row);
            return switch (column) { case 0 -> value.label(); case 1 -> value.before(); default -> value.after(); };
        }
    }
}
