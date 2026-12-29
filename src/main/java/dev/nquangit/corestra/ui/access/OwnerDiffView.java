package dev.nquangit.corestra.ui.access;

import burp.api.montoya.MontoyaApi;
import dev.nquangit.corestra.access.evaluate.OwnerDiff;
import dev.nquangit.corestra.access.matrix.AccessTestCase;
import dev.nquangit.corestra.access.result.AccessEvidence;
import dev.nquangit.corestra.access.result.AccessTestResult;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.ResponseDiff;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.UndoSlot;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.manual.ManualIgnoreRulesDialog;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import dev.nquangit.corestra.ui.component.UiPalette;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.font.TextAttribute;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Results detail "Vs owner": the shown result's response against the latest response of its owner row (the ALLOW
 * row of the same target and data). DENY rows that got 2xx are compared unasked, any other row on Compare. Facts
 * only: verdicts never change.
 */
final class OwnerDiffView extends JPanel {
    /** Responses sent by Learn noisy fields, on top of the owner's kept one. */
    static final int LEARN_SENDS = 3;

    /** One comparison; {@code ownerResultId} names the owner run it was made against. */
    record Compared(String ownerName, String ownerResultId, ResponseDiff.Result diff) { }

    private final AccessUiController controller;
    private final MontoyaApi api;
    private final Runnable onSummaries;
    private final Map<String, Compared> compared = new ConcurrentHashMap<>();
    private final Set<String> requested = ConcurrentHashMap.newKeySet();
    /** Results compared with older rules: shown until the new comparison is there. */
    private final Set<String> stale = ConcurrentHashMap.newKeySet();
    private volatile DiffIgnoreRules rules = DiffIgnoreRules.builtIn();
    private int generation;
    private String shown = "";

    private final JLabel summary = new JLabel(" ");
    private final JButton compare = StyledButton.neutral("Compare with owner");
    private final JButton ignore = StyledButton.neutral("Ignore rules…");
    private final JButton learn = StyledButton.neutral("Learn noisy fields");
    private final JButton leftOut = StyledButton.neutral("");
    private final UndoSlot undo = new UndoSlot();
    private boolean onlyIgnored;
    private final LineModel model = new LineModel();

