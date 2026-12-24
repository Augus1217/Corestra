package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.scenario.ScenarioRunner;
import dev.nquangit.corestra.ui.component.EmptyHint;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StatusPill;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Live scenario results list and the selected case's evidence. */
final class ResultsView extends JPanel {
    private static final String EMPTY = "empty";
    private static final String RESULTS = "results";

    private final MontoyaApi api;
    private final CardLayout cards = new CardLayout();
    private final JPanel card = new JPanel(cards);
    private final List<ScenarioResult> all = new ArrayList<>();
    private final ResultModel model = new ResultModel();
    private final JTable table = EmptyHint.table(model, "No matching results.");
    private final SegmentedControl<Boolean> filter = new SegmentedControl<Boolean>()
            .addSegment(false, "All", "Every case")
            .addSegment(true, "Findings", "Proven, check and no-answer cases");
    private final JLabel detailTitle = new JLabel("Result");
    private final StatusPill detailPill = new StatusPill("", UiPalette.Tone.MUTED);
    private final WrappedText reasons = new WrappedText("", 380);
    private final ValuesModel valuesModel = new ValuesModel();
    private final JTable values = new JTable(valuesModel);
    private final DefaultListModel<ScenarioResult.Sent> requestsModel = new DefaultListModel<>();
    private final JList<ScenarioResult.Sent> requests = new JList<>(requestsModel);
    private final MessageView request;
    private final MessageView response;
    private Integer selectedNumber;
    private boolean userPicked;
    private boolean refreshing;
    private ScenarioRunner.Summary summary;
    private String scenarioName = "Scenario";

    ResultsView(MontoyaApi api) {
        super(new BorderLayout());
        this.api = api;
        request = MessageView.request(api);
        response = MessageView.response(api);
        card.add(empty(), EMPTY);
        card.add(results(), RESULTS);
        add(card, BorderLayout.CENTER);
        cards.show(card, EMPTY);
    }

    List<ScenarioResult> rows() { return List.copyOf(all); }

    void begin(String scenarioName) {
        this.scenarioName = scenarioName;
        all.clear();
        selectedNumber = null;
        userPicked = false;
        summary = null;
        refreshRows(false);
        showDetail();
        cards.show(card, RESULTS);
    }

    void add(List<ScenarioResult> rows) {
        if (rows.isEmpty()) return;
        all.addAll(rows);
        Integer previous = selectedNumber;
        selectedNumber = ResultOrder.selection(all, selectedNumber, userPicked);
        refreshRows(false);
        if (!Objects.equals(previous, selectedNumber)) showDetail();
    }

    void finish(ScenarioRunner.Summary summary) {
        this.summary = summary;
        refreshRows(false);
    }

    void selectResult(int number) {
        selectedNumber = number;
        userPicked = true;
        filter.setSelected(false);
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

    private JComponent empty() {
        JPanel empty = new JPanel(new BorderLayout());
        JLabel hint = new JLabel("Results appear here after Test. Every case keeps its requests and values before and after.");
        hint.setForeground(UiPalette.muted());
        hint.setHorizontalAlignment(JLabel.CENTER);
        empty.add(hint, BorderLayout.CENTER);
        return empty;
    }

    private JComponent results() {
        filter.setSelected(false);
        filter.addChangeListener(ignored -> {
            refreshRows(false);
        });
        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 3));
        filters.add(filter);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(false);
        table.setRowHeight(table.getFontMetrics(table.getFont()).getHeight() + 8);
        table.getColumnModel().getColumn(0).setPreferredWidth(38);
        table.getColumnModel().getColumn(1).setPreferredWidth(180);
        table.getColumnModel().getColumn(2).setPreferredWidth(82);
        table.getColumnModel().getColumn(3).setPreferredWidth(300);
        table.getColumnModel().getColumn(2).setCellRenderer(StatusPill.renderer(value -> tone((ScenarioResult.Verdict) value),
                value -> verdict((ScenarioResult.Verdict) value)));
        table.getSelectionModel().addListSelectionListener(event -> {
            if (event.getValueIsAdjusting() || refreshing) return;
            ScenarioResult selected = selected();
            if (selected != null) {
                selectedNumber = selected.number();
                userPicked = true;
            }
            showDetail();
        });
        RowActions.on(table)
                .item("Send to Repeater", this::sendToRepeater).group(MenuGroup.RUN)
                .copy("Copy summary", row -> summary(model.row(row)))
                .install();
        JPanel left = new JPanel(new BorderLayout());
        left.add(filters, BorderLayout.NORTH);
        left.add(new JScrollPane(table), BorderLayout.CENTER);

