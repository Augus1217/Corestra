package dev.nquangit.corestra.ui.retry;

import dev.nquangit.corestra.http.answer.AnswerRules;
import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AnswerRuleDialogTest {
    @Test void anUntouchedConditionIsLeftOutAndAStoredRuleComesBackUnchanged() throws Exception {
        String request = "POST /api/pay HTTP/1.1\r\nHost: bank.test\r\n\r\n", response = "HTTP/1.1 200 OK\r\n\r\n{\"code\":\"E1\"}";
        SwingUtilities.invokeAndWait(() -> {
            AnswerRules.Rule fresh = new AnswerRuleDialog(null, request, 200, response).rule();
            assertEquals("bank.test", fresh.host());
            assertTrue(fresh.problem().isPresent(), "nothing says accepted or refused yet");
            var condition = new ConditionDraft(true, 1, dev.nquangit.corestra.http.retry.RetryConditionSource.RESPONSE_JSON_PATH, "code",
                    dev.nquangit.corestra.flow.control.StepConditionOperator.EQUALS, "00", false, false).toCondition();
            AnswerRules.Rule stored = new AnswerRules.Rule("bank.test", "^/api", "message", List.of(condition), List.of());
            assertEquals(stored, new AnswerRuleDialog(stored, request, 200, response).rule());
        });
    }

    @Test void howTheAnswerReadsStaysInSightWhateverTheHeight() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            AnswerRuleDialog form = new AnswerRuleDialog(null, "GET / HTTP/1.1\r\nHost: bank.test\r\n\r\n", 200, "HTTP/1.1 200 OK\r\n\r\n{}");
            form.setSize(680, 260);
            form.doLayout();
            java.awt.Component result = ((java.awt.BorderLayout) form.getLayout()).getLayoutComponent(java.awt.BorderLayout.SOUTH);
            assertTrue(result.getHeight() > 30 && result.getY() + result.getHeight() <= 260, result.getBounds().toString());
        });
    }

    @Test void aHalfTypedConditionIsNotAnErrorYet() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var half = new ConditionDraft(true, 1, dev.nquangit.corestra.http.retry.RetryConditionSource.RESPONSE_JSON_PATH, "code",
                    dev.nquangit.corestra.flow.control.StepConditionOperator.EQUALS, "", false, false);
            assertEquals("Condition on “code” needs a value to compare with", half.error());
            assertFalse(new RetryConditionEditor(half, draft -> { }).getComponent(1).isVisible());
        });
    }
}
