package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.http.message.HttpHeader;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.http.message.responses.HttpResponse;
import burp.api.montoya.ui.contextmenu.MessageEditorHttpRequestResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.TextNode;
import dev.nquangit.corestra.http.WireText;
import dev.nquangit.corestra.http.extract.ContentDecoding;
import dev.nquangit.corestra.integration.calls.CallHeaders;
import dev.nquangit.corestra.integration.calls.CallPlaceholders;
import dev.nquangit.corestra.integration.calls.CallPlan;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.ui.component.FilterField;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.JsonPathCompletion;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.ShrinkingGridBagLayout;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.AbstractAction;
import javax.swing.DefaultListCellRenderer;
import javax.swing.DefaultListModel;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;

/** Writes or changes a header that calls a project function around the request open in a Burp editor. */
public final class CallDialog {
    public static final String BEFORE = "Call a function before sending…", AFTER = "Call a function after the response…";
    /** Leaves of a large body, and what is shown of a value. */
    private static final int MAX_FIELDS = 300, MAX_VALUE = 80;

    private final Supplier<List<ProjectFunction>> functions;
    private final Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven;
    private final Supplier<String> key;
    private final Runnable openFunctions;

    /**
     * @param notGiven      what goes out for a parameter a call leaves out ({@link CallPlan#of})
     * @param key           the key of this project
     * @param openFunctions shows where functions are made
     */
    public CallDialog(Supplier<List<ProjectFunction>> functions, Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven, Supplier<String> key, Runnable openFunctions) {
        this.functions = Objects.requireNonNull(functions);
        this.notGiven = Objects.requireNonNull(notGiven);
        this.key = Objects.requireNonNull(key);
        this.openFunctions = Objects.requireNonNull(openFunctions);
    }

    public void open(Component anchor, MessageEditorHttpRequestResponse editor, boolean before) {
        List<ProjectFunction> all = functions.get();
        if (all.isEmpty()) {
            if (MessageDialogs.ask(anchor, "This project has no function yet. A function is a flow with a name, values that go in and values that come out,"
                    + " for example create_order(amount) → id.", "No function to call", "Open Functions", "Close")) openFunctions.run();
            return;
        }
        HttpRequest request = editor.requestResponse().request();
        Form form = new Form(before, all, notGiven, lines(request), atCaret(request, editor), request, editor.requestResponse().response(), key.get());
        while (FormDialogs.showForm(anchor, form, before ? "Call a function before sending" : "Call a function after the response", "scenario.call",
                "Write the header")) {
            if (form.refused()) continue;
            try { editor.setRequest(written(request, form.lines())); }
            catch (RuntimeException readOnly) { // what was typed stays on the screen
                form.fail("This editor cannot be changed. Send the request to Repeater and add the call there.");
                continue;
            }
            Toast.success(anchor, (before ? "Before: " : "After: ") + form.shown());
            return;
        }
    }

    /** A header of {@code request} that calls something, as it stands there. */
    record Line(String header, String value) {
        boolean before() { return CallHeaders.BEFORE.equalsIgnoreCase(header); }

        /** The call, or null when it cannot be read. */
        CallHeaders.Call call() {
            try { return CallHeaders.read(before(), value); } catch (IllegalArgumentException unreadable) { return null; }
        }
    }

    static List<Line> lines(HttpRequest request) {
        return request.headers().stream().filter(header -> CallHeaders.isCall(header.name())).map(header -> new Line(header.name(), header.value())).toList();
    }

    /** {@code request} with exactly these calls, in this order. */
    static HttpRequest written(HttpRequest request, List<Line> lines) {
        HttpRequest changed = CallHeaders.strip(request);
        for (Line line : lines) changed = changed.withAddedHeader(line.header(), line.value());
        return changed;
    }

    /** The value of the header the caret stands in, or "". */
    private static String atCaret(HttpRequest request, MessageEditorHttpRequestResponse editor) {
        try {
            String raw = request.toString();
            int caret = Math.min(editor.caretPosition(), raw.length());
            int start = raw.lastIndexOf('\n', caret - 1) + 1, end = raw.indexOf('\n', caret);
            String line = raw.substring(start, end < 0 ? raw.length() : end).strip();
            return line.substring(line.indexOf(':') + 1).strip();
        } catch (RuntimeException unknown) { return ""; }
    }

