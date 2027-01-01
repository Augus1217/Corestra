package dev.nquangit.corestra.ui.flowise;

import dev.nquangit.corestra.flow.FlowStep;
import dev.nquangit.corestra.flow.StoredRequestTemplate;
import dev.nquangit.corestra.session.SessionHeaderChoice;
import dev.nquangit.corestra.session.SessionManager;
import dev.nquangit.corestra.ui.component.ChooserPopup;
import dev.nquangit.corestra.ui.component.Tooltips;

import javax.swing.ButtonGroup;
import javax.swing.JMenu;
import javax.swing.JRadioButtonMenuItem;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Who a step is sent as: the {@value SessionManager#ACTOR_HEADER} line of its request, written and removed from the step's menu. */
final class StepPerson {
    private static final String LINE = SessionManager.ACTOR_HEADER.toLowerCase(java.util.Locale.ROOT) + ":";

    private StepPerson() { }

    /** The person the step's request names, or "" when it goes out as the flow's own session or as captured. */
    static String of(FlowStep step) {
        return step.requestTemplate() == null ? "" : step.requestTemplate().headerLines().stream().filter(StepPerson::names)
                .map(line -> line.substring(line.indexOf(':') + 1).strip()).findFirst().orElse("");
    }

    /** The step with {@code person} named in its request; "" takes the name out. */
    static FlowStep as(FlowStep step, String person) {
        StoredRequestTemplate request = step.requestTemplate();
        List<String> lines = new ArrayList<>(request.headerLines());
        lines.removeIf(StepPerson::names);
        if (!person.isEmpty()) lines.add(SessionManager.ACTOR_HEADER + ": " + person);
        return step.withRequestTemplate(request.with(request.method(), request.scheme(), request.host(), request.port(), request.pathAndQuery(), lines, request.body()));
    }

    private static boolean names(String line) { return line.toLowerCase(java.util.Locale.ROOT).startsWith(LINE); }

    /** "Send as" of a step: nobody named, then everyone a Session profile answers to. A name no enabled profile has stays listed, marked. */
    static JMenu menu(FlowStep step, List<SessionHeaderChoice> people, Consumer<String> choose) {
        JMenu menu = new JMenu("Send as");
        String now = of(step);
        menu.setToolTipText(Tooltips.text("Writes " + SessionManager.ACTOR_HEADER + " into this request. Corestra sends it with that person's session and takes the header out."));
        ButtonGroup group = new ButtonGroup();
        add(menu, group, "Nobody named (session of the run)", now.isEmpty(), () -> choose.accept(""));
        List<String> names = people.stream().filter(each -> each.header().equalsIgnoreCase(SessionManager.ACTOR_HEADER)).map(SessionHeaderChoice::value).distinct().toList();
        if (!now.isEmpty() && !names.contains(now)) add(menu, group, now.contains("{{") ? now : now + " (no enabled session has this name)", true, () -> { });
        for (String name : names) add(menu, group, name, name.equals(now), () -> choose.accept(name));
        menu.setEnabled(step.requestTemplate() != null);
        return menu;
    }

    private static void add(JMenu menu, ButtonGroup group, String text, boolean on, Runnable choose) {
        JRadioButtonMenuItem item = new JRadioButtonMenuItem(ChooserPopup.clip(text, 60), on);
        item.addActionListener(event -> { if (!on) choose.run(); });
        group.add(item); menu.add(item);
    }
}
