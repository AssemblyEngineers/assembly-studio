package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.assemblyengine.studio.contracts.SitePath;
import org.junit.jupiter.api.Test;

/// A file the agent broke without changing it is counted.
class RealAddedCellsBrokenFileTest extends RealAddedCellsReviewSupport {
  /// Closing the window ends every engine it started, the second engine that read the checkpoint's
  /// cells among them, so no later test meets them. The agent adds a file whose element has the
  /// name of one in a file it did not touch. The engine links both names in one finding, so the
  /// file the agent never changed now stops a plan. The review, driven by the real controller and
  /// engine, counts that finding, offers the way to it and does not recommend Keep.
  @Test
  void aFileTheAgentBrokeWithoutChangingItIsCountedAndKeepIsNotRecommended() throws Exception {
    var untouched =
        """
        cells platform_clearance {
          box = { min = [10, 200, 10] max = [12, 200, 12] }
          block = "minecraft:air"
        }
        """;
    try (var review = open(true, java.util.Map.of("other.ae", untouched))) {
      var view = review.view();
      await(
          () ->
              edt(() ->
                  named(view, "agentFindingsElsewhere") != null
                      && named(view, "agentFindingsElsewhere").getParent().isVisible()),
          () -> "The review never counted a finding outside the changed files: " + review.state());
      var elsewhere =
          edt(() ->
              ((javax.swing.text.JTextComponent) named(view, "agentFindingsElsewhere")).getText());
      var duplicates =
          review.engine().diagnostics().stream()
              .filter(d -> d.severity() == 1 && d.code().equals("AE2005"))
              .toList();
      assertEquals(1, duplicates.size(), review.state());
      var duplicate = duplicates.getFirst();
      assertEquals(1, duplicate.related().size());
      var other = duplicate.related().getFirst();
      assertEquals(
          Set.of("bay/platform.ae", "bay/other.ae"),
          Set.of(duplicate.file(), SitePath.slashed(other.file())));
      assertTrue(other.confirmed());
      assertEquals("1 finding here also points outside these files.", elsewhere, review.state());
      edt(() -> {
        var listed = new java.util.ArrayList<String>();
        for (var row : ((java.awt.Container) named(view, "agentFindings")).getComponents())
          if (row instanceof java.awt.Container held && named(held, "agentFinding") != null)
            listed.add(((javax.swing.JButton) named(held, "agentFinding")).getText());
        assertEquals(1, listed.size(), listed.toString());
        assertTrue(
            listed.getFirst().startsWith("AE2005 · " + duplicate.file() + ":"), listed.toString());
        var related = (javax.swing.JButton) named(view, "agentFindingRelated");
        assertTrue(related.getText().startsWith(SitePath.slashed(other.file()) + ":"));
        assertEquals(
            other.label(),
            ((javax.swing.text.JTextComponent) named(view, "agentFindingRelatedLabel")).getText());
        var meaning = (javax.swing.text.JTextComponent) named(view, "agentKeepMeaning");
        assertTrue(meaning.isVisible());
        assertEquals(
            "1 finding in these files stops a plan."
                + " You can still keep the changes. Fix the finding before planning the site.",
            meaning.getText());
        var all = (javax.swing.JButton) named(view, "agentFindingsAll");
        assertTrue(all.isShowing() || all.getParent().isVisible());
        javax.swing.JButton keep = null;
        for (var c : everything(view))
          if (c instanceof javax.swing.JButton button && "Keep changes".equals(button.getText()))
            keep = button;
        assertNotNull(keep);
        assertTrue(keep.isEnabled(), "keeping is still the builder's to choose");
        assertEquals(
            org.assemblyengine.studio.ui.Buttons.Role.SECONDARY,
            org.assemblyengine.studio.ui.Buttons.role(keep));
        return null;
      });
    }
    noEngineLeftRunning();
  }
}
