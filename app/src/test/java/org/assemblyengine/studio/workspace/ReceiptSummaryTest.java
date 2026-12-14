package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Dates;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ReceiptSummaryTest {
  private static final Path FIXTURES = Path.of("src/test/resources/contracts/receipt-store");
  private static final String APPLIED = "r-000000000001";
  private static final String ROLLBACK = "r-000000000002";
  private static final String INDEX_ONLY = "r-000000000003";

  @ParameterizedTest
  @EnumSource(Theme.class)
  void presentsRecordedChangesAndOpensFormsForTheFullReceiptId(Theme theme) throws Exception {
    var applied = read("applied", APPLIED);
    var rolledBack = read("rolled-back", ROLLBACK);
    var undone = read("rolled-back", APPLIED);
    var indexOnly = read("applied-index-only", INDEX_ONLY);
    var mismatched = read("result-of-another-request", APPLIED);
    assertEquals(ReceiptInspection.Status.MALFORMED, mismatched.result().status());

    var rollbackRequests = new ArrayList<String>();
    var retries = new ArrayList<String>();
    var checkRequests = new ArrayList<String>();
    var pane = new AtomicReference<ReceiptSummary>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var summary = new ReceiptSummary(rollbackRequests::add, checkRequests::add, retries::add);
      pane.set(summary);
      var rollback = named(summary, "receiptRollback", JButton.class);
      var check = named(summary, "receiptCheck", JButton.class);

      summary.loading(applied.metadata());
      assertThrows(AssertionError.class, () -> label(summary, "receiptState"));
      assertFalse(rollback.isEnabled());
      assertFalse(check.isEnabled());
      summary.showReceipt(applied.metadata(), applied.result());

      assertId(label(summary, "receiptId"), "r-1", APPLIED);
      assertId(label(summary, "receiptPlan"), "p-49bcd844", "p-49bcd844612d72ac");
      assertEquals(
          "File modified " + Dates.format(applied.metadata().modified()),
          label(summary, "receiptDate").getText());
      assertEquals("Apply recorded", label(summary, "receiptState").getText());
      assertEquals("sandbox", label(summary, "receiptServer").getText());
      assertEquals("Apply", label(summary, "receiptKind").getText());
      assertEquals("Kind in the receipt: apply", label(summary, "receiptKind").getToolTipText());
      assertEquals("256 writes, 0 clears", label(summary, "receiptCells").getText());
      assertEquals(
          "This receipt does not show what is in the world now.",
          named(summary, "receiptNote", JTextArea.class).getText());
      var details = named(summary, "receiptDetailsDisclosure", JToggleButton.class);
      var caveat = named(summary, "receiptNote", JTextArea.class);
      assertTrue(caveat.isVisible(), "The world-state caveat is visible before any disclosure");
      // A completed Apply can be rolled back, so there is no reason to give.
      assertFalse(named(summary, "receiptActionReason", JTextArea.class).isVisible());
      details.doClick(0);
      assertTrue(caveat.isVisible());
      details.doClick(0);

      summary.availability("An Apply is running.", "Fetch a world snapshot first.");
      assertFalse(rollback.isEnabled());
      assertEquals("An Apply is running.", rollback.getToolTipText());
      assertFalse(check.isEnabled());
      assertEquals("Fetch a world snapshot first.", check.getToolTipText());
      rollback.doClick(0);
      check.doClick(0);
      assertTrue(rollbackRequests.isEmpty());
      assertTrue(checkRequests.isEmpty());
      summary.availability(null, null);
      assertTrue(rollback.isEnabled());
      assertTrue(check.isEnabled());
      rollback.doClick(0);
      check.doClick(0);
    });
    ReviewScreenshotTest.shoot("receipt-summary", theme, pane.get(), new Dimension(320, 250));

    SwingUtilities.invokeAndWait(() -> {
      var summary = pane.get();
      var rollback = named(summary, "receiptRollback", JButton.class);
      var check = named(summary, "receiptCheck", JButton.class);
      summary.loading(rolledBack.metadata());
      assertFalse(rollback.isEnabled());
      assertFalse(check.isEnabled());
      summary.showReceipt(rolledBack.metadata(), rolledBack.result());
      assertEquals("Roll back recorded", label(summary, "receiptState").getText());
      // Why Roll back is off is said under it, not only in its tooltip.
      assertEquals(
          "A roll back cannot itself be rolled back.",
          named(summary, "receiptActionReason", JTextArea.class).getText());
      assertTrue(named(summary, "receiptActionReason", JTextArea.class).isVisible());
      // On show, not under the collapsed Details, where the journey never found it.
      for (Component c = label(summary, "receiptState"); c != summary; c = c.getParent())
        assertTrue(c.isVisible(), "the state is hidden by " + c);
      assertId(label(summary, "receiptRollbackTarget"), "r-1", APPLIED);
      assertEquals("Roll back", label(summary, "receiptKind").getText());
      assertEquals("Kind in the receipt: rollback", label(summary, "receiptKind").getToolTipText());
      assertFalse(rollback.isEnabled());
      // The engine's Check refuses a rollback receipt, so it is off with the way to compare.
      assertFalse(check.isEnabled());
      assertEquals(ReceiptSummary.NOT_CHECKABLE, check.getToolTipText());
      rollback.doClick(0);
      check.doClick(0);

      // Only the apply receipt that a roll back undid reads "Rolled back".
      summary.showReceipt(undone.metadata(), undone.result());
      assertEquals("Rolled back", label(summary, "receiptState").getText());
      assertEquals(
          "This Apply has been rolled back already.",
          named(summary, "receiptActionReason", JTextArea.class).getText());
      assertEquals("Apply", label(summary, "receiptKind").getText());
    });
    ReviewScreenshotTest.shoot(
        "receipt-summary-rolled-back", theme, pane.get(), new Dimension(320, 290));

    SwingUtilities.invokeAndWait(() -> {
      var summary = pane.get();
      var rollback = named(summary, "receiptRollback", JButton.class);
      var check = named(summary, "receiptCheck", JButton.class);
      summary.showReceipt(indexOnly.metadata(), indexOnly.result());
      assertEquals("Cell counts not recorded", label(summary, "receiptCells").getText());
      assertTrue(check.isEnabled());

      summary.showReceipt(mismatched.metadata(), mismatched.result());
      assertEquals(
          "The receipt file is not valid. It does not record a verified result.",
          named(summary, "receiptNote", JTextArea.class).getText());
      assertFalse(rollback.isEnabled());
      assertFalse(check.isEnabled());
      var details = named(summary, "receiptProblemDetails", JToggleButton.class);
      assertFalse(details.isSelected());
      details.doClick(0);
      assertEquals(
          mismatched.result().reason(),
          named(summary, "receiptProblemDetailsOutput", JTextArea.class).getText());
      var retry = named(summary, "receiptRetry", JButton.class);
      assertFalse(retry.isVisible());
      summary.showReceipt(
          mismatched.metadata(),
          new ReceiptInspection.Result(ReceiptInspection.Status.UNREADABLE, "I/O error", null));
      assertTrue(retry.isVisible());
      assertEquals("receipt.retry-read", retry.getActionCommand());
      retry.doClick(0);
      assertEquals(List.of(APPLIED), retries);
      rollback.doClick(0);
      check.doClick(0);
      assertEquals(List.of(APPLIED), rollbackRequests);
      // The rollback receipt's Check was off, so its click asked for nothing.
      assertEquals(List.of(APPLIED), checkRequests);
    });
  }

  private static SelectedReceipt read(String fixture, String id) {
    var site = FIXTURES.resolve(fixture);
    var metadata =
        SiteArtifacts.read(site).receipts().stream()
            .filter(receipt -> receipt.id().equals(id))
            .findFirst()
            .orElseThrow();
    return new SelectedReceipt(metadata, ReceiptInspection.inspect(site, id));
  }

  private record SelectedReceipt(SiteArtifacts.Receipt metadata, ReceiptInspection.Result result) {}

  private static void assertId(JLabel label, String shortId, String fullId) {
    assertEquals(shortId, label.getText());
    assertEquals(fullId, label.getToolTipText());
    assertEquals(fullId, label.getAccessibleContext().getAccessibleName());
  }

  private static JLabel label(ReceiptSummary summary, String name) {
    return named(summary, name, JLabel.class);
  }

  private static <T extends Component> T named(Component root, String name, Class<T> type) {
    var pending = new ArrayDeque<Component>();
    pending.add(root);
    while (!pending.isEmpty()) {
      var next = pending.removeFirst();
      if (name.equals(next.getName())) return type.cast(next);
      if (next instanceof Container container) {
        for (var child : container.getComponents()) pending.addLast(child);
      }
    }
    throw new AssertionError("Missing component " + name);
  }
}
