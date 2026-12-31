package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.http.message.HttpRequestResponse;
import burp.api.montoya.http.message.requests.HttpRequest;
import burp.api.montoya.ui.contextmenu.MessageEditorHttpRequestResponse;
import dev.nquangit.corestra.diagnostics.CorestraLog;
import dev.nquangit.corestra.flow.FlowDefinition;
import dev.nquangit.corestra.integration.calls.CallHeaders;
import dev.nquangit.corestra.scenario.FunctionSlots;
import dev.nquangit.corestra.scenario.LiveList;
import dev.nquangit.corestra.scenario.ManyValues;
import dev.nquangit.corestra.scenario.ProjectFunction;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioFlows;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.scenario.ScenarioProject;
import dev.nquangit.corestra.scenario.ScenarioSetup;
import dev.nquangit.corestra.scenario.ScenarioTest;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.FormDialogs;
import dev.nquangit.corestra.ui.component.MessageDialogs;
import dev.nquangit.corestra.ui.component.SegmentedControl;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.WrapLayout;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Makes a test out of one request in Repeater: one value of a list per case in the place that is marked, with the calls the request already has. */
public final class ManyValuesDialog {
    public static final String MENU = "Run with many values…";
    /** Group of Manual Testing that gets the flows made here. */
    static final String GROUP = "From Repeater";

    /** Whose session the request has; {@code problem} = why it cannot be told. */
    public record Sender(String profileId, String problem) { }
    /** What the dialog gives back. @param flow the flow to store first; null = it is there already */
    record Made(FlowDefinition flow, HttpRequestResponse pair, ProjectFunction main, ScenarioTest test, boolean run) { }

    private final ScenarioProject project;
    private final ScenarioFlows flows;
    private final Supplier<List<ScenariosPanel.Person>> people;
    /** Lists read with the people chosen in the dialog. */
    private final Function<Supplier<ScenarioSetup>, ListBox.Source> source;
    private final java.util.function.BiConsumer<Made, Component> done;
    private volatile Function<HttpRequest, Sender> sender = request -> new Sender("", "");
    private volatile Supplier<String> key = () -> "";
    private volatile Function<HttpRequestResponse, FlowDefinition> capture = pair -> { throw new IllegalStateException("Not ready yet"); };

    ManyValuesDialog(ScenarioProject project, ScenarioFlows flows, Supplier<List<ScenariosPanel.Person>> people, Function<Supplier<ScenarioSetup>, ListBox.Source> source, java.util.function.BiConsumer<Made, Component> done) {
        this.project = project; this.flows = flows; this.people = people; this.source = source; this.done = done;
    }
    /**
     * @param capture a request as a flow of Manual Testing with one step, not stored
     * @param key     the key of this project in the calls of a request
     */
    void connect(Function<HttpRequest, Sender> sender, Function<HttpRequestResponse, FlowDefinition> capture, Supplier<String> key) { this.sender = sender; this.capture = capture; this.key = key; }

    /** One place a value can go to. {@code marked} = only the marked part of the text there. */
    record Place(FunctionSlots.Choice choice, String now, boolean marked) {
        @Override public String toString() { return (marked ? "The marked text" : choice.slot().kind().equals("REQUEST_PATH_PART") ? choice.label().substring(choice.label().lastIndexOf("Path · ")) : choice.label().substring(choice.label().lastIndexOf(" · ") + 1).replaceFirst("^· ", "")) + "   now " + ChooserPopup.clip(now.isEmpty() ? "empty" : now, 40); }
    }
    /** The request read once: its flow with the marked text as a variable or without, and its calls. */
    record Source(HttpRequestResponse pair, FlowDefinition flow, FlowDefinition markedFlow, List<Place> places, int chosen, List<ManyValues.Step> before, List<ManyValues.Step> after, Map<String, String> filled, List<String> remarks) { }

    /** What a call before each value gives, for a place of the request. */
    record Given(ManyValues.Step step, String result) {
        String name() { return (step.name().isBlank() ? ManyValues.word(step.function().name()) : step.name()) + "." + ManyValues.word(result); }
        @Override public String toString() { return name(); }
    }

    static final String MARKED = "value";
    private static final Pattern CALLED = Pattern.compile("\\{\\{\\s*([A-Za-z][A-Za-z0-9_]*\\.[^{}|]+?)\\s*(\\|[^{}]*)?}}");

