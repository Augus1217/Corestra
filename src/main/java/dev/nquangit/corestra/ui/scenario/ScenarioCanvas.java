package dev.nquangit.corestra.ui.scenario;

import dev.nquangit.corestra.scenario.BlockTree;
import dev.nquangit.corestra.scenario.Scenario;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Tooltips;
import dev.nquangit.corestra.ui.component.UiPalette;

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
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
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
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Palette and nested block canvas, including host-independent mouse drag and drop. */
final class ScenarioCanvas extends JLayeredPane implements AutoCloseable {
    record Selection(boolean rule, List<Integer> path) {
        Selection { path = List.copyOf(path); }
    }

    private enum NewItem { CALL, REPEAT, VARY, MUTATE, VALUE_RULE, REFUSED_RULE }

    private final Supplier<Scenario> scenario;
    private final Supplier<Boolean> readOnly;
    private final Consumer<Selection> select;
    private final Consumer<List<Integer>> removeBlock;
    private final BiConsumer<List<Integer>, List<Integer>> moveBlock;
    private final BiConsumer<Scenario.Block, List<Integer>> addBlock;
    private final Consumer<Integer> removeRule;
    private final BiConsumer<Integer, Integer> moveRule;
    private final BiConsumer<Scenario.Rule, Integer> addRule;
    private final JPanel base = new JPanel(new BorderLayout());
    private final JPanel palette = new JPanel();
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

    ScenarioCanvas(Supplier<Scenario> scenario, Supplier<Boolean> readOnly, Consumer<Selection> select,
                   Consumer<List<Integer>> removeBlock, BiConsumer<List<Integer>, List<Integer>> moveBlock,
                   BiConsumer<Scenario.Block, List<Integer>> addBlock, Consumer<Integer> removeRule,
                   BiConsumer<Integer, Integer> moveRule, BiConsumer<Scenario.Rule, Integer> addRule) {
        this.scenario = Objects.requireNonNull(scenario);
        this.readOnly = Objects.requireNonNull(readOnly);
        this.select = Objects.requireNonNull(select);
        this.removeBlock = Objects.requireNonNull(removeBlock);
        this.moveBlock = Objects.requireNonNull(moveBlock);
        this.addBlock = Objects.requireNonNull(addBlock);
        this.removeRule = Objects.requireNonNull(removeRule);
        this.moveRule = Objects.requireNonNull(moveRule);
        this.addRule = Objects.requireNonNull(addRule);

        palette.setLayout(new BoxLayout(palette, BoxLayout.Y_AXIS));
        palette.setBorder(BorderFactory.createEmptyBorder(6, 6, 12, 6));
        palette.setPreferredSize(new Dimension(180, 1));
        JScrollPane paletteScroll = new JScrollPane(palette);
        paletteScroll.setBorder(new dev.nquangit.corestra.ui.component.ThemeBorder(0, 0, 0, 1, UiPalette::line));
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(10, 12, 28, 12));
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        base.add(paletteScroll, BorderLayout.WEST);
        base.add(scroll, BorderLayout.CENTER);
        add(base, DEFAULT_LAYER);
        overlay.setOpaque(false);
        add(overlay, DRAG_LAYER);
        setLayout(null);
        autoScroll.setRepeats(true);

