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
import dev.nquangit.corestra.scenario.ScenarioReport;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRun;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.ui.component.BurpIssueForm;
import dev.nquangit.corestra.ui.component.EmptyHint;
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
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Live scenario results list and the selected case's evidence. */
final class ResultsView extends JPanel {
    private static final String EMPTY = "empty";
    private static final String RESULTS = "results";

    private final CardLayout cards = new CardLayout();
    private final JPanel card = new JPanel(cards);
    private final List<ScenarioResult> all = new ArrayList<>();
    private final ResultModel model = new ResultModel();
    final JTable table = EmptyHint.table(model, () -> this.summary == null && this.all.isEmpty() ? "Running. Each case appears here once it is judged." : "No matching results.");
    final RowActions actions = RowActions.on(table);
    private enum Show { ALL, FINDINGS, CHANGED, ALLOWED }
    private final SegmentedControl<Show> filter = new SegmentedControl<Show>()
            .addSegment(Show.ALL, "All", "Every case")
            .addSegment(Show.FINDINGS, "Findings", "Every case that is not OK")
            .addSegment(Show.CHANGED, "Changed", "Cases whose result is not the one they had before this run, or not what you allowed")
            .addSegment(Show.ALLOWED, "Allowed", "Cases that are OK because you allow what they found");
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
    List<ScenarioResult> judged() { return all.stream().map(this::judged).toList(); }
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
        filter.setSegmentEnabled(Show.CHANGED, summary != null && changed() > 0);
        if (allowed == 0 && filter.getSelected() == Show.ALLOWED) filter.setSelected(Show.ALL);
    }

    /** @param before what was known of each case before this run, by label */
    void begin(String scenarioName, String about, Map<String, ScenarioResult.Verdict> before) {
        clear();
        this.before = before;
        this.scenarioName = scenarioName;
        scenarioAbout = about;
        cards.show(card, RESULTS);
    }

    void clear() {
        all.clear();
        selectedNumber = null;
        selectedNumbers = Set.of();
        userPicked = false;
        summary = null;
        before = Map.of();
        ran = "";
        filter.setSelected(Show.ALL);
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
            int at = -1;
            for (int i = all.size() - 1; i >= 0 && at < 0; i--) if (all.get(i).number() == row.number()) at = i;
            if (at < 0) all.add(row); else { all.set(at, row); again |= Objects.equals(selectedNumber, row.number()); }
        }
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
        all.clear();
        all.addAll(rows);
        refreshRows(false);
        showDetail();
    }

    /** Shows the rows of an earlier run again. */
    void restore(String scenarioName, String about, ScenarioRun run) {
        begin(scenarioName, about, run.before());
        add(run.rows());
        finish(run.summary(), run.at());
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
        ran = "Run " + java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", java.util.Locale.ENGLISH).format(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()));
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
        filter.setSelected(Show.ALL);
        refreshRows(true);
        showDetail();
    }

    /** Reloads the rows and keeps the selection; the detail (and the request being read) is left alone. */
    private void refreshRows(boolean scroll) {
        refreshing = true;
        try {
            model.refresh();
            selectNumber(selectedNumber, scroll);
        } finally {
            refreshing = false;
        }
    }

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
        chosen.setVisible(false);
        filters.add(chosen);
        filters.add(when);
        filters.add(save);
        table.setAutoCreateRowSorter(false);
        table.getColumnModel().getColumn(1).setPreferredWidth(180);
        table.getColumnModel().getColumn(3).setPreferredWidth(300);
        sizeTable();
        table.addPropertyChangeListener("font", event -> sizeTable());
        table.getColumnModel().getColumn(2).setCellRenderer(StatusPill.renderer(value -> tone(((ScenarioResult) value).verdict()),
                value -> ScenarioReport.words((ScenarioResult) value)));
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
                .install();
        JPanel left = new JPanel(new BorderLayout());
        left.add(filters, BorderLayout.NORTH);
        left.add(new JScrollPane(table), BorderLayout.CENTER);

        reasons.setEditable(false);
        reasons.setOpaque(false);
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
                split.setDividerLocation(0.4);
            }
        });
        warnings.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        warnings.setVisible(false);
        JPanel page = new JPanel(new BorderLayout());
        page.add(warnings, BorderLayout.NORTH);
        page.add(split, BorderLayout.CENTER);
        return page;
    }

    private void sizeTable() {
        java.awt.FontMetrics metrics = table.getFontMetrics(table.getFont());
        table.setRowHeight(metrics.getHeight() + 8);
        javax.swing.table.TableColumn number = table.getColumnModel().getColumn(0), result = table.getColumnModel().getColumn(2);
        int digit = metrics.charWidth('0');
        number.setMaxWidth(digit * 6 + 14);
        number.setPreferredWidth(digit * 4 + 14);
        int pill = 0; // never cut
        for (String words : List.of(verdict(ScenarioResult.Verdict.PROVEN), verdict(ScenarioResult.Verdict.OK) + " · allowed")) {
            StatusPill longest = new StatusPill(words, UiPalette.Tone.BAD);
            longest.setFont(table.getFont());
            pill = Math.max(pill, longest.getPreferredSize().width + 16);
        }
        result.setMaxWidth(pill + 40);
        result.setMinWidth(pill);
        result.setPreferredWidth(pill);
    }

    /** Selects the cases chosen before, the one shown last. */
    private void selectNumber(Integer number, boolean scroll) {
        table.clearSelection();
        int shown = -1;
        for (int row = 0; row < model.getRowCount(); row++) {
            int its = model.row(row).number();
            if (number != null && its == number) shown = row; else if (selectedNumbers.contains(its)) table.addRowSelectionInterval(row, row);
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
    private ScenarioResult raw(ScenarioResult shown) { return model.raw.getOrDefault(shown.number(), shown); }

    /** Those of them that change something: what the normal run does is what the others are compared with. */
    private List<ScenarioResult> changes() { return selection().stream().filter(row -> !label(row).endsWith(ScenarioRunner.NORMAL)).toList(); }
    private boolean mustRefuse() { return !changes().isEmpty() && changes().stream().allMatch(row -> host.setup().mustRefuse().contains(Allowed.key(row))); }
    private List<ScenarioResult> notAllowed() { return selection().stream().filter(row -> finding(row) && Allowed.of(row, allowedFor(row)).isEmpty()).toList(); }
    private List<ScenarioResult> allowed() { return selection().stream().filter(row -> !allowedFor(row).isEmpty()).toList(); }
    private static boolean finding(ScenarioResult row) { return row.verdict() == ScenarioResult.Verdict.PROVEN || row.verdict() == ScenarioResult.Verdict.CHECK; }
    private String onlyOne() { return table.getSelectedRowCount() > 1 ? "one case at a time" : null; }
    private static String several(List<ScenarioResult> rows, String one, String many) { return rows.size() == 1 ? one : String.format(many, rows.size()); }
    private void countChosen() { int rows = table.getSelectedRowCount(); chosen.setText(rows > 1 ? rows + " selected" : ""); chosen.setVisible(rows > 1); }

    /** The case below the list, as the run gave it. */
    private ScenarioResult detail;

    private void showDetail() {
        ScenarioResult row = selected();
        if (row == null && selectedNumber != null) row = all.stream().filter(result -> result.number() == selectedNumber).findFirst().orElse(null);
        ScenarioResult.Verdict was = row == null ? null : was(row);
        detail = row == null ? null : raw(row);
        if (row != null) row = judged(row);
        detailTitle.setText(row == null ? "Result" : row.label());
        detailPill.setText(row == null ? "" : ScenarioReport.words(row));
        detailPill.setTone(row == null ? UiPalette.Tone.MUTED : tone(row.verdict()));
        reasons.setText(row == null ? "" : (was == null ? "" : "Before this run: " + verdict(was) + "\n") + (row.reasons().isEmpty() ? "Nothing broke a check." : String.join("\n", row.reasons())));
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

    private final class ResultModel extends AbstractTableModel {
        private List<ScenarioResult> shown = List.of();
        /** By number, as the run gave them. */
        private Map<Integer, ScenarioResult> raw = Map.of();
        void refresh() {
            Show show = filter.getSelected();
            raw = all.stream().collect(java.util.stream.Collectors.toMap(ScenarioResult::number, row -> row, (one, other) -> one));
            shown = ResultOrder.ordered(all.stream().filter(row -> show != Show.CHANGED || isChanged(row)).map(ResultsView.this::judged)
                    .filter(row -> show == Show.FINDINGS ? row.verdict() != ScenarioResult.Verdict.OK : show != Show.ALLOWED || Allowed.is(row)).toList());
            fireTableDataChanged();
        }
        ScenarioResult row(int row) { return row < 0 || row >= shown.size() ? null : shown.get(row); }
        @Override public int getRowCount() { return shown.size(); }
        @Override public int getColumnCount() { return 4; }
        @Override public String getColumnName(int column) { return new String[]{"#", "Case", "Result", "What happened"}[column]; }
        @Override public Class<?> getColumnClass(int column) { return column == 2 ? ScenarioResult.class : Object.class; }
        @Override public Object getValueAt(int row, int column) {
            ScenarioResult result = shown.get(row); ScenarioResult.Verdict was = column == 3 ? was(raw(result)) : null;
            return switch (column) {
                case 0 -> result.number();
                case 1 -> result.label();
                case 2 -> result;
                default -> (ScenarioRun.earlier(result) ? "Earlier run. " : "") + (was == null ? "" : "Was " + verdict(was) + ". ") + (result.reasons().isEmpty() ? "Nothing broke a check" : result.verdict() == ScenarioResult.Verdict.OK ? String.join("; ", result.reasons()) : result.reasons().getFirst());
            };
        }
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