    public void open(Component anchor, MessageEditorHttpRequestResponse editor) {
        Source source;
        try { source = read(editor.requestResponse(), editor.selectionOffsets().map(range -> new int[]{range.startIndexInclusive(), range.endIndexExclusive()}).orElse(null), capture, project.functions(), key.get()); }
        catch (RuntimeException broken) {
            MessageDialogs.showMessageDialog(anchor, broken.getMessage() == null ? CorestraLog.describe(broken) : broken.getMessage(), MENU, JOptionPane.WARNING_MESSAGE);
            return;
        }
        Sender from = sender.apply(editor.requestResponse().request());
        show(anchor, new Form(source, null, null, from));
    }

    /** Opens the same dialog on a test that was made here. */
    void change(Component anchor, ScenarioTest test) {
        ManyValues many = ManyValues.of(test, project::function);
        if (many == null) { MessageDialogs.showMessageDialog(anchor, "This test cannot be changed here: one of its functions was deleted or it was changed elsewhere.", MENU, JOptionPane.WARNING_MESSAGE); return; }
        show(anchor, new Form(null, many, test, new Sender(test.setup().me(), "")));
    }

    static boolean madeHere(ScenarioTest test, Function<String, Optional<ProjectFunction>> functions) { return test != null && ManyValues.of(test, functions) != null; }

    private void show(Component anchor, Form form) {
        FormDialogs.offerAlso(form, form.old == null ? "Prepare only" : "Save only");
        FormDialogs.startAt(form, form.values.start());
        if (form.source != null && form.values.start() != null) form.values.start().selectAll(); // the value of the request: typing takes its place
        while (FormDialogs.showForm(anchor, form, MENU.replace("…", ""), "scenario.many", "Run")) {
            String problem = form.problem();
            if (!problem.isEmpty()) { MessageDialogs.showMessageDialog(anchor, problem, MENU, JOptionPane.WARNING_MESSAGE); continue; }
            form.stop();
            done.accept(form.made(!FormDialogs.also(form)), anchor);
            return;
        }
        form.stop();
    }

