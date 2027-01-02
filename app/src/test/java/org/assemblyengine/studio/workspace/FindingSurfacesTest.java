package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.artifacts.SiteArtifacts;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.FindingPlace;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.BlockedButtons;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.view3d.TileStreamer;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.command.PlanHistory;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.assemblyengine.studio.workspace.editor.EditorPanel;
import org.assemblyengine.studio.workspace.findings.FindingCount;
import org.assemblyengine.studio.workspace.findings.FindingsTestHooks;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.inspector.InspectorTestHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/// Findings that are not about a shape: a syntax error is titled by what it is and goes to the
/// source, an error outside every element shows in the Inspector and the preview, and a result that
/// needs no change is a quiet sentence, never a finding.
class FindingSurfacesTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", ".."));
  private static final Dimension WINDOW = new Dimension(1440, 900);
  private static final String ENGINE_WORDS =
      "`@` cannot appear here after `4`: the language expects a value: an integer, a string in"
          + " double quotes, a list `[...]` or a record `{...}`.\nRemove or replace `@`.";
  @TempDir Path root;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void relatedMarkOpensTheOneFindingAndLinksBackToItsExactRange(Theme theme) throws Exception {
    try (var surface = new Surface(theme, "", false)) {
      surface.await(() -> Path.of("piece.ae").equals(surface.editor.selectedEditor().file()));
      var editor = surface.editor.selectedEditor();
      var text = surface.editor.currentText();
      var link =
          new FindingPlace(
              Path.of("piece.ae"), new Diagnostic.SourceRange(0, 0, 10), "Also named sample", text);
      var first =
          new Diagnostic(
              "site.ae",
              0,
              5,
              9,
              1,
              "AE2005",
              null,
              null,
              "Repeated name",
              null,
              "",
              "",
              null,
              true,
              null,
              null,
              null,
              new Diagnostic.Evidence(0, "First name", List.of(link), "site test {}\n"));
      surface.language.diagnostics = List.of(first);
      surface.language.fire();
      surface.await(() ->
          editor.hasFindingAt(0)
              && FindingsTestHooks.live(surface.view.allFindings()).stream()
                  .anyMatch(f -> first.equals(f.diagnostic())));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(FindingCount.item(surface.language.server, null).getText().contains("1 error"));
        editor.openFindingAt(0);
      });
      surface.await(() ->
          surface.editor.selectedEditor().file().equals(Path.of("site.ae"))
              && surface.editor.selectedEditor().cardOpen());
      SwingUtilities.invokeAndWait(() -> {
        var linkButton = named(surface.editor.selectedEditor().area(), "findingRelatedSource");
        var button = assertInstanceOf(AbstractButton.class, linkButton);
        assertEquals("Also named sample", button.getText());
        button.doClick();
      });
      surface.await(() -> surface.editor.selectedEditor() == editor);
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(0, editor.area().getCaretPosition());
        assertEquals(text.substring(0, 10), editor.area().getSelectedText());
      });
      var collision = new Diagnostic("piece.ae", 0, 0, 4, 1, "AE1001", null, null, "Local error");
      surface.language.diagnostics = List.of(collision, first);
      surface.language.fire();
      surface.await(() -> FindingsTestHooks.live(surface.view.allFindings()).size() == 2);
      SwingUtilities.invokeAndWait(() -> editor.openFindingAt(0));
      surface.await(editor::cardOpen);
      SwingUtilities.invokeAndWait(() -> {
        var other =
            assertInstanceOf(AbstractButton.class, named(editor.area(), "findingOnSameLine"));
        assertEquals("Also named sample", other.getText());
        other.doClick();
      });
      surface.await(() ->
          surface.editor.selectedEditor().file().equals(Path.of("site.ae"))
              && surface.editor.selectedEditor().cardOpen());
      surface.language.diagnostics = List.of();
      surface.language.fire();
      surface.await(() -> !editor.hasFindingAt(0));
    }
  }

  @Test
  void twoFindingsLinkedToTheSameLineAreBothReachableFromItsMark() throws Exception {
    try (var surface =
        new Surface(
            Theme.DARK,
            "",
            false,
            "sample",
            List.of(Path.of("site.ae"), Path.of("piece.ae"), Path.of("third.ae")))) {
      var piece = Path.of("piece.ae");
      surface.await(() -> piece.equals(surface.editor.currentFile()));
      var editor = surface.editor.selectedEditor();
      var text = surface.editor.currentText();
      var first = linkedFinding("site.ae", "First reference", text);
      var second = linkedFinding("third.ae", "Second reference", text);
      Files.writeString(root.resolve("third.ae"), "site test {}\n");
      surface.language.diagnostics = List.of(first, second);
      surface.language.fire();
      surface.await(() ->
          editor.hasFindingAt(0) && FindingsTestHooks.live(surface.view.allFindings()).size() == 2);
      SwingUtilities.invokeAndWait(() -> editor.openFindingAt(0));
      surface.await(() ->
          surface.editor.currentFile().equals(Path.of("site.ae"))
              && surface.editor.selectedEditor().cardOpen());
      SwingUtilities.invokeAndWait(() -> {
        var choice =
            assertInstanceOf(
                AbstractButton.class,
                named(surface.editor.selectedEditor().area(), "findingOnSameLine"));
        assertEquals("Second reference", choice.getText());
        choice.doClick();
      });
      surface.await(() ->
          surface.editor.currentFile().equals(Path.of("third.ae"))
              && surface.editor.selectedEditor().cardOpen());
      SwingUtilities.invokeAndWait(() -> {
        var choice =
            assertInstanceOf(
                AbstractButton.class,
                named(surface.editor.selectedEditor().area(), "findingOnSameLine"));
        assertEquals("First reference", choice.getText());
      });
    }
  }

  private static Diagnostic linkedFinding(String file, String label, String text) {
    var link =
        new FindingPlace(Path.of("piece.ae"), new Diagnostic.SourceRange(0, 0, 10), label, text);
    return new Diagnostic(
        file,
        0,
        5,
        9,
        1,
        "AE2005",
        null,
        null,
        "Repeated name",
        null,
        "",
        "",
        null,
        true,
        null,
        null,
        null,
        new Diagnostic.Evidence(0, "Name", List.of(link), "site test {}\n"));
  }

  @Test
  void aChangedClosedFileOpensAtAClampedPointWithoutMarkingNewText() throws Exception {
    try (var surface = new Surface(Theme.DARK, "", false)) {
      var file = Path.of("piece.ae");
      surface.await(() -> file.equals(surface.editor.currentFile()));
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(surface.editor.closeCurrent());
        surface.editor.open(Path.of("site.ae"));
      });
      surface.await(() -> Path.of("site.ae").equals(surface.editor.currentFile()));
      var place = new FindingPlace(file, new Diagnostic.SourceRange(3, 6, 11), "Also here", null);
      var first =
          new Diagnostic(
              "site.ae",
              0,
              5,
              9,
              1,
              "AE2005",
              null,
              null,
              "Repeated name",
              null,
              "",
              "",
              null,
              true,
              null,
              null,
              null,
              new Diagnostic.Evidence(0, "First name", List.of(place), "site test {}\n"));
      surface.language.diagnostics = List.of(first);
      surface.language.fire();
      surface.await(() -> surface.editor.selectedEditor().hasFindingAt(0));
      SwingUtilities.invokeAndWait(() -> surface.editor.selectedEditor().openFindingAt(0));
      surface.await(() -> surface.editor.selectedEditor().cardOpen());
      Files.writeString(root.resolve(file), "new");
      SwingUtilities.invokeAndWait(() -> {
        var button =
            assertInstanceOf(
                AbstractButton.class,
                named(surface.editor.selectedEditor().area(), "findingRelatedSource"));
        button.doClick();
      });
      surface.await(() -> file.equals(surface.editor.currentFile()));
      SwingUtilities.invokeAndWait(() -> {
        var editor = surface.editor.selectedEditor();
        assertEquals("new", editor.area().getText());
        assertEquals(3, editor.area().getCaretPosition());
        assertNull(editor.area().getSelectedText());
        assertFalse(editor.hasFindingAt(0));
      });
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aSyntaxErrorIsTitledByWhatItIsAndItsOnlyActionIsGoToSource(Theme theme) throws Exception {
    try (var surface = new Surface(theme, "", true)) {
      surface.select("sample");
      SwingUtilities.invokeAndWait(() -> {
        var preview = surface.view.view3dPane();
        preview.setMode(ViewMode.PLAN);
        preview.showPreviewProblem(
            "test-world",
            new TileStreamer.PreviewProgress("Loading the world", 0, 1, null, () -> {}, null));
        assertNull(preview.previewProgressUnavailable("scene.cancel-loading"));
      });
      surface.language.diagnostics =
          List.of(
              new Diagnostic(
                  "piece.ae", 2, 14, 15, 1, "AE1001", null, "unexpected_character", ENGINE_WORDS));
      surface.language.fire();

      surface.await(() -> "Unexpected @ in sample".equals(text(surface.problems())));
      assertEquals("Unexpected @ in sample", text(surface.preview()));
      for (Component place : List.of(surface.problems(), surface.preview())) {
        var action = assertInstanceOf(JButton.class, named(place, "designMessageAction"));
        assertEquals("Go to source", action.getText());
        assertEquals("finding.go-to-source", action.getActionCommand(), "never a setting to go to");
      }
      assertNull(
          buttonWith(surface.view, "Go to setting"), "no surface offers a setting for a typo");
      var details =
          assertInstanceOf(
              AbstractButton.class,
              named(named(surface.inspector(), "inspectorElementMessage"), "designMessageDetails"));
      SwingUtilities.invokeAndWait(details::doClick);
      var raw =
          assertInstanceOf(
              JTextComponent.class,
              named(named(surface.inspector(), "inspectorElementMessage"), "designMessageRaw"));
      assertTrue(raw.getText().startsWith("AE1001\n"), raw.getText());
      assertTrue(raw.getText().contains("Remove or replace `@`."), "the engine's words stay");
      surface.captureInspector(
          "finding-syntax-error",
          theme,
          raw,
          named(surface.problems(), "designMessageAction"),
          named(surface.preview(), "designMessageText"),
          named(surface.preview(), "designMessageAction"));

      SwingUtilities.invokeAndWait(
          () -> ((JButton) named(surface.preview(), "designMessageAction")).doClick());
      surface.await(() -> surface.editor.caretLine() == 3);
    }
  }

  @ParameterizedTest
  @CsvSource({"grade, true", "platform_deck, true", "platform_deck, false"})
  void aMissingDelimiterUsesTheEnginesExactCopy(String element, boolean retainedElement)
      throws Exception {
    var message = "Expected { after " + element;
    try (var surface = new Surface(Theme.DARK, "", retainedElement, element)) {
      if (retainedElement) surface.select(element);
      SwingUtilities.invokeAndWait(() -> surface.view.view3dPane().setMode(ViewMode.PLAN));
      surface.language.diagnostics =
          List.of(
              new Diagnostic(
                  "piece.ae", 1, 2, 3, 1, "AE1001", null, "unexpected_character", message));
      surface.language.fire();

      assertSyntaxCopy(surface.view, message, message, "piece.ae:2", 1);
    }
  }

  @Test
  void aMissingEarthworkBraceUsesTheEnginesExactMessageAcrossSurfaces() throws Exception {
    var fixture = EarthworksSite.copyAsBuiltTo(root.resolve("site"));
    var site = fixture.site();
    var model = EarthworksWorkspaceFixture.world(fixture);
    var engine = (LanguageServerSession) model.lsp();
    var preferences = fixture.preferences(root.resolve("state"));
    var view =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return WorkspaceView.of(model)
              .changeTheme(t -> {})
              .onQuit(() -> {})
              .preferences(preferences)
              .build();
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
      var grade = EarthworksWorkspaceFixture.WORLD_DESIGN;
      String original = Files.readString(site.resolve(grade));
      String withoutBrace = original.replace("earthwork grade {", "earthwork grade");
      assertFalse(original.equals(withoutBrace), "remove the opening brace from the fixture");
      SwingUtilities.invokeAndWait(() -> view.editorPanel().open(grade));
      await(
          () ->
              original.equals(view.editorPanel().currentText())
                  && engine.elements().stream().anyMatch(e -> e.name().equals("bay.grade")),
          "The Earthworks design did not load");
      SwingUtilities.invokeAndWait(() -> {
        view.reveal("bay.grade");
        view.view3dPane().setMode(ViewMode.PLAN);
        ExtensionUiFixture.currentEditor(view.editorPanel()).setText(withoutBrace);
      });
      String expected = "Expected `{` after `grade`.";
      await(
          () ->
              engine.diagnostics().stream()
                  .anyMatch(d ->
                      "AE1001".equals(d.code())
                          && "unexpected_character".equals(d.cause())
                          && d.message().startsWith(expected + "\n")),
          "The engine did not report the missing opening brace");
      assertSyntaxCopy(view, expected, expected, "bay/grade.ae:2", 1);

      int closing = original.indexOf("\n}\n\nlandform");
      assertTrue(closing > 0, "find the grade block's closing brace");
      String unclosed = original.substring(0, closing);
      SwingUtilities.invokeAndWait(
          () -> ExtensionUiFixture.currentEditor(view.editorPanel()).setText(unclosed));
      String closingMessage = "Expected `}` to close `grade`.";
      await(
          () ->
              engine.diagnostics().stream()
                  .anyMatch(
                      d -> "AE1001".equals(d.code()) && d.message().startsWith(closingMessage)),
          "The engine did not name the unclosed block");
      var diagnostic =
          engine.diagnostics().stream()
              .filter(d -> d.message().startsWith(closingMessage))
              .findFirst()
              .orElseThrow();
      assertSyntaxCopy(
          view,
          closingMessage,
          closingMessage,
          "bay/grade.ae:" + (diagnostic.line() + 1),
          diagnostic.displayRange(unclosed).line());
      int openingLine =
          (int) unclosed.lines().takeWhile(line -> !line.contains("earthwork grade {")).count();
      await(
          () -> view.editorPanel().selectedEditor().hasFindingAt(openingLine),
          "The editor did not mark the opening brace");
      SwingUtilities.invokeAndWait(
          () -> assertEditorMark(view, openingLine, "This `{` is never closed."));
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  private static void assertSyntaxCopy(
      WorkspaceView view, String headline, String listTitle, String location, int primaryLine)
      throws Exception {
    await(
        () -> headline.equals(text(inspectorMessage(view))),
        "The Inspector did not show: " + headline);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(headline, text(view.view3dPane()), "preview notice");
      var action =
          assertInstanceOf(JButton.class, named(inspectorMessage(view), "designMessageAction"));
      assertEquals("Go to source", action.getText());
      // The line beside the source is plain text, so the catalog's backticks are left out.
      assertEditorMark(view, primaryLine, FindingCopy.plain(headline));
      var problems = FindingsTestHooks.surface(view.allFindings());
      var list = problemList(problems);
      assertEquals(listTitle + ", " + location, firstProblemLabel(list), "Problems list");
      list.setSelectedIndex(0);
      assertEquals(headline, text(problems), "Problems detail");
    });
  }

  private static void assertEditorMark(WorkspaceView view, int line, String expected) {
    var editor = view.editorPanel().selectedEditor();
    assertTrue(editor.hasFindingAt(line), "editor problem on line " + (line + 1));
    var source = editor.area().getAccessibleContext();
    // The editor appends one accessible label per marked line, in source order.
    int index = source.getAccessibleChildrenCount();
    for (int at = line; at < editor.area().getLineCount(); at++) {
      if (editor.hasFindingAt(at)) index--;
    }
    var marker = assertInstanceOf(JLabel.class, source.getAccessibleChild(index));
    assertEquals(expected, marker.getText(), "editor problem line");
    assertEquals(expected, marker.getAccessibleContext().getAccessibleName());
  }

  private static JList<?> problemList(Component component) {
    if (component instanceof JList<?> list) return list;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var list = problemList(child);
        if (list != null) return list;
      }
    return null;
  }

  private static <T> String firstProblemLabel(JList<T> list) {
    assertEquals(1, list.getModel().getSize());
    return list.getCellRenderer()
        .getListCellRendererComponent(list, list.getModel().getElementAt(0), 0, false, false)
        .getAccessibleContext()
        .getAccessibleName();
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anErrorOutsideEveryElementShowsItsFindingTitle(Theme theme) throws Exception {
    try (var surface = new Surface(theme, "\n/\n", false)) {
      outsideError(surface);
      String title = "Unexpected /";
      surface.await(() -> title.equals(text(surface.problems())));
      assertTrue(
          SwingUtilities.isDescendingFrom(
              named(surface.problems(), "designMessageText"),
              named(surface.inspector(), "inspectorEmptyMessage")),
          "it sits above the empty state: "
              + chain(named(surface.problems(), "designMessageText")));
      afterwards(surface, theme, "finding-outside-element-none-selected", title);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aDuplicateNameFindingOnAnElementHeaderIsAttributedByItsRange(Theme theme) throws Exception {
    try (var surface = new Surface(theme, "", true, "grade")) {
      surface.select("grade");
      surface.language.reportedElements =
          List.of(
              new LanguageServer.Element(
                  "grade",
                  "test_piece",
                  "fixture.test",
                  "piece.ae",
                  0,
                  12,
                  new LanguageServer.Box(2, 3, 4, 6, 3, 8),
                  15,
                  20),
              new LanguageServer.Element(
                  "grade",
                  "test_piece",
                  "fixture.test",
                  "piece.ae",
                  14,
                  26,
                  new LanguageServer.Box(2, 3, 4, 6, 3, 8)));
      String title = "More than one block is named `grade`";
      surface.language.diagnostics =
          List.of(new Diagnostic("piece.ae", 0, 0, 5, 1, "AE2001", null, null, title));
      SwingUtilities.invokeAndWait(() -> surface.view.view3dPane().setMode(ViewMode.PLAN));
      surface.language.fire();

      surface.await(() -> ("grade: " + title).equals(text(surface.preview())));
      assertEquals("grade: " + title, text(surface.problems()));
      assertEquals(
          "Go to source",
          assertInstanceOf(JButton.class, named(surface.preview(), "designMessageAction"))
              .getText());
      surface.captureInspector(
          "finding-duplicate-name-header",
          theme,
          named(surface.problems(), "designMessageText"),
          named(surface.preview(), "designMessageText"));
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void anErrorOutsideTheSelectedElementShowsInItsElementAreaToo(Theme theme) throws Exception {
    try (var surface = new Surface(theme, "\n/\n", true)) {
      surface.select("sample");
      outsideError(surface);
      String title = "Unexpected /";
      surface.await(() -> title.equals(text(surface.problems())));
      assertTrue(
          SwingUtilities.isDescendingFrom(
              named(surface.problems(), "designMessageText"),
              named(surface.inspector(), "inspectorElementMessage")),
          chain(named(surface.problems(), "designMessageText")));
      afterwards(surface, theme, "finding-outside-element-selected", title);
    }
  }

  /// The repair the source card offers for a block in `site.ae` is also beside the finding in the
  /// preview and in the Inspector, with the way to the source as the quieter link.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void aBlockSiteAeCannotHoldOffersItsRepairInThePreviewAndTheInspector(Theme theme)
      throws Exception {
    try (var surface = new Surface(theme, "", false)) {
      var asked = new ArrayList<String>();
      SwingUtilities.invokeAndWait(() ->
          surface.standIns.moveBlock.set(
              (request, blocked, io, mover) -> asked.add(request.suggested())));
      surface.language.diagnostics =
          List.of(
              new Diagnostic(
                  "site.ae",
                  0,
                  0,
                  5,
                  1,
                  "AE2002",
                  "block.placement",
                  "not_accepted",
                  "`site.ae` holds only the site block, so a `cells` block cannot be here.\n"
                      + "Move this block to a design file, such as `platform.ae`.",
                  null,
                  "Move this block to a design file, such as `platform.ae`.",
                  ""));
      surface.language.checking = true;
      SwingUtilities.invokeAndWait(() -> surface.view.view3dPane().setMode(ViewMode.PLAN));
      surface.language.fire();

      String title = "site.ae holds only the site block, so a cells block cannot be here";
      surface.await(() -> title.equals(text(surface.problems())));
      assertEquals(title, text(surface.preview()));
      SwingUtilities.invokeAndWait(() -> {
        for (Component place : List.of(surface.problems(), surface.preview())) {
          var repair = assertInstanceOf(JButton.class, named(place, "designMessageAction"));
          BlockedButtons.assertInert(repair);
          assertEquals(
              "Wait for the design check to finish before moving the block.",
              repair.getToolTipText());
          repair.doClick(0);
        }
      });
      assertTrue(asked.isEmpty());
      surface.language.checking = false;
      surface.language.fire();
      surface.await(
          () -> Buttons.acts((AbstractButton) named(surface.preview(), "designMessageAction")));
      SwingUtilities.invokeAndWait(() -> {
        surface.view.doLayout();
        for (Component place : List.of(surface.problems(), surface.preview())) {
          var repair = assertInstanceOf(JButton.class, named(place, "designMessageAction"));
          assertEquals("Move block…", repair.getText());
          assertEquals("finding.move-block", repair.getActionCommand());
          var source =
              assertInstanceOf(AbstractButton.class, named(place, "designMessageSecondary"));
          assertEquals("Go to source", source.getText());
          repair.doClick();
        }
      });
      SwingUtilities.invokeAndWait(() -> surface.view.run("finding.move-block"));
      assertEquals(List.of("platform.ae", "platform.ae", "platform.ae"), asked);
      surface.captureInspector(
          "finding-site-block-repair",
          theme,
          named(surface.problems(), "designMessageAction"),
          named(surface.problems(), "designMessageSecondary"),
          named(surface.preview(), "designMessageAction"),
          named(surface.preview(), "designMessageSecondary"));
      SwingUtilities.invokeAndWait(
          () -> ((AbstractButton) named(surface.problems(), "designMessageSecondary")).doClick());
      surface.await(() -> "site.ae:1".equals(surface.view.caretPlace()));
    }
  }

  private static void outsideError(Surface surface) throws Exception {
    surface.language.diagnostics =
        List.of(
            new Diagnostic(
                "piece.ae",
                11,
                0,
                1,
                1,
                "AE1001",
                null,
                "unexpected_character",
                "`/` cannot appear here after `}`: the language expects a block header such as"
                    + " `cells floor {`.\nRemove or replace `/`."));
    SwingUtilities.invokeAndWait(() -> surface.view.view3dPane().setMode(ViewMode.PLAN));
    surface.language.fire();
  }

  private static void afterwards(Surface surface, Theme theme, String shot, String title)
      throws Exception {
    assertEquals(title, text(surface.preview()));
    assertEquals(
        "Go to source",
        assertInstanceOf(JButton.class, named(surface.problems(), "designMessageAction"))
            .getText());
    assertFalse(
        showingText(surface.preview(), "No cells"), "no unrelated empty layer text beside it");
    for (var again : List.of("blocks the preview", "No cells to show yet"))
      assertFalse(
          showingText(surface.preview(), again),
          "one state, one message: the empty state repeats nothing of the notice: " + again);
    assertNull(
        buttonWith(surface.preview(), "Open finding"), "and offers no second way to the finding");
    surface.captureInspector(
        shot,
        theme,
        named(surface.problems(), "designMessageText"),
        named(surface.preview(), "designMessageText"));
    SwingUtilities.invokeAndWait(
        () -> ((JButton) named(surface.problems(), "designMessageAction")).doClick());
    surface.await(() -> surface.editor.caretLine() == 12);
  }

  /// The empty view names drawing tools only when an extension adds them to the rail.
  @Test
  void theEmptyTopViewNamesDrawingToolsOnlyOnceTheRailHasThem() throws Exception {
    try (var surface = new Surface(Theme.DARK, "", false)) {
      SwingUtilities.invokeAndWait(() -> surface.view.view3dPane().setMode(ViewMode.PLAN));
      surface.language.fire();
      surface.await(() ->
          showingText(surface.preview(), "Add an element to a design file to see its cells."));
      assertFalse(showingText(surface.preview(), "Draw with the tools"));

      // Any registered id stands in for an extension's tool.
      var tool =
          new ExtensionCommand(
              "view.zoom-in", "Grade area", "Set a grade.", "area", "A", () -> false);
      SwingUtilities.invokeAndWait(() -> {
        surface
            .view
            .workspaceToolbar()
            .extensionGroups(
                List.of(
                    new WorkspaceToolbar.ExtensionGroup(
                        "earthworks", "Earthworks", List.of(tool))));
        // The sentence follows the rail at once, not at the next design check.
        assertTrue(showingText(surface.preview(), "Draw with the tools on the left."));
      });
      assertFalse(showingText(surface.preview(), "Add an element"));
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void aResultThatNeedsNoChangeIsAQuietSentenceNotAFinding(Theme theme) throws Exception {
    try (var surface = new Surface(theme, "", true)) {
      surface.useReadableSnapshot();
      surface.select("sample");
      // A check of the text as it is, so its word on the cells stands.
      surface.language.current = true;
      var otherFileOutcome =
          new Diagnostic(
              "other.ae",
              0,
              0,
              4,
              2,
              "AE5007",
              null,
              "nothing_written",
              "sample wrote nothing: nothing_written.",
              null,
              "",
              "",
              "sample",
              true);
      surface.language.outcomes =
          List.of(
              otherFileOutcome,
              new Diagnostic(
                  "piece.ae",
                  0,
                  0,
                  4,
                  2,
                  "AE5007",
                  null,
                  "nothing_written",
                  "sample wrote nothing: nothing_written."));
      surface.language.fire();
      surface.openInspector();
      surface.await(() ->
          named(surface.inspector(), "inspectorStateNote") instanceof JLabel note
              && visible(note)
              && "The cells are already in place"
                  .equals(note.getAccessibleContext().getAccessibleName()));
      // The scripted language service has no settings to give, so the Inspector's own "couldn't
      // load the settings" problem turns up whenever that reply fails. It sits in the settings
      // area, not where findings go, so only the finding places are checked.
      assertNull(named(surface.problems(), "designMessage"), "no finding in the Inspector");
      assertNull(named(surface.preview(), "designMessage"), "no notice in the preview");
      assertNull(FindingCount.item(surface.language.server, null), "the status bar counts nothing");
      assertTrue(
          FindingsTestHooks.live(surface.view.allFindings()).isEmpty(),
          "the findings list stays empty");
      surface.captureInspector(
          "finding-quiet-outcome", theme, named(surface.inspector(), "inspectorStateNote"));

      surface.language.outcomes = List.of(otherFileOutcome);
      surface.language.fire();
      surface.await(() -> !((JLabel) named(surface.inspector(), "inspectorStateNote")).isVisible());
      assertEquals("sample", edt(surface.view::selectedElementForTest));
    }
  }

  /// The engine says cells are in place from the site's world snapshot. After a Roll back that
  /// snapshot is older than the world, so the Inspector says so and offers the fetch, as the Plan
  /// pane does, and never that the cells are in place.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void cellsInPlaceInASnapshotOlderThanARollBackAreNotSaidToBeInPlace(Theme theme)
      throws Exception {
    try (var surface = new Surface(theme, "", true)) {
      var rollback =
          new SiteArtifacts.Receipt(
              "r-000000000002",
              "p-93eac92c8fbfeb59",
              "rollback",
              "done",
              "sandbox",
              Instant.parse("2026-12-11T05:46:00Z"),
              2_579_397L);
      var world =
          new AtomicReference<>(new PlanHistory.World(PlanHistory.World.Kind.CHANGED, rollback));
      edt(() -> {
        surface
            .view
            .designMessages()
            .onSnapshotWorld(world::get, () -> true, () -> surface.view.run("server.fetch-world"));
        surface.view.designMessages().refresh();
        return null;
      });
      surface.select("sample");
      // A check of the text as it is, so its word on the cells stands.
      surface.language.current = true;
      surface.language.outcomes =
          List.of(
              new Diagnostic(
                  "piece.ae",
                  0,
                  0,
                  4,
                  2,
                  "AE5007",
                  null,
                  "nothing_written",
                  "sample wrote nothing: nothing_written."));
      surface.language.fire();

      surface.await(() ->
          named(surface.problems(), "designMessageText") instanceof Component text
              && text.getAccessibleContext()
                  .getAccessibleName()
                  .equals(
                      "The world snapshot is older than Roll back r-2, so Studio can’t tell"
                          + " whether these cells are in place now."));
      edt(() -> {
        assertFalse(
            ((JLabel) named(surface.inspector(), "inspectorStateNote")).isVisible(),
            "the Inspector never says the cells are in place");
        var fetch = (JButton) named(surface.problems(), "designMessageAction");
        assertEquals("Fetch world…", fetch.getText());
        assertEquals("server.fetch-world", fetch.getActionCommand());
        assertTrue(fetch.isFocusable(), "the fetch is reached by keyboard");
        assertNull(named(surface.preview(), "designMessage"), "the 3D view draws the snapshot");
        return null;
      });
      surface.captureInspector(
          "inspector-snapshot-older-than-rollback",
          theme,
          named(surface.problems(), "designMessageText"),
          named(surface.problems(), "designMessageAction"));

      // Once the site uses a snapshot fetched after the Roll back, the engine's word stands.
      world.set(new PlanHistory.World(PlanHistory.World.Kind.CURRENT, null));
      edt(() -> {
        surface
            .view
            .designMessages()
            .onSnapshotWorld(world::get, () -> true, () -> surface.view.run("server.fetch-world"));
        surface.view.designMessages().refresh();
        return null;
      });
      surface.await(() ->
          named(surface.inspector(), "inspectorStateNote") instanceof JLabel note
              && note.isVisible()
              && "The cells are already in place"
                  .equals(note.getAccessibleContext().getAccessibleName()));
      assertNull(named(surface.problems(), "designMessage"));
    }
  }

  /// Only an explicit engine outcome confirms cells are in place. Adopted cells and site-wide
  /// refusals can both omit that outcome.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void theEngineSilenceAboutCellsMakesNoClaimAboutTheWorld(Theme theme) throws Exception {
    try (var surface = new Surface(theme, "", true)) {
      edt(() -> {
        surface
            .view
            .designMessages()
            .onSnapshotWorld(
                () -> new PlanHistory.World(PlanHistory.World.Kind.CURRENT, null),
                () -> true,
                () -> surface.view.run("server.fetch-world"));
        surface.view.designMessages().refresh();
        return null;
      });
      surface.language.current = true;
      surface.select("sample");
      var inPlace =
          List.of(
              new Diagnostic(
                  "piece.ae",
                  0,
                  0,
                  4,
                  2,
                  "AE5007",
                  null,
                  "nothing_written",
                  "sample wrote nothing: nothing_written."));
      surface.language.outcomes = inPlace;
      surface.language.fire();
      surface.await(() -> "The cells are already in place".equals(stateNote(surface)));

      // An element that adopts its cells gets no word that they are in place.
      surface.language.outcomes = List.of();
      surface.language.fire();
      surface.await(() ->
          "sample".equals(InspectorTestHooks.shownElement(surface.view.elementInspector()))
              && stateNote(surface) == null);
      var name = assertInstanceOf(JLabel.class, named(surface.inspector(), "inspectorElementName"));
      assertEquals("sample", name.getText());
      surface.captureInspector("inspector-adopting-element", theme, name);

      surface.language.outcomes = inPlace;
      surface.language.fire();
      surface.await(() -> "The cells are already in place".equals(stateNote(surface)));

      // A plan refused for the whole site publishes only that refusal.
      surface.language.outcomes = List.of();
      surface.language.diagnostics =
          List.of(
              new Diagnostic(
                  "site.ae",
                  0,
                  0,
                  0,
                  1,
                  "AE5003",
                  "index.invalid",
                  "inconsistent",
                  "The ownership index is invalid: index/cells (inconsistent).",
                  null,
                  null,
                  null,
                  null,
                  false,
                  null));
      surface.language.fire();
      surface.await(() -> stateNote(surface) == null);

      surface.language.diagnostics = List.of();
      surface.language.outcomes = inPlace;
      surface.language.fire();
      surface.await(() -> "The cells are already in place".equals(stateNote(surface)));

      // A check of earlier text or snapshot cannot confirm the cells are still in place.
      surface.language.current = false;
      surface.language.fire();
      surface.await(() -> stateNote(surface) == null);
    }
  }

  /// What the Inspector's line under the element says, or null when it shows none.
  private static String stateNote(Surface surface) {
    return named(surface.inspector(), "inspectorStateNote") instanceof JLabel note
            && note.isVisible()
        ? note.getAccessibleContext().getAccessibleName()
        : null;
  }

  /// The Inspector withholds the in-place outcome while snapshot freshness is unread or unknown.
  @Test
  void cellsInPlaceInASnapshotWhoseTickCantBeReadAreNotSaidToBeInPlace() throws Exception {
    try (var surface = new Surface(Theme.DARK, "", true)) {
      var world = new AtomicReference<PlanHistory.World>(PlanHistory.World.UNKNOWN);
      edt(() -> {
        surface
            .view
            .designMessages()
            .onSnapshotWorld(world::get, () -> true, () -> surface.view.run("server.fetch-world"));
        surface.view.designMessages().refresh();
        return null;
      });
      surface.select("sample");
      // A check of the text as it is, so its word on the cells stands.
      surface.language.current = true;
      surface.language.outcomes =
          List.of(
              new Diagnostic(
                  "piece.ae",
                  0,
                  0,
                  4,
                  2,
                  "AE5007",
                  null,
                  "nothing_written",
                  "sample wrote nothing: nothing_written."));
      surface.language.fire();
      surface.await(() ->
          named(surface.problems(), "designMessageText") instanceof Component text
              && PlanHistory.World.UNREAD_SNAPSHOT.equals(
                  text.getAccessibleContext().getAccessibleName()));
      edt(() -> {
        assertFalse(
            ((JLabel) named(surface.inspector(), "inspectorStateNote")).isVisible(),
            "the Inspector never says the cells are in place");
        assertEquals(
            "Fetch world…", ((JButton) named(surface.problems(), "designMessageAction")).getText());
        return null;
      });

      // While the snapshot's tick is still being read, nothing is said of the cells.
      world.set(null);
      edt(() -> {
        surface
            .view
            .designMessages()
            .onSnapshotWorld(world::get, () -> true, () -> surface.view.run("server.fetch-world"));
        surface.view.designMessages().refresh();
        return null;
      });
      surface.await(() -> named(surface.problems(), "designMessage") == null);
      edt(() -> {
        assertFalse(
            ((JLabel) named(surface.inspector(), "inspectorStateNote")).isVisible(),
            "the Inspector never says the cells are in place");
        return null;
      });
    }
  }

  /// A selected tile still supplies freshness evidence even when snapshot choosers leave it out.
  @Test
  void theTileTheSiteUsesIsReadToTellWhetherItsCellsAreInPlace() throws Exception {
    var tile = "7b".repeat(32);
    Files.createDirectories(root.resolve(".ae/manifests"));
    Files.createDirectories(root.resolve(".ae/snapshots"));
    Files.writeString(
        root.resolve(".ae/manifests/" + "7c".repeat(32) + ".json"),
        "{\"dimension\":\"minecraft:overworld\",\"height\":384,\"min_y\":-64,\"tick\":100,"
            + "\"tiles\":[{\"digest\":\"sha256:"
            + tile
            + "\"}]}");
    Files.writeString(
        root.resolve(".ae/snapshots/" + tile + ".json"),
        "{\"blocks\":[],\"dimension\":\"minecraft:overworld\",\"height\":384,\"min_y\":-64,"
            + "\"tick\":100}");
    try (var surface = new Surface(Theme.DARK, "", true)) {
      // The watcher's late word on the files written above would read the snapshots again by
      // itself.
      edt(() -> {
        surface.view.stopWatchingSiteForTest();
        return null;
      });
      surface.select("sample");
      // A check of the text as it is, so its word on the cells stands.
      surface.language.current = true;
      surface.language.outcomes =
          List.of(
              new Diagnostic(
                  "piece.ae",
                  0,
                  0,
                  4,
                  2,
                  "AE5007",
                  null,
                  "nothing_written",
                  "sample wrote nothing: nothing_written."));
      surface.language.fire();
      // No snapshot is chosen yet, and the Inspector says so rather than that it can't read when
      // one was fetched.
      surface.await(() ->
          named(surface.problems(), "designMessageText") instanceof Component text
              && PlanHistory.World.NO_SNAPSHOT_CHOSEN.equals(
                  text.getAccessibleContext().getAccessibleName()));

      surface.language.context =
          new LanguageContext(1, new LanguageContext.Input(tile, "stored"), null);
      surface.language.fire();
      surface.await(() ->
          named(surface.inspector(), "inspectorStateNote") instanceof JLabel note
              && note.isVisible()
              && "The cells are already in place"
                  .equals(note.getAccessibleContext().getAccessibleName()));
      assertNull(edt(() -> named(surface.problems(), "designMessage")));
    }
  }

  @Test
  void aStrayCharacterNamesItselfAndOtherSyntaxErrorsUseTheEnginesFirstSentence() {
    assertEquals("Unexpected @", FindingCopy.title(finding("unexpected_character", ENGINE_WORDS)));
    assertEquals(
        "Unexpected character U+00A0",
        FindingCopy.title(
            finding(
                "unexpected_character",
                "the character U+00A0 cannot appear here after `4`: the language expects a"
                    + " value.\nDelete the invisible character the character U+00A0; it often"
                    + " arrives by copying text.")));
    assertEquals(
        "grade.ae ends before block grade is closed: the { on line 1 has no matching }",
        FindingCopy.title(
            finding(
                "unexpected_end",
                "`grade.ae` ends before block grade is closed: the `{` on line 1 has no matching"
                    + " `}`.\nAdd the missing `}`.")));
    assertEquals(
        "The block platform_deck never closes",
        FindingCopy.title(
            finding("unexpected_end", "The block `platform_deck` never closes.\nAdd `}`.")));
    assertEquals(
        "Unexpected character",
        FindingCopy.title(
            finding(
                "unexpected_character",
                "The file cannot be read as the .ae language: unexpected_character.")));
  }

  private static Findings.Finding finding(String cause, String message) {
    return Findings.fromDiagnostic(
        new Diagnostic("grade.ae", 0, 0, 1, 1, "AE1001", null, cause, message));
  }

  private static String chain(Component component) {
    var names = new StringBuilder();
    for (var at = component; at != null; at = at.getParent())
      names.append(at.getClass().getSimpleName()).append('[').append(at.getName()).append("] < ");
    return names.toString();
  }

  private static String text(Component place) {
    return named(place, "designMessageText") instanceof JTextComponent prose
        ? prose.getText()
        : null;
  }

  private static Component inspectorMessage(WorkspaceView view) {
    var empty = named(view.elementInspector(), "inspectorEmptyMessage");
    return empty != null && empty.isVisible()
        ? empty
        : named(view.elementInspector(), "inspectorElementMessage");
  }

  private static void await(BooleanSupplier condition, String failure) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (!edt(condition::getAsBoolean)) {
      if (System.nanoTime() >= deadline) fail(failure);
      Thread.sleep(20);
    }
  }

  private static AbstractButton buttonWith(Component root, String label) {
    if (root instanceof AbstractButton button && root.isShowing() && label.equals(button.getText()))
      return button;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = buttonWith(child, label);
        if (found != null) return found;
      }
    return null;
  }

  private static boolean visible(Component component) {
    for (var at = component; at != null; at = at.getParent()) if (!at.isVisible()) return false;
    return true;
  }

  private static boolean showingText(Component root, String prefix) {
    if (!root.isVisible()) return false;
    if (((root instanceof JLabel label
            && label.getText() != null
            && label.getText().contains(prefix))
        || (root instanceof JTextComponent field
            && field.getText() != null
            && field.getText().contains(prefix)))) return true;
    if (root instanceof Container container)
      for (var child : container.getComponents()) if (showingText(child, prefix)) return true;
    return false;
  }

  /// A workspace whose engine is scripted: one element in lines 0 to 9 of `piece.ae`.
  private static final String SITE_SNAPSHOT = "5a".repeat(32);

  private final class Surface implements AutoCloseable {
    final Language language;
    final StandIns standIns = new StandIns();
    WorkspaceView view;
    EditorPanel editor;

    Surface(Theme theme, String trailer, boolean elements) throws Exception {
      this(theme, trailer, elements, "sample");
    }

    Surface(Theme theme, String trailer, boolean elements, String element) throws Exception {
      this(theme, trailer, elements, element, List.of(Path.of("site.ae"), Path.of("piece.ae")));
    }

    Surface(Theme theme, String trailer, boolean elements, String element, List<Path> files)
        throws Exception {
      language = new Language(element);
      language.elements = elements;
      root = root.toRealPath();
      Files.writeString(
          root.resolve("piece.ae"),
          Files.readString(ROOT.resolve("fixtures/test-extension/site/piece.ae"))
                  .replace("test_piece sample", "test_piece " + element)
              + trailer);
      Files.writeString(root.resolve("site.ae"), "site test {}\n");
      var site = DemoSiteFixture.localWithFakeLanguage(root, language.server, files);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var mutations = new MutationRuns();
        view =
            WorkspaceView.of(site)
                .mutationRuns(mutations)
                .prompts(standIns.prompts())
                .deliveries(standIns.deliveries())
                .build();
        view.setSize(WINDOW);
        editor = view.editorPanel();
      });
      WorkspaceTestSupport.awaitLoaded(view);
      SwingUtilities.invokeAndWait(() -> editor.open(Path.of("piece.ae")));
      await(() -> editor.currentText() != null && !editor.currentText().isEmpty());
    }

    Component inspector() {
      return view.elementInspector();
    }

    /// Where the Inspector keeps what is wrong with the design: under the strip of the selected
    /// element, or above the empty state. Its own load problems sit elsewhere.
    Component problems() {
      return inspectorMessage(view);
    }

    Component preview() {
      return view.view3dPane();
    }

    void openInspector() throws Exception {
      // Reveal selects the source. Opening the Inspector is a separate workspace action.
      SwingUtilities.invokeAndWait(() -> {
        if (!visible(inspector()) || !SwingUtilities.isDescendingFrom(inspector(), view)) {
          view.run("view.inspector");
        }
      });
    }

    void captureInspector(String name, Theme theme, Component... evidence) throws Exception {
      openInspector();
      ReviewScreenshotTest.shoot(
          name,
          theme,
          view,
          WINDOW,
          () -> {
            assertInFrame(inspector());
            for (var component : evidence) assertInFrame(component);
          });
    }

    private void assertInFrame(Component component) {
      var witness = assertInstanceOf(JComponent.class, component);
      assertTrue(
          SwingUtilities.isDescendingFrom(witness, view)
              && visible(witness)
              && !witness.getVisibleRect().isEmpty(),
          () -> "Screenshot must show " + chain(witness));
    }

    /// Has the site use a world snapshot whose tick Studio reads, with no run after it, so the
    /// engine's word that cells are in place stands.
    void useReadableSnapshot() throws Exception {
      Files.createDirectories(root.resolve(".ae/manifests"));
      Files.writeString(
          root.resolve(".ae/manifests/" + SITE_SNAPSHOT + ".json"),
          "{\"dimension\":\"minecraft:overworld\",\"height\":384,\"min_y\":-64,\"tick\":100,"
              + "\"tiles\":[]}");
      language.context =
          new LanguageContext(1, new LanguageContext.Input(SITE_SNAPSHOT, "stored"), null);
      language.fire();
    }

    void select(String element) throws Exception {
      SwingUtilities.invokeAndWait(() -> view.reveal(element));
      await(() -> element.equals(InspectorTestHooks.shownElement(view.elementInspector())));
    }

    void await(BooleanSupplier condition) throws Exception {
      for (int attempts = 0; attempts < 500; attempts++) {
        if (edt(condition::getAsBoolean)) return;
        Thread.sleep(20);
      }
      fail("The condition was not met in time");
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(view::dispose);
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(failure);
      } catch (InvocationTargetException failure) {
        throw new IllegalStateException(failure.getCause());
      }
    }
  }

  /// A language service that reports what a test sets and says so to whoever listens.
  private static final class Language {
    volatile List<Diagnostic> diagnostics = List.of();
    volatile List<Diagnostic> outcomes = List.of();
    volatile boolean elements = true;
    volatile boolean checking;
    // Whether the last check is of the files as they are.
    volatile boolean current;
    volatile LanguageContext context;
    volatile List<LanguageServer.Element> reportedElements;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    final LanguageServer server;

    Language(String name) {
      reportedElements =
          List.of(
              new LanguageServer.Element(
                  name,
                  "test_piece",
                  "fixture.test",
                  "piece.ae",
                  0,
                  9,
                  new LanguageServer.Box(2, 3, 4, 6, 3, 8)));
      var unavailable = new UnavailableLanguageServer();
      server =
          (LanguageServer)
              Proxy.newProxyInstance(
                  LanguageServer.class.getClassLoader(),
                  new Class<?>[] {LanguageServer.class},
                  (proxy, method, args) ->
                      switch (method.getName()) {
                        case "state" -> LanguageServer.State.READY;
                        case "elements", "shownElements" ->
                            elements ? reportedElements : List.<LanguageServer.Element>of();
                        case "fileVersions" -> Map.of("piece.ae", 1);
                        case "checkingDesign" -> checking;
                        case "designCurrent" -> current;
                        case "diagnostics" -> diagnostics;
                        case "outcomes" -> outcomes;
                        case "context", "chosenContext" -> Optional.ofNullable(context);
                        case "onChange" -> {
                          var listener = (Runnable) args[0];
                          listeners.add(listener);
                          yield (Runnable) () -> listeners.remove(listener);
                        }
                        default -> method.invoke(unavailable, args);
                      });
    }

    void fire() {
      for (var listener : listeners) listener.run();
    }
  }
}
