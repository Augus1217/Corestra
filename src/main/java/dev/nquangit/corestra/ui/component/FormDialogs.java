package dev.nquangit.corestra.ui.component;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JOptionPane;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JPopupMenu;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import javax.swing.table.TableModel;
import javax.swing.text.JTextComponent;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsEnvironment;
import java.awt.Insets;
import java.awt.Rectangle;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * OK/Cancel form dialogs that fit small screens: resizable, bounded to the owner's monitor,
 * scrolled when the form is taller than the screen, polished like the main tabs, and with any
 * in-progress table cell edit committed before the caller reads the form.
 */
public final class FormDialogs {
    private FormDialogs() {
    }

    /** Size preference prefix: {@code corestra.dialog.size.<key>} = {@code "WxH"}. */
    public static final String SIZE_PREFIX = "corestra.dialog.size.";
    // A size within this many pixels of the one the code set is not a user resize (window managers nudge sizes).
    private static final int RESIZE_TOLERANCE = 3;
    private static final int MIN_REMEMBERED_WIDTH = 240, MIN_REMEMBERED_HEIGHT = 140;
    private static volatile Function<String, String> sizeReader;
    private static volatile BiConsumer<String, String> sizeWriter;

    /**
     * Installs the process-wide store for remembered dialog sizes (bootstrap: Burp user preferences).
     * {@code null} removes it; without a store sizes are simply not remembered.
     */
    public static void installSizeStore(Function<String, String> reader, BiConsumer<String, String> writer) {
        sizeReader = reader;
        sizeWriter = writer;
    }

    /**
     * Shows {@code content} in a modal OK/Cancel dialog.
     *
     * @return {@code true} when the user pressed OK
     */
    public static boolean showForm(Component parent, JComponent content, String title) {
        return showForm(parent, content, title, null);
    }

    /**
     * Shows {@code content} in a modal OK/Cancel dialog that reopens at the size the user last gave dialogs of
     * {@code sizeKey} (a stable code constant such as {@code "access.authProvider"}; {@code null} = not remembered).
     * Esc and ✕ ask first when the user changed an input (see {@link #pickOnly}); Cancel closes at once. The same
     * {@code content} shown again (after an invalid OK) is still compared with its first opening.
     *
     * @return {@code true} when the user pressed OK
     */
    public static boolean showForm(Component parent, JComponent content, String title, String sizeKey) {
        return showForm(parent, content, title, sizeKey, null);
    }