    /** One value that can be put into a field. */
    record Value(String placeholder, String now) {
        @Override public String toString() { return placeholder + (now.isBlank() ? "" : "    " + now); }
    }

    static final class Form extends JPanel {
        final JComboBox<Object> which = new JComboBox<>();
        final JComboBox<ProjectFunction> function;
        final JTextField name = new JTextField(20);
        final Map<String, ArgumentField> fields = new LinkedHashMap<>();
        final DefaultListModel<Value> model = new DefaultListModel<>();
        final JList<Value> values = new JList<>(model);
        final WrappedText preview = new WrappedText("", 620), problem = new WrappedText("", 620), usage = new WrappedText("", 460);
        /** The rows of the form; those from {@link #firstParam} on belong to the picked function. */
        private final JPanel head = new JPanel(new ShrinkingGridBagLayout());
        private final int firstParam;
        private final JPanel usable = new JPanel(new BorderLayout(0, 4));
        private final FilterField filter;
        private final boolean before;
        private final String key;
        private final List<ProjectFunction> functions;
        private final Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven;
        private final List<Line> existing;
        private final HttpRequest request;
        private final HttpResponse response;
        /** Arguments as they were read, with the text shown for them: an untouched object stays an object. */
        private final Map<String, JsonNode> read = new LinkedHashMap<>();
        private final Map<String, String> readAs = new LinkedHashMap<>();
        /** Every argument text of the picked call, also of parameters the picked function does not have. */
        private final Map<String, String> typed = new LinkedHashMap<>();
        private List<Value> all = List.of();
        private JTextField target;
        private String suggested = "";
        private boolean loading, tried;

