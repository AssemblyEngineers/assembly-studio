package org.assemblyengine.studio.workspace.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.ReceiptInspection;
import org.assemblyengine.studio.artifacts.RecordFixtures;
import org.assemblyengine.studio.artifacts.RecordLimits;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.CommandBlock;
import org.assemblyengine.studio.ui.Dates;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.command.CommandConfirmation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ReceiptSummaryTest {
  private static final Path FIXTURES = Path.of("src/test/resources/contracts/receipt-store");
  private static final String APPLIED = "r-000000000001";
  private static final String ROLLBACK = "r-000000000002";
  private static final String INDEX_ONLY = "r-000000000003";
  private static final String LAST_STAGE_ROLLBACK = "r-000000000004";

  @ParameterizedTest
  @EnumSource(Theme.class)
  void presentsRecordedChangesAndOpensFormsForTheFullReceiptId(Theme theme) throws Exception {
    var applied = read("applied", APPLIED);
    var rolledBack = read("rolled-back", ROLLBACK);
    var undone = read("rolled-back", APPLIED);
    var indexOnly = read("applied-index-only", INDEX_ONLY);
    var mismatched = read("result-of-another-request", APPLIED);
    assertEquals(ReceiptInspection.Status.MALFORMED, mismatched.result().status());

    var requests = new Requests();
    var pane = new AtomicReference<ReceiptSummary>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var summary =
          new ReceiptSummary(
              requests.rollbacks()::add, requests.checks()::add, requests.retries()::add);
      pane.set(summary);
      assertCompletedApply(summary, applied, requests);
    });
    ReviewScreenshotTest.shoot("receipt-summary", theme, pane.get(), new Dimension(320, 250));

    SwingUtilities.invokeAndWait(
        () -> assertRollbackAndReversedApply(pane.get(), rolledBack, undone));
    ReviewScreenshotTest.shoot(
        "receipt-summary-rolled-back", theme, pane.get(), new Dimension(320, 290));

    SwingUtilities.invokeAndWait(
        () -> assertReadFailures(pane.get(), indexOnly, mismatched, requests));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void zeroRequestAndLeftCellsAreVisibleTogether(Theme theme, @TempDir Path temporary)
      throws Exception {
    var selected = allLeftReceipt(temporary);
    var pane = new AtomicReference<ReceiptSummary>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var summary = new ReceiptSummary(id -> {}, id -> {}, id -> {});
      summary.viewportChanged(320);
      summary.showReceipt(selected.metadata(), selected.result());
      assertEquals("0 cells requested for reversal", label(summary, "receiptCells").getText());
      var left = named(summary, "receiptRollbackDetails", JTextArea.class);
      assertTrue(left.isVisible());
      assertTrue(left.getText().contains("The record shows 2 cells left in place."));
      assertTrue(
          left.getText().contains("the block changed after Apply. Positions include (3, 1, 1)."));
      assertTrue(
          left.getText()
              .contains(
                  "another cell in the same unit was left in place. Positions include (3, 0, 1)."));
      assertEquals(left.getText(), left.getAccessibleContext().getAccessibleName());
      pane.set(summary);
    });
    ReviewScreenshotTest.shoot(
        "receipt-summary-rollback-left", theme, pane.get(), new Dimension(320, 395));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aChangeTooLargeToOpenSaysWhyAndHowToRollItBack(Theme theme, @TempDir Path temporary)
      throws Exception {
    var site = temporary.toRealPath();
    var record = Files.createDirectories(site.resolve("receipts").resolve(APPLIED));
    for (String name : List.of("receipt.json", "request.json"))
      Files.copy(
          FIXTURES.resolve("applied/receipts").resolve(APPLIED).resolve(name),
          record.resolve(name));
    RecordFixtures.sparse(record.resolve("request.json"), RecordLimits.DEFAULT.requestBytes() + 1);
    var selected = read(site, APPLIED);
    assertTrue(selected.result().tooLarge(), selected.result().reason());
    var pane = new AtomicReference<ReceiptSummary>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var summary =
          new ReceiptSummary(
              id -> {},
              id -> {},
              id -> {},
              receipt ->
                  new ReceiptSummary.RollbackCommand(
                      CommandConfirmation.rollbackLine(
                          "/opt/engine/bin/ae",
                          receipt.id(),
                          Path.of("/Users/builder/Library/servers.json"),
                          receipt.server()),
                      false));
      summary.viewportChanged(320);
      summary.showReceipt(selected.metadata(), selected.result());
      var note = named(summary, "receiptNote", JTextArea.class);
      assertEquals(
          "This change is too large for Studio to open. You can roll it back from the command"
              + " line, in the site’s folder.",
          note.getText());
      var command = named(summary, "receiptCliPreview", JTextArea.class);
      assertEquals(
          "/opt/engine/bin/ae rollback r-000000000001 --servers"
              + " /Users/builder/Library/servers.json --server sandbox",
          command.getText());
      assertTrue(command.isVisible());
      var rollback = named(summary, "receiptRollback", JButton.class);
      BlockedButtons.assertInert(rollback);
      assertEquals("This change is too large for Studio to open.", rollback.getToolTipText());
      pane.set(summary);
    });
    ReviewScreenshotTest.shoot(
        "receipt-summary-too-large", theme, pane.get(), new Dimension(320, 380));

    // A record that is wrong, and not only large, gets no command.
    SwingUtilities.invokeAndWait(() -> {
      pane.get()
          .showReceipt(
              selected.metadata(),
              new ReceiptInspection.Result(ReceiptInspection.Status.MALFORMED, "wrong", null));
      var block = named(pane.get(), "receiptCliPreview", JTextArea.class);
      var parent = block.getParent();
      while (!(parent instanceof CommandBlock)) parent = parent.getParent();
      assertFalse(parent.isVisible());
    });
  }

  /// Only a change that can still be rolled back gets a command.
  @Test
  void aRollbackAndAChangeThatIsOverGetNoCommand() throws Exception {
    var tooLarge =
        new ReceiptInspection.Result(
            ReceiptInspection.Status.REFUSED, "Record is too large for Studio. synthetic", null);
    SwingUtilities.invokeAndWait(() -> {
      var summary =
          new ReceiptSummary(
              id -> {},
              id -> {},
              id -> {},
              receipt -> new ReceiptSummary.RollbackCommand("ae rollback", false));
      summary.showReceipt(listed("apply", "done"), tooLarge);
      var block = named(summary, "receiptCliPreview", JTextArea.class).getParent();
      while (!(block instanceof CommandBlock)) block = block.getParent();
      assertTrue(block.isVisible());
      for (var over :
          List.of(
              listed("rollback", "done"),
              listed("apply", "rolled_back"),
              listed("apply", "failed"))) {
        summary.showReceipt(over, tooLarge);
        assertFalse(block.isVisible(), over.kind() + " " + over.state());
      }
    });
  }

  private static SiteArtifacts.Receipt listed(String kind, String state) {
    return new SiteArtifacts.Receipt(
        APPLIED, "p-49bcd844612d72ac", kind, state, "sandbox", Instant.EPOCH);
  }

  private static SelectedReceipt allLeftReceipt(Path site) throws Exception {
    var source = Path.of("src/test/resources/mutation-evidence/receipt/staged-rolled-back");
    Path relative = Path.of("receipts", LAST_STAGE_ROLLBACK, "receipt.json");
    var receipt = new TreeMap<>(Json.object(Json.read(source.resolve(relative))));
    receipt.remove("request");
    receipt.remove("result");
    receipt.put("dimension", "minecraft:overworld");
    receipt.put(
        "left",
        Json.parse(
            """
            [{"at":[3,0,1],"cause":"unit"},{"at":[3,1,1],"cause":"changed"}]
            """));
    var file = site.toRealPath().resolve(relative);
    Files.createDirectories(file.getParent());
    Files.writeString(file, Json.encode(receipt));
    return read(site.toRealPath(), LAST_STAGE_ROLLBACK);
  }

  private static void assertCompletedApply(
      ReceiptSummary summary, SelectedReceipt applied, Requests requests) {
    var rollback = named(summary, "receiptRollback", JButton.class);
    var check = named(summary, "receiptCheck", JButton.class);
    summary.loading(applied.metadata());
    assertThrows(AssertionError.class, () -> label(summary, "receiptState"));
    BlockedButtons.assertInert(rollback);
    BlockedButtons.assertInert(check);
    summary.showReceipt(applied.metadata(), applied.result());

    assertId(label(summary, "receiptId"), "r-1", APPLIED);
    assertId(label(summary, "receiptPlan"), "p-49bcd844", "p-49bcd844612d72ac");
    assertEquals(
        "File modified " + Dates.format(applied.metadata().modified()),
        label(summary, "receiptDate").getText());
    assertEquals("Apply recorded", label(summary, "receiptState").getText());
    assertEquals("sandbox", label(summary, "receiptServer").getText());
    assertEquals("Apply", label(summary, "receiptKind").getText());
    assertEquals("Recorded as: apply", label(summary, "receiptKind").getToolTipText());
    assertEquals("256 writes, 0 clears", label(summary, "receiptCells").getText());
    var details = named(summary, "receiptDetailsDisclosure", JToggleButton.class);
    var caveat = named(summary, "receiptNote", JTextArea.class);
    assertEquals("This record does not show what is in the world now.", caveat.getText());
    assertTrue(caveat.isVisible(), "The world-state caveat is visible before any disclosure");
    assertFalse(named(summary, "receiptActionReason", JTextArea.class).isVisible());
    details.doClick(0);
    assertTrue(caveat.isVisible());
    details.doClick(0);

    summary.availability("An Apply is running.", "Fetch a world snapshot first.");
    BlockedButtons.assertInert(rollback);
    assertEquals("An Apply is running.", rollback.getToolTipText());
    BlockedButtons.assertInert(check);
    assertEquals("Fetch a world snapshot first.", check.getToolTipText());
    rollback.doClick(0);
    check.doClick(0);
    assertTrue(requests.rollbacks().isEmpty());
    assertTrue(requests.checks().isEmpty());
    summary.availability(null, null);
    assertTrue(Buttons.acts(rollback));
    assertTrue(Buttons.acts(check));
    rollback.doClick(0);
    check.doClick(0);
  }

  private static void assertRollbackAndReversedApply(
      ReceiptSummary summary, SelectedReceipt rolledBack, SelectedReceipt undone) {
    var rollback = named(summary, "receiptRollback", JButton.class);
    var check = named(summary, "receiptCheck", JButton.class);
    summary.loading(rolledBack.metadata());
    BlockedButtons.assertInert(rollback);
    BlockedButtons.assertInert(check);
    rollback.doClick(0);
    check.doClick(0);
    summary.showReceipt(rolledBack.metadata(), rolledBack.result());
    assertEquals("Roll back recorded", label(summary, "receiptState").getText());
    assertEquals("256 cells requested for reversal", label(summary, "receiptCells").getText());
    var actionReason = named(summary, "receiptActionReason", JTextArea.class);
    assertEquals("A roll back cannot itself be rolled back.", actionReason.getText());
    assertTrue(actionReason.isVisible());
    for (Component c = label(summary, "receiptState"); c != summary; c = c.getParent())
      assertTrue(c.isVisible(), "the state is hidden by " + c);
    assertId(label(summary, "receiptRollbackTarget"), "r-1", APPLIED);
    assertEquals("Roll back", label(summary, "receiptKind").getText());
    assertEquals("Recorded as: rollback", label(summary, "receiptKind").getToolTipText());
    BlockedButtons.assertInert(rollback);
    assertCheckRefusal(
        summary, ROLLBACK, APPLIED, "This is a rollback. Check requires a completed Apply.");
    rollback.doClick(0);
    check.doClick(0);

    summary.showReceipt(undone.metadata(), undone.result());
    assertEquals("Rolled back", label(summary, "receiptState").getText());
    assertFalse(actionReason.isVisible());
    assertEquals("", actionReason.getText());
    assertFalse(named(summary, "receiptRollbackDetails", JTextArea.class).isVisible());
    assertEquals("Apply", label(summary, "receiptKind").getText());
    BlockedButtons.assertInert(rollback);
    assertEquals(
        "This Apply has been rolled back already.",
        rollback.getAccessibleContext().getAccessibleDescription());
    assertCheckRefusal(
        summary,
        APPLIED,
        ROLLBACK,
        "This Apply has been rolled back. Check requires a completed Apply.");
    rollback.doClick(0);
    check.doClick(0);
  }

  private static void assertCheckRefusal(
      ReceiptSummary summary, String selected, String other, String reason) {
    var check = named(summary, "receiptCheck", JButton.class);
    var note = named(summary, "receiptNote", JTextArea.class);
    BlockedButtons.assertInert(check);
    assertEquals(reason, note.getText());
    assertEquals(reason, note.getAccessibleContext().getAccessibleName());
    assertEquals(reason, check.getToolTipText());
    assertEquals(reason, check.getAccessibleContext().getAccessibleDescription());
    assertEquals(reason, summary.checkRefusal(selected));
    assertNull(
        summary.checkRefusal(other), "a read cannot decide Check eligibility for another receipt");
  }

  private static void assertReadFailures(
      ReceiptSummary summary,
      SelectedReceipt indexOnly,
      SelectedReceipt mismatched,
      Requests requests) {
    var rollback = named(summary, "receiptRollback", JButton.class);
    var check = named(summary, "receiptCheck", JButton.class);
    summary.showReceipt(indexOnly.metadata(), indexOnly.result());
    assertEquals("Cell counts not recorded", label(summary, "receiptCells").getText());
    assertTrue(Buttons.acts(check));

    summary.showReceipt(mismatched.metadata(), mismatched.result());
    assertEquals(
        "The file recording this change is not valid. It does not record a verified result.",
        named(summary, "receiptNote", JTextArea.class).getText());
    BlockedButtons.assertInert(rollback);
    BlockedButtons.assertInert(check);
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
    assertEquals(List.of(APPLIED), requests.retries());
    rollback.doClick(0);
    check.doClick(0);
    assertEquals(List.of(APPLIED), requests.rollbacks());
    assertEquals(List.of(APPLIED), requests.checks());
  }

  private record Requests(List<String> rollbacks, List<String> checks, List<String> retries) {
    Requests() {
      this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
    }
  }

  private static SelectedReceipt read(String fixture, String id) {
    return read(FIXTURES.resolve(fixture), id);
  }

  private static SelectedReceipt read(Path site, String id) {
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
