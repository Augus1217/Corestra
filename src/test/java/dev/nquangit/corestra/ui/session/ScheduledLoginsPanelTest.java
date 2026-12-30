package dev.nquangit.corestra.ui.session;

import dev.nquangit.corestra.session.SessionScheduledJob;
import dev.nquangit.corestra.session.SessionSchedulerSnapshot;
import org.junit.jupiter.api.Test;

import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ScheduledLoginsPanelTest {
    @Test
    void refreshesOnlyWhenShowingAndStopsAfterClose() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        SwingUtilities.invokeAndWait(() -> {
            ScheduledLoginsPanel panel = new ScheduledLoginsPanel(() -> {
                reads.incrementAndGet();
                return snapshot();
            }, List::of, id -> { });
            JPanel host = new JPanel();
            host.add(panel);
            panel.refreshJobs();
            assertEquals(0, reads.get());
            try {
                host.addNotify();
                assertTrue(panel.isShowing());
                assertTrue(reads.get() > 0, "Showing the page should load immediately");
                host.setVisible(false);
                int hiddenReads = reads.get();
                panel.refreshJobs();
                assertEquals(hiddenReads, reads.get());
                host.setVisible(true);
                assertTrue(reads.get() > hiddenReads);
                panel.close();
                int closedReads = reads.get();
                panel.refreshJobs();
                assertEquals(closedReads, reads.get());
            } finally {
                panel.close();
                host.removeNotify();
            }
        });
    }

    @Test
    void aFailedReadSaysWhy() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ScheduledLoginsPanel panel = new ScheduledLoginsPanel(() -> { throw new IllegalStateException("closed"); }, List::of, id -> { });
            JPanel host = new JPanel();
            host.add(panel);
            try {
                host.addNotify();
                assertEquals("Scheduler status unavailable: closed", panel.summary.getText());
            } finally {
                panel.close();
                host.removeNotify();
            }
        });
    }

    @Test
    void theEditActionOfARowOpensItsSchedule() throws Exception {
        List<String> opened = new java.util.ArrayList<>();
        SwingUtilities.invokeAndWait(() -> {
            ScheduledLoginsPanel panel = new ScheduledLoginsPanel(ScheduledLoginsPanelTest::snapshot, List::of, opened::add);
            JPanel host = new JPanel();
            host.add(panel);
            try {
                host.addNotify();
                panel.table.setRowSelectionInterval(0, 0);
                panel.table.getActionMap().get("corestra.rowEdit").actionPerformed(new java.awt.event.ActionEvent(panel.table, 0, ""));
            } finally {
                panel.close();
                host.removeNotify();
            }
        });
        assertEquals(List.of("binding"), opened);
    }

    @Test
    void rendersCountdownAndKeepsLastOutcomeSeparateFromCurrentStatus() {
        ScheduledLoginsPanel.JobsTableModel model = new ScheduledLoginsPanel.JobsTableModel();
        model.update(snapshot(), List.of());
        assertEquals(1, model.getRowCount());
        assertEquals("Retry / backoff", model.getValueAt(0, 3));
        assertTrue(model.getValueAt(0, 8).toString().startsWith("In 30 s"));
        assertEquals("SKIPPED", model.getValueAt(0, 9));
        assertFalse(model.isCellEditable(0, 0));
        assertEquals(dev.nquangit.corestra.ui.component.UiPalette.Tone.WARN,
                ScheduledLoginsPanel.tone(String.valueOf(model.getValueAt(0, 3))));
        assertEquals(dev.nquangit.corestra.ui.component.UiPalette.Tone.INFO, ScheduledLoginsPanel.tone("Running"));
        assertEquals(dev.nquangit.corestra.ui.component.UiPalette.Tone.MUTED, ScheduledLoginsPanel.tone("Stopped"));
    }

    @Test
    void neverShowsTheFlowIdWhenTheFlowIsMissing() {
        ScheduledLoginsPanel.JobsTableModel model = new ScheduledLoginsPanel.JobsTableModel();
        model.update(snapshot(), List.of());
        String flowColumn = model.getValueAt(0, 2).toString();
        assertFalse(flowColumn.contains("keep"), flowColumn);
        assertTrue(flowColumn.contains("deleted flow"), flowColumn);
    }

    private static SessionSchedulerSnapshot snapshot() {
        return new SessionSchedulerSnapshot(1000, true, false, 0, 4, 0, List.of(
                new SessionScheduledJob("binding", "Alice handler", "Alice", "Keep-alive", "keep",
                        SessionScheduledJob.Status.BACKOFF, 10, 900, 1000, 100, 31000, "SKIPPED")));
    }
}
