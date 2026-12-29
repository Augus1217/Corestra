package dev.nquangit.corestra.ui.retry;

import dev.nquangit.corestra.http.answer.AnswerGuess;
import dev.nquangit.corestra.http.answer.AnswerRules;
import dev.nquangit.corestra.ui.component.InlineMessage;
import dev.nquangit.corestra.ui.component.StyledButton;
import dev.nquangit.corestra.ui.component.Toast;
import dev.nquangit.corestra.ui.component.UiPalette;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/** Asks once per server what its answers mean, when they all say 200; takes no room until there is something to ask. */
public final class AnswerQuestion extends JPanel {
    private AnswerRules.Store store;
    private Runnable answered = () -> { };
    private int asked;
    private AnswerGuess shown;

    public AnswerQuestion() {
        super(new BorderLayout());
        setName("answerQuestion");
        setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        setVisible(false);
    }

    /** @param answered runs after the user has chosen how to read the answers */
    public void setStore(AnswerRules.Store store, Runnable answered) {
        this.store = store; this.answered = answered;
        store.onChange(() -> javax.swing.SwingUtilities.invokeLater(() -> { if (shown != null && !open(shown)) close(); })); // answered in another tab
    }

    /** Whether nobody has answered this in the meantime: "Use it" would then replace a rule of the user's own. */
    private boolean open(AnswerGuess guess) {
        if (store.byStatus().contains(guess.host())) return false;
        List<AnswerRules.Rule> own = store.rules().rules().stream().filter(rule -> rule.isFor(guess.host())).toList();
        return guess.completes() ? !store.leftUnclear.contains(guess.host()) && own.stream().anyMatch(rule -> rule.id().equals(guess.rule().id()) && rule.refused().isEmpty() && rule.accepted().equals(guess.rule().accepted())) : own.isEmpty();
    }

    /** Also drops a look that is still running, which would ask the same again. */
    private void close() { asked++; show(null); }

    /** Looks at these answers off the event thread. A question on screen goes when they no longer lead to it, but stays when there were too few to tell. */
    public void offer(Supplier<List<AnswerGuess.Sample>> samples) {
        if (store == null) return;
        int mine = ++asked;
        AnswerRules rules = store.rules();
        List<String> byStatus = store.byStatus();
        if (shown != null && !open(shown)) show(null);
        String host = shown == null ? null : shown.host();
        new SwingWorker<Optional<AnswerGuess>, Void>() {
            private boolean few;
            @Override protected Optional<AnswerGuess> doInBackground() {
                List<AnswerGuess.Sample> seen = samples.get();
                long same = host == null ? 0 : seen.stream().filter(sample -> AnswerRules.host(sample.request()).equalsIgnoreCase(host)).count();
                few = same > 0 && same < AnswerGuess.ENOUGH;
                return AnswerGuess.of(rules, byStatus, seen);
            }
            @Override protected void done() {
                if (mine != asked) return;
                try {
                    AnswerGuess guess = get().filter(AnswerQuestion.this::open).orElse(null);
                    if (guess != null || !few) show(guess);
                }
                catch (Exception failed) { dev.nquangit.corestra.diagnostics.CorestraLog.report(dev.nquangit.corestra.diagnostics.CorestraLog.Area.EXTENSION, "Answer rules", "Answers could not be read: " + failed.getMessage()); }
            }
        }.execute();
    }

    void show(AnswerGuess guess) {
        shown = guess;
        removeAll();
        if (guess != null) {
            StyledButton use = StyledButton.neutral("Use it"), status = StyledButton.ghost(guess.completes() ? "Leave it unclear" : "HTTP status is enough"), edit = StyledButton.ghost("Edit…");
            use.addActionListener(event -> answer(guess, () -> store.put(guess.rule()), "Answers of " + guess.host() + " are read by " + guess.selector() + " from now on. Change it in Project › Answer rules"));
            if (guess.completes()) status.addActionListener(event -> { store.leftUnclear.add(guess.host()); close(); });
            else status.addActionListener(event -> answer(guess, () -> store.keepByStatus(guess.host()), "Answers of " + guess.host() + " are read by their status. Change it in Project › Answer rules"));
            edit.addActionListener(event -> { if (AnswerRuleDialog.edit(this, store, guess.rule(), guess.example().request(), guess.example().status(), guess.example().response())) { close(); answered.run(); } });
            add(new InlineMessage(UiPalette.Tone.INFO, guess.question(), use, status, edit), BorderLayout.CENTER);
        }
        setVisible(guess != null);
        revalidate(); repaint();
    }

    private void answer(AnswerGuess guess, Runnable save, String said) {
        if (!open(guess)) {
            close();
            Toast.show(getParent(), UiPalette.Tone.INFO, "Nothing changed: you have already said how to read the answers of " + guess.host() + ". See Project › Answer rules", null, null);
            return;
        }
        try { save.run(); }
        catch (RuntimeException failed) { Toast.error(this, "Not saved: " + failed.getMessage()); return; }
        Toast.success(getParent(), said);
        close();
        answered.run();
    }
}
