package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.HierarchyEvent;
import java.awt.geom.Rectangle2D;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.CommandPaletteTest;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.diff.DiffView;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.serve.WorkspaceEdit.Range;
import org.assemblyengine.studio.settings.SiteState;
import org.assemblyengine.studio.settings.SiteStateStore;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FocusReturn;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.dock.DockArea;
import org.assemblyengine.studio.workspace.dock.DockHost;
import org.assemblyengine.studio.workspace.dock.PaneRegistry;
import org.assemblyengine.studio.workspace.editor.EditorTestHooks;
import org.assemblyengine.studio.workspace.editor.FindingFix;
import org.assemblyengine.studio.workspace.editor.RetainedDeclaration;
import org.assemblyengine.studio.workspace.editor.SessionOperations;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FindingFixPresenterTest {
  private static final Path FIRST = Path.of("repairs/east/piers.ae");
  private static final Path SECOND = Path.of("repairs/west/piers.ae");
  private static final Path EXCLUDED = Path.of("repairs/yonder/piers.ae");
  private static final Path OTHER = Path.of("spare.ae");
  private static final Path SITE_FILE = Path.of("site.ae");
  private static final String FIRST_ELEMENT = "east_edge_" + "viaduct_".repeat(14) + "north";
  private static final String EAST = "east_edge";
  private static final String WEST = "west_edge";
  private static final String EAST_CELLS =
      "cells east_edge { box = { min = [2, 0, 1] max = [2, 0, 1] } block = \"minecraft:stone\" }";
  private static final String WEST_CELLS =
      "cells west_edge { box = { min = [3, 0, 1] max = [3, 0, 1] } block = \"minecraft:stnoe\" }";
  private static final Dimension COMPACT = new Dimension(960, 640);

  @TempDir Path temporary;
  private EarthworksWorkspaceFixture fixture;
  private WorkspaceView view;
  private DelayedFocus focus;

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (view != null) view.dispose();
      if (focus != null) focus.close();
    });
  }

  @Test
  void filteredFindingsReviewOneFixInAnotherFileAndKeepItUndoable() throws Exception {
    open();
    var review = onEdt(() -> reviewButton(FindingFixPresenter.REVIEW));
    SwingUtilities.invokeAndWait(() -> {
      BlockedButtons.assertInert(review);
      query().setText("repairs/");
    });
    startReadyReview(() -> {
      assertNull(view.allFindings().selectedLiveFinding());
      query().setText("no matching finding");
      BlockedButtons.assertInert(review);
      query().setText("repairs/");
      assertTrue(Buttons.acts(review), review::getToolTipText);

      sources().setSelectedItem("Saved");
      BlockedButtons.assertInert(review);
      sources().setSelectedItem("Live and saved");
      assertTrue(Buttons.acts(review), review::getToolTipText);
      assertEquals(3, view.allFindings().navigable().size());
      assertNull(view.allFindings().selectedLiveFinding());
      review.doClick(0);
    });
    awaitOffer();
    SwingUtilities.invokeAndWait(this::inspectFilteredRows);
    ReviewScreenshotTest.shootEveryTheme("fix-review-960x640", view, new Dimension(960, 640));
    ReviewScreenshotTest.shootEveryTheme("fix-review-1440x900", view, new Dimension(1440, 900));
    openExcludedSourceAndReturnToReview();
    applyAndUndo();
  }

  private void inspectFilteredRows() {
    assertFixPath(FIRST);
    assertNull(view.editorPanel().openDesignText(SECOND).orElse(null));
    press("go.next-finding");
    assertFixPath(SECOND);
    press("go.next-finding");
    assertFixPath(EXCLUDED);
    BlockedButtons.assertInert(reviewButton(FindingFixPresenter.APPLY));
    assertTrue(Buttons.acts(reviewButton(FindingFixPresenter.SOURCE)));
    assertTrue(textVisible(comparison(), "The engine offers no automatic fix for this finding."));
    press("go.next-finding");
    assertFixPath(FIRST);
    press("go.prev-finding");
    assertFixPath(EXCLUDED);
    press("go.prev-finding");
    assertFixPath(SECOND);
    assertTrue(textVisible(comparison(), "\"minecraft:stnoe\""));
    assertTrue(textVisible(comparison(), "\"minecraft:stone\""));
    assertEquals(SITE_FILE, view.editorPanel().currentFile());
    assertEquals("repairs/", query().getText());
  }

  @Test
  void emptyDrawerHintsFollowTheActiveFilters() throws Exception {
    open();
    SwingUtilities.invokeAndWait(() -> {
      query().setText("no matching finding");
      assertEmptyHint("Clear the filter.");

      focus.move(sources());
      sources().setSelectedItem("Saved");
      assertEmptyHint("Clear the filter or show live and saved findings.");
      assertTrue(sources().isFocusOwner());

      query().setText("   ");
      assertEmptyHint("Show live and saved findings.");

      sources().setSelectedItem("Live and saved");
      assertFalse(emptyFindings().isVisible());
    });
  }

  @Test
  void reviewingTheLastMatchingFixReturnsKeyboardFocusToTheFilter() throws Exception {
    open();
    String filter = "west_edge · Unlisted block";
    SwingUtilities.invokeAndWait(() -> {
      focus.move(query());
      query().setText(filter);
      assertEquals(1, view.allFindings().navigable().size());
    });
    startReadyReview(() -> press(FindingFixPresenter.REVIEW));
    awaitOffer();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(comparison().controlsFocusTarget().isFocusOwner());
      beginHandoff(FindingFixPresenter.APPLY);
    });
    SwingUtilities.invokeAndWait(() -> finishHandoff(SITE_FILE));

    awaitState(
        () -> emptyFindings().isVisible() && view.statusBar().message().contains("Fix applied"),
        "the applied fix to leave the filtered findings",
        20);
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(query().isFocusOwner(), () -> "Focus owner: " + focus.getFocusOwner());
      assertEquals(filter, query().getText());
      assertEmptyHint("Clear the filter.");
    });
    ReviewScreenshotTest.shootEveryTheme("findings-no-matches-960x640", view, COMPACT);
  }

  private Container emptyFindings() {
    return (Container) ExtensionUiFixture.named(view.allFindings().surface(), "findingsEmpty");
  }

  private void assertEmptyHint(String hint) {
    var empty = emptyFindings();
    assertTrue(empty.isVisible());
    assertEquals(
        List.of("No findings match", hint),
        Stream.of(empty.getComponents())
            .filter(JLabel.class::isInstance)
            .map(JLabel.class::cast)
            .map(JLabel::getText)
            .toList());
  }

  @Test
  void filteringStartsAtTheFirstMatchAndReviewKeepsTheWorkingPreview() throws Exception {
    open();
    SwingUtilities.invokeAndWait(() -> {
      focus.move(query());
      query().setText("repairs/");
      assertNull(view.allFindings().selectedLiveFinding());
      press("go.next-finding");
    });
    awaitWorkingSource(FIRST, FIRST_ELEMENT);
    SwingUtilities.invokeAndWait(() -> {
      assertConciseBlockFinding();
      press("go.next-finding");
    });
    awaitWorkingSource(SECOND, "west_edge");
    awaitState(
        () -> textVisible(view.view3dPane(), "Unlisted block in west_edge"),
        "the working preview notice");

    startReadyReview(() -> press(FindingFixPresenter.REVIEW));
    awaitOffer();
    SwingUtilities.invokeAndWait(this::checkComparisonContext);
    ReviewScreenshotTest.shootEveryTheme("fix-review-working-preview-960x640", view, COMPACT);
    SwingUtilities.invokeAndWait(this::assertWrappedTarget);

    SwingUtilities.invokeAndWait(() -> reviewButton(FindingFixPresenter.SOURCE).doClick(0));
    awaitWorkingSource(FIRST, FIRST_ELEMENT);
    SwingUtilities.invokeAndWait(() -> assertFalse(view.editorPanel().comparing()));
  }

  private void assertConciseBlockFinding() {
    var drawer = view.allFindings().surface();
    var title = namedText(drawer, "designMessageText");
    assertEquals("Unlisted block in " + FIRST_ELEMENT, title.getText());
    assertFalse(title.getText().contains("selected registry"));
    var details = WorkspaceTestSupport.component(drawer, JToggleButton.class);
    assertFalse(details.isSelected());
    details.doClick(0);
    assertEquals(
        FindingCopy.details(view.allFindings().selectedLiveFinding()),
        namedText(drawer, "designMessageRaw").getText());
    assertTrue(textVisible(view.editorPanel(), "Use minecraft:stone"));
  }

  @Test
  void reviewKeepsThePreviewOnAnotherDeclarationOnTheSameLine() throws Exception {
    var source = EAST_CELLS + " " + WEST_CELLS;
    prepareSameLineSite(source + "\n");
    var listing = new DelayedElementListing(temporary.resolve("listing"));
    var engine = openWorkspace(listing.launcher(fixture.executable()));
    awaitState(listing::holding, "the first element listing to be held");
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(engine.elements().isEmpty());
      assertNull(RetainedDeclaration.find(engine, EAST, SECOND));
      assertEquals(SITE_FILE, view.editorPanel().currentFile());
    });
    listing.release();
    awaitState(
        () -> {
          // A live diagnostic can precede the binding that makes an element reveal possible.
          if (!sameLineDeclarationsRetained(engine)) return false;
          view.reveal(EAST);
          return true;
        },
        "the retained same-line declarations",
        20);
    awaitWorkingSource(SECOND, EAST);
    awaitState(
        () -> EAST.equals(InspectorTestHooks.shownElement(view.elementInspector())),
        "the working Inspector");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1, view.editorPanel().caretColumn());
      focus.move(query());
      query().setText(WEST);
    });

    startReadyReview(() -> press(FindingFixPresenter.REVIEW));
    awaitOffer();
    SwingUtilities.invokeAndWait(() -> {
      var westDeclaration = RetainedDeclaration.find(engine, WEST, SECOND);
      assertNotNull(westDeclaration);
      assertEquals(
          new Position(0, EAST_CELLS.length() + 1),
          new Position(
              westDeclaration.element().first(), westDeclaration.element().firstCharacter()));
      assertEquals(source.length(), westDeclaration.element().endCharacter());
      var diagnostic = view.allFindings().selectedLiveFinding().diagnostic();
      var nameStart = source.indexOf(WEST);
      assertEquals(
          new Diagnostic.SourceRange(0, nameStart, nameStart + WEST.length()),
          diagnostic.primaryRange());
      var literal = "\"minecraft:stnoe\"";
      var start = source.indexOf(literal);
      assertEquals(
          new Diagnostic.SourceRange(0, start, start + literal.length()),
          diagnostic.displayRange());
      assertEquals(WEST, diagnostic.namedPart());
      assertFixPath(SECOND);
      assertEquals("Edit in west_edge", namedText(comparison(), "findingFixTarget").getText());
      assertTrue(textVisible(comparison(), "Preview selection stays on east_edge in " + SECOND));
      assertEquals(EAST, view.selectedElementForTest());
      var previewTitle = namedText(view.view3dPane(), "designMessageText");
      assertTrue(previewTitle.getText().startsWith("east_edge: "));
      assertEquals(
          previewTitle.getText(),
          namedText(view.elementInspector(), "designMessageText").getText());
    });
    ReviewScreenshotTest.shootEveryTheme("fix-review-same-line-960x640", view, COMPACT);
  }

  @Test
  void revealsOnTheSameLineReplaceTheRestoredSelectionAndSurviveANewCheck() throws Exception {
    var comment = "# cells west_edge\n";
    var declarations = "  " + EAST_CELLS + "    " + WEST_CELLS;
    var eastColumn = declarations.indexOf(EAST_CELLS) + 1;
    var westColumn = declarations.indexOf(WEST_CELLS) + 1;
    prepareSameLineSite(comment + declarations + " # cells east_edge\n");
    rememberWestWithTheCaretAtEast(eastColumn);
    var engine = openWorkspace(fixture.executable());
    awaitState(
        () ->
            sameLineDeclarationsRetained(engine)
                && WEST.equals(InspectorTestHooks.shownElement(view.elementInspector())),
        "the restored selection and its retained declarations",
        20);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(WEST, view.selectedElementForTest());
      assertEquals(eastColumn, view.editorPanel().caretColumn());
      revealAndAssert(EAST, eastColumn);
      revealAndAssert(WEST, westColumn);
    });

    var before = engine.fileVersions().get(SECOND.toString());
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().insert(" ", comment.length()));
    awaitState(
        () ->
            !before.equals(engine.elementVersions().get(SECOND.toString()))
                && sameLineDeclarationsRetained(engine),
        "a new binding for the edited source",
        20);
    SwingUtilities.invokeAndWait(() -> {
      assertSourceSelection(WEST, westColumn + 1);
      revealAndAssert(EAST, eastColumn + 1);
      assertOutsideDeclaration(eastColumn + 1 + EAST_CELLS.length());
      assertOutsideDeclaration(westColumn + 1 + WEST_CELLS.length() + 1);
    });
  }

  private void prepareSameLineSite(String source) throws Exception {
    fixture = EarthworksWorkspaceFixture.copy(temporary);
    Files.createDirectories(fixture.site().resolve(SECOND).getParent());
    Files.writeString(fixture.site().resolve(SECOND), source);
  }

  private void rememberWestWithTheCaretAtEast(int eastColumn) throws Exception {
    var file = SECOND.toString();
    var saved = new SiteState.Selection(file, WEST, null, -1, null);
    var placement =
        new SiteState.View(null, null, ViewMode.SCENE.name(), false, null, null, null, saved);
    var tabs = new SiteState.Tabs(List.of(new SiteState.OpenTab(file, 2, eastColumn)), file);
    SiteStateStore.open(fixture.preferences().siteStatesDirectory(), fixture.site())
        .save(SiteState.empty().withView(placement).withTabs(tabs));
  }

  private static boolean sameLineDeclarationsRetained(LanguageServerSession engine) {
    var east = RetainedDeclaration.find(engine, EAST, SECOND);
    var west = RetainedDeclaration.find(engine, WEST, SECOND);
    return east != null && west != null && east.key().snapshot().equals(west.key().snapshot());
  }

  private void revealAndAssert(String element, int column) {
    view.reveal(element);
    assertSourceSelection(element, column);
  }

  private void assertSourceSelection(String element, int column) {
    var editor = view.editorPanel();
    assertEquals(SECOND, editor.currentFile());
    assertEquals(2, editor.caretLine());
    assertEquals(column, editor.caretColumn());
    assertEquals(element, view.selectedElementForTest());
    assertEquals(element, editor.editorElementAtAction().orElseThrow().name());
  }

  private void assertOutsideDeclaration(int column) {
    var editor = view.editorPanel();
    editor.caret(2, column);
    assertTrue(editor.editorElementAtAction().isEmpty());
    assertEquals(SECOND.toString(), editor.current().crumb.getText());
  }

  @Test
  void aFixWithoutAKnownDeclarationShowsItsFullPathAndExactRange() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var diagnostic =
          new Diagnostic(FIRST.toString(), 2, 4, 7, 1, "AE1001", null, null, "Unexpected text.");
      var edit =
          new FindingFix.Snippet(new Range(new Position(2, 4), new Position(2, 7)), "bad", "");
      var row = new FindingFixReview.Row(diagnostic, "Remove text", List.of(edit), List.of(), null);
      var comparison = new FindingFixComparison(id -> {});
      comparison.show(
          Findings.fromDiagnostic(diagnostic),
          row,
          new FindingFixReview.Update(List.of(row), false, null),
          null,
          "Preview selection stays on west_edge in " + SECOND + ".",
          null,
          null);
      assertNull(namedText(comparison, "findingFixTarget"));
      assertEquals(FIRST.toString(), namedText(comparison, "findingFixPath").getText());
      assertTrue(textVisible(comparison, "Line 3, columns 5 to 7"));
    });
  }

  private void checkComparisonContext() {
    assertFixPath(SECOND);
    assertFalse(textVisible(comparison(), "Preview selection stays on"));
    var camera = view.view3dPane().camera();
    var sizes = view.dockHost().sizes();
    var drawer = view.allFindings().surface();
    focus.move(WorkspaceTestSupport.component(drawer, JToggleButton.class));
    press("go.prev-finding");
    assertEquals(WorkspaceTestSupport.component(drawer, JList.class), focus.getFocusOwner());
    assertFixPath(FIRST);
    assertEquals("Edit in " + FIRST_ELEMENT, namedText(comparison(), "findingFixTarget").getText());
    assertEquals(FIRST.toString(), namedText(comparison(), "findingFixPath").getText());
    assertTrue(textVisible(comparison(), "Line 3, columns 11 to 27"));
    assertTrue(textVisible(comparison(), "Preview selection stays on west_edge in " + SECOND));
    assertEquals(
        "Unlisted block in west_edge", namedText(view.view3dPane(), "designMessageText").getText());
    assertEquals("west_edge", view.selectedElementForTest());
    assertEquals(SECOND, view.editorPanel().currentFile());
    assertEquals(camera, view.view3dPane().camera());
    assertEquals(sizes, view.dockHost().sizes());
    press("go.next-finding");
    assertFixPath(SECOND);
    assertEquals("Edit in west_edge", namedText(comparison(), "findingFixTarget").getText());
    assertFalse(textVisible(comparison(), "Preview selection stays on"));
    press("go.prev-finding");
    assertFixPath(FIRST);
  }

  private void assertWrappedTarget() {
    var target = namedText(comparison(), "findingFixTarget");
    var path = namedText(comparison(), "findingFixPath");
    assertTrue(target.getHeight() > target.getFontMetrics(target.getFont()).getHeight());
    assertTrue(target.getY() + target.getHeight() <= path.getY());
    var end = lastCharacter(target);
    assertTrue(target.getVisibleRect().contains(end.getBounds()), () -> "Clipped target: " + end);
  }

  private static Rectangle2D lastCharacter(JTextComponent text) {
    try {
      return text.modelToView2D(text.getDocument().getLength() - 1);
    } catch (BadLocationException failure) {
      throw new AssertionError(failure);
    }
  }

  private void awaitWorkingSource(Path file, String element) throws Exception {
    awaitState(
        () ->
            file.equals(view.editorPanel().currentFile())
                && element.equals(view.selectedElementForTest()),
        "working source for " + element,
        20);
  }

  private static JTextComponent namedText(Component surface, String name) {
    return (JTextComponent) ExtensionUiFixture.named(surface, name);
  }

  private void openExcludedSourceAndReturnToReview() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      press("go.next-finding");
      assertFixPath(EXCLUDED);
    });
    ReviewScreenshotTest.shoot(
        "fix-review-excluded-960x640", Theme.DARK, view, new Dimension(960, 640));
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.SOURCE));
    SwingUtilities.invokeAndWait(() -> finishHandoff(SITE_FILE));
    awaitState(
        () -> EXCLUDED.equals(view.editorPanel().currentFile()), "the excluded finding source");
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(view.editorPanel().comparing());
      assertEquals("repairs/", query().getText());
    });
    startReadyReview(() -> press(FindingFixPresenter.REVIEW));
    SwingUtilities.invokeAndWait(() -> press("go.prev-finding"));
    awaitOffer();
    SwingUtilities.invokeAndWait(() -> assertFixPath(SECOND));
  }

  private void applyAndUndo() throws Exception {
    var saved = Files.readString(fixture.site().resolve(SECOND));
    var delivery = new LinkedBlockingQueue<Runnable>();
    var filterBounds =
        onEdt(() -> {
          EditorTestHooks.diagnosticDelivery(view.editorPanel(), delivery::add);
          return compactFindings();
        });
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.APPLY));
    SwingUtilities.invokeAndWait(() -> finishHandoff(EXCLUDED));
    var mount = delivery.poll(10, TimeUnit.SECONDS);
    assertNotNull(mount, "The selected fix opens its target file");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(filterBounds, compactFindings());
      assertTrue(Buttons.acts(reviewButton(FindingFixPresenter.CLOSE)));
      assertTrue(view.statusBar().message().contains("Rechecking"));
    });
    ReviewScreenshotTest.shoot("fix-review-applying-960x640", Theme.DARK, view, COMPACT);
    SwingUtilities.invokeAndWait(() -> {
      EditorTestHooks.diagnosticDelivery(view.editorPanel(), SwingUtilities::invokeLater);
      mount.run();
    });
    awaitState(
        () ->
            view.editorPanel().openDesignText(SECOND).filter(s -> s.contains("stone")).isPresent(),
        "the reviewed edit in the target working file",
        15);
    assertEquals(saved, Files.readString(fixture.site().resolve(SECOND)));
    checkAppliedLayout(filterBounds);
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(view.editorPanel().comparing());
      assertEquals(SECOND, view.editorPanel().currentFile());
      assertTrue(view.editorPanel().dirtyFiles().contains(SECOND));
      assertTrue(view.editorPanel().openDesignText(FIRST).isEmpty());
    });
    replayReviewedFixInPalette(saved);
    assertTrue(Files.readString(fixture.site().resolve(FIRST)).contains("stnoe"));
    assertTrue(Files.readString(fixture.site().resolve(OTHER)).contains("stnoe"));
  }

  private void replayReviewedFixInPalette(String saved) throws Exception {
    var editor = onEdt(() -> view.editorPanel().selectedEditor().area());
    var fixed = onEdt(editor::getText);
    SwingUtilities.invokeAndWait(
        () -> CommandPaletteTest.chooseReviewedFixHistory(view, editor, false));
    awaitState(
        () ->
            saved.equals(editor.getText())
                && view.unavailableReason("edit.redo-workspace-edit") == null,
        "the original working text after Undo");
    assertEquals(saved, Files.readString(fixture.site().resolve(SECOND)));
    SwingUtilities.invokeAndWait(
        () -> CommandPaletteTest.chooseReviewedFixHistory(view, editor, true));
    awaitState(
        () ->
            fixed.equals(editor.getText())
                && view.unavailableReason("edit.undo-workspace-edit") == null,
        "the corrected working text after Redo");
    assertEquals(saved, Files.readString(fixture.site().resolve(SECOND)));
  }

  private void checkAppliedLayout(Rectangle filterBounds) throws Exception {
    awaitState(
        () ->
            view.allFindings().navigable().stream()
                .noneMatch(finding ->
                    SECOND.toString().equals(finding.diagnostic().file())
                        && finding.message().contains("stnoe")),
        "the fixed spelling finding leaves the drawer");
    awaitState(() -> view.statusBar().message().contains("Fix applied"), "the one fix result");
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(filterBounds, compactFindings());
      assertFalse(textVisible(view.allFindings().surface(), "Fix applied"));
    });
    ReviewScreenshotTest.shoot("fix-review-applied-960x640", Theme.DARK, view, COMPACT);
  }

  @Test
  void aFloatingFindingsDrawerCanOwnTheSourceHandoff() throws Exception {
    var host = WorkspaceView.hostFactory;
    try {
      SwingUtilities.invokeAndWait(
          () -> WorkspaceView.hostFactory = FindingFixPresenterTest::floatingDrawer);
      open();
    } finally {
      SwingUtilities.invokeAndWait(() -> WorkspaceView.hostFactory = host);
    }
    showFirstOffer();
    SwingUtilities.invokeAndWait(() -> {
      assertNull(view.dockHost().selectedDrawerPane());
      assertTrue(view.dockHost().isFloating("findings"));
      press("go.prev-finding");
      assertFixPath(EXCLUDED);
      beginHandoff(FindingFixPresenter.SOURCE);
    });
    SwingUtilities.invokeAndWait(() -> finishHandoff(SITE_FILE));
    awaitState(
        () -> EXCLUDED.equals(view.editorPanel().currentFile()), "source from floating Findings");
  }

  private static DockHost floatingDrawer(PaneRegistry panes, WorkspaceView view) {
    // A headless host can exercise floating-pane ownership without creating a native window.
    var dock = new DockArea(panes, view);
    return (DockHost)
        Proxy.newProxyInstance(
            DockHost.class.getClassLoader(),
            new Class<?>[] {DockHost.class},
            (proxy, method, args) -> {
              switch (method.getName()) {
                case "selectedDrawerPane":
                  return null;
                case "isFloating":
                  return "findings".equals(args[0]);
                case "sourceJumpState":
                  return InvocationHandler.invokeDefault(proxy, method, args);
                default:
                  try {
                    return method.invoke(dock, args);
                  } catch (InvocationTargetException failure) {
                    throw failure.getCause();
                  }
              }
            });
  }

  private Rectangle compactFindings() {
    ReviewScreenshotTest.capture(view, COMPACT, () -> {});
    var pane = view.allFindings().surface();
    var list = WorkspaceTestSupport.component(pane, JList.class);
    var viewport = (JViewport) list.getParent();
    assertTrue(
        viewport.getExtentSize().height >= list.getCellBounds(0, 1).height,
        "At least two full finding rows remain visible");
    var query = query();
    return SwingUtilities.convertRectangle(query.getParent(), query.getBounds(), pane);
  }

  @Test
  void anExpiredOrSupersededFocusRequestCannotApplyWhenFocusEventuallyArrives() throws Exception {
    open();
    showFirstOffer();
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.APPLY));
    awaitState(
        () -> view.statusBar().message().contains("couldn’t focus Findings"),
        "the focus request expires");
    SwingUtilities.invokeAndWait(focus::deliver);
    SwingUtilities.invokeAndWait(this::assertFirstFixStillPending);

    SwingUtilities.invokeAndWait(() -> {
      beginHandoff(FindingFixPresenter.APPLY);
      view.run("view.theme-dark");
      focus.deliver();
    });
    SwingUtilities.invokeAndWait(this::assertFirstFixStillPending);
  }

  private void assertFirstFixStillPending() {
    assertTrue(view.editorPanel().comparing());
    assertTrue(view.editorPanel().openDesignText(FIRST).isEmpty());
    assertEquals(SITE_FILE, view.editorPanel().currentFile());
  }

  @Test
  void aDelayedFocusGrantCannotResumeAnAbandonedDecision() throws Exception {
    open();
    showFirstOffer();
    SwingUtilities.invokeAndWait(() -> beginHandoff(FindingFixPresenter.APPLY));
    var grant =
        onEdt(() -> {
          assertTrue(
              view.editorPanel().comparing(), "Keep the focused card until Findings gains focus");
          focus.move(previewControl());
          assertFalse(view.editorPanel().comparing());
          return focus.release();
        });
    assertNull(onEdt(() -> view.editorPanel().openDesignText(FIRST).orElse(null)));

    showFirstOffer();
    SwingUtilities.invokeAndWait(() -> {
      grant.run();
      assertFirstFixStillPending();
      beginHandoff(FindingFixPresenter.APPLY);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(view.editorPanel().comparing());
      view.dispose();
      focus.deliver();
    });
    assertNull(onEdt(() -> view.editorPanel().currentFile()));
    assertTrue(Files.readString(fixture.site().resolve(FIRST)).contains("stnoe"));
  }

  private void showFirstOffer() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (query().getText().isEmpty()) query().setText("repairs/");
    });
    startReadyReview(() -> press(FindingFixPresenter.REVIEW));
    awaitOffer();
  }

  private void startReadyReview(Runnable start) throws Exception {
    // Diagnostics and the initial tab can arrive before the check becomes eligible for fixes.
    // Ask once, in the event thread turn which observes the same readiness as the real command.
    awaitState(
        () -> {
          if (view.unavailableReason(FindingFixPresenter.REVIEW) != null) return false;
          start.run();
          assertTrue(view.editorPanel().comparing(), view.statusBar()::message);
          return true;
        },
        "the design check to allow fix review",
        20);
  }

  private void beginHandoff(String action) {
    var button = reviewButton(action);
    var card = comparison();
    var fallback = previewControl();
    focus.move(button);
    focus.hold();
    // An AWT card removal can queue a traversal to Preview ahead of the requested list focus.
    card.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0
          && card.getParent() == null
          && SwingUtilities.isDescendingFrom(focus.getFocusOwner(), card))
        SwingUtilities.invokeLater(() -> focus.move(fallback));
    });
    button.doClick();
  }

  private void finishHandoff(Path source) {
    assertTrue(view.editorPanel().comparing(), "Keep the focused card until Findings gains focus");
    assertEquals(source, view.editorPanel().currentFile());
    focus.deliver();
  }

  private Component previewControl() {
    var control = WorkspaceTestSupport.component(view.view3dPane(), JButton.class);
    assertEquals("view3d", view.dockHost().paneContaining(control));
    return control;
  }

  @Test
  void anExpiredOfferAndAnotherComparisonCannotApplyOrReplaceEachOther() throws Exception {
    open();
    SwingUtilities.invokeAndWait(() -> query().setText("repairs/"));
    checkComparisonOwnership();
    startReadyReview(() -> press(FindingFixPresenter.REVIEW));
    awaitOffer();
    SwingUtilities.invokeAndWait(
        () -> view.editorPanel().selectedEditor().area().append("\n// Unsaved note\n"));
    awaitState(() -> !Buttons.acts(reviewButton(FindingFixPresenter.APPLY)), "the expired offer");
    SwingUtilities.invokeAndWait(() -> {
      view.run(FindingFixPresenter.APPLY);
      assertFalse(view.editorPanel().dirtyFiles().contains(FIRST));
      view.run(FindingFixPresenter.CLOSE);
      assertFalse(view.editorPanel().comparing());
      assertEquals(SITE_FILE, view.editorPanel().currentFile());
      assertEquals("repairs/", query().getText());
    });
  }

  private void checkComparisonOwnership() throws Exception {
    awaitState(
        () -> {
          if (view.unavailableReason(FindingFixPresenter.REVIEW) != null) return false;
          var editor = view.editorPanel();
          var other = new DiffView("other.ae", "before", "after");
          editor.reviewDiff(other);
          assertEquals(
              "Pause the open comparison to review fixes.",
              view.unavailableReason(FindingFixPresenter.REVIEW));
          view.run(FindingFixPresenter.REVIEW);
          assertEquals(1, other.changeCount());
          assertTrue(SwingUtilities.isDescendingFrom(other, editor));
          editor.reviewDiff(null);
          view.run(FindingFixPresenter.REVIEW);
          assertTrue(editor.comparing());
          editor.reviewDiff(null);
          assertTrue(editor.comparing());
          editor.reviewDiff(other);
          assertTrue(SwingUtilities.isDescendingFrom(other, editor));
          assertNotNull(view.unavailableReason(FindingFixPresenter.APPLY));
          assertNotNull(view.unavailableReason(FindingFixPresenter.CLOSE));
          editor.reviewDiff(null);
          return true;
        },
        "the initial design check to allow fix review",
        20);
    assertTrue(onEdt(() -> view.editorPanel().openDesignText(FIRST).isEmpty()));
  }

  private void open() throws Exception {
    fixture = EarthworksWorkspaceFixture.copy(temporary);
    design(FIRST, FIRST_ELEMENT, 2, "minecraft:stnoe");
    design(SECOND, "west_edge", 3, "minecraft:stnoe");
    design(EXCLUDED, "north_edge", 4, "missing_namespace:unknown_material");
    design(OTHER, "south_edge", 5, "minecraft:stnoe");
    openWorkspace(fixture.executable());
  }

  private LanguageServerSession openWorkspace(Path launcher) throws Exception {
    focus = onEdt(DelayedFocus::new);
    var model = DemoSite.openLocal(fixture.site());
    var engine = (LanguageServerSession) model.lsp();
    view = fixture.open(Theme.DARK, model, launcher, new SessionOperations());
    WorkspaceTestSupport.awaitLoaded(view);
    fixture.selectStoredInputs(engine);
    SwingUtilities.invokeAndWait(() -> {
      ReviewScreenshotTest.capture(view, new Dimension(960, 640), () -> {});
      view.run("view.findings");
    });
    awaitState(
        () ->
            view.allFindings().live().stream()
                .anyMatch(f ->
                    f.diagnostic().file().equals(SECOND.toString())
                        && !f.diagnostic().fixTitle().isBlank()),
        "a live block spelling fix",
        20);
    awaitState(
        () -> !view.editorPanel().isBusy() && view.editorPanel().currentFile() != null,
        "the initial site tab");
    return engine;
  }

  private void design(Path file, String name, int x, String block) throws Exception {
    Files.createDirectories(fixture.site().resolve(file).getParent());
    Files.writeString(
        fixture.site().resolve(file),
        """
        cells %s {
          box = { min = [%d, 0, 1] max = [%d, 0, 1] }
          block = "%s"
        }
        """
            .formatted(name, x, x, block));
  }

  private void awaitOffer() throws Exception {
    awaitState(
        () -> {
          var apply = findButton(view, FindingFixPresenter.APPLY);
          return apply != null && Buttons.acts(apply);
        },
        "the proposed edit",
        20);
  }

  private JTextField query() {
    return WorkspaceTestSupport.component(view.allFindings().surface(), JTextField.class);
  }

  private JComboBox<?> sources() {
    return WorkspaceTestSupport.component(view.allFindings().surface(), JComboBox.class);
  }

  private void assertFixPath(Path path) {
    assertTrue(textVisible(comparison(), path.toString()), () -> "Missing comparison for " + path);
  }

  private FindingFixComparison comparison() {
    return WorkspaceTestSupport.component(view.editorPanel(), FindingFixComparison.class);
  }

  private void press(String id) {
    var key = Actions.get(id).keyStroke();
    assertNotNull(key);
    var binding = view.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
    assertEquals(id, binding);
    view.getActionMap()
        .get(binding)
        .actionPerformed(new ActionEvent(view, ActionEvent.ACTION_PERFORMED, id));
  }

  private JButton reviewButton(String id) {
    var button = findButton(view, id);
    assertNotNull(button, id);
    return button;
  }

  private static JButton findButton(Component root, String id) {
    if (!root.isVisible()) return null;
    if (root instanceof JButton button && id.equals(button.getActionCommand())) return button;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) {
        var found = findButton(child, id);
        if (found != null) return found;
      }
    return null;
  }

  private static boolean textVisible(Component root, String text) {
    if (!root.isVisible()) return false;
    if (root instanceof JTextComponent field && field.getText().contains(text)) return true;
    if (root instanceof Container parent)
      for (var child : parent.getComponents()) if (textVisible(child, text)) return true;
    return false;
  }

  private static final class DelayedFocus extends DefaultKeyboardFocusManager
      implements FocusReturn.Grants, AutoCloseable {
    private final KeyboardFocusManager previous = getCurrentKeyboardFocusManager();
    private boolean held;
    private Component pending;

    DelayedFocus() {
      setCurrentKeyboardFocusManager(this);
    }

    void move(Component target) {
      setGlobalFocusOwner(target);
      setGlobalPermanentFocusOwner(target);
    }

    void hold() {
      held = true;
    }

    void deliver() {
      release().run();
    }

    Runnable release() {
      var target = pending;
      assertNotNull(target, "The captured focus request is still pending");
      pending = null;
      held = false;
      return () -> move(target);
    }

    @Override
    public void grant(Component target) {
      if (held) pending = target;
      else move(target);
    }

    @Override
    public void close() {
      move(null);
      setCurrentKeyboardFocusManager(previous);
    }
  }
}
