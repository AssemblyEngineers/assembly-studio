package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JSplitPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.editor.SourceChangeMarks;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercises the editor actions and layout after a versioned print edit in the recorded workspace.
class SourceChangeLayoutTest {
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final Path DESIGN = Path.of("plots/east.ae");
  private static final long RECORDED_VERSION = 17;
  private static final int BOUNDS_LINE = 10;
  private static final String BOUNDS = "  bounds = { min = [96, 60, -39] max = [116, 66, -33] }";
  private static final String NOTE =
      " # Keep the approach clear for track work and leave enough room between the platform"
          + " and the road for a second access path.";
  private static final int LEADING_NOTES = 60;
  private static final int INITIAL_CARET = 8;

  @TempDir Path temporary;
  private WorkspaceView view;

  @AfterEach
  void closeWorkspace() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aChangeWiderThanTheEditorShowsItsStartThenOffersSoftWrap(Theme theme) throws Exception {
    var root = open(theme, 0);
    SwingUtilities.invokeAndWait(this::narrowEditor);
    var change = applyPrintedNote(root, BOUNDS_LINE);
    SwingUtilities.invokeAndWait(() -> {
      layout(view);
      change.viewport().setViewPosition(new Point());
      assertFalse(change.source().getLineWrap());
      assertFalse(
          change.viewport().getViewRect().contains(change.opening()), "The start is offscreen");
      assertTrue(
          change.span().width + StudioTheme.px("space-16") > change.viewport().getWidth(),
          "The change is wider than the editor");
      assertEquals(INITIAL_CARET, change.source().getCaretPosition());
      assertRevealOffered(change, "Changed →");
    });
    ReviewScreenshotTest.shoot("source-change-wide-offscreen", theme, view, WINDOW);
    SwingUtilities.invokeAndWait(() -> clickMarker(change));
    SwingUtilities.invokeAndWait(() -> assertStartAndWrapOffer(change));
    ReviewScreenshotTest.shoot("source-change-wide-start", theme, view, WINDOW);
    SwingUtilities.invokeAndWait(() -> clickMarker(change));
    awaitState(change::wholeChangeVisible, "the wrapped change to be fully visible");
    SwingUtilities.invokeAndWait(() -> {
      assertChangeRevealed(change);
      assertTrue(view.isActionSelected("view.soft-wrap-source"));
    });
    StudioPreferences.flushPendingWrites().get(5, TimeUnit.SECONDS);
    assertTrue(new StudioPreferences(preferencesFile()).sourceSoftWrap(root));
    ReviewScreenshotTest.shoot("source-change-wide-wrapped", theme, view, WINDOW);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aWrappedChangeRunningPastTheEditorIsShownWhole(Theme theme) throws Exception {
    var root = open(theme, LEADING_NOTES);
    SwingUtilities.invokeAndWait(() -> view.run("view.soft-wrap-source"));
    var change = applyPrintedNote(root, BOUNDS_LINE + LEADING_NOTES);
    SwingUtilities.invokeAndWait(() -> {
      layout(view);
      assertTrue(change.source().getLineWrap());
      var opening = change.opening();
      var viewport = change.viewport();
      assertTrue(change.span().height > opening.height, "The changed line wraps");
      // Put the first row at the bottom so only part of the change is visible.
      viewport.setViewPosition(new Point(0, opening.y + opening.height - viewport.getHeight()));
      assertTrue(viewport.getViewRect().contains(opening), "The first row shows");
      assertFalse(viewport.getViewRect().contains(change.span()), "The rest runs past the editor");
      assertRevealOffered(change, "Changed ↓");
    });
    ReviewScreenshotTest.shoot("source-change-wrapped-offscreen", theme, view, WINDOW);
    SwingUtilities.invokeAndWait(() -> {
      clickMarker(change);
      assertChangeRevealed(change);
    });
    ReviewScreenshotTest.shoot("source-change-wrapped-shown", theme, view, WINDOW);
  }

  private Path open(Theme theme, int precedingNotes) throws Exception {
    var root = WorkspaceTestSupport.copyDemoSite(temporary, "neotrains-east").toRealPath();
    var file = root.resolve(DESIGN);
    if (precedingNotes > 0)
      Files.writeString(file, "# Site notes\n".repeat(precedingNotes) + Files.readString(file));
    var site = DemoSite.open(root);
    var preferences = new StudioPreferences(preferencesFile());
    preferences.loaded().get(5, TimeUnit.SECONDS);
    view =
        onEdt(() -> {
          StudioTheme.install(theme);
          return WorkspaceView.of(site)
              .changeTheme(selected -> {})
              .preferences(preferences)
              .build();
        });
    WorkspaceTestSupport.awaitLoaded(view);
    awaitState(() -> DESIGN.equals(view.editorPanel().currentFile()), "the recorded design tab");
    SwingUtilities.invokeAndWait(() -> {
      view.view3dPane().setMode(ViewMode.PLAN);
      view.setSize(WINDOW);
      layoutWorkspace();
    });
    return root;
  }

  private Path preferencesFile() {
    return temporary.resolve("state/preferences.properties");
  }

  private PrintedChange applyPrintedNote(Path root, int line) throws Exception {
    var panel = view.editorPanel();
    var editor = onEdt(panel::selectedEditor);
    var source = onEdt(editor::area);
    var before = onEdt(source::getText);
    int first = onEdt(() -> source.getLineStartOffset(line)) + BOUNDS.length();
    assertEquals(BOUNDS, before.substring(first - BOUNDS.length(), first));
    assertEquals('\n', before.charAt(first), "The edit is at the end of the bounds line");
    var position = new WorkspaceEdit.Position(line, BOUNDS.length());
    var edit =
        new WorkspaceEdit(
            List.of(
                new WorkspaceEdit.FileEdit(
                    root.resolve(DESIGN).toUri().toString(),
                    RECORDED_VERSION,
                    List.of(
                        new WorkspaceEdit.TextEdit(
                            new WorkspaceEdit.Range(position, position), NOTE)))));
    var result = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    SwingUtilities.invokeAndWait(() -> {
      source.setCaretPosition(INITIAL_CARET);
      panel.applyPrintedEdit(edit, "Add approach note", result::complete);
    });
    var outcome = result.get(5, TimeUnit.SECONDS);
    var applied = assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome, outcome::toString);
    assertEquals(List.of(DESIGN), applied.files());
    assertEquals(
        before.substring(0, first) + NOTE + before.substring(first), onEdt(source::getText));
    assertEquals(before, Files.readString(root.resolve(DESIGN)), "The printed edit is unsaved");
    return onEdt(() -> {
      var marks =
          assertInstanceOf(
              SourceChangeMarks.class,
              SwingUtilities.getAncestorOfClass(SourceChangeMarks.class, source));
      var marker = assertInstanceOf(JButton.class, named(marks, "sourceChangeMarker"));
      var focused = new AtomicReference<Component>();
      marks.focusRequest(focused::set);
      return new PrintedChange(
          source, editor.component().getViewport(), marker, first, first + NOTE.length(), focused);
    });
  }