    /** Reads the request, off no network. @param marked start and end of the marked bytes, or null */
    static Source read(HttpRequestResponse pair, int[] marked, Function<HttpRequestResponse, FlowDefinition> capture, List<ProjectFunction> functions, String key) {
        List<String> remarks = new ArrayList<>();
        List<ManyValues.Step> before = new ArrayList<>(), after = new ArrayList<>();
        java.util.Set<String> given = new java.util.HashSet<>();
        for (CallDialog.Line line : CallDialog.lines(pair.request())) {
            CallHeaders.Call call = line.call();
            ProjectFunction function = call == null ? null : functions.stream().filter(each -> each.name().equals(call.function())).findFirst().orElse(null);
            if (function == null) { remarks.add("Not taken over: " + line.value() + (call == null ? " (it cannot be read)" : " (no such function)")); continue; }
            (call.before() ? before : after).add(new ManyValues.Step(function, call.name(), call.texts()));
            if (!call.key().equals(key)) remarks.add("Written for another project: " + line.value() + ". It calls " + function.name() + " of this one now");
            if (call.before()) function.returns().keySet().forEach(result -> given.add(call.name() + "." + result));
        }
        HttpRequest request = CallHeaders.strip(pair.request());
        HttpRequestResponse plain = HttpRequestResponse.httpRequestResponse(request, pair.response());
        FlowDefinition flow = capture.apply(plain);
        Map<String, String> filled = new LinkedHashMap<>();
        Matcher called = CALLED.matcher(request.toString());
        while (called.find()) if (given.contains(called.group(1).strip())) filled.put(called.group(1).strip(), "{{" + called.group(1).strip() + "}}");
        List<Place> places = new ArrayList<>();
        Function<ProjectFunction.Slot, String> captured = FunctionSlots.capturedTexts(flow);
        for (FunctionSlots.Choice choice : FunctionSlots.params(flow, true)) if (!choice.slot().isVariable()) places.add(new Place(choice, dev.nquangit.corestra.http.WireText.readable(captured.apply(choice.slot())), false));
        String text = "";
        FlowDefinition markedFlow = null;
        if (marked != null && marked[1] > marked[0]) {
            byte[] raw = pair.request().toByteArray().getBytes();
            byte[] part = java.util.Arrays.copyOfRange(raw, Math.min(marked[0], raw.length), Math.min(marked[1], raw.length));
            text = new String(part, java.nio.charset.StandardCharsets.UTF_8);
            byte[] all = new byte[raw.length - part.length + MARKED.length() + 4];
            System.arraycopy(raw, 0, all, 0, marked[0]);
            byte[] name = ("{{" + MARKED + "}}").getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            System.arraycopy(name, 0, all, marked[0], name.length);
            System.arraycopy(raw, marked[1], all, marked[0] + name.length, raw.length - marked[1]);
            HttpRequest changed = CallHeaders.strip(HttpRequest.httpRequest(pair.request().httpService(), burp.api.montoya.core.ByteArray.byteArray(all)));
            if (CallHeaders.has(pair.request()) && inCall(raw, marked[0])) remarks.add("The marked text belongs to a function call, which stays as it is. Choose what changes under “For each”");
            else {
                markedFlow = capture.apply(HttpRequestResponse.httpRequestResponse(changed, pair.response()));
                if (!dev.nquangit.corestra.flow.ManualRequestTemplate.variableKeys(markedFlow.steps().getFirst().requestTemplate()).contains(MARKED)) {
                    markedFlow = null;
                    remarks.add("The marked text cannot be changed here: the method and the HTTP version stay as they are. Choose what changes under “For each”");
                }
            }
        }
        String chosenText = text;
        places.removeIf(place -> place.choice().word() && !place.now().equals(chosenText)); // a word of the path is no value, unless it is the one marked
        int chosen = -1;
        if (markedFlow != null) { // several places may hold the same text: only the marked one is another text now
            Function<ProjectFunction.Slot, String> there = FunctionSlots.capturedTexts(markedFlow);
            String step = markedFlow.steps().getFirst().id(); // it was captured on its own
            for (int i = 0; i < places.size() && chosen < 0; i++) if (places.get(i).now().equals(chosenText) && there.apply(new ProjectFunction.Slot(step, places.get(i).choice().slot().kind(), places.get(i).choice().slot().selector())).contains("{{" + MARKED + "}}")) chosen = i;
        }
        if (markedFlow != null) { // a part of a value, or a place no list names
            places.add(chosen < 0 ? 0 : places.size(), new Place(new FunctionSlots.Choice(ProjectFunction.Slot.variable(MARKED), "The marked text", text, MARKED), text, true));
            if (chosen < 0) chosen = 0;
        }
        if (places.isEmpty()) throw new IllegalStateException("This request has no value to change. Mark the text that should change, then open this again.");
        return new Source(plain, flow, markedFlow, places, Math.max(0, chosen), before, after, filled, remarks);
    }
    /** Whether a position stands in one of our own headers. */
    private static boolean inCall(byte[] raw, int at) {
        int start = at;
        while (start > 0 && raw[start - 1] != '\n') start--;
        String line = new String(raw, start, Math.min(raw.length - start, 40), java.nio.charset.StandardCharsets.ISO_8859_1);
        return line.contains(":") && CallHeaders.isCall(line.substring(0, line.indexOf(':')).strip());
    }

    /** "pay" for POST /api/v2/orders/88214/pay: the last word of the path that is no id. */
    static String nameOf(String path) {
        String[] parts = path.split("[?#]", 2)[0].split("/");
        for (int i = parts.length - 1; i >= 0; i--) if (parts[i].matches("[A-Za-z][A-Za-z_-]*(\\.[a-z]+)?")) return parts[i].replaceAll("\\..*", "").replace('-', '_');
        return "request";
    }

    enum Must { OBSERVE, REFUSED, VALUE }

    final class Form extends JPanel {
        final ManyValues oldMany;
        final ScenarioTest old;
        private final Source source;
        private final String flowId, functionId = UUID.randomUUID().toString();
        final JTextField param = new JTextField(12);
        final JComboBox<Place> place = new JComboBox<>();
        final ListBox values;
        final JComboBox<ScenariosPanel.Person> me = new JComboBox<>();
        /** Who else a function that gives the values is called as; shown only then. */
        final JComboBox<ScenariosPanel.Person> other = new JComboBox<>();
        private final JPanel otherRow = line();
        final SegmentedControl<Must> must = new SegmentedControl<>();
        final JComboBox<String> read = new JComboBox<>();
        final JComboBox<Scenario.Compare> compare = new JComboBox<>(new Scenario.Compare[]{Scenario.Compare.EXACTLY, Scenario.Compare.AT_MOST, Scenario.Compare.AT_LEAST, Scenario.Compare.NOT});
        final JTextField than = new JTextField("0", 6);
        final JComboBox<Scenario.When> when = new JComboBox<>(Scenario.When.values());
        final List<ManyValues.Step> before = new ArrayList<>(), after = new ArrayList<>();
        private final WrappedText asTyped = new WrappedText("Each value takes the place of the marked text exactly as you typed it, without any encoding.", 480);
        private Place was;
        /** What a call before gives and where it goes; "Nowhere" is the first place. shortcut: one result in one place; more need {{name.result}} written in the request in Repeater. */
        final JComboBox<Given> given = new JComboBox<>();
        final JComboBox<Object> goes = new JComboBox<>();
        private final JPanel givenRow = line();
        private static final String NOWHERE = "Nowhere, it is not used";
        final WrappedText plan = new WrappedText("", 520);
        private final Timer wait = new Timer(250, event -> count());
        private SwingWorker<ScenarioPlanner.Estimate, Void> counting;
        private String problem = "Still counting the cases";
        private long cases, requests;