        getInputMap(WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).put(KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "scenario.cancelDrag");
        getActionMap().put("scenario.cancelDrag", new javax.swing.AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { cancelDrag(); }
        });
        rebuild(null);
    }

    @Override public void doLayout() {
        base.setBounds(0, 0, getWidth(), getHeight());
        overlay.setBounds(0, 0, getWidth(), getHeight());
    }

    boolean dragging() { return drag != null && drag.started; }

    void setEditing(boolean editing) {
        this.editing = editing;
        palette.setEnabled(editing && !readOnly.get());
        for (Card card : cards) card.setEditing(editing && !readOnly.get());
    }

    void setSelection(Selection selection) {
        selected = selection;
        for (Card card : cards) card.repaint();
    }

    Selection selection() { return selected; }

    /** Rebuilds while keeping scroll and the selected card's keyboard focus. */
    void rebuild(Selection selection) {
        if (drag != null) return;
        Point view = scroll.getViewport().getViewPosition();
        boolean restoreFocus = cards.stream().anyMatch(Component::isFocusOwner);
        selected = selection;
        gaps.clear();
        cards.clear();
        rebuildPalette();
        content.removeAll();
        addBlocks(scenario.get().run(), List.of(), content, 0);
        JLabel rules = section("Must always hold");
        rules.setBorder(BorderFactory.createEmptyBorder(12, 0, 5, 0));
        content.add(rules);
        addRuleGap(0);
        for (int i = 0; i < scenario.get().rules().size(); i++) {
            Scenario.Rule rule = scenario.get().rules().get(i);
            Card card = new Card(new Selection(true, List.of(i)), ScenarioSentences.rule(rule), "", UiPalette.Tone.OK::foreground);
            int index = i;
            card.remove.addActionListener(event -> removeRule.accept(index));
            content.add(card);
            cards.add(card);
            addRuleGap(i + 1);
        }
        content.add(Box.createVerticalGlue());
        content.revalidate();
        content.repaint();
        setEditing(editing);
        SwingUtilities.invokeLater(() -> {
            scroll.getViewport().setViewPosition(clamp(view, scroll.getViewport()));
            if (restoreFocus && selected != null) cards.stream().filter(c -> c.selection.equals(selected)).findFirst()
                    .ifPresent(c -> c.requestFocusInWindow());
        });
    }

    private void rebuildPalette() {
        palette.removeAll();
        palette.add(section("Functions"));
        for (Scenario.Fn fn : scenario.get().functions()) {
            palette.add(paletteCard(fn.name(), fn.signature(), NewItem.CALL, fn.name()));
        }
        JButton addFunction = StyledButton.ghost("+ Add function");
        addFunction.setAlignmentX(Component.LEFT_ALIGNMENT);
        addFunction.setName("addFunction");
        palette.add(addFunction);
        palette.add(section("Control"));
        palette.add(paletteCard("Repeat", "Run blocks N times", NewItem.REPEAT, null));
        palette.add(paletteCard("Try values", "One case per value", NewItem.VARY, null));
        palette.add(paletteCard("Mutate flow", "Skip, repeat, swap…", NewItem.MUTATE, null));
        palette.add(section("Checks"));
        palette.add(paletteCard("Value rule", "Compare values before and after", NewItem.VALUE_RULE, null));
        palette.add(paletteCard("Other must be refused", "Check cross-person access", NewItem.REFUSED_RULE, null));
        palette.revalidate();
        palette.repaint();
    }

    JButton addFunctionButton() {
        for (Component component : palette.getComponents()) {
            if (component instanceof JButton button && "addFunction".equals(button.getName())) return button;
        }
        return null;
    }

    private JComponent paletteCard(String title, String detail, NewItem item, String function) {
        JPanel card = new PaletteCard(title, detail);
        DragSource source = new DragSource(item, function, null);
        DragMouse mouse = new DragMouse(source);
        card.addMouseListener(mouse);
        card.addMouseMotionListener(mouse);
        card.getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "scenario.append");
        card.getActionMap().put("scenario.append", new javax.swing.AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { append(source); }
        });
        return card;
    }

    private void addBlocks(List<Scenario.Block> blocks, List<Integer> parent, JPanel into, int depth) {
        addGap(into, append(parent, 0), blocks.isEmpty());
        for (int i = 0; i < blocks.size(); i++) {
            Scenario.Block block = blocks.get(i);
            List<Integer> path = append(parent, i);
            ScenarioSentences.Text words = ScenarioSentences.block(block);
            ColorSource bar = block.kind() == Scenario.Block.Kind.MUTATE ? UiPalette::accent
                    : block.container() ? UiPalette.Tone.INFO::foreground : UiPalette.Tone.INFO::foreground;
            Card card = new Card(new Selection(false, path), words.title(), words.detail(), bar);
            card.remove.addActionListener(event -> removeBlock.accept(path));
            cards.add(card);
            into.add(card);
            if (block.container()) {
                JPanel children = new JPanel();
                children.setLayout(new BoxLayout(children, BoxLayout.Y_AXIS));
                children.setBorder(BorderFactory.createEmptyBorder(5, 16, 2, 0));
                addBlocks(block.blocks(), path, children, depth + 1);
                into.add(children);
            }
            addGap(into, append(parent, i + 1), false);
        }
    }

    private void addGap(JPanel into, List<Integer> path, boolean empty) {
        GapView gap = new GapView(path, false, empty);
        gaps.add(gap);
        into.add(gap);
    }

    private void addRuleGap(int index) {
        GapView gap = new GapView(List.of(index), true, scenario.get().rules().isEmpty());
        gaps.add(gap);
        content.add(gap);
    }

    private void append(DragSource source) {
        if (!editable()) return;
        if (source.item == NewItem.VALUE_RULE || source.item == NewItem.REFUSED_RULE) {
            addRule.accept(newRule(source.item), scenario.get().rules().size());
            return;
        }
        List<Integer> target = List.of(scenario.get().run().size());
        if (selected != null && !selected.rule()) {
            Scenario.Block block = BlockTree.get(scenario.get().run(), selected.path());
            if (block != null && block.container()) target = append(selected.path(), block.blocks().size());
        }
        addBlock.accept(newBlock(source), target);
    }

    private boolean editable() {
        return editing && !readOnly.get();
    }

    private Scenario.Block newBlock(DragSource source) {
        String first = scenario.get().functions().isEmpty() ? "function" : scenario.get().functions().getFirst().name();
        return switch (source.item) {
            case CALL -> Scenario.Block.call(source.function == null ? first : source.function, Scenario.Who.ME, Map.of());
            case REPEAT -> Scenario.Block.repeat("2", List.of());
            case VARY -> Scenario.Block.vary("value", "1, 2", List.of());
            case MUTATE -> Scenario.Block.mutate(first, List.of(Scenario.Change.SKIP, Scenario.Change.REPEAT));
            default -> throw new IllegalArgumentException("Not a block");
        };
    }

    private Scenario.Rule newRule(NewItem item) {
        Scenario.Fn reads = scenario.get().functions().stream().filter(fn -> !fn.returns().isEmpty()).findFirst().orElse(null);
        return item == NewItem.REFUSED_RULE ? Scenario.Rule.refused(Scenario.Who.OTHER)
                : Scenario.Rule.change(reads == null ? "function" : reads.name(), reads == null ? "value" : reads.returns().getFirst(), Scenario.Compare.AT_MOST, "0", Scenario.When.ALWAYS);
    }

    private void begin(DragSource source, MouseEvent event) {
        if (source.path == null && !editable()) return;
        drag = new Drag(source, event.getLocationOnScreen(), label(source));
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
        boolean wasDrag = drag.started;
        if (wasDrag) finishDrag(event.getLocationOnScreen());
        else {
            DragSource source = drag.source;
            drag = null;
            if (source.path == null) append(source);
            else select.accept(source.selection());
        }
    }

    private void updateDrag(Point screen) {
        Point here = new Point(screen);
        SwingUtilities.convertPointFromScreen(here, this);
        overlay.ghost = new Rectangle(here.x + 10, here.y + 10, Math.min(260, Math.max(100,
                overlay.getFontMetrics(getFont()).stringWidth(drag.title) + 24)), 30);
        Point canvasPoint = new Point(screen);
        SwingUtilities.convertPointFromScreen(canvasPoint, content);
        List<CanvasDropTargets.Gap> choices = gaps.stream().map(gap -> new CanvasDropTargets.Gap(
                SwingUtilities.convertRectangle(gap.getParent(), gap.getBounds(), content), gap.path, gap.rule)).toList();
        List<Integer> from = drag.source.path;
        boolean rule = drag.source.rule();
        drag.target = CanvasDropTargets.choose(choices, canvasPoint, from, rule);
        GapView chosen = gaps.stream().filter(gap -> gap.rule == rule && gap.path.equals(drag.target)).findFirst().orElse(null);
        overlay.line = chosen == null ? null : SwingUtilities.convertRectangle(chosen.getParent(), chosen.getBounds(), this);
        overlay.repaint();
    }

    private void finishDrag(Point screen) {
        Drag finished = drag;
        Point point = new Point(screen);
        SwingUtilities.convertPointFromScreen(point, scroll);
        boolean inside = scroll.contains(point) && editable();
        List<Integer> target = inside ? finished.target : null;
        stopDrag();
        if (target == null) return;
        DragSource source = finished.source;
        if (source.rule()) {
            if (source.path == null) addRule.accept(newRule(source.item), target.getFirst());
            else moveRule.accept(source.path.getFirst(), target.getFirst());
        } else if (source.path == null) addBlock.accept(newBlock(source), target);
        else moveBlock.accept(source.path, target);
    }

    private void cancelDrag() {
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

    private static List<Integer> append(List<Integer> path, int value) {
        List<Integer> out = new ArrayList<>(path);
        out.add(value);
        return List.copyOf(out);
    }

    private static JLabel section(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        label.setBorder(BorderFactory.createEmptyBorder(7, 3, 4, 3));
        return label;
    }

    private String label(DragSource source) {
        if (source.path != null) {
            if (source.rule()) return ScenarioSentences.rule(scenario.get().rules().get(source.path.getFirst()));
            Scenario.Block block = BlockTree.get(scenario.get().run(), source.path);
            return block == null ? "Block" : ScenarioSentences.block(block).title();
        }
        return switch (source.item) {
            case CALL -> source.function + "()";
            case REPEAT -> "Repeat";
            case VARY -> "Try values";
            case MUTATE -> "Mutate flow";
            case VALUE_RULE -> "Value rule";
            case REFUSED_RULE -> "Other must be refused";
        };
    }

    @Override public void close() { cancelDrag(); }

    private record DragSource(NewItem item, String function, List<Integer> path) {
        boolean rule() { return item == NewItem.VALUE_RULE || item == NewItem.REFUSED_RULE; }
        Selection selection() { return new Selection(rule(), path); }
    }

    private final class Drag {
        final DragSource source;
        final Point press;
        final String title;
        final java.awt.event.AWTEventListener listener;
        boolean started;
        List<Integer> target;

        Drag(DragSource source, Point press, String title) {
            this.source = source;
            this.press = press;
            this.title = title;
            listener = event -> {
                if (!(event instanceof MouseEvent mouse)) return;
                if (mouse.getID() == MouseEvent.MOUSE_DRAGGED || mouse.getID() == MouseEvent.MOUSE_MOVED) moved(mouse);
                else if (mouse.getID() == MouseEvent.MOUSE_RELEASED) {
                    if (SwingUtilities.isRightMouseButton(mouse)) cancelDrag(); else released(mouse);
                } else if (mouse.getID() == MouseEvent.MOUSE_PRESSED && SwingUtilities.isRightMouseButton(mouse)) cancelDrag();
            };
        }
    }

    private final class DragMouse extends MouseAdapter {
        private final DragSource source;
        DragMouse(DragSource source) { this.source = source; }
        @Override public void mousePressed(MouseEvent event) {
            if (SwingUtilities.isRightMouseButton(event)) cancelDrag();
            else if (SwingUtilities.isLeftMouseButton(event)) begin(source, event);
        }
        @Override public void mouseDragged(MouseEvent event) { moved(event); }
        @Override public void mouseReleased(MouseEvent event) { if (SwingUtilities.isLeftMouseButton(event)) released(event); }
    }

    private final class Card extends JPanel {
        final Selection selection;
        final JButton remove = StyledButton.ghost("×");
        ColorSource bar;

        Card(Selection selection, String title, String detail, ColorSource bar) {
            super(new BorderLayout(6, 1));
            this.selection = selection;
            this.bar = bar;
            setOpaque(false);
            setFocusable(true);
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, detail.isBlank() ? 38 : 54));
            setBorder(BorderFactory.createEmptyBorder(7, 10, 7, 5));
            // On the card, not its labels: a label with a tooltip swallows the mouse events the card needs.
            setToolTipText(Tooltips.text(detail.isBlank() ? title : title + "\n" + detail));
            JLabel heading = new JLabel(title);
            heading.setFont(heading.getFont().deriveFont(Font.BOLD));
            add(heading, BorderLayout.NORTH);
            if (!detail.isBlank()) {
                JLabel muted = new JLabel(detail);
                muted.setForeground(UiPalette.muted());
                add(muted, BorderLayout.CENTER);
            }
            remove.setToolTipText(Tooltips.text("Remove (Delete)"));
            add(remove, BorderLayout.EAST);
            NewItem item = selection.rule() ? NewItem.VALUE_RULE : blockItem(BlockTree.get(scenario.get().run(), selection.path()));
            DragMouse mouse = new DragMouse(new DragSource(item, null, selection.path()));
            addMouseListener(mouse);
            addMouseMotionListener(mouse);
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "scenario.select");
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "scenario.delete");
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, InputEvent.ALT_DOWN_MASK), "scenario.up");
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, InputEvent.ALT_DOWN_MASK), "scenario.down");
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_UP, 0), "scenario.focusUp");
            getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, 0), "scenario.focusDown");
            getActionMap().put("scenario.select", swingAction(() -> select.accept(selection)));
            getActionMap().put("scenario.delete", swingAction(() -> {
                if (selection.rule()) removeRule.accept(selection.path().getFirst()); else removeBlock.accept(selection.path());
            }));
            getActionMap().put("scenario.up", swingAction(() -> move(-1)));
            getActionMap().put("scenario.down", swingAction(() -> move(1)));
            getActionMap().put("scenario.focusUp", swingAction(() -> focus(-1)));
            getActionMap().put("scenario.focusDown", swingAction(() -> focus(1)));
        }

        void setEditing(boolean on) {
            remove.setEnabled(on);
            remove.setVisible(!readOnly.get());
        }

        private void focus(int delta) {
            int index = cards.indexOf(this) + delta;
            if (index >= 0 && index < cards.size()) cards.get(index).requestFocusInWindow();
        }

        private void move(int delta) {
            if (!editing || readOnly.get()) return;
            int index = selection.path().getLast();
            int target = index + delta;
            if (target < 0) return;
            if (selection.rule()) {
                if (target < scenario.get().rules().size()) moveRule.accept(index, target);
                return;
            }
            List<Integer> parent = selection.path().subList(0, selection.path().size() - 1);
            List<Scenario.Block> siblings = parent.isEmpty() ? scenario.get().run()
                    : Objects.requireNonNull(BlockTree.get(scenario.get().run(), parent)).blocks();
            if (target < siblings.size()) moveBlock.accept(selection.path(),
                    append(parent, delta < 0 ? index - 1 : index + 2));
        }

        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setColor(UiPalette.surface());
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 6, 6);
            g.setColor(selection.equals(selected) ? UiPalette.selectionBar() : UiPalette.line());
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 6, 6);
            g.setColor(bar.color());
            g.fillRoundRect(0, 0, 4, getHeight(), 6, 6);
            if (selection.equals(selected)) {
                g.setStroke(new BasicStroke(2));
                g.setColor(UiPalette.selectionBar());
                g.drawRoundRect(1, 1, getWidth() - 3, getHeight() - 3, 6, 6);
            }
            g.dispose();
            super.paintComponent(graphics);
        }
    }

    private static NewItem blockItem(Scenario.Block block) {
        if (block == null || block.kind() == null) return NewItem.CALL;
        return switch (block.kind()) {
            case CALL -> NewItem.CALL;
            case REPEAT -> NewItem.REPEAT;
            case VARY -> NewItem.VARY;
            case MUTATE -> NewItem.MUTATE;
        };
    }

    private final class GapView extends JComponent {
        final List<Integer> path;
        final boolean rule;
        final boolean empty;
        GapView(List<Integer> path, boolean rule, boolean empty) {
            this.path = path;
            this.rule = rule;
            this.empty = empty;
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, empty ? 34 : 10));
            setPreferredSize(new Dimension(20, empty ? 34 : 10));
            setToolTipText(empty ? Tooltips.text("Drop a block here") : null);
        }
        @Override protected void paintComponent(Graphics graphics) {
            if (!empty) return;
            Graphics2D g = (Graphics2D) graphics.create();
            g.setColor(UiPalette.line());
            g.setStroke(new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 1, new float[]{4, 4}, 0));
            g.drawRoundRect(1, 2, getWidth() - 3, getHeight() - 5, 5, 5);
            g.setColor(UiPalette.muted());
            String text = rule ? "Drop a rule here" : "Drop a block here";
            int x = Math.max(4, (getWidth() - g.getFontMetrics().stringWidth(text)) / 2);
            g.drawString(text, x, (getHeight() + g.getFontMetrics().getAscent()) / 2 - 2);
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
                g.setComposite(java.awt.AlphaComposite.SrcOver.derive(0.82f));
                g.setColor(UiPalette.surface());
                g.fillRoundRect(ghost.x, ghost.y, ghost.width, ghost.height, 6, 6);
                g.setColor(UiPalette.selectionBar());
                g.drawRoundRect(ghost.x, ghost.y, ghost.width, ghost.height, 6, 6);
                g.setColor(UiPalette.text());
                g.drawString(drag.title, ghost.x + 10, ghost.y + 20);
            }
            g.dispose();
        }
    }

    private static final class PaletteCard extends JPanel {
        PaletteCard(String title, String detail) {
            super(new BorderLayout(0, 1));
            setOpaque(false);
            setFocusable(true);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setAlignmentX(Component.LEFT_ALIGNMENT);
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
            setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
            setToolTipText(Tooltips.text(detail));
            JLabel heading = new JLabel(title);
            heading.setFont(heading.getFont().deriveFont(Font.BOLD));
            JLabel muted = new JLabel(detail);
            muted.setForeground(UiPalette.muted());
            add(heading, BorderLayout.NORTH);
            add(muted, BorderLayout.CENTER);
        }
        @Override protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setColor(UiPalette.surface());
            g.fillRoundRect(0, 0, getWidth(), getHeight(), 6, 6);
            g.setColor(UiPalette.line());
            g.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 6, 6);
            g.dispose();
            super.paintComponent(graphics);
        }
    }

    private interface ColorSource { Color color(); }

    private static javax.swing.Action swingAction(Runnable run) {
        return new javax.swing.AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) { run.run(); }
        };
    }
}
