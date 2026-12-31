package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.LinkSite;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ToolLayer;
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
    var site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    LinkSite.copyInputs(site);
    var open = ExtensionUiFixture.openWorldSite(site, temporary.resolve("state"), Theme.DARK, ae);
    exercise(open, "bay.sample", "Before: the assembly now");

    // The pinned Engine serves worlds. Run the same checks on the original site when a
    // pre-conversion runtime is supplied, in a separate folder with its own preferences.
    var legacy = System.getenv("AE_LEGACY");
    if (legacy != null && !legacy.isBlank()) {
      var executable = Path.of(legacy, "ae");
      assertTrue(Files.isExecutable(executable), "legacy runtime absent at " + executable);
      var original = openLegacy(executable, temporary.resolve("legacy"));
      exercise(original, "sample", "Before: the site now");
    }
  }

  private static void exercise(ExtensionUiFixture.Open open, String sample, String beforeLabel)
      throws Exception {
    var view = open.view();
    try {
      assertFalse(onEdt(view::isDisplayable), "no window");
      awaitState(
          () ->
              open.site().lsp().designCurrent()
                  && open.site().lsp().elements().stream()
                      .anyMatch(element -> element.name().equals(sample)),
          "the design to be checked",
          90);
      var before = files(open);

      run(view, "survey-box");
      awaitState(() -> view.toolsForTest().session().hostDraft() != null, "the box drawing", 90);
      var jobs = onEdt(() -> view.extensionSession().loadedModules().getFirst().context().jobs());
      var request =
          new Jobs.SurveyRequest(
              "copy_style", Jobs.SurveyArea.DRAWN_BOX, Map.of("name", "second"), "surveyed.ae");
      var second =
          onEdt(() -> assertThrows(RuntimeException.class, () -> jobs.startSurvey(request)));
      assertEquals(
          "An extension already has a survey in progress for this site.", second.getMessage());

      // By the keyboard: the first corner typed as coordinates, then the width, the length and the
      // height typed on the canvas, the last of which finishes the box.
      type(view, "2, 4, 4");
      measure(view, "7");
      measure(view, "5");
      measure(view, "4");
      var engine = open.site().lsp();
      var design =
          engine.elements().stream().filter(e -> e.name().equals(sample)).findFirst().orElseThrow();
      var release = holdChecks(engine, Path.of(design.path()));
      start(view, "Run Copy Style", "7 × 4 × 5 blocks");
      // Held for a design check, every control that speaks of the job calls it a survey.
      awaitState(() -> solveButton(view).getText().equals("Cancel survey"), "the held survey", 90);
      onEdt(() -> {
        assertEquals("Cancel survey", view.actionName(Actions.get("solve.cancel")));
        assertEquals(ToolLayer.SURVEY_WAITS, view.unavailableReason("tools.draw"));
        assertEquals(
            ToolLayer.SURVEY_WAITS, view.toolsForTest().layer().unavailableReason("handles.next"));
        assertEquals(
            "The survey hasn’t started. Cancel survey stops it while it waits.",
            view.unavailableReason("tools.cancel-job"));
        return null;
      });
      release.run();
      awaitState(() -> view.unavailableReason("proposal.accept") == null, "the review", 90);
      assertEquals(before, files(open), "a review writes nothing");
      var shown = onEdt(() -> text(view));
      assertTrue(shown.contains(KIT), shown);
      assertTrue(shown.contains("surveyed.ae"), shown);
      assertTrue(shown.contains("Proposed: this survey"), shown);
      assertTrue(shown.contains(beforeLabel), shown);
      assertTrue(shown.contains("Adds " + KIT), shown);

      SwingUtilities.invokeAndWait(() -> view.run("proposal.reject"));
      awaitState(() -> !view.proposals().isOpen(), "the rejection", 90);
      assertEquals(before, files(open), "nothing is left of a rejected survey");

      acceptAndUndo(open, sample, before);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void acceptAndUndo(
      ExtensionUiFixture.Open open, String sample, Map<String, String> before) throws Exception {
    var view = open.view();
    var root = open.site().root();
    var local =
        open.site().world().map(world -> root.resolve(world.assembly().name())).orElse(root);
    SwingUtilities.invokeAndWait(() -> view.reveal(sample));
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
            Files.exists(local.resolve(KIT))
                && view.unavailableReason("proposal.undo-accept") == null,
        "the acceptance",
        90);
    assertEquals(open.site().world().isEmpty(), Files.exists(root.resolve(KIT)), "kit location");
    var piece = Files.readString(local.resolve("piece.ae"));
    assertTrue(piece.contains("test_deck surveyed {"), piece);
    assertTrue(piece.contains("kit = \"kits/surveyed.aekit\""), piece);
    var kit = Files.readString(local.resolve(KIT));
    // As wide as the box, in the two rows its depth gives by default.
    assertTrue(kit.contains("rows = [\n    \"ddddd\",\n    \"ddddd\"\n  ]"), kit);

    SwingUtilities.invokeAndWait(() -> view.run("proposal.undo-accept"));
    // Undo replaces the design through a temporary file. Wait for replay to finish before
    // walking the tree, so the file cannot disappear between listing and reading it.
    awaitState(
        () -> !view.proposals().changingFiles() && !Files.exists(local.resolve(KIT)),
        "the undo",
        90);
    assertEquals(before, files(open), "undo restores every file");
  }

  /// Keeps a design check running, by reporting a file as changed whenever one settles, until the
  /// returned task is run.
  private static Runnable holdChecks(LanguageServer engine, Path design) {
    var holding = new AtomicBoolean(true);
    Runnable report = () -> engine.watchedFileChanged(design, LanguageServer.FileEvent.CHANGED);
    var stop =
        engine.onChange(() -> {
          if (holding.get() && !engine.checkingDesign()) report.run();
        });
    report.run();
    return () -> {
      holding.set(false);
      stop.run();
    };
  }

  private static AbstractButton solveButton(WorkspaceView view) {
    return (AbstractButton) named(view, "workspaceSolve");
  }

  private static void run(WorkspaceView view, String action) throws Exception {
    var id = ExtensionPresentation.actionId("fixture.test", action);
    SwingUtilities.invokeAndWait(() -> view.run(id));
  }

  /// Opens the drawing's coordinate field and presses Enter in it on `text`.
  private static void type(WorkspaceView view, String text) throws Exception {
    awaitState(() -> view.unavailableReason("tools.draw") == null, "the coordinate field", 90);
    SwingUtilities.invokeAndWait(() -> {
      view.run("tools.draw");
      var field = coordinateField(view);
      assertNotNull(field);
      field.setText(text);
      field.postActionEvent();
    });
  }

  private static JTextField coordinateField(Component root) {
    if (root instanceof JTextField field) {
      var name = field.getAccessibleContext().getAccessibleName();
      if (name != null && (name.startsWith("Drawing point") || name.equals("Y in blocks")))
        return field;
    }
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = coordinateField(child);
        if (found != null) return found;
      }
    return null;
  }

  /// The canvas's own keys for a measurement: its digits, then Enter.
  private static void measure(WorkspaceView view, String digits) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var canvas = measuring(view);
      assertNotNull(canvas);
      for (char digit : digits.toCharArray()) press(canvas, "measurement.type." + (int) digit);
      press(canvas, "measurement.accept");
    });
  }

  private static void press(JComponent canvas, String key) {
    var action = canvas.getActionMap().get(key);
    action.actionPerformed(new ActionEvent(canvas, ActionEvent.ACTION_PERFORMED, key));
  }

  private static JComponent measuring(Component root) {
    if (root instanceof JComponent component
        && component.getActionMap().get("measurement.accept") != null) return component;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = measuring(child);
        if (found != null) return found;
      }
    return null;
  }

  /// Presses the preview card's button once it shows this survey.
  private static void start(WorkspaceView view, String title, String size) throws Exception {
    awaitState(() -> text(view).contains(title) && text(view).contains(size), title, 90);
    assertTrue(onEdt(() -> text(view)).contains("Cancel survey"), "the drawing strip's notice");
    var button = onEdt(() -> named(view, "solvePreviewStart"));
    assertNotNull(button);
    assertEquals("Run survey", onEdt(() -> ((AbstractButton) button).getText()));
    SwingUtilities.invokeAndWait(() -> ((AbstractButton) button).doClick(0));
  }

  private static ExtensionUiFixture.Open openLegacy(Path ae, Path temporary) throws Exception {
    var site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    // The engine says where an element is only once it has lowered it, which takes a fetched world
    // and block list.
    LinkSite.copyInputs(site);
    var preferences =
        new StudioPreferences(temporary.resolve("state").resolve("preferences.properties"));
    preferences.setEnginePath(ae);
    ExtensionUiFixture.rememberConsent(site, temporary.resolve("state"));
    return ExtensionUiFixture.openSite(site, preferences, Theme.DARK, ae, new StandIns());
  }

  /// Every file of the site but Studio and Engine state, by what it holds.
  private static Map<String, String> files(ExtensionUiFixture.Open open) {
    var root = open.site().root();
    var held = new TreeMap<String, String>();
    var visitor =
        new SimpleFileVisitor<Path>() {
          // The scene keeps scratch files under .ae, which may go while they are being walked.
          @Override
          public FileVisitResult preVisitDirectory(Path directory, BasicFileAttributes facts) {
            return directory.equals(root.resolve(".ae"))
                    || directory.equals(root.resolve(".ae-world"))
                ? FileVisitResult.SKIP_SUBTREE
                : FileVisitResult.CONTINUE;
          }

          @Override
          public FileVisitResult visitFile(Path file, BasicFileAttributes facts)
              throws IOException {
            var bytes = Files.readAllBytes(file);
            held.put(root.relativize(file).toString(), HexFormat.of().formatHex(bytes));
            return FileVisitResult.CONTINUE;
          }
        };
    try {
      Files.walkFileTree(root, visitor);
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