        reasons.setEditable(false);
        reasons.setOpaque(false);
        values.setFillsViewportHeight(false);
        values.setRowHeight(values.getFontMetrics(values.getFont()).getHeight() + 7);
        requests.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        requests.setCellRenderer(new RequestRenderer());
        requests.addListSelectionListener(event -> { if (!event.getValueIsAdjusting()) showRequest(); });
        JPanel right = new JPanel(new BorderLayout());
        JPanel header = new JPanel(new BorderLayout(6, 0));
        detailTitle.setFont(detailTitle.getFont().deriveFont(Font.BOLD));
        header.add(detailTitle, BorderLayout.CENTER);
        header.add(detailPill, BorderLayout.EAST);
        header.setBorder(BorderFactory.createEmptyBorder(5, 7, 5, 7));
        right.add(header, BorderLayout.NORTH);

        JPanel evidence = new JPanel();
        evidence.setLayout(new javax.swing.BoxLayout(evidence, javax.swing.BoxLayout.Y_AXIS));
        evidence.setBorder(BorderFactory.createEmptyBorder(5, 7, 5, 7));
        evidence.add(section("Reasons"));
        evidence.add(reasons);
        evidence.add(section("Values"));
        JScrollPane valueScroll = new JScrollPane(values);
        valueScroll.setPreferredSize(new Dimension(250, 90));
        valueScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        evidence.add(valueScroll);
        evidence.add(section("Requests"));
        JScrollPane requestList = new JScrollPane(requests);
        requestList.setPreferredSize(new Dimension(250, 105));
        requestList.setAlignmentX(Component.LEFT_ALIGNMENT);
        evidence.add(requestList);