        Form(boolean before, List<ProjectFunction> functions, Function<ProjectFunction, Map<String, FunctionSlots.NotGiven>> notGiven, List<Line> existing, String atCaret, HttpRequest request, HttpResponse response, String key) {
            super(new BorderLayout(0, 8));
            this.before = before; this.functions = List.copyOf(functions); this.notGiven = notGiven; this.existing = List.copyOf(existing); this.request = request; this.response = response; this.key = key;
            function = new JComboBox<>(functions.toArray(ProjectFunction[]::new));
            function.setRenderer(new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                    return super.getListCellRendererComponent(list, value instanceof ProjectFunction one ? ScenariosPanel.signature(one) : "Choose a function", index, selected, focus);
                }
            });
            which.addItem("New call");
            existing.stream().filter(line -> line.before() == before && line.call() != null).forEach(which::addItem);
            which.setRenderer(new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected, boolean focus) {
                    return super.getListCellRendererComponent(list, value instanceof Line line ? "Change " + line.call().shown() : value, index, selected, focus);
                }
            });

            int row = 0;
            if (which.getItemCount() > 1) add(head, row++, new JLabel("Call"), which);
            add(head, row++, new JLabel("Function"), function);
            add(head, row++, new JLabel("Name"), name);
            usage.setForeground(UiPalette.muted());
            add(head, row++, null, usage);
            firstParam = row;
            JPanel top = new JPanel(new BorderLayout(0, 8));
            WrappedText order = new WrappedText(before ? "Runs before the request leaves, calls from top to bottom. When a call fails, the request is not sent."
                    : "Runs when the response is there, also after an error. What it gave is in the response header " + CallHeaders.RESULT + ".", 620);
            order.setForeground(UiPalette.muted());
            top.add(order, BorderLayout.NORTH);
            top.add(head, BorderLayout.CENTER);
            add(top, BorderLayout.NORTH);

            filter = new FilterField("Filter values", usable, text -> filter());
            FormDialogs.pickOnly(filter);
            values.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            values.setVisibleRowCount(7);
            values.setPrototypeCellValue(new Value("{{response.header.Content-Security-Policy}}", "a value of usual length"));
            values.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent event) {
                    int index = values.locationToIndex(event.getPoint());
                    if (SwingUtilities.isLeftMouseButton(event) && index >= 0 && values.getCellBounds(index, index).contains(event.getPoint())) insert(model.get(index));
                }
            });
            values.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "corestra.insert");
            values.getActionMap().put("corestra.insert", new AbstractAction() {
                @Override public void actionPerformed(ActionEvent event) { if (values.getSelectedValue() != null) insert(values.getSelectedValue()); }
            });
            JPanel title = new JPanel(new BorderLayout(8, 0));
            JLabel usableTitle = new JLabel("Values you can use: click one to put it where the caret is");
            usableTitle.setLabelFor(values);
            title.add(usableTitle, BorderLayout.CENTER);
            title.add(filter, BorderLayout.EAST);
            usable.add(title, BorderLayout.NORTH);
            usable.add(new JScrollPane(values), BorderLayout.CENTER);
            add(usable, BorderLayout.CENTER);

            JPanel bottom = new JPanel(new BorderLayout(0, 6));
            problem.setForeground(UiPalette.Tone.BAD.foreground());
            problem.setVisible(false);
            bottom.add(preview, BorderLayout.NORTH);
            bottom.add(problem, BorderLayout.SOUTH);
            add(bottom, BorderLayout.SOUTH);

            which.addActionListener(event -> load());
            function.addActionListener(event -> { if (!loading) rebuild(); });
            name.getDocument().addDocumentListener(onChange());
            for (int i = 1; i < which.getItemCount(); i++) if (((Line) which.getItemAt(i)).value().equals(atCaret)) which.setSelectedIndex(i);
            load();
        }

        /** Shows the picked call, or an empty one. */
        private void load() {
            loading = true;
            read.clear();
            readAs.clear();
            typed.clear();
            fields.clear();
            tried = false;
            CallHeaders.Call call = which.getSelectedItem() instanceof Line line ? line.call() : null;
            if (call == null) function.setSelectedIndex(0);
            else { // a deleted function is shown as "Choose a function", never as another one
                function.setSelectedItem(functions.stream().filter(one -> one.name().equals(call.function())).findFirst().orElse(null));
                read.putAll(call.args());
                call.texts().forEach((param, text) -> readAs.put(param, ArgumentField.typed(text)));
                typed.putAll(readAs);
            }
            suggested = call == null ? "" : null;
            name.setText(call == null ? "" : call.name());
            loading = false;
            rebuild();
        }

        private ProjectFunction picked() { return (ProjectFunction) function.getSelectedItem(); }

        /** One field per parameter of the picked function; a text stays for every function that has its parameter. */
        private void rebuild() {
            fields.forEach((param, field) -> typed.put(param, field.getText()));
            if (suggested != null && name.getText().equals(suggested)) name.setText(suggested = suggestion());
            fields.clear();
            GridBagLayout grid = (GridBagLayout) head.getLayout();
            for (Component old : head.getComponents()) if (grid.getConstraints(old).gridy >= firstParam) head.remove(old);
            target = null;
            int row = firstParam;
            Map<String, FunctionSlots.NotGiven> left = picked() == null ? Map.of() : notGiven.apply(picked());
            if (picked() != null) for (String param : picked().params().keySet()) {
                ArgumentField field = new ArgumentField(param, typed.getOrDefault(param, ""), left.get(param), 34);
                if (read.containsKey(param) && typed.get(param).equals(readAs.get(param))) readAs.put(param, field.getText()); // as the field shows it
                field.getDocument().addDocumentListener(onChange());
                field.addFocusListener(new FocusAdapter() { @Override public void focusGained(FocusEvent event) { target = field; } });
                JLabel label = new JLabel(param);
                label.setToolTipText(Tooltips.text(param));
                add(head, row++, label, field);
                fields.put(param, field);
                if (target == null) target = field;
            }
            if (!left.isEmpty()) {
                WrappedText how = new WrappedText(ArgumentField.HOW, 460);
                how.setForeground(UiPalette.muted());
                add(head, row, null, how);
            }
            usable.setVisible(!fields.isEmpty());
            all = usable(before, earlier(), request, response);
            filter.setVisible(all.size() >= FilterField.FROM);
            filter();
            changed();
            revalidate();
            repaint();
        }

        /** "order" for create_order, unique among the calls of the request. */
        private String suggestion() {
            if (picked() == null) return "";
            String[] words = picked().name().replaceAll("[^A-Za-z0-9]+", " ").strip().split(" ");
            String base = words[words.length - 1];
            if (CallHeaders.nameProblem(base) != null) base = before ? "before" : "after";
            base = base.substring(0, 1).toLowerCase(Locale.ROOT) + base.substring(1);
            List<String> taken = others().stream().map(Line::call).filter(Objects::nonNull).map(call -> call.name().toLowerCase(Locale.ROOT)).toList();
            String free = base;
            for (int i = 2; taken.contains(free.toLowerCase(Locale.ROOT)); i++) free = base + i;
            return free;
        }

        private List<Line> others() { return existing.stream().filter(line -> line != which.getSelectedItem()).toList(); }

        /** The calls that have run when this one does. */
        private Map<String, ProjectFunction> earlier() {
            Map<String, ProjectFunction> known = new LinkedHashMap<>();
            for (boolean kind : before ? new boolean[]{true} : new boolean[]{true, false}) for (Line line : existing) {
                if (line == which.getSelectedItem()) { if (kind == before) break; else continue; }
                CallHeaders.Call call = line.call();
                if (call == null || line.before() != kind) continue;
                functions.stream().filter(one -> one.name().equals(call.function())).findFirst().ifPresent(one -> known.put(call.name(), one));
            }
            return known;
        }

        private void filter() {
            List<Value> shown = all.stream().filter(value -> value.toString().toLowerCase(Locale.ROOT).contains(filter.filter())).toList();
            model.clear();
            model.addAll(shown);
            filter.setCount(shown.size(), all.size());
        }

        private void insert(Value value) {
            if (target == null) return;
            target.replaceSelection(value.placeholder());
            target.requestFocusInWindow();
        }

        private DocumentListener onChange() {
            return new DocumentListener() {
                @Override public void insertUpdate(DocumentEvent event) { changed(); }
                @Override public void removeUpdate(DocumentEvent event) { changed(); }
                @Override public void changedUpdate(DocumentEvent event) { }
            };
        }

        private void changed() {
            if (loading) return;
            preview.setText(picked() == null ? "" : (before ? CallHeaders.BEFORE : CallHeaders.AFTER) + ": " + value());
            String own = name.getText().strip();
            List<String> results = picked() == null ? List.of() : List.copyOf(picked().returns().keySet());
            usage.setText(own.isEmpty() ? "" : results.isEmpty() ? "It gives nothing back." : (before ? "The request and later calls can use " : "Later calls can use ")
                    + String.join(", ", results.stream().map(result -> "{{" + own + "." + result + "}}").toList()));
            if (tried) show(problem());
        }

        /** The header value as it will be written. */
        String value() {
            Map<String, JsonNode> args = new LinkedHashMap<>();
            fields.forEach((param, field) -> {
                if (read.containsKey(param) && field.getText().equals(readAs.get(param))) args.put(param, read.get(param));
                else if (field.argument() != null) args.put(param, TextNode.valueOf(field.argument()));
            });
            return CallHeaders.write(key, name.getText().strip(), picked().name(), args);
        }

        String shown() { return name.getText().strip() + " = " + picked().name(); }

        /** The calls of the request with this one. */
        List<Line> lines() {
            Line mine = new Line(before ? CallHeaders.BEFORE : CallHeaders.AFTER, value());
            List<Line> lines = new ArrayList<>(existing);
            int at = lines.indexOf(which.getSelectedItem());
            if (at < 0) lines.add(mine); else lines.set(at, mine);
            return lines;
        }

        /** Why the header cannot be written, or null. */
        String problem() {
            if (picked() == null) return "Choose a function.";
            if (name.getText().isBlank()) return "Give the call a name, such as order.";
            String wrong = CallHeaders.nameProblem(name.getText().strip());
            if (wrong != null) return wrong + ".";
            List<String> with = new ArrayList<>(), without = new ArrayList<>();
            CallPlan.of(calls(lines()), functions, notGiven, List.of(), with);
            CallPlan.of(calls(others()), functions, notGiven, List.of(), without);
            with.removeAll(without); // mistakes of the other calls are not this one's
            return with.isEmpty() ? null : with.getFirst() + ".";
        }

        private static List<CallHeaders.Call> calls(List<Line> lines) { return lines.stream().map(Line::call).filter(Objects::nonNull).toList(); }

        boolean refused() {
            tried = true;
            String why = problem();
            show(why);
            return why != null;
        }

        void fail(String why) { show(why); }

        private void show(String why) {
            problem.setText(Objects.requireNonNullElse(why, ""));
            problem.setVisible(why != null);
            revalidate();
        }

        private static void add(JPanel panel, int row, JLabel label, JComponent field) {
            GridBagConstraints left = new GridBagConstraints();
            left.gridx = 0; left.gridy = row; left.anchor = GridBagConstraints.WEST; left.insets = new Insets(3, 0, 3, 10);
            if (label != null) { panel.add(label, left); label.setLabelFor(field); }
            GridBagConstraints right = new GridBagConstraints();
            right.gridx = 1; right.gridy = row; right.weightx = 1; right.fill = GridBagConstraints.HORIZONTAL; right.insets = new Insets(3, 0, 3, 0);
            panel.add(field, right);
        }
    }

    /** What an argument can take: results of earlier calls, then parts of the request, then of the response shown now. */
    static List<Value> usable(boolean before, Map<String, ProjectFunction> earlier, HttpRequest request, HttpResponse response) {
        List<Value> values = new ArrayList<>();
        earlier.forEach((name, function) -> function.returns().keySet().forEach(result -> values.add(new Value("{{" + name + "." + result + "}}", "from " + function.name()))));
        if (!before) {
            values.add(new Value("{{response.status}}", response == null ? "" : String.valueOf(response.statusCode())));
            if (response != null) {
                body(values, "response", response.headers(), response.bodyToString());
                response.headers().stream().filter(header -> header.name().equalsIgnoreCase("Set-Cookie") && header.value().indexOf('=') > 0).forEach(header -> {
                    String pair = header.value().split(";", 2)[0];
                    values.add(new Value("{{response.cookie." + pair.substring(0, pair.indexOf('=')).strip() + "}}", cut(pair.substring(pair.indexOf('=') + 1))));
                });
                headers(values, "response", response.headers());
            } else values.add(new Value("{{response.json.<path>}}", "send the request once to see its fields here"));
            values.add(new Value("{{response.body}}", "the whole body"));
        }
        body(values, "request", request.headers(), request.bodyToString());
        headers(values, "request", request.headers());
        return values.stream().distinct().filter(value -> CallPlaceholders.shown(value.placeholder()).equals(List.of(value.placeholder())) && value.placeholder().indexOf('|') < 0).toList();
    }

    private static void body(List<Value> values, String of, List<HttpHeader> headers, String body) {
        String encoding = headers.stream().filter(header -> header.name().equalsIgnoreCase("Content-Encoding")).map(HttpHeader::value).findFirst().orElse("");
        JsonPathCompletion.candidates(WireText.readable(ContentDecoding.text(Objects.requireNonNullElse(body, ""), encoding))).stream()
                .filter(field -> !field.preview().matches("(?s)\\{\\d+ fields}|\\[\\d+ items]|.*\\{\\{.*")).limit(MAX_FIELDS)
                .forEach(field -> values.add(new Value("{{" + of + ".json." + field.render(JsonPathCompletion.Dialect.INJECT, "") + "}}", cut(field.preview()))));
    }

    private static void headers(List<Value> values, String of, List<HttpHeader> headers) {
        headers.stream().filter(header -> !CallHeaders.isCall(header.name()) && !header.name().equalsIgnoreCase(CallHeaders.RESULT) && !header.name().startsWith(":") && !header.name().equalsIgnoreCase("Set-Cookie")
                        && !header.value().contains("{{"))
                .forEach(header -> values.add(new Value("{{" + of + ".header." + header.name() + "}}", cut(header.value()))));
    }

    private static String cut(String value) {
        String line = WireText.readable(value).replaceAll("\\s+", " ");
        return line.length() <= MAX_VALUE ? line : line.substring(0, MAX_VALUE) + "…";
    }
}
