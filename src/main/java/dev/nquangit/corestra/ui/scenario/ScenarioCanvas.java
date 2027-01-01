package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.BlockTree;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.scenario.ScenarioPlanner;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.ThemeBorder;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;
import dev.nquangit.corestra.ui.component.UiTheme;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JViewport;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import java.awt.AWTEvent;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * The steps and checks of a scenario as one column of cards. With {@link Actions} it is the editor: the selected card
 * opens its form in place, "+" between two cards inserts there and cards are dragged to reorder. Without, it is the
 * read-only plan of the run page.
 */
final class ScenarioCanvas extends JLayeredPane implements AutoCloseable {
    record Selection(boolean rule, List<Integer> path) {
        Selection { path = List.copyOf(path); }
    }

    /** What the editor does; the canvas itself never changes the scenario. */
    interface Actions {
        void removeBlock(List<Integer> path);
        void moveBlock(List<Integer> from, List<Integer> to);
        void removeRule(int index);
        void moveRule(int from, int before);
        /** Offers the steps that can be inserted at {@code at}. */
        void chooseStep(Component anchor, List<Integer> at);
        /** Offers the checks that can be inserted before {@code index}. */
        void chooseCheck(Component anchor, int index);
        /** The fields of the selected card. */
        JComponent form(Selection selection);
        /** Name, functions, people and inputs, above the steps. */
        JComponent intro();
    }

    private static final int GAP = 12;

    private final Supplier<Scenario> scenario;
    private final java.util.function.Consumer<Selection> select;
    private final Actions actions;
    private final JPanel content = new FitWidthPanel();
    private final JScrollPane scroll = new JScrollPane(content);
    private final Overlay overlay = new Overlay();
    private final List<GapView> gaps = new ArrayList<>();
    private final List<Card> cards = new ArrayList<>();
    private final javax.swing.Timer autoScroll = new javax.swing.Timer(50, this::autoScroll);
    private Selection selected;
    private Drag drag;
    private Point lastPointer;
    private boolean editing = true;
    private boolean focusSelected;
    /** What a call does inside, one line per step; only for reading. */
    java.util.function.Function<Scenario.Block, List<String>> inside = block -> List.of();

