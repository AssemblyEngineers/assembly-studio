package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.assemblyengine.studio.workspace.review.ReviewTestHooks.proposals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.assemblyengine.studio.workspace.review.ReviewTestHooks;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RealCheckpointEvidenceTest {
  private static final String UNSAVED = "unsaved edits";
  private static final String SOURCE_NOTICE = "Unsaved edits. Review shows saved files.";
  private static final Path ENGINE = TestEngine.runtime().resolve("ae");
  private static final String REGISTRY =
      "0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0";
  private static final Path DESIGN = Path.of("bay/floor.ae");
  private static final Path FIXTURE =
      TestEngine.projectRoot().resolve("app/src/test/resources/contracts/plan-directory/one-box");

  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void reviewOpensTheSavedFileDiffWhenNoSnapshotIsChosen(Theme theme) throws Exception {
    assumeTrue(Files.isExecutable(ENGINE), "The pinned Engine runtime is required");
    var root = registryOnlySite().toRealPath();
    var site = DemoSite.openWorld(WorldServeFixture.scope(ENGINE, root).inspection());
    var engine = (LanguageServerSession) site.lsp();
    var preferences = new StudioPreferences(temporary.resolve("settings/preferences.properties"));
    preferences.setSiteTrust(root, true);
    preferences.setEnginePath(ENGINE);
    var view =
        onEdt(() -> {
          StudioTheme.install(theme);
          return WorkspaceView.of(site)
              .changeTheme(changedTheme -> {})
              .preferences(preferences)
              .build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      EngineWaits.awaitResponsive(engine, 30);
      selectBlockList(engine);
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(DESIGN));
      awaitState(
          () -> DESIGN.equals(view.editorPanel().currentFile()) && !view.editorPanel().isBusy(),
          "the design file to open");
      EngineWaits.await(engine, engine::designCurrent, "the initial design check");
      awaitState(
          () -> view.unavailableReason(ProposalController.SAVE_CHECKPOINT) == null,
          "Save checkpoint to be available");
      SwingUtilities.invokeAndWait(() -> view.run(ProposalController.SAVE_CHECKPOINT));
      awaitState(
          () -> proposals(view.proposals()).proposal().manualCheckpoint(),
          "the checkpoint to save");
      editAndOpenReview(view, engine);

      var pane = proposals(view.proposals()).pane();
      var note = (JTextComponent) named(pane.component(), "reviewDesignNote");
      awaitState(() -> note.getText().contains("world snapshot"), "the reason cells are absent");
      assertFalse(onEdt(note::getText).contains("couldn’t read"));
      assertTrue(onEdt(() -> named(pane.component(), "reviewEngineSettings").isVisible()));
      ReviewScreenshotTest.shoot(
          "checkpoint-no-snapshot", theme, pane.component(), new Dimension(380, 520));
      SwingUtilities.invokeAndWait(() -> {
        ((AbstractButton) named(pane.component(), "reviewFilesButton")).doClick();
        pane.fileList().setSelectedIndex(0);
        assertEquals(DESIGN.toString(), pane.fileList().getSelectedValue().path());
        assertEquals(1, pane.diffView().changeCount());
        assertTrue(pane.diffView().nextChange());
      });
      ReviewScreenshotTest.shoot(
          "checkpoint-files-no-snapshot", theme, pane.component(), new Dimension(380, 520));
      verifyUnsavedComparison(view, theme);
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void verifyUnsavedComparison(WorkspaceView view, Theme theme) throws Exception {
    openComparisonSource(view);
    var saved = onEdt(() -> view.editorPanel().currentText());
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("\n# Unsaved edit"));
    awaitState(() -> reviewNote(view).getText().contains(UNSAVED), "the unsaved comparison");
    for (var size : List.of(new Dimension(1440, 900), new Dimension(960, 720))) {
      SwingUtilities.invokeAndWait(() -> {
        ReviewScreenshotTest.capture(view, size, () -> {});
        view.run(ReviewTestHooks.REVIEW_FILES);
      });
      awaitState(view.editorPanel()::comparing, "the saved file comparison");
      checkAndCaptureReview(view, theme, size);
      openComparisonSource(view);
      if (size.width == 1440) SwingUtilities.invokeAndWait(() -> view.run("view.site"));
      awaitState(() -> visibleSourceNotice(view), "the notice in the preview beside source");
      checkAndCaptureSource(view, theme, size);
    }
    undoSourceEdit(view, saved);
  }

  private static void checkAndCaptureReview(WorkspaceView view, Theme theme, Dimension size)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(view, size, () -> {});
      var pane = proposals(view.proposals()).pane();
      assertEquals(1, pane.tabs().getSelectedIndex());
      BlockedButtons.assertInert(pane.button(ProposalController.ACCEPT));
      assertEquals("Checkpoint 1", renderedLabel(view, "reviewCheckpoint").getText());
      var date = renderedLabel(view, "reviewCheckpointSavedAt");
      assertTrue(date.getText().startsWith("Saved "));
      assertTrue(date.getToolTipText().contains(date.getAccessibleContext().getAccessibleName()));
      var note = rendered(view, reviewNote(view));
      assertTrue(note.getText().contains("Save or undo your unsaved edits"), note.getText());
      assertTrue(note.getText().contains("Review shows the saved files."), note.getText());
      assertTrue(note.getText().contains("use Keep changes."), note.getText());
      assertFalse(note.getText().contains("world snapshot"), note.getText());
      assertFalse(visibleSourceNotice(view), "Review already shows the warning");
    });
    ReviewScreenshotTest.shoot("checkpoint-unsaved-review-" + size.width, theme, view, size);
  }

  private static void checkAndCaptureSource(WorkspaceView view, Theme theme, Dimension size)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(view, size, () -> {});
      assertFalse(visibleIn(view, reviewNote(view)));
      var notice = assertInstanceOf(JTextComponent.class, named(view, "previewLoadingText"));
      assertEquals(SOURCE_NOTICE, rendered(view, notice).getText());
      assertFalse(renderedLabel(view, "previewReadout").getText().contains("Details"));
    });
    ReviewScreenshotTest.shoot("checkpoint-unsaved-source-" + size.width, theme, view, size);
  }

  private static void undoSourceEdit(WorkspaceView view, String saved) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(view.editorPanel().selectedEditor().area(), "edit.undo");
      }
      assertEquals(saved, view.editorPanel().currentText());
      assertFalse(visibleSourceNotice(view));
      assertFalse(reviewNote(view).getText().contains(UNSAVED));
      view.run(ReviewTestHooks.REVIEW_FILES);
    });
    awaitState(() -> reviewNote(view).getText().contains("world snapshot"), "the no-snapshot note");
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(view, new Dimension(960, 720), () -> {});
      assertTrue(rendered(view, reviewNote(view)).getText().contains("world snapshot"));
      assertTrue(proposals(view.proposals()).pane().button(ProposalController.ACCEPT).isEnabled());
      assertNull(view.unavailableReason(ProposalController.ACCEPT));
      assertFalse(visibleSourceNotice(view));
    });
  }

  private static void openComparisonSource(WorkspaceView view) throws Exception {
    SwingUtilities.invokeAndWait(
        () -> ((AbstractButton) named(view.editorPanel(), "openComparisonSource")).doClick(0));
    awaitState(() -> !view.editorPanel().comparing(), "the editor to return to source");
  }

  private static JTextComponent reviewNote(WorkspaceView view) {
    return (JTextComponent)
        named(proposals(view.proposals()).pane().component(), "reviewDesignNote");
  }

  private static boolean visibleSourceNotice(WorkspaceView view) {
    var found = named(view.view3dPane(), "previewLoadingText");
    return found instanceof JTextComponent text
        && SOURCE_NOTICE.equals(text.getText())
        && visibleIn(view, text);
  }

  private static boolean visibleIn(Component root, Component child) {
    for (var parent = child; parent != null; parent = parent.getParent()) {
      if (!parent.isVisible()) return false;
      if (parent == root) return true;
    }
    return false;
  }

  private static JLabel renderedLabel(WorkspaceView view, String name) {
    return rendered(view, assertInstanceOf(JLabel.class, named(view, name)));
  }

  private static <T extends JComponent> T rendered(WorkspaceView view, T component) {
    assertTrue(visibleIn(view, component), component.getName());
    var bounds = new Rectangle(0, 0, component.getWidth(), component.getHeight());
    assertTrue(bounds.width > 0 && bounds.height > 0, component.getName());
    assertEquals(bounds, component.getVisibleRect(), component.getName());
    var preferred = component.getPreferredSize();
    assertTrue(bounds.height >= preferred.height, component.getName());
    if (component instanceof JLabel)
      assertTrue(bounds.width >= preferred.width, component.getName());
    return component;
  }

  private static void editAndOpenReview(WorkspaceView view, LanguageServerSession engine)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var area = view.editorPanel().selectedEditor().area();
      area.setText(area.getText().replace("minecraft:stone", "minecraft:dirt"));
      view.run("file.save");
    });
    awaitState(() -> !view.editorPanel().currentDirty(), "the changed file to save");
    EngineWaits.await(engine, engine::designCurrent, "the saved design to bind");
    SwingUtilities.invokeAndWait(() -> view.run(ProposalController.REVIEW));
  }

  private static void selectBlockList(LanguageServerSession engine) throws Exception {
    engine
        .setContext(LanguageContext.Change.KEEP, LanguageContext.Change.select(REGISTRY))
        .get(30, TimeUnit.SECONDS);
  }

  private Path registryOnlySite() throws Exception {
    var root = Files.createDirectory(temporary.resolve("site"));
    Files.copy(FIXTURE.resolve("site.ae"), root.resolve("site.ae"));
    Files.copy(FIXTURE.resolve(DESIGN.getFileName()), root.resolve(DESIGN.getFileName()));
    Files.writeString(root.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}\n");
    copyInput(root, Path.of(".ae", "registry", REGISTRY + ".json"));
    return WorldServeFixture.convert(ENGINE, root);
  }

  private static void copyInput(Path root, Path input) throws Exception {
    Files.createDirectories(root.resolve(input).getParent());
    Files.copy(FIXTURE.resolve(input), root.resolve(input));
  }
}
