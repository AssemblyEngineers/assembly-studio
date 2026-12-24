package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The test extension's survey against the pinned Engine, in a window that is never shown. It
/// proposes a kit and a deck that uses it. Rejecting leaves every file of the site as it was, and
/// accepting writes both, which Undo Accept takes back.
class RealSurveyTest {
  private static final String KIT = "data/kits/surveyed.aekit";

  @TempDir Path temporary;

  // Plants: a box, a setting or a path that does not reach the engine as the module asked, an
  // acceptance that writes one of the two files, or a rejection that leaves something behind.
  @Test
  void aSurveyOfADrawnBoxIsRejectedWithoutATraceAndOneOfTheSelectionIsAcceptedWhole()
      throws Exception {
    var ae = LinkSite.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var open = open(ae);
    var view = open.view();
    try {
      awaitState(
          () ->
              open.site().lsp().designCurrent()
                  && open.site().lsp().elements().stream()
                      .anyMatch(element -> element.name().equals("sample")),
          "the design to be checked",
          90);
      var before = files(open);

      run(view, "survey-box");
      awaitState(() -> view.toolsForTest().session().hostDraft() != null, "the box drawing", 90);
      SwingUtilities.invokeAndWait(() -> {
        var drawing = view.toolsForTest().session();
        drawing.addCell(new Point(2, 4, 4));
        drawing.oppositeCorner(new Point(8, 4, 8));
        drawing.setHeight(6, true);
        drawing.commit();
      });
      start(view, "Run Copy Style", "7 × 7 × 5 blocks");
      awaitState(() -> view.unavailableReason("proposal.accept") == null, "the review", 90);
      assertEquals(before, files(open), "a review writes nothing");
      var shown = onEdt(() -> text(view));
      assertTrue(shown.contains(KIT), shown);
      assertTrue(shown.contains("surveyed.ae"), shown);
      assertTrue(shown.contains("Proposed: this survey"), shown);
      assertTrue(shown.contains("Adds " + KIT), shown);

      SwingUtilities.invokeAndWait(() -> view.run("proposal.reject"));
      awaitState(() -> !view.proposals().isOpen(), "the rejection", 90);
      assertEquals(before, files(open), "nothing is left of a rejected survey");

      SwingUtilities.invokeAndWait(() -> view.reveal("sample"));
      var selection =
          onEdt(() -> view.extensionSession().loadedModules().getFirst().context().selection());
      awaitState(() -> selection.current().elements().size() == 1, "the selection", 90);
      awaitState(() -> open.site().lsp().designCurrent(), "the design to be checked again", 90);
      run(view, "survey-selection");
      start(view, "Run Copy Style", "5 × 1 × 5 blocks");
      awaitState(() -> view.unavailableReason("proposal.accept") == null, "the review", 90);
      SwingUtilities.invokeAndWait(() -> view.run("proposal.accept"));
      awaitState(
          () ->
              Files.exists(open.site().root().resolve(KIT))
                  && view.unavailableReason("proposal.undo-accept") == null,
          "the acceptance",
          90);
      var piece = Files.readString(open.site().root().resolve("piece.ae"));
      assertTrue(piece.contains("test_deck surveyed {"), piece);
      assertTrue(piece.contains("kit = \"kits/surveyed.aekit\""), piece);
      var kit = Files.readString(open.site().root().resolve(KIT));
      // As wide as the box, in the two rows its depth gives by default.
      assertTrue(kit.contains("rows = [\n    \"ddddd\",\n    \"ddddd\"\n  ]"), kit);

      SwingUtilities.invokeAndWait(() -> view.run("proposal.undo-accept"));
      awaitState(() -> before.equals(files(open)), "the undo", 90);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void run(WorkspaceView view, String action) throws Exception {
    var id = ExtensionPresentation.actionId("fixture.test", action);
    SwingUtilities.invokeAndWait(() -> view.run(id));
  }

  /// Presses the preview card's button once it shows this survey.
  private static void start(WorkspaceView view, String title, String size) throws Exception {
    awaitState(() -> text(view).contains(title) && text(view).contains(size), title, 90);
    var button = onEdt(() -> named(view, "solvePreviewStart"));
    assertNotNull(button);
    SwingUtilities.invokeAndWait(() -> ((AbstractButton) button).doClick(0));
  }

  private ExtensionUiFixture.Open open(Path ae) throws Exception {
    var site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    // The engine says where an element is only once it has lowered it, which takes a fetched world
    // and block list.
    for (var directory : List.of("snapshots", "registry")) {
      var input = EarthworksSite.inputFile(EarthworksSite.source().resolve(".ae/" + directory));
      var target = Files.createDirectories(site.resolve(".ae/" + directory));
      Files.copy(input, target.resolve(input.getFileName()));
    }
    var preferences =
        new StudioPreferences(temporary.resolve("state").resolve("preferences.properties"));
    preferences.setEnginePath(ae);
    ExtensionUiFixture.rememberConsent(site, temporary.resolve("state"));
    var open = ExtensionUiFixture.openSite(site, preferences, Theme.DARK, ae, new StandIns());
    assertFalse(onEdt(() -> open.view().isDisplayable()), "no window");
    return open;
  }

  /// Every file of the site but what Studio and the Engine keep under `.ae`, by what it holds.
  private static Map<String, String> files(ExtensionUiFixture.Open open) {
    var root = open.site().root();
    var held = new TreeMap<String, String>();
    try (var walk = Files.walk(root)) {
      for (var file : walk.filter(Files::isRegularFile).toList()) {
        var path = root.relativize(file);
        if (!path.startsWith(".ae"))
          held.put(path.toString(), HexFormat.of().formatHex(Files.readAllBytes(file)));
      }
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
    return held;
  }

  /// What the labels, buttons and text of a tree say.
  private static String text(Component root) {
    var said = new StringBuilder();
    if (!root.isVisible()) return "";
    if (root instanceof javax.swing.JLabel label) said.append(label.getText()).append('\n');
    if (root instanceof AbstractButton button) said.append(button.getText()).append('\n');
    if (root instanceof javax.swing.text.JTextComponent area)
      said.append(area.getText()).append('\n');
    if (root instanceof Container container)
      for (var child : container.getComponents()) said.append(text(child));
    return said.toString();
  }

  private static Component named(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name);
        if (found != null) return found;
      }
    return null;
  }
}