    /** @param actions null = read-only */
    ScenarioCanvas(Supplier<Scenario> scenario, java.util.function.Consumer<Selection> select, Actions actions) {
        this.scenario = Objects.requireNonNull(scenario);
        this.select = Objects.requireNonNull(select);
        this.actions = actions;
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(8, 12, 28, 12));
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, DEFAULT_LAYER);
        overlay.setOpaque(false);
        add(overlay, DRAG_LAYER);
        setLayout(null);
        autoScroll.setRepeats(true);
        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "scenario.cancelDrag");
        getActionMap().put("scenario.cancelDrag", new javax.swing.AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { cancelDrag(); }
            // Esc belongs to the drawer unless a card is being dragged.
            @Override public boolean isEnabled() { return dragging(); }
        });
        rebuild(null);
    }

    @Override public void doLayout() {
        scroll.setBounds(0, 0, getWidth(), getHeight());
        overlay.setBounds(0, 0, getWidth(), getHeight());
    }

    @Override public Dimension getPreferredSize() { return scroll.getPreferredSize(); }

    boolean dragging() { return drag != null && drag.started; }

    private boolean editable() { return actions != null && editing; }

    void setEditing(boolean editing) {
        if (actions == null || this.editing == editing) return;
        this.editing = editing;
        if (!editing) cancelDrag();
        enable(content, editing);
    }

    private static void enable(Component component, boolean on) {
        component.setEnabled(on);
        if (component instanceof Container container) for (Component child : container.getComponents()) enable(child, on);
    }

    Selection selection() { return selected; }

    /** Card texts only: the form being typed in stays as it is. */
    void refreshTitles() { cards.forEach(Card::refresh); }

    /** Rebuilds while keeping the scroll position and the focused field or card. */
    void rebuild(Selection selection) {
        if (drag != null) return;
        Point view = scroll.getViewport().getViewPosition();
        Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        boolean inside = focus != null && SwingUtilities.isDescendingFrom(focus, content);
        String field = inside ? fieldName(focus) : null;
        boolean opened = !Objects.equals(selected, selection);
        boolean card = focusSelected || inside && field == null;
        focusSelected = false;
        selected = selection;
        gaps.clear();
        cards.clear();
        content.removeAll();
        if (actions != null) {
            JComponent intro = actions.intro();
            intro.setAlignmentX(Component.LEFT_ALIGNMENT);
            content.add(intro);
        }
        content.add(section("Steps", "Run from top to bottom, once per case"));
        addBlocks(scenario.get().run(), List.of(), content);
        List<Scenario.Rule> rules = scenario.get().rules();
        content.add(section("Must always hold", rules.isEmpty() && ScenarioPlanner.judgedWithoutRule(scenario.get())
                ? "No rule yet, so only the answers are judged. Add a rule on a balance or a state to see what really changed"
                : "Checked after every case; a case that breaks one is “Rule broken”"));
        for (int i = 0; i < rules.size(); i++) {
            addGap(content, List.of(i), true);
            addCard(content, new Selection(true, List.of(i)));
        }
        addEnd(content, List.of(rules.size()), true, rules.isEmpty());
        content.add(Box.createVerticalGlue());
        content.revalidate();
        content.repaint();
        if (!editing) enable(content, false);
        SwingUtilities.invokeLater(() -> {
            scroll.getViewport().setViewPosition(clamp(view, scroll.getViewport()));
            Card current = cards.stream().filter(c -> c.selection.equals(selected)).findFirst().orElse(null);
            if (opened && current != null) current.scrollRectToVisible(new Rectangle(0, 0, 1, Math.min(current.getHeight(), scroll.getViewport().getHeight())));
            Component again = field == null ? null : named(content, field);
            if (again != null) again.requestFocusInWindow();
            else if (card && current != null) current.requestFocusInWindow();
        });
    }

    /** Fields are rebuilt with their form; their names say which one had the focus. */
    private String fieldName(Component focus) {
        for (Component at = focus; at != null && at != content; at = at.getParent())
            if (at.getName() != null && at.getName().startsWith("field:")) return at.getName();
        return null;
    }

    private static Component named(Container root, String name) {
        for (Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            Component found = child instanceof Container container ? named(container, name) : null;
            if (found != null) return found;
        }
        return null;
    }

    private void addBlocks(List<Scenario.Block> blocks, List<Integer> parent, JPanel into) {
        for (int i = 0; i < blocks.size(); i++) {
            List<Integer> path = append(parent, i);
            addGap(into, path, false);
            addCard(into, new Selection(false, path));
            List<String> steps = blocks.get(i).container() ? List.of() : inside.apply(blocks.get(i));
            if (!steps.isEmpty()) {
                JPanel lines = indented();
                for (String step : steps) { JLabel line = muted(step); line.setToolTipText(Tooltips.text(step.strip())); line.setBorder(BorderFactory.createEmptyBorder(2, 0, 0, 0)); lines.add(line); }
                into.add(lines);
            }
            if (blocks.get(i).container()) {
                JPanel children = indented();
                addBlocks(blocks.get(i).blocks(), path, children);
                into.add(children);
            }
        }
        addEnd(into, append(parent, blocks.size()), false, blocks.isEmpty());
    }

    private static JPanel indented() {
        JPanel children = new JPanel();
        children.setOpaque(false);
        children.setLayout(new BoxLayout(children, BoxLayout.Y_AXIS));
        children.setAlignmentX(Component.LEFT_ALIGNMENT);
        children.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createEmptyBorder(0, 14, 0, 0),
                BorderFactory.createCompoundBorder(new ThemeBorder(0, 2, 0, 0, UiPalette::line), BorderFactory.createEmptyBorder(0, 12, 0, 0))));
        return children;
    }

    private void addCard(JPanel into, Selection at) {
        Card card = new Card(at);
        cards.add(card);
        into.add(card);
    }

    private void addGap(JPanel into, List<Integer> path, boolean rule) {
        GapView gap = new GapView(path, rule);
        gaps.add(gap);
        into.add(gap);
    }

    /** The end of a list: the last drop place and, in the editor, its "+ Add" button. */
    private void addEnd(JPanel into, List<Integer> path, boolean rule, boolean empty) {
        addGap(into, path, rule);
        if (actions == null) {
            if (empty) into.add(muted(rule ? "No checks yet" : "No steps yet"));
            return;
        }
        JButton add = StyledButton.neutral(rule ? "+ Add check" : "+ Add step");
        add.setAlignmentX(Component.LEFT_ALIGNMENT);
        add.setName("field:add" + rule + path);
        add.addActionListener(event -> choose(add, path, rule));
        into.add(add);
    }

    private void choose(Component anchor, List<Integer> path, boolean rule) {
        if (!editable()) return;
        if (rule) actions.chooseCheck(anchor, path.getFirst()); else actions.chooseStep(anchor, path);
    }

    private void begin(Card card, MouseEvent event) {
        drag = new Drag(card, event.getLocationOnScreen());
        lastPointer = event.getLocationOnScreen();
    }

    private void moved(MouseEvent event) {
        if (drag == null) return;
        lastPointer = event.getLocationOnScreen();
        if (!drag.started && editable() && drag.press.distance(lastPointer) >= 6) {
            drag.started = true;
            Toolkit.getDefaultToolkit().addAWTEventListener(drag.listener, AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK);
            autoScroll.start();
        }
        if (drag.started) updateDrag(lastPointer);
    }

    private void released(MouseEvent event) {
        if (drag == null) return;
        if (drag.started) { finishDrag(event.getLocationOnScreen()); return; }
        Selection pressed = drag.card.selection;
        drag = null;
        focusSelected = true;
        select.accept(actions != null && pressed.equals(selected) ? null : pressed); // a second click folds the card
    }

    private void updateDrag(Point screen) {
        Point here = new Point(screen);
        SwingUtilities.convertPointFromScreen(here, this);
        overlay.ghost = new Rectangle(here.x + 10, here.y + 10, Math.clamp(
                overlay.getFontMetrics(getFont()).stringWidth(drag.title) + 24, 100, 300), 30);
        Point canvasPoint = new Point(screen);
        SwingUtilities.convertPointFromScreen(canvasPoint, content);
        List<CanvasDropTargets.Gap> choices = gaps.stream().map(gap -> new CanvasDropTargets.Gap(
                SwingUtilities.convertRectangle(gap.getParent(), gap.getBounds(), content), gap.path, gap.rule)).toList();
        boolean rule = drag.card.selection.rule();
        drag.target = CanvasDropTargets.choose(choices, canvasPoint, drag.card.selection.path(), rule);
        GapView chosen = gaps.stream().filter(gap -> gap.rule == rule && gap.path.equals(drag.target)).findFirst().orElse(null);
        overlay.line = chosen == null ? null : SwingUtilities.convertRectangle(chosen.getParent(), chosen.getBounds(), this);
        overlay.repaint();
    }

    private void finishDrag(Point screen) {
        Drag finished = drag;
        Point point = new Point(screen);
        SwingUtilities.convertPointFromScreen(point, scroll);
        List<Integer> target = scroll.contains(point) && editable() ? finished.target : null;
        stopDrag();
        if (target == null) return;
        Selection from = finished.card.selection;
        if (from.rule()) actions.moveRule(from.path().getFirst(), target.getFirst());
        else actions.moveBlock(from.path(), target);
    }

    void cancelDrag() {
        if (drag != null) stopDrag();
    }

    private void stopDrag() {
        if (drag != null && drag.started) Toolkit.getDefaultToolkit().removeAWTEventListener(drag.listener);
        drag = null;
        autoScroll.stop();
        overlay.ghost = null;
        overlay.line = null;
        overlay.repaint();
    }

    private void autoScroll(ActionEvent ignored) {
        if (drag == null || lastPointer == null) return;
        Point point = new Point(lastPointer);
        SwingUtilities.convertPointFromScreen(point, scroll.getViewport());
        Rectangle visible = scroll.getViewport().getViewRect();
        int delta = point.y < 28 ? -16 : point.y > scroll.getViewport().getHeight() - 28 ? 16 : 0;
        if (delta != 0) {
            visible.y = Math.clamp(visible.y + delta, 0, Math.max(0, content.getHeight() - visible.height));
            content.scrollRectToVisible(visible);
            updateDrag(lastPointer);
        }
    }

    private static Point clamp(Point point, JViewport viewport) {
        Dimension view = viewport.getViewSize();
        Dimension extent = viewport.getExtentSize();
        return new Point(Math.clamp(point.x, 0, Math.max(0, view.width - extent.width)),
                Math.clamp(point.y, 0, Math.max(0, view.height - extent.height)));
    }

    static List<Integer> append(List<Integer> path, int value) {
        List<Integer> out = new ArrayList<>(path);
        out.add(value);
        return List.copyOf(out);
    }

    private static JComponent section(String title, String about) {
        JPanel row = new JPanel(new BorderLayout(8, 0)) {
            @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setBorder(BorderFactory.createEmptyBorder(12, 0, 0, 0));
        JLabel label = new JLabel(title);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        row.add(label, BorderLayout.WEST);
        row.add(muted(about), BorderLayout.CENTER);
        return row;
    }

    private static JLabel muted(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(UiPalette.muted());
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    private ScenarioSentences.Text words(Selection at) {
        if (at.rule()) {
            int index = at.path().getFirst();
            return index < scenario.get().rules().size() ? new ScenarioSentences.Text(ScenarioSentences.rule(scenario.get().rules().get(index)), "")
                    : new ScenarioSentences.Text("Check", "");
        }
        Scenario.Block block = BlockTree.get(scenario.get().run(), at.path());
        return block == null || block.kind() == null ? new ScenarioSentences.Text("Unknown step", "") : ScenarioSentences.block(block);
    }

    @Override public void close() { cancelDrag(); }

    private final class Drag {
        final Card card;
        final Point press;
        final String title;
        final java.awt.event.AWTEventListener listener;
        boolean started;
        List<Integer> target;

        Drag(Card card, Point press) {
            this.card = card;
            this.press = press;
            this.title = card.heading.getText();
            listener = event -> {
                if (!(event instanceof MouseEvent mouse)) return;
                if (mouse.getID() == MouseEvent.MOUSE_DRAGGED || mouse.getID() == MouseEvent.MOUSE_MOVED) moved(mouse);
                else if (mouse.getID() == MouseEvent.MOUSE_RELEASED) {
                    if (SwingUtilities.isRightMouseButton(mouse)) cancelDrag(); else released(mouse);
                } else if (mouse.getID() == MouseEvent.MOUSE_PRESSED && SwingUtilities.isRightMouseButton(mouse)) cancelDrag();
            };
        }
    }

    private final class Card extends JPanel {
        final Selection selection;
        final JLabel heading = new JLabel();
        final JLabel detail = muted("");
        final boolean accent;

        Card(Selection selection) {
            super(new BorderLayout(0, 0));
            this.selection = selection;
            Scenario.Block block = selection.rule() ? null : BlockTree.get(scenario.get().run(), selection.path());
            accent = block != null && block.kind() == Scenario.Block.Kind.MUTATE;
            setOpaque(false);
            setFocusable(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 5));
            JPanel top = new JPanel(new BorderLayout(8, 0));
            top.setOpaque(false);
            heading.setFont(heading.getFont().deriveFont(Font.BOLD));
            JPanel text = new JPanel(new BorderLayout());
            text.setOpaque(false);
            text.add(heading, BorderLayout.CENTER);
            text.add(detail, BorderLayout.SOUTH);
            if (!selection.rule()) {
                JLabel number = muted(selection.path().stream().map(at -> String.valueOf(at + 1)).collect(java.util.stream.Collectors.joining(".")));
                number.setVerticalAlignment(JLabel.TOP);
                top.add(number, BorderLayout.WEST);
            }
            top.add(text, BorderLayout.CENTER);
            if (actions != null) {
                JButton remove = StyledButton.ghost("×");
                remove.setToolTipText(Tooltips.text("Remove (Delete)"));
                remove.addActionListener(event -> remove());
                top.add(remove, BorderLayout.EAST);
            }
            add(top, BorderLayout.NORTH);
            if (actions != null && selection.equals(selected)) {
                JComponent form = actions.form(selection);
                form.setOpaque(false);
                form.setCursor(Cursor.getDefaultCursor());
                form.setBorder(BorderFactory.createEmptyBorder(6, selection.rule() ? 0 : 16, 4, 6));
                form.addMouseListener(new MouseAdapter() { }); // a click between two fields must not fold the card
                add(form, BorderLayout.CENTER);
            }
            refresh();
            MouseAdapter mouse = new MouseAdapter() {
                @Override public void mousePressed(MouseEvent event) {
                    if (SwingUtilities.isRightMouseButton(event)) cancelDrag();
                    else if (SwingUtilities.isLeftMouseButton(event)) begin(Card.this, event);
                }
                @Override public void mouseDragged(MouseEvent event) { moved(event); }
                @Override public void mouseReleased(MouseEvent event) { if (SwingUtilities.isLeftMouseButton(event)) released(event); }
            };
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            key(KeyEvent.VK_ENTER, 0, () -> { focusSelected = true; select.accept(selection.equals(selected) && actions != null ? null : selection); });
            key(KeyEvent.VK_UP, 0, () -> focus(-1));
            key(KeyEvent.VK_DOWN, 0, () -> focus(1));
            if (actions == null) return;
            key(KeyEvent.VK_DELETE, 0, this::remove);
            key(KeyEvent.VK_UP, InputEvent.ALT_DOWN_MASK, () -> move(-1));
            key(KeyEvent.VK_DOWN, InputEvent.ALT_DOWN_MASK, () -> move(1));
        }

        @Override public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }

        void refresh() {
            ScenarioSentences.Text words = words(selection);
            heading.setText(words.title());
            detail.setText(words.detail());
            detail.setVisible(!words.detail().isBlank());
            // On the card, not its labels: a label with a tooltip swallows the mouse events the card needs.
            setToolTipText(Tooltips.text(words.detail().isBlank() ? words.title() : words.title() + "\n" + words.detail()));
        }

        private void key(int code, int modifiers, Runnable run) {
            String name = "scenario." + code + "." + modifiers;
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(code, modifiers), name);
            getActionMap().put(name, new javax.swing.AbstractAction() {
                @Override public void actionPerformed(ActionEvent event) { run.run(); }
            });
        }

        private void remove() {
            if (!editable()) return;
            if (selection.rule()) actions.removeRule(selection.path().getFirst()); else actions.removeBlock(selection.path());
        }

        private void focus(int delta) {
            int index = cards.indexOf(this) + delta;
            if (index < 0 || index >= cards.size()) return;
            Card next = cards.get(index);
            next.requestFocusInWindow();
            next.scrollRectToVisible(new Rectangle(0, 0, 1, next.getHeight()));
        }

        private void move(int delta) {
            if (!editable()) return;
            int index = selection.path().getLast();
            int target = index + delta;
            if (target < 0) return;
            if (selection.rule()) {
                if (target < scenario.get().rules().size()) actions.moveRule(index, delta < 0 ? target : index + 2);
                return;
            }
            List<Integer> parent = selection.path().subList(0, selection.path().size() - 1);
            List<Scenario.Block> siblings = parent.isEmpty() ? scenario.get().run()
                    : Objects.requireNonNull(BlockTree.get(scenario.get().run(), parent)).blocks();
            if (target < siblings.size()) actions.moveBlock(selection.path(), append(parent, delta < 0 ? index - 1 : index + 2));
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            boolean on = selection.equals(selected);
            g.setColor(UiPalette.surface());
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
            g.setColor(selection.rule() ? UiPalette.Tone.OK.foreground() : accent ? UiPalette.accent() : UiPalette.Tone.INFO.foreground());
            g.fillRoundRect(0, 0, 4, getHeight(), 4, 4);
            g.setColor(on ? UiPalette.selectionBar() : UiPalette.line());
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);
            if (isFocusOwner()) dev.nquangit.corestra.ui.component.FocusRing.paint(g, 0, 0, getWidth(), getHeight(), 8);
            g.dispose();
            super.paintComponent(graphics);
        }
    }

    /** Space between two cards: a place to drop, and in the editor a "+" that inserts right there. */
    private final class GapView extends JComponent {
        final List<Integer> path;
        final boolean rule;
        private boolean hover;

        GapView(List<Integer> path, boolean rule) {
            this.path = path;
            this.rule = rule;
            setAlignmentX(Component.LEFT_ALIGNMENT);
            int height = actions == null ? 6 : GAP;
            setPreferredSize(new Dimension(20, height));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
            if (actions == null) return;
            setToolTipText(Tooltips.text(rule ? "Add a check here" : "Add a step here"));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                @Override public void mouseEntered(MouseEvent event) { hover = editable(); repaint(); }
                @Override public void mouseExited(MouseEvent event) { hover = false; repaint(); }
                @Override public void mousePressed(MouseEvent event) { if (SwingUtilities.isLeftMouseButton(event)) choose(GapView.this, path, rule); }
            });
        }

        @Override protected void paintComponent(Graphics graphics) {
            if (!hover || dragging()) return;
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int x = getWidth() / 2, y = getHeight() / 2;
            g.setColor(UiPalette.selectionBar());
            g.drawLine(0, y, getWidth(), y);
            g.fillOval(x - 6, y - 6, 12, 12);
            g.setColor(UiPalette.onAccent());
            g.drawLine(x - 3, y, x + 3, y);
            g.drawLine(x, y - 3, x, y + 3);
            g.dispose();
        }
    }

    private final class Overlay extends JComponent {
        Rectangle ghost;
        Rectangle line;
        @Override public boolean contains(int x, int y) { return false; }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            if (line != null) {
                g.setColor(UiPalette.selectionBar());
                g.setStroke(new BasicStroke(3));
                g.drawLine(line.x, line.y + line.height / 2, line.x + line.width, line.y + line.height / 2);
            }
            if (ghost != null && drag != null) {
                g.setComposite(java.awt.AlphaComposite.SrcOver.derive(0.88f));
                g.setColor(UiPalette.surface());
                g.fillRoundRect(ghost.x, ghost.y, ghost.width, ghost.height, 8, 8);
                g.setColor(UiPalette.selectionBar());
                g.drawRoundRect(ghost.x, ghost.y, ghost.width, ghost.height, 8, 8);
                g.setColor(UiPalette.text());
                g.clipRect(ghost.x, ghost.y, ghost.width - 8, ghost.height);
                UiTheme.smoothText(g);
                g.drawString(drag.title, ghost.x + 10, ghost.y + 20);
            }
            g.dispose();
        }
    }
}