    /** {@link #showForm(Component, JComponent, String, String)} whose OK button says {@code okText}, e.g. "Import" (null = OK). */
    public static boolean showForm(Component parent, JComponent content, String title, String sizeKey, String okText) {
        UiPolish.apply(content);
        JComponent body = content;
        Rectangle screen = usableScreen(parent);
        Dimension preferred = content.getPreferredSize();
        if (screen != null && (preferred.height > screen.height - 140 || preferred.width > screen.width - 60)) {
            JScrollPane scroll = new JScrollPane(content);
            scroll.setBorder(BorderFactory.createEmptyBorder());
            scroll.getVerticalScrollBar().setUnitIncrement(16);
            scroll.setPreferredSize(new Dimension(Math.min(preferred.width + 20, screen.width - 60),
                    Math.min(preferred.height + 4, screen.height - 140)));
            body = scroll;
        }
        if (content.getClientProperty(OPENED_WITH) == null) content.putClientProperty(OPENED_WITH, inputs(content));
        JTextComponent start = startsWithText(content);
        JOptionPane pane = new JOptionPane(body, JOptionPane.PLAIN_MESSAGE, JOptionPane.OK_CANCEL_OPTION) {
            @Override public void selectInitialValue() {
                super.selectInitialValue();
                if (start != null) start.requestFocusInWindow(); // on OK, a space typed at once would press it
            }
            @Override public void setValue(Object value) {
                boolean closed = value == null || Integer.valueOf(CLOSED_OPTION).equals(value); // ✕ or Esc
                if (closed && changed(content) && !confirmDiscard(this, title)) return;
                if (Integer.valueOf(JOptionPane.OK_OPTION).equals(value) && content.getClientProperty(OK_BLOCKED) != null) return;
                super.setValue(closed ? CLOSED_OPTION : value); // null would leave the dialog open
            }
        };
        acceptOnEnter(content, pane);
        JButton ok = MessageDialogs.okCancel(pane, okText == null ? "OK" : okText);
        JDialog dialog = pane.createDialog(parent, title);
        java.beans.PropertyChangeListener okState = event -> showOkState(ok, content);
        content.addPropertyChangeListener(OK_BLOCKED, okState);
        content.addPropertyChangeListener(OK_TEXT, okState);
        if (content.getClientProperty(ALSO) instanceof String also) {
            StyledButton second = StyledButton.neutral(also);
            content.putClientProperty(ALSO_PRESSED, null);
            second.addActionListener(event -> { content.putClientProperty(ALSO_PRESSED, true); pane.setValue(JOptionPane.OK_OPTION); });
            content.addPropertyChangeListener(OK_BLOCKED, event -> second.setEnabled(content.getClientProperty(OK_BLOCKED) == null));
            second.setEnabled(content.getClientProperty(OK_BLOCKED) == null);
            pane.setOptions(new Object[]{ok, second, pane.getOptions()[1]});
        }
        showOkState(ok, content);
        dialog.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE); // setValue above decides
        dialog.setResizable(true);
        if (screen != null) {
            dialog.setSize(Math.min(dialog.getWidth(), screen.width), Math.min(dialog.getHeight(), screen.height));
            dialog.setLocationRelativeTo(parent);
        }
        Fit fit = autoFit(dialog, sizeKey);
        int[] needed = {0};
        java.beans.PropertyChangeListener refit = event -> SwingUtilities.invokeLater(() -> {
            int before = needed[0]; needed[0] = content.getPreferredSize().height;
            if (needed[0] > before || !userResized(dialog.getSize(), fit.lastAuto)) fitToContent(dialog, fit); // a height the user chose stays until the content needs more than it did
        });
        content.addPropertyChangeListener(REFIT, refit);
        dialog.setVisible(true);
        dialog.dispose();
        content.removePropertyChangeListener(REFIT, refit);
        content.removePropertyChangeListener(OK_BLOCKED, okState);
        content.removePropertyChangeListener(OK_TEXT, okState);
        Object value = pane.getValue();
        commitEdits(content);
        return value instanceof Integer option && option == JOptionPane.OK_OPTION;
    }

    /** The field the typing starts in, when it is not the first one of the form. */
    public static void startAt(JComponent content, JTextComponent field) { content.putClientProperty(START, field); }
    private static final String START = "corestra.form.start", REFIT = "corestra.form.refit";

    /** Gives the dialog of {@code content} the height it needs now; for a text that became longer or shorter, which no show or hide tells. */
    public static void refit(JComponent content) { content.putClientProperty(REFIT, new Object()); }

    /** The text field a form begins with, or null when something else comes first. */
    static JTextComponent startsWithText(Component part) {
        if (part instanceof JComponent form && form.getClientProperty(START) instanceof JTextComponent field) return field;
        List<Component> first = new ArrayList<>();
        firstInput(part, first);
        return !first.isEmpty() && first.getFirst() instanceof JTextComponent text ? text : null;
    }

    private static void firstInput(Component part, List<Component> found) {
        if (!found.isEmpty() || !part.isVisible()) return;
        if (part instanceof JTextComponent text ? text.isEditable() && text.isEnabled() : part instanceof javax.swing.AbstractButton || part instanceof JComboBox<?> || part instanceof JTable || part instanceof ChipField || part instanceof javax.swing.JList<?>) found.add(part);
        else if (part instanceof Container container) for (Component child : container.getComponents()) firstInput(child, found);
    }

    /** Enter in a text field means OK; left to the option pane it closed the dialog and dropped what was typed. */
    private static void acceptOnEnter(JComponent content, JOptionPane pane) {
        content.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT)
                .put(javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ENTER, 0), "corestra.accept");
        content.getActionMap().put("corestra.accept", new javax.swing.AbstractAction() {
            @Override public boolean isEnabled() { // buttons, lists and tables keep their own Enter
                return java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner() instanceof javax.swing.JTextField;
            }
            @Override public void actionPerformed(java.awt.event.ActionEvent event) {
                if (accepts(java.awt.KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner())) pane.setValue(JOptionPane.OK_OPTION);
            }
        });
    }

    /** Not in a filter: what it hides may be ticked, and Enter there means "find". Taken all the same, or the option pane would press its button. */
    static boolean accepts(Component focused) { return !(focused instanceof FilterField); }

    private static final String OK_BLOCKED = "corestra.form.okBlocked";

    /** While {@code reason} is not null, OK of the dialog showing {@code content} is off and its tooltip says why. */
    public static void blockOk(JComponent content, String reason) {
        content.putClientProperty(OK_BLOCKED, reason);
    }

    private static final String OK_TEXT = "corestra.form.okText", ALSO = "corestra.form.also", ALSO_PRESSED = "corestra.form.alsoPressed";

    /** Changes what the OK button of the dialog showing {@code content} says, for example with a number that follows the form. */
    public static void okText(JComponent content, String text) { content.putClientProperty(OK_TEXT, text); }

    /** A second way to accept the form, beside OK; {@link #also} tells which one was pressed. */
    public static void offerAlso(JComponent content, String text) { content.putClientProperty(ALSO, text); }
    public static boolean also(JComponent content) { return content.getClientProperty(ALSO_PRESSED) != null; }

    private static void showOkState(JButton ok, JComponent content) {
        if (content.getClientProperty(OK_TEXT) instanceof String text) ok.setText(text);
        String reason = (String) content.getClientProperty(OK_BLOCKED);
        ok.setEnabled(reason == null);
        ok.setToolTipText(Tooltips.text(reason));
    }

    private static final String OPENED_WITH = "corestra.form.openedWith", PICK_ONLY = "corestra.form.pickOnly";

    /** Marks a form (or a part, such as a filter) whose inputs only pick something: Esc and ✕ never ask about it. */
    public static <T extends JComponent> T pickOnly(T part) {
        part.putClientProperty(PICK_ONLY, true);
        return part;
    }

    /** Marks a rebuilt form that already holds the user's edits: Esc and ✕ ask even when nothing changed since it opened. */
    public static void markChanged(JComponent content) {
        content.putClientProperty(OPENED_WITH, List.of("edited before"));
    }

    /** {@code fill} adds inputs that were read after the form opened: they are no edit, unless the user has edited something already. */
    public static void keepUnchanged(JComponent content, Runnable fill) {
        boolean edited = changed(content);
        fill.run();
        if (!edited) content.putClientProperty(OPENED_WITH, inputs(content));
    }

    /** Whether the inputs below {@code content} differ from those it first opened with. */
    static boolean changed(JComponent content) {
        return !inputs(content).equals(content.getClientProperty(OPENED_WITH));
    }

    private static boolean confirmDiscard(Component dialogContent, String title) {
        return MessageDialogs.confirm(dialogContent, "Discard what you entered?", title, "Discard", "Keep editing");
    }

    /** What the user entered below {@code root}, in component order; ends no edit and changes nothing. */
    static List<Object> inputs(Component root) {
        List<Object> values = new ArrayList<>();
        collectInputs(root, values);
        return values;
    }

    private static void collectInputs(Component part, List<Object> values) {
        if (part instanceof JComponent component && component.getClientProperty(PICK_ONLY) != null) return;
        switch (part) {
            case JTextComponent text -> {
                if (text.isEditable()) values.add(text.getText());
            }
            case JToggleButton toggle -> values.add(toggle.isSelected());
            case JComboBox<?> combo -> values.add(combo.isEditable() ? combo.getEditor().getItem() : combo.getSelectedItem());
            case ChipField chips -> {
                values.add(chips.getValues());
                if (chips.input() != null) values.add(chips.input().getText());
            }
            case JTable table -> collectCells(table, values);
            case Container container -> {
                for (Component child : container.getComponents()) collectInputs(child, values);
            }
            default -> { }
        }
    }

    private static void collectCells(JTable table, List<Object> values) {
        TableModel model = table.getModel();
        int editedRow = table.isEditing() ? table.convertRowIndexToModel(table.getEditingRow()) : -1;
        int editedColumn = table.isEditing() ? table.convertColumnIndexToModel(table.getEditingColumn()) : -1;
        for (int row = 0; row < model.getRowCount(); row++) {
            List<Object> cells = new ArrayList<>();
            for (int column = 0; column < model.getColumnCount(); column++) {
                Object value = model.getValueAt(row, column);
                if (row == editedRow && column == editedColumn) {
                    List<Object> typed = inputs(table.getEditorComponent());
                    // An open editor nobody typed in is no change.
                    if (typed.size() == 1 && !Objects.toString(typed.getFirst(), "").equals(Objects.toString(value, ""))) {
                        value = typed.getFirst();
                    }
                }
                cells.add(value);
            }
            values.add(cells);
        }
    }

    /** {@link #autoFit(Window, String)} without remembering the size. */
    public static void autoFit(Window window) {
        autoFit(window, null);
    }

    /**
     * Refits {@code window} whenever a component inside it is shown or hidden (for example rule
     * fields that appear for one extractor type). Until the user resizes the window the height follows
     * the content and the width only grows; once the user resized it (or it opened at a remembered size)
     * it never shrinks and only grows when the content needs more room. The window never exceeds or
     * leaves its screen. The listener is removed when the window closes. Call after the window's
     * initial size is set; {@code sizeKey} as in {@link #rememberSize}.
     */
    public static Fit autoFit(Window window, String sizeKey) {
        if (window == null || GraphicsEnvironment.isHeadless()) return null;
        Fit fit = rememberSize(window, sizeKey);
        boolean[] pending = {false};
        AWTEventListener listener = event -> {
            int id = event.getID();
            if ((id != ComponentEvent.COMPONENT_SHOWN && id != ComponentEvent.COMPONENT_HIDDEN)
                    || !(event.getSource() instanceof Component source) || source == window
                    || !window.isShowing() || !SwingUtilities.isDescendingFrom(source, window)
                    || SwingUtilities.getAncestorOfClass(JPopupMenu.class, source) != null || pending[0]) {
                return;
            }
            pending[0] = true; // one refit per burst of visibility changes
            SwingUtilities.invokeLater(() -> {
                pending[0] = false;
                fitToContent(window, fit);
            });
        };
        Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.COMPONENT_EVENT_MASK);
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                Toolkit.getDefaultToolkit().removeAWTEventListener(listener);
            }
        });
        return fit;
    }

    /**
     * Reopens {@code window} at the size the user last gave windows of {@code sizeKey} (clamped to the
     * screen, centred on the owner) and stores its size on close when the user resized it. Call after the
     * window's initial size is set. Does nothing to the size when {@code sizeKey} is null or none is stored.
     */
    public static Fit rememberSize(Window window, String sizeKey) {
        Fit fit = new Fit(window.getSize());
        if (sizeKey == null || GraphicsEnvironment.isHeadless()) return fit;
        Dimension stored = parseSize(read(sizeKey));
        if (stored != null) {
            Rectangle screen = usableScreen(window.getOwner() != null ? window.getOwner() : window);
            window.setSize(clampSize(stored, screen));
            window.setLocationRelativeTo(window.getOwner());
            fit.lastAuto = null; // a remembered size is the user's choice: never shrink it
        }
        window.addWindowListener(new WindowAdapter() {
            @Override public void windowClosed(WindowEvent event) {
                if (userResized(window.getSize(), fit.lastAuto)) write(sizeKey, formatSize(window.getSize()));
            }
        });
        return fit;
    }

    /** Sizing memory of one window: the size the code last set, {@code null} once the user sized it. */
    public static final class Fit {
        private Dimension lastAuto;

        private Fit(Dimension lastAuto) {
            this.lastAuto = lastAuto;
        }
    }

    static void fitToContent(Window window, Fit fit) {
        if (!window.isShowing()) return;
        window.invalidate(); // revalidate() stops at the root pane: without this the window answers with its old preferred size
        window.validate();
        boolean user = userResized(window.getSize(), fit.lastAuto);
        Rectangle bounds = fittedBounds(window.getBounds(), user ? null : fit.lastAuto, window.getPreferredSize(),
                usableScreen(window));
        fit.lastAuto = user ? null : bounds.getSize();
        if (bounds.equals(window.getBounds())) return;
        window.setBounds(bounds);
        window.validate();
    }

    /** True when {@code current} is not the size the code set last ({@code lastAuto} null = the user already sized it). */
    static boolean userResized(Dimension current, Dimension lastAuto) {
        return lastAuto == null || Math.abs(current.width - lastAuto.width) > RESIZE_TOLERANCE
                || Math.abs(current.height - lastAuto.height) > RESIZE_TOLERANCE;
    }

    /**
     * Next bounds of a refitting window: the width only grows to the content; the height follows the content
     * until the user resized the window (see {@link #userResized}), after which it only grows too. Bounded to
     * and kept on {@code screen} (null = unbounded).
     */
    static Rectangle fittedBounds(Rectangle current, Dimension lastAuto, Dimension preferred, Rectangle screen) {
        int width = Math.max(current.width, preferred.width);
        int height = userResized(current.getSize(), lastAuto) ? Math.max(current.height, preferred.height) : preferred.height;
        Rectangle bounds = new Rectangle(current.x, current.y, width, height);
        if (screen != null) {
            bounds.width = Math.min(width, screen.width);
            bounds.height = Math.min(height, screen.height);
            bounds.x = Math.max(screen.x, Math.min(bounds.x, screen.x + screen.width - bounds.width));
            bounds.y = Math.max(screen.y, Math.min(bounds.y, screen.y + screen.height - bounds.height));
        }
        return bounds;
    }

    /** A remembered size bounded to {@code screen} (null = unbounded) and never smaller than a usable minimum. */
    static Dimension clampSize(Dimension size, Rectangle screen) {
        int width = Math.max(MIN_REMEMBERED_WIDTH, size.width), height = Math.max(MIN_REMEMBERED_HEIGHT, size.height);
        return screen == null ? new Dimension(width, height)
                : new Dimension(Math.min(width, screen.width), Math.min(height, screen.height));
    }

    /** Parses {@code "WxH"}; null when absent or malformed. */
    static Dimension parseSize(String text) {
        if (text == null) return null;
        String[] parts = text.strip().split("x", -1);
        if (parts.length != 2) return null;
        try {
            int width = Integer.parseInt(parts[0]), height = Integer.parseInt(parts[1]);
            return width > 0 && height > 0 ? new Dimension(width, height) : null;
        } catch (NumberFormatException malformed) {
            return null;
        }
    }

    static String formatSize(Dimension size) {
        return size.width + "x" + size.height;
    }

    /** A small remembered layout choice (sizes, folds); null = nothing stored. */
    public static String read(String key) {
        Function<String, String> reader = sizeReader;
        return reader == null ? null : reader.apply(SIZE_PREFIX + key);
    }

    public static void write(String key, String value) {
        BiConsumer<String, String> writer = sizeWriter;
        if (writer != null) writer.accept(SIZE_PREFIX + key, value);
    }

    /** Commits every in-progress table cell edit below {@code root} so models hold the typed values. */
    public static void commitEdits(Component root) {
        if (root instanceof JTable table && table.isEditing() && !table.getCellEditor().stopCellEditing()) {
            table.getCellEditor().cancelCellEditing();
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                commitEdits(child);
            }
        }
    }

    private static Rectangle usableScreen(Component parent) {
        if (GraphicsEnvironment.isHeadless()) return null;
        GraphicsConfiguration configuration = parent == null ? null : parent.getGraphicsConfiguration();
        if (configuration == null) {
            configuration = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice().getDefaultConfiguration();
        }
        Rectangle bounds = configuration.getBounds();
        Insets insets = Toolkit.getDefaultToolkit().getScreenInsets(configuration);
        return new Rectangle(bounds.x + insets.left, bounds.y + insets.top,
                bounds.width - insets.left - insets.right, bounds.height - insets.top - insets.bottom);
    }
}