        Form(Source source, ManyValues many, ScenarioTest old, Sender from) {
            super(new BorderLayout(0, 6));
            ListBox.Source lists = ManyValuesDialog.this.source.apply(() -> readAs);
            this.source = source; this.oldMany = many; this.old = old;
            flowId = source == null ? many.main().flowId() : source.flow().id();
            wait.setRepeats(false);
            ScenarioForms.Form form = new ScenarioForms.Form();
            String path = source == null ? flows.resolve(many.main().flowId()).map(FlowDefinition::name).orElse(many.main().name()) : source.pair().request().method() + " " + ChooserPopup.clip(source.pair().request().path(), 90);
            form.add("Request", new WrappedText(path, 480));
            people.get().forEach(me::addItem);
            me.insertItemAt(new ScenariosPanel.Person("", "As captured"), 0);
            me.setSelectedIndex(0);
            for (int i = 0; i < me.getItemCount(); i++) if (me.getItemAt(i).id().equals(from.profileId())) me.setSelectedIndex(i);
            form.add("Run as", me);
            values = new ListBox(source == null ? old.setup().inputs().getOrDefault(ManyValues.LIST, "") : ScenarioPlanner.asItem(source.places().get(source.chosen()).now()), lists, () -> 1);
            JPanel each = line();
            if (source != null) {
                source.places().forEach(place::addItem);
                place.setSelectedIndex(source.chosen());
                each.add(place);
                each.add(new JLabel("called"));
                param.setText(ManyValues.word(source.places().get(source.chosen()).choice().name()));
                was = source.places().get(source.chosen());
                place.addActionListener(event -> {
                    if (place.getSelectedItem() instanceof Place next && next != was) {
                        if (values.getText().equals(ScenarioPlanner.asItem(was.now()))) values.setText(ScenarioPlanner.asItem(next.now())); // still what the other place holds
                        was = next;
                        param.setText(ManyValues.word(next.choice().name()));
                        asTyped.setVisible(next.marked());
                    }
                    changed();
                });
            } else { param.setText(many.param()); param.setEditable(false); param.setToolTipText("The name stays: the steps of this test use it"); }
            each.add(param);
            form.add("For each", each);
            asTyped.setForeground(UiPalette.muted());
            asTyped.setVisible(was != null && was.marked());
            form.add("", asTyped);
            form.add("Values", values);
            other.addItem(new ScenariosPanel.Person("", "Choose somebody"));
            people.get().forEach(other::addItem);
            if (old != null) for (int i = 0; i < other.getItemCount(); i++) if (other.getItemAt(i).id().equals(old.setup().person(Scenario.Who.OTHER))) other.setSelectedIndex(i);
            otherRow.add(new JLabel("The other person is"));
            otherRow.add(other);
            otherRow.setVisible(readByOther());
            form.add("", otherRow);
            before.addAll(source == null ? many.before() : source.before());
            after.addAll(source == null ? many.after() : source.after());
            form.add("Before each", steps(before));
            givenRow.add(new JLabel("Put"));
            givenRow.add(given);
            givenRow.add(new JLabel("into"));
            givenRow.add(goes);
            given.getAccessibleContext().setAccessibleName("What a call before gives");
            goes.getAccessibleContext().setAccessibleName("Place in the request");
            givenRow.setVisible(false);
            form.add("", givenRow);
            form.add("After each", steps(after));
            must.addSegment(Must.OBSERVE, "Only observe", "No rule: every case shows what happened, and none reads OK or Rule broken");
            must.addSegment(Must.REFUSED, "Must be refused", "A value that is accepted breaks the rule");
            must.addSegment(Must.VALUE, "A value must hold", "A value that a function reads is compared with what it was before the case");
            form.add("Check", must);
            JPanel rule = line();
            java.util.stream.Stream.of(false, true).flatMap(changing -> project.functions().stream().filter(function -> changing == flows.resolve(function.flowId()).stream().flatMap(flow -> function.of(flow).steps().stream()).anyMatch(step -> step.enabled() && ScenarioPlanner.changesState(step)))) // a value is looked at often: first what only reads
                    .forEach(function -> function.returns().keySet().forEach(result -> read.addItem(function.name() + "." + result)));
            rule.add(read);
            rule.add(new JLabel("changes by"));
            rule.add(compare);
            rule.add(than);
            rule.add(when);
            compare.setRenderer(words(value -> ((Scenario.Compare) value).words));
            when.setRenderer(words(value -> switch ((Scenario.When) value) { case ALWAYS -> "always"; case ACCEPTED -> "when it was accepted"; case REFUSED -> "when it was refused"; }));
            form.add("", rule);
            if (many != null && many.check() != null) {
                read.setSelectedItem(many.check().function().name() + "." + many.check().get());
                compare.setSelectedItem(many.check().must()); than.setText(many.check().than()); when.setSelectedItem(many.check().when());
            } else after.stream().filter(step -> !step.function().returns().isEmpty()).findFirst().ifPresent(step -> read.setSelectedItem(step.function().name() + "." + step.function().returns().keySet().iterator().next()));
            must.setSelected(many == null || many.check() == null && !many.refuse() ? Must.OBSERVE : many.refuse() && many.check() == null ? Must.REFUSED : Must.VALUE);
            if (read.getItemCount() == 0) {
                must.setSegmentEnabled(Must.VALUE, false);
                must.setToolTipText("“A value must hold” needs a function that gives a value, such as a balance. Make one in Functions first");
            }
            rule.setVisible(must.getSelected() == Must.VALUE);
            must.addChangeListener(next -> { rule.setVisible(next == Must.VALUE); changed(); revalidate(); });
            JPanel top = new JPanel(new BorderLayout()); // a taller window keeps the rows together
            top.setOpaque(false);
            top.add(form.panel, BorderLayout.NORTH);
            add(top, BorderLayout.CENTER);
            JPanel foot = new JPanel(new BorderLayout(0, 4));
            foot.setOpaque(false);
            List<String> remarks = new ArrayList<>(source == null ? List.of() : source.remarks());
            if (!from.problem().isEmpty()) remarks.add("Whose request this is could not be told: " + from.problem() + ". Choose it above");
            if (!remarks.isEmpty()) {
                WrappedText left = new WrappedText(String.join("\n", remarks), 520);
                left.setForeground(UiPalette.Tone.WARN.foreground());
                foot.add(left, BorderLayout.NORTH);
            }
            foot.add(plan, BorderLayout.CENTER);
            WrappedText note = new WrappedText(old == null ? "Makes a test in Scenarios, a function, and a flow in Manual Testing under “" + GROUP + "”. The Library does not change." : "Changes this test only.", 520);
            note.setForeground(UiPalette.muted());
            foot.add(note, BorderLayout.SOUTH);
            add(foot, BorderLayout.SOUTH);
            values.onChange(() -> { if (otherRow.isVisible() != readByOther()) { otherRow.setVisible(readByOther()); revalidate(); } changed(); });
            offerGiven();
            goes.addActionListener(event -> { if (!offering) chosenByHand = true; });
            for (JComboBox<?> box : List.of(me, other, read, compare, when, given, goes)) box.addActionListener(event -> changed());
            for (JTextField field : List.of(param, than)) field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
                @Override public void insertUpdate(javax.swing.event.DocumentEvent event) { changed(); }
                @Override public void removeUpdate(javax.swing.event.DocumentEvent event) { changed(); }
                @Override public void changedUpdate(javax.swing.event.DocumentEvent event) { changed(); }
            });
            readAs = ScenarioSetup.empty().withPeople(chosen(me), chosen(other));
            count();
        }

        private boolean offering, chosenByHand;
        private Given placed;
        /** Offers what the calls before give and the places it may go to. What the user chose stays while it is offered. */
        void offerGiven() {
            if (source == null || offering) return;
            offering = true;
            Map<String, Given> byName = new LinkedHashMap<>(); // of two calls under one name, {{name.result}} is the last one's
            for (ManyValues.Step step : before) for (String result : step.function().returns().keySet()) { Given each = new Given(step, result); if (!source.filled().containsKey(each.name())) byName.put(each.name(), each); }
            List<Given> results = List.copyOf(byName.values());
            if (!results.equals(items(given))) {
                Object old = given.getSelectedItem();
                Given was = old == null ? null : byName.get(((Given) old).name());
                given.removeAllItems(); results.forEach(given::addItem);
                if (was != null) given.setSelectedItem(was); else chosenByHand = false;
            }
            Object now = goes.getSelectedItem();
            List<Object> places = new ArrayList<>(List.of(NOWHERE));
            if (place.getSelectedItem() instanceof Place varied) source.places().stream().filter(each -> each != varied && !each.marked() && !each.now().contains("{{") && !(varied.marked() && holdsMark(each, varied))).forEach(places::add);
            if (!places.equals(items(goes))) { goes.removeAllItems(); places.forEach(goes::addItem); }
            Given from = (Given) given.getSelectedItem();
            if (!places.contains(now) || !chosenByHand && (from == null || placed == null || !from.name().equals(placed.name()))) {
                List<Object> fits = from == null ? List.of() : places.stream().filter(each -> each instanceof Place other && fits(from, other)).toList();
                goes.setSelectedItem(fits.size() == 1 ? fits.getFirst() : NOWHERE);
                chosenByHand = false;
            } else goes.setSelectedItem(now);
            placed = from;
            givenRow.setVisible(!results.isEmpty());
            offering = false;
        }
        private Function<ProjectFunction.Slot, String> there;
        /** Whether the marked text is a part of what stands there. Within a number the body is no JSON until the value is in: then every place with that text may be the one. */
        private boolean holdsMark(Place each, Place varied) {
            if (there == null) there = FunctionSlots.capturedTexts(source.markedFlow());
            String text = java.util.Objects.requireNonNullElse(there.apply(new ProjectFunction.Slot(source.markedFlow().steps().getFirst().id(), each.choice().slot().kind(), each.choice().slot().selector())), "");
            return text.contains("{{" + MARKED + "}}") || text.isEmpty() && each.now().contains(varied.now());
        }
        private static List<Object> items(JComboBox<?> box) { List<Object> all = new ArrayList<>(); for (int i = 0; i < box.getItemCount(); i++) all.add(box.getItemAt(i)); return all; }
        /** Only the same name, or for create_order.id the id of an order: a wrong place would change what is sent. Never a header. */
        private static boolean fits(Given from, Place place) {
            if (place.choice().slot().kind().contains("HEADER")) return false;
            List<String> gives = nameWords(from.result()), takes = nameWords(place.choice().name());
            return takes.equals(gives) || takes.size() == gives.size() + 1 && takes.subList(1, takes.size()).equals(gives) && takes.getFirst().equals(noun(nameWords(from.step().function().name())));
        }
        /** What a function is about: “order” of create_order_2 and of create_order_for_user. */
        private static String noun(List<String> name) { return name.stream().takeWhile(word -> !List.of("for", "by", "of", "to", "from", "with", "as").contains(word)).filter(word -> !word.matches("\\d+")).reduce("", (first, second) -> second); }
        private static List<String> nameWords(String name) { return java.util.Arrays.stream(name.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase(java.util.Locale.ROOT).split("[^\\p{L}\\d]+")).filter(word -> !word.isEmpty()).map(word -> word.replaceAll("(?<=...)s$", "")).toList(); }
        /** The parameter that takes it, or null. */
        private String givenParam() { return source == null || !(given.getSelectedItem() instanceof Given from) || !(goes.getSelectedItem() instanceof Place) ? null
                : dev.nquangit.corestra.scenario.SuggestedPlaces.free(ManyValues.word(from.result()), new java.util.HashSet<>(java.util.stream.Stream.concat(source.filled().keySet().stream(), java.util.stream.Stream.of(param.getText().strip())).toList())); }

        private void changed() {
            if (offering) return;
            offerGiven();
            readAs = ScenarioSetup.empty().withPeople(chosen(me), chosen(other));
            if (counting != null) counting.cancel(true); // it would say “Run 1 case” about the list before
            problem = "Still counting the cases";
            FormDialogs.blockOk(this, problem);
            wait.restart();
        }
        void stop() { wait.stop(); if (counting != null) counting.cancel(true); }

        private JComponent steps(List<ManyValues.Step> steps) {
            JPanel row = line();
            Runnable[] fill = new Runnable[1];
            fill[0] = () -> {
                row.removeAll();
                for (ManyValues.Step step : List.copyOf(steps)) {
                    JButton call = StyledButton.neutral(shown(step) + "  ✕");
                    call.setToolTipText("Take this call out");
                    call.getAccessibleContext().setAccessibleName("Take out " + shown(step));
                    call.addActionListener(event -> { steps.remove(step); fill[0].run(); changed(); });
                    row.add(call);
                }
                JButton add = StyledButton.neutral("+ Call a function");
                add.setEnabled(!project.functions().isEmpty());
                if (!add.isEnabled()) add.setToolTipText("This project has no function yet");
                add.addActionListener(event -> ChooserPopup.show(add, "Functions", "Its parameters go out as captured", project.functions().stream().map(function -> new ChooserPopup.Option(function.name(),
                        ChooserPopup.clip(String.join(", ", function.returns().keySet()), ChooserPopup.MAX_DETAIL_CHARS), false, false, () -> { steps.add(new ManyValues.Step(function, "", Map.of())); fill[0].run(); changed(); })).toList()));
                row.add(add);
                row.revalidate(); row.repaint();
            };
            fill[0].run();
            return row;
        }

        private ManyValues many() {
            Map<String, String> filled = new LinkedHashMap<>(source == null ? oldMany.filled() : source.filled());
            if (givenParam() != null) filled.put(givenParam(), "{{" + ((Given) given.getSelectedItem()).name() + "}}");
            ManyValues.Check check = null;
            if (must.getSelected() == Must.VALUE && read.getSelectedItem() instanceof String name) {
                for (ProjectFunction function : project.functions()) for (String result : function.returns().keySet()) if (check == null && name.equals(function.name() + "." + result))
                    check = new ManyValues.Check(function, result, (Scenario.Compare) compare.getSelectedItem(), than.getText().strip(), (Scenario.When) when.getSelectedItem());
            }
            return new ManyValues(main(), param.getText().strip(), filled, before, after, must.getSelected() == Must.REFUSED, check);
        }
        private ProjectFunction main() {
            if (source == null) return oldMany.main();
            Map<String, ProjectFunction.Slot> params = new LinkedHashMap<>();
            if (place.getSelectedItem() instanceof Place chosen) params.put(param.getText().strip(), chosen.choice().slot());
            source.filled().keySet().forEach(variable -> params.put(variable, ProjectFunction.Slot.variable(variable)));
            if (givenParam() != null) { ProjectFunction.Slot slot = ((Place) goes.getSelectedItem()).choice().slot(); params.put(givenParam(), new ProjectFunction.Slot(flow().steps().getFirst().id(), slot.kind(), slot.selector())); }
            return new ProjectFunction(functionId, ProjectFunction.freeName(nameOf(source.pair().request().path()), project.functions()), flowId, params, Map.of());
        }
        private FlowDefinition flow() { return source == null ? null : place.getSelectedItem() instanceof Place chosen && chosen.marked() ? withId(source.markedFlow()) : source.flow(); }
        private FlowDefinition withId(FlowDefinition flow) { return new FlowDefinition(flowId, source.flow().name(), flow.description(), flow.enabled(), flow.steps(), flow.rules(), flow.aggregation(), flow.triggerConfig()); }

        private ScenarioTest test() {
            String title = old != null ? old.scenario().name() : source.flow().name() + " · " + param.getText().strip();
            String person = me.getSelectedItem() instanceof ScenariosPanel.Person chosen ? chosen.id() : "";
            ScenarioTest test = many().test(title, values.getText(), person, old);
            return readByOther() && other.getSelectedItem() instanceof ScenariosPanel.Person chosen ? test.withSetup(test.setup().withPerson(Scenario.Who.OTHER, chosen.id())) : test;
        }
        /** Who the lists are read as; kept, because they are read off the UI thread. */
        private volatile ScenarioSetup readAs = ScenarioSetup.empty();
        private String chosen(JComboBox<ScenariosPanel.Person> box) { return box.getSelectedItem() instanceof ScenariosPanel.Person person ? person.id() : ""; }
        private boolean readByOther() { return LiveList.all(values.getText()).stream().anyMatch(list -> list.as() == Scenario.Who.OTHER); }

        private String shown(ManyValues.Step step) {
            String args = step.args().entrySet().stream().map(arg -> arg.getKey() + " = " + arg.getValue()).collect(java.util.stream.Collectors.joining(", "));
            return ChooserPopup.clip((step.name().isBlank() ? "" : step.name() + " = ") + step.function().name() + "(" + args + ")", 70);
        }

        private void count() {
            if (counting != null) counting.cancel(true);
            String wrong = values.getText().isBlank() ? "Enter the values, load a file, or choose a function" : values.problem();
            if (param.getText().isBlank()) wrong = "Give the value a name";
            if (!wrong.isEmpty()) { says(wrong, false); return; }
            ScenarioTest test = test();
            ProjectFunction main = many().main();
            FlowDefinition flow = flow();
            ScenarioPlanner planner = new ScenarioPlanner(id -> id.equals(main.id()) ? Optional.of(main) : project.function(id), id -> flow != null && id.equals(flow.id()) ? Optional.of(flow) : flows.resolve(id),
                    id -> flow != null && id.equals(flow.id()) || flows.manual(id), project::functions);
            counting = new SwingWorker<>() {
                @Override protected ScenarioPlanner.Estimate doInBackground() { return planner.estimate(test.scenario(), test.setup().withLimits(ScenarioSetup.MAX_REQUESTS, 0)); }
                @Override protected void done() {
                    if (isCancelled()) return;
                    try {
                        ScenarioPlanner.Estimate estimate = get();
                        cases = estimate.cases(); requests = estimate.requests();
                        if (!estimate.problems().isEmpty()) says(String.join("\n", estimate.problems()), false);
                        else says((LiveList.in(values.getText()) ? "One case for each value the function gives" : number(cases) + (cases == 1 ? " case · about " : " cases · about ") + number(requests) + (requests == 1 ? " request" : " requests") + time(requests))
                                + (estimate.notes().isEmpty() ? "" : "\n" + String.join("\n", estimate.notes())), true);
                    } catch (InterruptedException | java.util.concurrent.ExecutionException failed) { says(CorestraLog.describe(failed.getCause() == null ? failed : failed.getCause()), false); }
                }
            };
            counting.execute();
        }
        private void says(String text, boolean ready) {
            problem = ready ? "" : text;
            plan.setText(text);
            plan.setForeground(ready ? UiPalette.text() : UiPalette.Tone.WARN.foreground());
            FormDialogs.blockOk(this, ready ? null : text);
            FormDialogs.okText(this, !ready || LiveList.in(values.getText()) ? "Run" : "Run " + number(cases) + (cases == 1 ? " case" : " cases"));
            revalidate();
            FormDialogs.refit(this);
        }
        /** Wide enough for the place and its name on one line. */
        @Override public java.awt.Dimension getPreferredSize() {
            java.awt.Dimension size = super.getPreferredSize();
            return new java.awt.Dimension(Math.max(size.width, 58 * getFontMetrics(getFont()).charWidth('m')), size.height);
        }
        /** How long that many take when each answers as fast as the one in the editor. */
        private String time(long requests) {
            long millis = source == null ? 0 : source.pair().timingData().map(timing -> timing.timeBetweenRequestSentAndEndOfResponse()).map(java.time.Duration::toMillis).orElse(0L);
            if (millis <= 0) return "";
            long seconds = requests * millis / 1000;
            return " · about " + (seconds < 90 ? Math.max(1, seconds) + " s" : number(seconds / 60) + " min") + " when each takes " + millis + " ms, like this one";
        }

        String problem() { return problem; }
        /** The run may send what was shown, and a fifth more for sign-ins and controls. */
        Made made(boolean run) {
            ScenarioTest test = test();
            int most = (int) Math.min(ScenarioSetup.MAX_REQUESTS, Math.max(test.setup().maxRequests(), requests + requests / 5 + 20));
            return new Made(flow(), source == null ? null : source.pair(), many().main(), test.withSetup(test.setup().withLimits(most, test.setup().waitMillis())), run);
        }
    }

    private static JPanel line() {
        JPanel line = new JPanel(new WrapLayout(FlowLayout.LEADING, 6, 2));
        line.setOpaque(false);
        line.setBorder(javax.swing.BorderFactory.createEmptyBorder(-2, -6, 0, 0));
        return line;
    }
    private static javax.swing.DefaultListCellRenderer words(Function<Object, String> words) {
        return new javax.swing.DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(javax.swing.JList<?> list, Object value, int index, boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list, value == null ? "" : words.apply(value), index, selected, focus);
            }
        };
    }
    private static String number(long value) { return String.format(java.util.Locale.ROOT, "%,d", value); }
}