        JTabbedPane messages = new JTabbedPane();
        messages.addTab("Request", request.component());
        messages.addTab("Response", response.component());
        JSplitPane detail = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(evidence), messages);
        detail.setResizeWeight(0.5);
        right.add(detail, BorderLayout.CENTER);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, left, right);
        split.setResizeWeight(0.52);
        return split;
    }

    private void selectNumber(Integer number, boolean scroll) {
        if (number == null) {
            table.clearSelection();
            return;
        }
        for (int row = 0; row < model.getRowCount(); row++) {
            if (model.row(row).number() == number) {
                table.getSelectionModel().setSelectionInterval(row, row);
                if (scroll) table.scrollRectToVisible(table.getCellRect(row, 0, true));
                return;
            }
        }
    }

    private ScenarioResult selected() {
        int row = table.getSelectedRow();
        return row < 0 || row >= model.getRowCount() ? null : model.row(row);
    }

    private void showDetail() {
        ScenarioResult row = selected();
        if (row == null && selectedNumber != null) row = all.stream().filter(result -> result.number() == selectedNumber).findFirst().orElse(null);
        detailTitle.setText(row == null ? "Result" : row.label());
        detailPill.setText(row == null ? "" : verdict(row.verdict()));
        detailPill.setTone(row == null ? UiPalette.Tone.MUTED : tone(row.verdict()));
        reasons.setText(row == null || row.reasons().isEmpty() ? "No problems found." : String.join("\n", row.reasons()));
        reasons.setCaretPosition(0);
        valuesModel.set(row == null ? List.of() : row.values());
        requestsModel.clear();
        if (row != null) row.sent().forEach(requestsModel::addElement);
        if (!requestsModel.isEmpty()) requests.setSelectedIndex(0);
        else showRequest();
    }

    private void showRequest() {
        ScenarioResult.Sent sent = requests.getSelectedValue();
        request.show(sent == null ? "" : sent.request());
        response.show(sent == null ? "" : sent.response());
    }

    private void sendToRepeater() {
        if (api == null) return;
        ScenarioResult.Sent sent = requests.getSelectedValue();
        ScenarioResult result = selected();
        if (sent == null || sent.request() == null || sent.request().isBlank()) return;
        Endpoint endpoint = endpoint(sent.request());
        if (endpoint == null) return;
        HttpService service = HttpService.httpService(endpoint.host(), endpoint.port(), endpoint.secure());
        api.repeater().sendToRepeater(HttpRequest.httpRequest(service, sent.request()),
                "Scenario · " + (result == null ? scenarioName : result.label()));
    }

    static Endpoint endpoint(String request) {
        for (String line : request.split("\\r?\\n")) {
            if (!line.regionMatches(true, 0, "Host:", 0, 5)) continue;
            String value = line.substring(5).strip();
            if (value.isEmpty()) return null;
            String host = value;
            int port = 443;
            if (value.startsWith("[")) {
                int close = value.indexOf(']');
                if (close < 0) return null;
                host = value.substring(1, close);
                if (close + 1 < value.length() && value.charAt(close + 1) == ':') port = port(value.substring(close + 2), 443);
            } else {
                int colon = value.lastIndexOf(':');
                if (colon > 0 && value.indexOf(':') == colon) {
                    host = value.substring(0, colon);
                    port = port(value.substring(colon + 1), 443);
                }
            }
            return new Endpoint(host, port, port != 80);
        }
        return null;
    }

    private static int port(String text, int fallback) {
        try { return Integer.parseInt(text); } catch (RuntimeException ignored) { return fallback; }
    }

    private static String summary(ScenarioResult result) {
        if (result == null) return "";
        return "#" + result.number() + " " + result.label() + " — " + verdict(result.verdict())
                + (result.reasons().isEmpty() ? "" : "\n" + String.join("\n", result.reasons()));
    }

    private static JLabel section(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setBorder(BorderFactory.createEmptyBorder(6, 0, 3, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private static String verdict(ScenarioResult.Verdict verdict) {
        return switch (verdict) { case PROVEN -> "Proven"; case CHECK -> "Check"; case NO_ANSWER -> "No answer"; case OK -> "OK"; };
    }

    private static UiPalette.Tone tone(ScenarioResult.Verdict verdict) {
        return switch (verdict) { case PROVEN -> UiPalette.Tone.BAD; case CHECK, NO_ANSWER -> UiPalette.Tone.WARN; case OK -> UiPalette.Tone.OK; };
    }

    record Endpoint(String host, int port, boolean secure) { }

    private final class ResultModel extends AbstractTableModel {
        private List<ScenarioResult> shown = List.of();
        void refresh() {
            shown = ResultOrder.ordered(all.stream().filter(row -> !Boolean.TRUE.equals(filter.getSelected())
                    || row.verdict() != ScenarioResult.Verdict.OK).toList());
            fireTableDataChanged();
        }
        ScenarioResult row(int row) { return row < 0 || row >= shown.size() ? null : shown.get(row); }
        @Override public int getRowCount() { return shown.size(); }
        @Override public int getColumnCount() { return 4; }
        @Override public String getColumnName(int column) { return new String[]{"#", "Case", "Result", "What happened"}[column]; }
        @Override public Class<?> getColumnClass(int column) { return column == 2 ? ScenarioResult.Verdict.class : Object.class; }
        @Override public Object getValueAt(int row, int column) {
            ScenarioResult result = shown.get(row);
            return switch (column) {
                case 0 -> result.number();
                case 1 -> result.label();
                case 2 -> result.verdict();
                default -> result.reasons().isEmpty() ? "No problems found" : result.reasons().getFirst();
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

    private static final class RequestRenderer extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                 boolean selected, boolean focus) {
            ScenarioResult.Sent sent = (ScenarioResult.Sent) value;
            String status = sent.problem() != null && !sent.problem().isBlank() ? "not sent"
                    : sent.dropped() ? "dropped" : String.valueOf(sent.status());
            JLabel label = (JLabel) super.getListCellRendererComponent(list,
                    (index + 1) + ". " + sent.step() + " · " + sent.who() + " · " + status, index, selected, focus);
            label.setToolTipText(Tooltips.text(sent.problem()));
            return label;
        }
    }

    private interface MessageView {
        Component component();
        void show(String raw);

        static MessageView request(MontoyaApi api) {
            if (api == null) return text();
            HttpRequestEditor editor = api.userInterface().createHttpRequestEditor(EditorOptions.READ_ONLY);
            return new MessageView() {
                @Override public Component component() { return editor.uiComponent(); }
                @Override public void show(String raw) { editor.setRequest(HttpRequest.httpRequest(raw == null ? "" : raw)); }
            };
        }

        static MessageView response(MontoyaApi api) {
            if (api == null) return text();
            HttpResponseEditor editor = api.userInterface().createHttpResponseEditor(EditorOptions.READ_ONLY);
            return new MessageView() {
                @Override public Component component() { return editor.uiComponent(); }
                @Override public void show(String raw) { editor.setResponse(HttpResponse.httpResponse(raw == null ? "" : raw)); }
            };
        }

        private static MessageView text() {
            JTextArea area = new JTextArea();
            area.setEditable(false);
            area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, area.getFont().getSize()));
            JScrollPane pane = new JScrollPane(area);
            pane.setBorder(new ThemeBorder(1, 0, 0, 0, UiPalette::line));
            return new MessageView() {
                @Override public Component component() { return pane; }
                @Override public void show(String raw) { area.setText(raw == null ? "" : raw); area.setCaretPosition(0); }
            };
        }
    }
}