    OwnerDiffView(AccessUiController controller, MontoyaApi api, Runnable onSummaries) {
        super(new BorderLayout(0, 4));
        this.controller = controller;
        this.api = api;
        this.onSummaries = onSummaries;
        compare.setToolTipText("Compare this result's response with its owner row's latest response");
        ignore.setToolTipText("Fields and headers the owner diff does not count (project)");
        learn.setToolTipText("Send the owner's request " + LEARN_SENDS + " more times and ignore fields that change between them");
        compare.addActionListener(event -> { requested.add(shown); refresh(); });
        ignore.addActionListener(event -> editRules());
        learn.addActionListener(event -> learnNoise());
        leftOut.setName("ownerDiffLeftOut");
        leftOut.setToolTipText("Show only what the ignore rules leave out, or everything again");
        leftOut.addActionListener(event -> { onlyIgnored = !onlyIgnored; show(shown); });
        JTable table = EmptyHint.table(model, "No differences.");
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setDefaultRenderer(Object.class, new LineRenderer());
        BooleanSupplier noField = () -> table.getSelectedRow() < 0 || model.lines.get(table.getSelectedRow()).ignored() || model.lines.get(table.getSelectedRow()).rule() == null;
        RowActions.on(table)
                .item("Ignore here", () -> ManualIgnoreRulesDialog.add(this, undo, model.lines.get(table.getSelectedRow()).rule(), "Vs owner", this::ownRules, this::applyRules))
                .hiddenWhen(noField)
                .item("Ignore everywhere", () -> ManualIgnoreRulesDialog.add(this, undo, model.lines.get(table.getSelectedRow()).rule(), "every comparison",
                        controller.ignoredEverywhere()::rules, controller.ignoredEverywhere()::save))
                .hiddenWhen(noField)
                .item("Edit ignore rules…", this::editRules)
                .undo(undo)
                .install();
        JPanel bar = new JPanel(new WrapLayout(FlowLayout.LEFT, 6, 2));
        bar.add(compare);
        bar.add(ignore);
        bar.add(learn);
        bar.add(leftOut);
        JPanel top = new JPanel(new BorderLayout());
        top.add(summary, BorderLayout.NORTH); // above the buttons: it is long, and they would cut it
        top.add(bar, BorderLayout.CENTER);
        top.setBorder(BorderFactory.createEmptyBorder(2, 2, 2, 2));
        add(top, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        show("");
        controller.ignoredEverywhere().onChange(this::rulesChanged);
        rulesChanged();
    }

    /** Reads both lists again and compares again, off the EDT; also after a project import. */
    private void rulesChanged() {
        List<DiffIgnoreRules.Rule> own = api == null ? rules.userRules()
                : DiffIgnoreRules.load(api.persistence().extensionData(), OwnerDiff.STORAGE_KEY, "Access owner diff ignore rules");
        useRules(own);
    }

    private void useRules(List<DiffIgnoreRules.Rule> own) {
        DiffIgnoreRules next = new DiffIgnoreRules(own, controller.ignoredEverywhere().rules());
        if (next.userRules().equals(rules.userRules()) && next.everywhereRules().equals(rules.everywhereRules())) return;
        rules = next;
        stale.addAll(compared.keySet());
        refresh();
    }

    private List<DiffIgnoreRules.Rule> ownRules() { return rules.userRules(); }

    /** The rules comparisons use now (built-ins, the project's own and those ignored everywhere). */
    DiffIgnoreRules rules() { return rules; }

    /** Column text for a result: the summary once compared, else "". */
    String summaryOf(String resultId) {
        Compared c = compared.get(resultId);
        return c == null ? "" : OwnerDiff.shown(c.diff());
    }

    /** Recomputes, off the EDT, the comparisons that are due (automatic or asked for) and missing or stale. */
    void refresh() {
        int run = ++generation;
        DiffIgnoreRules current = rules;
        Set<String> asked = new HashSet<>(requested), old = new HashSet<>(stale);
        new SwingWorker<Map<String, Compared>, Void>() {
            @Override
            protected Map<String, Compared> doInBackground() {
                List<AccessTestCase> rows = controller.testCases();
                Map<String, AccessTestCase> byId = rows.stream().collect(Collectors.toMap(AccessTestCase::id, r -> r, (a, b) -> a));
                Map<String, Compared> out = new java.util.HashMap<>();
                Map<String, AccessTestResult> latest = new java.util.LinkedHashMap<>();
                controller.results().forEach(result -> latest.put(result.id(), result));
                Set<String> ids = new java.util.LinkedHashSet<>(latest.keySet());
                ids.addAll(asked);
                for (String resultId : ids) {
                    AccessTestResult result = latest.containsKey(resultId) ? latest.get(resultId) : historyResult(resultId);
                    AccessTestCase row = result == null ? null : byId.get(result.testCaseId());
                    AccessEvidence evidence = row == null ? null : controller.evidenceByResultId(resultId).orElse(null);
                    if (evidence == null || evidence.responseRaw().isBlank()) continue;
                    if (!asked.contains(resultId) && !OwnerDiff.automatic(row, evidence.responseRaw())) continue;
                    Optional<AccessTestCase> owner = OwnerDiff.ownerRow(row, rows);
                    Optional<AccessEvidence> ownerEvidence = owner.flatMap(o -> controller.latestResponseEvidence(o.id()));
                    if (ownerEvidence.isEmpty()) continue;
                    Compared known = compared.get(resultId);
                    if (known != null && !old.contains(resultId) && known.ownerResultId().equals(ownerEvidence.get().resultId())) continue;
                    out.put(resultId, new Compared(owner.get().name(), ownerEvidence.get().resultId(),
                            OwnerDiff.diff(ownerEvidence.get().responseRaw(), evidence.responseRaw(), current)));
                }
                return out;
            }

            @Override
            protected void done() {
                if (run != generation || current != rules) return;
                try {
                    Map<String, Compared> done = get();
                    if (!old.isEmpty()) compared.keySet().removeAll(old); // one that could not be compared again has no owner answer any more
                    compared.putAll(done);
                    stale.removeAll(old);
                } catch (Exception failed) {
                    CorestraLog.warn(CorestraLog.Area.ACCESS, "Owner diff", "Comparison failed", CorestraLog.describe(failed));
                }
                onSummaries.run();
                show(shown);
            }
        }.execute();
    }

    private AccessTestResult historyResult(String resultId) {
        for (AccessTestCase row : controller.testCases()) {
            for (AccessTestResult result : controller.resultHistory(row.id())) if (result.id().equals(resultId)) return result;
        }
        return null;
    }

    /** Shows the comparison of one result (or why there is none). */
    void show(String resultId) {
        shown = resultId == null ? "" : resultId;
        Compared c = compared.get(shown);
        AccessTestCase row = rowOf(shown);
        Optional<AccessTestCase> owner = row == null ? Optional.empty() : OwnerDiff.ownerRow(row, controller.testCases());
        compare.setEnabled(owner.isPresent() && c == null);
        learn.setEnabled(owner.isPresent());
        if (c != null) {
            ResponseDiff.Result d = c.diff();
            ResponseDiff.LeftOut ignored = d.leftOut(true);
            if (ignored.total() == 0) onlyIgnored = false;
            summary.setText("Owner: " + c.ownerName() + " (latest run) · status " + d.refStatus() + " → " + d.otherStatus()
                    + " · length " + d.refSize() + " → " + d.otherSize() + " · " + OwnerDiff.summary(d) + (OwnerDiff.differences(d) == 0 && ignored.total() > 0 ? " only after the ignore rules" : "")
                    + (d.truncated() ? " · first " + ResponseDiff.MAX_FIELDS + " fields" : ""));
            leftOut.setText(onlyIgnored ? "Show all differences" : ignored.toString());
            leftOut.setVisible(ignored.total() > 0);
            model.set(lines(d).stream().filter(line -> !onlyIgnored || line.ignored()).toList());
            return;
        }
        leftOut.setVisible(false);
        model.set(List.of());
        if (shown.isBlank()) summary.setText("Select a result.");
        else if (row == null) summary.setText("The row of this result was deleted.");
        else if (owner.isEmpty()) summary.setText(row.expected() == dev.nquangit.corestra.access.matrix.ExpectedResult.ALLOW
                ? "ALLOW rows are owners: select a DENY or REVIEW row of the same template and data."
                : "No owner row: add an ALLOW row with the same target and data profile.");
        else if (controller.latestResponseEvidence(owner.get().id()).isEmpty()) summary.setText("Owner row " + owner.get().name() + " has no response yet: run it first.");
        else summary.setText("Not compared yet. DENY rows that got 2xx are compared automatically.");
    }

    private AccessTestCase rowOf(String resultId) {
        if (resultId.isBlank()) return null;
        AccessTestResult result = controller.results().stream().filter(r -> r.id().equals(resultId)).findFirst()
                .orElseGet(() -> historyResult(resultId));
        return result == null ? null : controller.testCases().stream().filter(r -> r.id().equals(result.testCaseId())).findFirst().orElse(null);
    }

    /** Table lines: status, body (non-JSON), then changed JSON leaves and headers; unchanged ones are left out. */
    static List<Line> lines(ResponseDiff.Result d) {
        List<Line> out = new ArrayList<>();
        if (d.refStatus() != d.otherStatus()) out.add(new Line("Status", "", String.valueOf(d.refStatus()), String.valueOf(d.otherStatus()), "changed", null, null));
        if (!d.json() && !d.bodiesIdentical()) out.add(new Line("Body", "sha256 " + d.refHash() + " → " + d.otherHash(),
                d.refSize() + " bytes", d.otherSize() + " bytes", "changed", d.bodyBy(), null));
        for (ResponseDiff.Field f : d.fields()) {
            if (f.change() != ResponseDiff.Change.SAME) out.add(new Line("JSON", f.path(), f.ref(), f.other(), change(f.change()), f.by(),
                    () -> DiffIgnoreRules.forPath(f.path())));
        }
        for (ResponseDiff.HeaderRow h : d.headers()) {
            if (h.change() != ResponseDiff.Change.SAME) out.add(new Line("Header", h.name(), h.ref(), h.other(), change(h.change()), h.by(),
                    () -> new DiffIgnoreRules.Rule(DiffIgnoreRules.Where.HEADER, h.name(), false)));
        }
        return out;
    }

    private static String change(ResponseDiff.Change change) {
        return switch (change) {
            case ADDED -> "only here";
            case REMOVED -> "only owner";
            case CHANGED -> "changed";
            case SAME -> "same";
        };
    }

    private void editRules() {
        ManualIgnoreRulesDialog.show(this, rules, new int[0], "Vs owner", "Vs owner · Ignore rules",
                "Ignored fields stay listed (struck through); they stop counting in the summary column.").ifPresent(lists -> {
            applyRules(lists.own());
            controller.ignoredEverywhere().save(lists.everywhere());
        });
    }

    private void applyRules(List<DiffIgnoreRules.Rule> edited) {
        if (api != null) DiffIgnoreRules.save(api.persistence().extensionData(), OwnerDiff.STORAGE_KEY, edited);
        useRules(edited);
    }

    private void learnNoise() {
        AccessTestCase row = rowOf(shown);
        AccessTestCase owner = row == null ? null : OwnerDiff.ownerRow(row, controller.testCases()).orElse(null);
        if (owner == null) return;
        Optional<AccessEvidence> kept = controller.latestResponseEvidence(owner.id());
        String[] options = {"Send " + LEARN_SENDS + " requests", "Cancel"};
        if (MessageDialogs.showOptionDialog(this, "Send the request of " + owner.name() + " " + LEARN_SENDS
                        + " more times? Fields that change between these identical requests are added to the ignore rules. "
                        + "The row's setup, post-checks and teardown run too, if it has any; the runs are not kept as results.",
                "Learn noisy fields", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE, null, options, options[0]) != 0) return;
        learn.setEnabled(false);
        DiffIgnoreRules current = rules;
        new SwingWorker<OwnerDiff.Learned, Void>() {
            @Override
            protected OwnerDiff.Learned doInBackground() {
                List<String> samples = new ArrayList<>();
                kept.ifPresent(e -> samples.add(e.responseRaw()));
                samples.addAll(controller.sampleResponses(owner.id(), LEARN_SENDS));
                return OwnerDiff.noisyRules(samples, current);
            }

            @Override
            protected void done() {
                learn.setEnabled(true);
                try {
                    OwnerDiff.Learned learned = get();
                    if (learned.statusVaries()) Toast.warn(OwnerDiffView.this, "The status of " + owner.name() + " changed between identical requests");
                    if (learned.rules().isEmpty()) {
                        Toast.info(OwnerDiffView.this, "No field changed between identical requests of " + owner.name());
                        CorestraLog.info(CorestraLog.Area.ACCESS, "Owner diff", "Learn noisy fields: nothing changed for " + owner.name(), null);
                        return;
                    }
                    List<DiffIgnoreRules.Rule> merged = new ArrayList<>(rules.userRules());
                    merged.addAll(learned.rules());
                    applyRules(merged);
                    String names = learned.rules().stream().map(DiffIgnoreRules.Rule::pattern).collect(Collectors.joining(", "));
                    CorestraLog.info(CorestraLog.Area.ACCESS, "Owner diff", "Learned " + learned.rules().size()
                            + " noisy rule(s) from " + owner.name(), names);
                    Toast.success(OwnerDiffView.this, "Now ignored: " + names);
                } catch (Exception failed) {
                    Toast.error(OwnerDiffView.this, "Learn noisy fields failed: " + failed.getMessage());
                    CorestraLog.warn(CorestraLog.Area.ACCESS, "Owner diff", "Learn noisy fields failed for " + owner.name(),
                            CorestraLog.describe(failed));
                }
            }
        }.execute();
    }

    /** One table line; {@code by} = whose rule ignores it (struck through), null = counted; {@code rule} = the rule that would, null when none can. */
    record Line(String where, String name, String owner, String shown, String change, DiffIgnoreRules.Origin by, Supplier<DiffIgnoreRules.Rule> rule) {
        boolean ignored() { return by != null; }
        private boolean sameText(Line other) {
            return where.equals(other.where) && name.equals(other.name) && java.util.Objects.equals(owner, other.owner)
                    && java.util.Objects.equals(shown, other.shown) && change.equals(other.change) && by == other.by;
        }
    }

    private static final class LineModel extends AbstractTableModel {
        private static final String[] COLUMNS = {"Where", "Field", "Owner", "This result", "Change"};
        private List<Line> lines = List.of();

        void set(List<Line> lines) {
            boolean sameRows = lines.size() == this.lines.size(), same = sameRows;
            for (int i = 0; same && i < lines.size(); i++) same = lines.get(i).sameText(this.lines.get(i));
            if (same) return; // a refresh keeps the scroll position
            this.lines = lines;
            if (sameRows && !lines.isEmpty()) fireTableRowsUpdated(0, lines.size() - 1); else fireTableDataChanged(); // the selection stays when only the marks changed
        }
        boolean ignored(int row) { return lines.get(row).ignored(); }
        @Override public int getRowCount() { return lines.size(); }
        @Override public int getColumnCount() { return COLUMNS.length; }
        @Override public String getColumnName(int column) { return COLUMNS[column]; }
        @Override public Object getValueAt(int row, int column) {
            Line line = lines.get(row);
            return switch (column) {
                case 0 -> line.where();
                case 1 -> line.name();
                case 2 -> line.owner();
                case 3 -> line.shown();
                default -> !line.ignored() ? line.change() : line.by() == DiffIgnoreRules.Origin.EVERYWHERE ? "ignored everywhere" : line.change() + " (ignored)";
            };
        }
    }

    private final class LineRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected, boolean focus, int row, int column) {
            super.getTableCellRendererComponent(table, value == null ? "—" : value, selected, focus, row, column);
            boolean grey = model.ignored(table.convertRowIndexToModel(row));
            setFont(grey ? table.getFont().deriveFont(Map.of(TextAttribute.STRIKETHROUGH, TextAttribute.STRIKETHROUGH_ON)) : table.getFont());
            if (!selected) setForeground(grey ? UiPalette.muted() : table.getForeground());
            setToolTipText(Tooltips.text(value == null ? null : value.toString()));
            return this;
        }
    }
}
