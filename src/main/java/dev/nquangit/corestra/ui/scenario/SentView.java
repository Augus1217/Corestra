package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;
import burp.api.montoya.http.HttpService;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.editor.EditorOptions;
import burp.api.montoya.ui.editor.HttpRequestEditor;
import burp.api.montoya.ui.editor.HttpResponseEditor;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.ui.component.MenuGroup;
import dev.nquangit.corestra.ui.component.RowActions;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Font;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** The requests of one call or case: a list, and the request and response of the selected one. */
final class SentView {
    private final MontoyaApi api;
    private final DefaultListModel<ScenarioResult.Sent> model = new DefaultListModel<>();
    final JList<ScenarioResult.Sent> list = new JList<>(model);
    /** Request and response of the selected one, below a line that says why one of them is empty. */
    final JPanel messages = new JPanel(new BorderLayout());
    private final JTabbedPane tabs = new JTabbedPane();
    final WrappedText empty = new WrappedText("");
    private final MessageView request;
    private final MessageView response;
    private final Supplier<String> caption;
    /** Asks what the answer of a request means; null = not offered. */
    Consumer<ScenarioResult.Sent> meaning;

    private NormalDiffView normal;

    /** @param caption name of the Repeater tab a request is sent to */
    SentView(MontoyaApi api, Supplier<String> caption) {
        this.api = api;
        this.caption = caption;
        request = MessageView.request(api);
        response = MessageView.response(api);
        tabs.addTab("Request", request.component());
        tabs.addTab("Response", response.component());
        empty.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        empty.setVisible(false);
        messages.add(empty, BorderLayout.NORTH);
        messages.add(tabs, BorderLayout.CENTER);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new Renderer());
        list.addListSelectionListener(event -> { if (!event.getValueIsAdjusting()) showSelected(); });
        RowActions.on(list).item("Send to Repeater", this::sendToRepeater).group(MenuGroup.RUN)
                .item("What does this answer mean?…", () -> meaning.accept(list.getSelectedValue())).group(MenuGroup.EDIT)
                .hiddenWhen(() -> meaning == null || list.getSelectedValue() == null || list.getSelectedValue().status() <= 0).install();
    }

    /** Adds a page that compares the answer with the one in the normal run. */
    void compareWith(java.util.function.Function<ScenarioResult.Sent, dev.nquangit.corestra.scenario.NormalRun> found) {
        normal = new NormalDiffView(api, found);
        tabs.addTab("Vs normal run", normal);
        tabs.addChangeListener(event -> compare());
    }

    /** Only while it is looked at. */
    private void compare() { if (normal != null && tabs.getSelectedComponent() == normal) normal.show(list.getSelectedValue()); }

    void show(List<ScenarioResult.Sent> sent, int focus) {
        model.clear();
        model.addAll(sent);
        if (sent.isEmpty()) { showSelected(); return; }
        list.setSelectedIndex(focus);
        list.ensureIndexIsVisible(focus);
    }

    private void showSelected() {
        ScenarioResult.Sent sent = list.getSelectedValue();
        request.show(sent == null ? "" : sent.request());
        response.show(sent == null ? "" : sent.response());
        empty.setText(sent == null ? "" : whyEmpty(sent));
        empty.setVisible(!empty.getText().isEmpty());
        compare();
        messages.revalidate();
    }

    /** Why the request or the response has no text; blank = both are there. */
    static String whyEmpty(ScenarioResult.Sent sent) {
        if (sent.dropped()) return "The text of this request and its answer was not kept, to save memory. Run the case again to see it.";
        String why = sent.problem().isBlank() ? "" : ": " + sent.problem();
        return sent.request().isBlank() ? "Not sent" + why : sent.response().isBlank() ? "No answer" + why : "";
    }

    void sendToRepeater() {
        ScenarioResult.Sent sent = list.getSelectedValue();
        if (api == null || sent == null) return;
        if (sent.request().isBlank() || sent.origin().isBlank()) {
            Toast.warn(list, sent.origin().isBlank() ? "The target of this request is not known" : "This request was not kept");
            return;
        }
        api.repeater().sendToRepeater(HttpRequest.httpRequest(HttpService.httpService(sent.origin()), sent.request()), "Scenario · " + caption.get());
    }

    private static final class Renderer extends DefaultListCellRenderer {
        @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
            ScenarioResult.Sent sent = (ScenarioResult.Sent) value;
            String status = sent.status() > 0 ? String.valueOf(sent.status()) : sent.request().isBlank() && !sent.dropped() ? "not sent" : "no answer";
            JLabel label = (JLabel) super.getListCellRendererComponent(list, (index + 1) + ". " + sent.step() + " · " + sent.whom() + " · " + status + (sent.answer().isBlank() ? "" : " · " + sent.answer())
                    + (sent.dropped() ? " · text not kept" : ""), index, selected, focus);
            label.setToolTipText(Tooltips.text(sent.at() > 0 ? "Sent " + dev.nquangit.corestra.scenario.ScenarioReport.time(sent.at()) + ", answered in " + sent.millis() + " ms" + (sent.problem().isBlank() ? "" : "\n" + sent.problem()) : sent.problem()));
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
                @Override public void show(String raw) { editor.setRequest(HttpRequest.httpRequest(raw)); }
            };
        }

        static MessageView response(MontoyaApi api) {
            if (api == null) return text();
            HttpResponseEditor editor = api.userInterface().createHttpResponseEditor(EditorOptions.READ_ONLY);
            return new MessageView() {
                @Override public Component component() { return editor.uiComponent(); }
                @Override public void show(String raw) { editor.setResponse(HttpResponse.httpResponse(raw)); }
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
                @Override public void show(String raw) { area.setText(raw); area.setCaretPosition(0); }
            };
        }
    }
}