  private void narrowEditor() {
    var source = view.editorPanel().selectedEditor().area();
    for (var parent = source.getParent(); parent != null; parent = parent.getParent()) {
      if (parent instanceof JSplitPane split
          && split.getOrientation() == JSplitPane.HORIZONTAL_SPLIT
          && SwingUtilities.isDescendingFrom(source, split.getLeftComponent())) {
        split.setDividerLocation(360);
        layoutWorkspace();
        return;
      }
    }
    throw new AssertionError("The source editor is missing its preview split");
  }

  private void assertRevealOffered(PrintedChange change, String label) {
    assertTrue(change.marker().isVisible());
    assertEquals(label, change.marker().getText());
    assertNull(view.unavailableReason("go.source-change"));
  }

  private void clickMarker(PrintedChange change) {
    // The offscreen renderer can settle font metrics on paint. Refresh the marker before acting.
    layout(view);
    var marker = change.marker();
    assertTrue(marker.isVisible());
    marker.doClick(0);
  }

  private void assertStartAndWrapOffer(PrintedChange change) {
    var visible = change.viewport().getViewRect();
    var opening = change.opening();
    assertTrue(visible.contains(opening), "The start is shown: " + opening + " in " + visible);
    assertEquals(
        StudioTheme.px("space-16"),
        opening.x - visible.x,
        "The start has a margin: " + opening + " in " + visible);
    change.assertCaretAndFocus();
    var marker = change.marker();
    assertTrue(marker.isVisible());
    assertEquals("Turn on soft wrap", marker.getText());
    assertEquals("Turn on soft wrap", marker.getAccessibleContext().getAccessibleName());
    assertEquals("view.soft-wrap-source", marker.getClientProperty("studio.actionId"));
    assertEquals(
        "The change is wider than the editor. Turn on soft wrap to see all of it.",
        view.unavailableReason("go.source-change"));
    assertFalse(change.source().getLineWrap());
  }

  private void assertChangeRevealed(PrintedChange change) {
    assertTrue(change.source().getLineWrap());
    var visible = change.viewport().getViewRect();
    assertTrue(
        visible.contains(change.span()),
        "The whole change is shown: " + change.span() + " in " + visible);
    assertFalse(change.marker().isVisible());
    assertEquals(
        "No source change is outside the editor view.", view.unavailableReason("go.source-change"));
    change.assertCaretAndFocus();
  }

  private void layoutWorkspace() {
    for (int pass = 0; pass < 6; pass++) layout(view);
  }

  private static void layout(Container root) {
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private record PrintedChange(
      RSyntaxTextArea source,
      JViewport viewport,
      JButton marker,
      int start,
      int end,
      AtomicReference<Component> focused) {
    Rectangle opening() {
      return rect(start);
    }

    Rectangle span() {
      return opening().union(rect(end));
    }

    boolean wholeChangeVisible() {
      return source.getLineWrap() && viewport.getViewRect().contains(span()) && !marker.isVisible();
    }

    void assertCaretAndFocus() {
      assertEquals(start, source.getCaretPosition(), "The caret is at the change");
      assertSame(source, focused.get(), "Focus is in the editor");
    }

    private Rectangle rect(int offset) {
      try {
        return source.modelToView2D(offset).getBounds();
      } catch (BadLocationException failure) {
        throw new AssertionError(failure);
      }
    }
  }
}
