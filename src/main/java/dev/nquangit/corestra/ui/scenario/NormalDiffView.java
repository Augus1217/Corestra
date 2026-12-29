package dev.nquangit.corestra.ui.scenario;

import burp.api.montoya.MontoyaApi;
import dev.nquangit.corestra.access.evaluate.OwnerDiff;
import dev.nquangit.corestra.http.diff.DiffIgnoreRules;
import dev.nquangit.corestra.http.diff.IgnoredEverywhere;
import dev.nquangit.corestra.http.diff.ResponseDiff;
import dev.nquangit.corestra.manual.ManualIgnoreRules;
import dev.nquangit.corestra.scenario.NormalRun;
import dev.nquangit.corestra.scenario.ScenarioResult;
import dev.nquangit.corestra.ui.component.ResponseDiffTable;
import dev.nquangit.corestra.ui.component.WrappedText;

import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.util.function.Function;

/** What the answer of a step has other than the same step of the normal run. Facts only: it changes no verdict. */
final class NormalDiffView extends JPanel {
    private final MontoyaApi api;
    private final Function<ScenarioResult.Sent, NormalRun> normal;
    final WrappedText caption = new WrappedText("");
    private final ResponseDiffTable table = new ResponseDiffTable("Normal run", "This case");
    private int asked;

    NormalDiffView(MontoyaApi api, Function<ScenarioResult.Sent, NormalRun> normal) {
        super(new BorderLayout());
        this.api = api; this.normal = normal;
        caption.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        add(caption, BorderLayout.NORTH);
        add(table, BorderLayout.CENTER);
    }

    void show(ScenarioResult.Sent sent) {
        int mine = ++asked;
        NormalRun found = sent == null ? null : normal.apply(sent);
        boolean compared = found != null && found.why().isBlank();
        table.setVisible(false);
        caption.setText(compared ? "Comparing…" : found == null ? "Choose a request." : found.why());
        if (!compared) return;
        new SwingWorker<ResponseDiff.Result, Void>() {
            @Override protected ResponseDiff.Result doInBackground() {
                return OwnerDiff.diff(found.sent().response(), sent.response(), api == null ? DiffIgnoreRules.builtIn() : new ManualIgnoreRules(ManualIgnoreRules.load(api.persistence().extensionData()), new IgnoredEverywhere(api.persistence().extensionData()).rules()));
            }
            @Override protected void done() {
                if (mine != asked) return;
                try {
                    ResponseDiff.Result diff = get();
                    caption.setText(words(found, sent, diff));
                    table.show(diff);
                    table.setVisible(true);
                    revalidate();
                } catch (Exception failed) { caption.setText("These answers could not be compared: " + ScenariosPanel.message(failed.getCause() == null ? failed : failed.getCause())); }
            }
        }.execute();
    }

    private static String words(NormalRun found, ScenarioResult.Sent sent, ResponseDiff.Result diff) {
        int count = OwnerDiff.differences(diff);
        long ignored = diff.fields().stream().filter(each -> each.ignored() && each.change() != ResponseDiff.Change.SAME).count() + diff.headers().stream().filter(each -> each.ignored() && each.change() != ResponseDiff.Change.SAME).count();
        if (diff.bodyBy() != null) ignored++;
        return "Case " + found.row().number() + ", “" + found.row().label() + "”, step " + found.sent().step() + (found.sent().who().equals(sent.who()) ? "" : ", sent there by " + found.sent().whom()) + ": " + (count == 0 ? diff.truncated() ? "no difference in what was compared" : "the same answer" : (diff.truncated() ? "at least " : "") + (count == 1 ? "1 difference" : count + " differences"))
                + (ignored > 0 ? ". " + ignored + " more ignored, by the ignore rules of Manual Testing › Compare and Project › Ignored fields" : "")
                + (diff.truncated() ? ". Only the first " + ResponseDiff.MAX_FIELDS + " fields were compared, not the rest" : "")
                + (cut(sent) || cut(found.sent()) ? ". An answer was too long to keep whole, so only its beginning is compared, as text" : "");
    }

    private static boolean cut(ScenarioResult.Sent sent) { return sent.response().endsWith("… cut"); }
}
