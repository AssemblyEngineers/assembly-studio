package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.Test;

/// A file the agent broke without changing it is counted.
class RealAddedCellsBrokenFileTest extends RealAddedCellsReviewSupport {
  /// Closing the window ends every engine it started, the second engine that read the checkpoint's
  /// cells among them, so no later test meets them. The agent adds a file whose element has the
  /// name of one in a file it did not touch. The engine reports the name at both, so the file the
  /// agent never changed now stops a plan. The review, driven by the real controller and the real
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
      var outside =
          review.engine().diagnostics().stream()
              .filter(d -> d.severity() == 1 && !d.file().equals("bay/platform.ae"))
              .toList();
      assertFalse(outside.isEmpty(), "the engine reports the untouched file: " + review.state());
      assertTrue(
          outside.stream().allMatch(d -> d.file().equals("bay/other.ae")), outside.toString());
      assertEquals(ReviewTestHooks.elsewhereText(outside.size()), elsewhere, review.state());
      edt(() -> {
        var listed = new java.util.ArrayList<String>();
        for (var row : ((java.awt.Container) named(view, "agentFindings")).getComponents())
          if (row instanceof java.awt.Container held && named(held, "agentFinding") != null)
            listed.add(((javax.swing.JButton) named(held, "agentFinding")).getText());
        assertTrue(
            listed.stream().noneMatch(place -> place.contains("other.ae")),
            "the list is of the changed files: " + listed);
        assertTrue(
            listed.stream().anyMatch(place -> place.startsWith("AE2005 · bay/platform.ae:")),
            listed.toString());
        var meaning = (javax.swing.text.JTextComponent) named(view, "agentKeepMeaning");
        assertTrue(meaning.isVisible());
        assertEquals(
            "1 finding in these files and 1 outside them stop a plan."
                + " You can still keep the changes. Fix the findings before planning the site.",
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
