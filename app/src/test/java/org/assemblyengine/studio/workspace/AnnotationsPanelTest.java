package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.EarthworksSite;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.demo.DemoSiteFixture;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.proposal.Annotations;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.ListRows;
import org.assemblyengine.studio.ui.PaneContent;
import org.assemblyengine.studio.view3d.Camera;
import org.assemblyengine.studio.workspace.annotations.AnnotationsPanel;
import org.assemblyengine.studio.workspace.annotations.AnnotationsTestHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AnnotationsPanelTest {
  @TempDir Path root;
  private final StandIns standIns = new StandIns();
  private WorkspaceView view;
  private AnnotationsPanel panel;

  private void open() throws Exception {
    open(Theme.DARK);
  }

  private void open(Theme theme) throws Exception {
    Files.writeString(root.resolve("site.ae"), "site = {}\n");
    open(DemoSite.openLocal(root), theme);
  }

  private void open(DemoSite site, Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var mutations = new MutationRuns();
      view =
          WorkspaceView.of(site)
              .mutationRuns(mutations)
              .prompts(standIns.prompts())
              .deliveries(standIns.deliveries())
              .build();
      panel = find(view, AnnotationsPanel.class);
      assertNotNull(panel);
    });
    WorkspaceTestSupport.awaitLoaded(view);
  }

  @AfterEach
  void close() throws Exception {
    if (view != null) SwingUtilities.invokeAndWait(view::dispose);
  }

  @Test
  void addressedBoxesDefaultToTheirTopCentre() {
    var area = shape("areas", 0, "box", 4, -64, 2, 11, -56, 13);
    var padBox = shape("pads", 0, "box", -9, -64, -7, -2, -56, 2);
    var pad =
        new ElementShapes.Shape(
            padBox.id(), padBox.name(), padBox.role(), padBox.value(), false, true, -60, true);
    var box = shape("bounds", -1, null, 100, 2, 200, 104, 9, 206);
    assertEquals(
        new Annotation.Position(7, -56, 7), AnnotationsTestHooks.shapePosition(area).orElseThrow());
    assertEquals(
        new Annotation.Position(-6, -60, -3),
        AnnotationsTestHooks.shapePosition(pad).orElseThrow());
    assertEquals(
        new Annotation.Position(102, 9, 203),
        AnnotationsTestHooks.shapePosition(box).orElseThrow());
  }

  @Test
  void relinkComparesElementAndFileAndKeepsAnExistingMemberAddress() {
    var part = new Annotation.MemberAddress(new ShapeId("areas", 0, "box"), "Area 1");
    var note =
        new Annotation(
            "a1",
            Optional.empty(),
            Optional.empty(),
            Optional.of(new Annotation.Position(1, 2, 3)),
            Optional.empty(),
            Annotation.Status.OPEN,
            Optional.of("awning"),
            Optional.of("first/piers.ae"),
            Optional.empty(),
            Optional.of(part),
            "Check");
    assertTrue(
        AnnotationsTestHooks.sameTarget(
            note,
            new Annotations.Target("awning", Optional.of("first/piers.ae"), Optional.empty())));
    assertFalse(
        AnnotationsTestHooks.sameTarget(
            note,
            new Annotations.Target("awning", Optional.of("second/piers.ae"), Optional.of(part))));
    assertFalse(
        AnnotationsTestHooks.sameTarget(
            note,
            new Annotations.Target("shelter", Optional.of("first/piers.ae"), Optional.of(part))));
  }

  @Test
  void relinkUsesTheSelectedFileAndPreservesTheNoteAndPoint() throws Exception {
    open();
    SwingUtilities.invokeAndWait(() -> AnnotationsTestHooks.settledDesign(panel, Optional::empty));
    Files.createDirectories(Annotations.file(root).getParent());
    Files.writeString(
        Annotations.file(root),
        """
        {"version":1,"annotations":[
          {"id":"a1","at":[15,88,100],"element":"awning","file":"old/piers.ae",
           "address":{"member":"areas","row":0,"field":"box","label":"Area 1"},
           "note":"Check the edge","status":"open"}
        ]}
        """);
    AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      AnnotationsTestHooks.select(panel, "a1");
      AnnotationsTestHooks.selection(
          panel,
          () ->
              Optional.of(
                  new Annotations.Target("awning", Optional.of("old/piers.ae"), Optional.empty())));
      assertNotNull(panel.unavailableReason("annotations.relink"));
      AnnotationsTestHooks.selection(
          panel,
          () ->
              Optional.of(
                  new Annotations.Target("awning", Optional.of("new/piers.ae"), Optional.empty())));
      assertNull(panel.unavailableReason("annotations.relink"));
      panel.run("annotations.relink");
    });
    awaitAnnotation(() ->
        edtUnchecked(() ->
            !panel.saving()
                && panel.notes().getFirst().file().equals(Optional.of("new/piers.ae"))));
    var saved = Annotations.read(root).getFirst();
    assertEquals(Optional.of(new Annotation.Position(15, 88, 100)), saved.at());
    assertEquals("Check the edge", saved.note());
    assertEquals(Optional.empty(), saved.memberAddress());
  }

  @Test
  void observedRemovalStaysLostWhenTheNameReturnsUntilExplicitRelink() throws Exception {
    open();
    var present = new AtomicBoolean(true);
    var target = new Annotations.Target("awning", Optional.of("a.ae"), Optional.empty());
    SwingUtilities.invokeAndWait(() -> {
      var awning = new LanguageServer.Element("awning", "cells", "core", "a.ae", 0, 0, null);
      AnnotationsTestHooks.settledDesign(
          panel, () -> Optional.of(present.get() ? List.of(awning) : List.of()));
      AnnotationsTestHooks.selection(panel, () -> Optional.of(target));
    });
    var note =
        edt(() ->
                AnnotationsTestHooks.addAt(
                    panel, new Annotation.Position(15, 88, 100), "Check the edge"))
            .get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> {
      AnnotationsTestHooks.select(panel, note.id());
      present.set(false);
      panel.elementsChanged();
      assertTrue(AnnotationsTestHooks.lost(panel, panel.selectedNote()));
    });
    awaitAnnotation(() -> edtUnchecked(() -> panel.notes().getFirst().lostAssociation()));
    assertTrue(Annotations.read(root).getFirst().lostAssociation());
    SwingUtilities.invokeAndWait(() -> {
      present.set(true);
      panel.elementsChanged();
      assertTrue(AnnotationsTestHooks.lost(panel, panel.selectedNote()));
    });
    awaitAnnotation(
        () -> edtUnchecked(() -> panel.unavailableReason("annotations.relink") == null));
    SwingUtilities.invokeAndWait(() -> panel.run("annotations.relink"));
    awaitAnnotation(() ->
        edtUnchecked(
            () -> !panel.saving() && !AnnotationsTestHooks.lost(panel, panel.notes().getFirst())));
    assertFalse(Annotations.read(root).getFirst().lostAssociation());
  }

  @Test
  void replacementInOneCheckStaysLostThroughRenameAndReopenUntilRelink() throws Exception {
    Files.writeString(root.resolve("site.ae"), "site example {}\n");
    Files.writeString(root.resolve("a.ae"), "cells awning {}\n");
    Files.writeString(root.resolve("b.ae"), "# Spare design file\n");
    var design = new AnnotationDesign();
    open(design.site(), Theme.DARK);
    var point = new Annotation.Position(15, 88, 100);
    var note =
        edt(
                () -> {
                  view.selectElementForTest("awning");
                  return AnnotationsTestHooks.addAt(panel, point, "Check the edge");
                })
            .get(5, TimeUnit.SECONDS);
    assertEquals(Optional.of("a.ae"), note.file());
    assertFalse(edt(() -> AnnotationsTestHooks.lost(panel, note)));

    Files.writeString(root.resolve("a.ae"), "# The original declaration was removed\n");
    Files.writeString(root.resolve("b.ae"), "road awning {}\n");
    SwingUtilities.invokeAndWait(() -> {
      // The first settled reply after both edits already contains an awning.
      design.settle(
          new LanguageServer.Element("awning", "road", "example.road", "b.ae", 0, 0, null));
      assertTrue(AnnotationsTestHooks.lost(panel, note));
    });
    var lost = AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS).getFirst();
    assertTrue(lost.lostAssociation());

    renameReplacement();
    assertEquals("road shelter {}\n", Files.readString(root.resolve("b.ae")));
    assertEquals(lost, Annotations.read(root).getFirst());
    SwingUtilities.invokeAndWait(view::dispose);
    design.settle(
        new LanguageServer.Element("shelter", "road", "example.road", "b.ae", 0, 0, null));

    open(design.site(), Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      AnnotationsTestHooks.select(panel, note.id());
      assertEquals(lost, panel.selectedNote());
      assertTrue(AnnotationsTestHooks.lost(panel, panel.selectedNote()));
      view.selectElementForTest("shelter");
      assertNull(view.unavailableReason("annotations.relink"));
      view.run("annotations.relink");
    });
    awaitAnnotation(() -> edtUnchecked(() -> !panel.saving()));
    var linked = Annotations.read(root).getFirst();
    assertEquals(note.id(), linked.id());
    assertEquals(note.note(), linked.note());
    assertEquals(note.at(), linked.at());
    assertEquals(Optional.of("shelter"), linked.element());
    assertEquals(Optional.of("b.ae"), linked.file());
    assertFalse(linked.lostAssociation());
    assertFalse(edt(() -> AnnotationsTestHooks.lost(panel, linked)));
  }

  /// Opens the site with `awning`, a `cells` element in a.ae, and a note on it.
  private Annotation noteOnAwning(AnnotationDesign design) throws Exception {
    Files.writeString(root.resolve("site.ae"), "site example {}\n");
    Files.writeString(root.resolve("a.ae"), "cells awning {}\n");
    Files.writeString(root.resolve("b.ae"), "# Spare design file\n");
    open(design.site(), Theme.DARK);
    var note =
        edt(
                () -> {
                  view.selectElementForTest("awning");
                  return AnnotationsTestHooks.addAt(
                      panel, new Annotation.Position(15, 88, 100), "Check the edge");
                })
            .get(5, TimeUnit.SECONDS);
    assertEquals(Optional.of("awning"), note.element());
    assertEquals("Linked", edt(() -> AnnotationsTestHooks.link(panel, note)));
    assertEquals("awning · a.ae", edt(() -> AnnotationsTestHooks.linkText(panel, note)));
    return note;
  }

  private Annotations.Link recordedLink(Annotation note) {
    try {
      return Annotations.readNotes(root).link(note.id());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void assertKept(Annotation original, Annotation latest) {
    assertEquals(original.id(), latest.id());
    assertEquals(original.note(), latest.note());
    assertEquals(original.at(), latest.at());
    assertEquals(original.status(), latest.status());
  }

  @Test
  void aRenamedElementCarriesItsNoteWithTextAndCoordinates() throws Exception {
    var design = new AnnotationDesign();
    var note = noteOnAwning(design);
    Files.writeString(root.resolve("a.ae"), "cells awning {}\n");
    renameReplacement();
    design.settle(new LanguageServer.Element("shelter", "cells", "core", "a.ae", 0, 0, null));
    var renamed = AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS).getFirst();
    assertKept(note, renamed);
    assertEquals(Optional.of("shelter"), renamed.element());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Linked", AnnotationsTestHooks.link(panel, renamed));
      assertEquals("shelter · a.ae", AnnotationsTestHooks.linkText(panel, renamed));
    });
  }

  /// A rename saves the design before it moves the notes, so the engine can report the new name
  /// while the notes still have the old one.
  @Test
  void aCheckInTheMiddleOfARenameDoesNotLoseTheNote() throws Exception {
    var design = new AnnotationDesign();
    var note = noteOnAwning(design);
    var shelter = new LanguageServer.Element("shelter", "cells", "core", "a.ae", 0, 0, null);
    design.duringRename =
        () -> {
          edt(() -> {
            AnnotationsTestHooks.settledDesign(panel, () -> Optional.of(List.of(shelter)));
            assertEquals("Unsettled", AnnotationsTestHooks.link(panel, note));
            return null;
          });
          // The panel saves what it saw in the order it saw it, so this waits for that.
          AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS);
          return null;
        };
    renameReplacement();
    var renamed = AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS).getFirst();
    assertKept(note, renamed);
    assertEquals(Optional.of("shelter"), renamed.element());
    assertFalse(renamed.lostAssociation());
    assertEquals("Linked", edt(() -> AnnotationsTestHooks.link(panel, renamed)));
  }

  /// The engine can also still report the old name when the notes have moved to the new one.
  @Test
  void aLateCheckAfterARenameDoesNotLoseTheNoteAndALaterRemovalDoes() throws Exception {
    var design = new AnnotationDesign();
    var note = noteOnAwning(design);
    var settled = new AtomicReference<List<LanguageServer.Element>>();
    settled.set(List.of(new LanguageServer.Element("awning", "cells", "core", "a.ae", 0, 0, null)));
    edt(() -> {
      AnnotationsTestHooks.settledDesign(panel, () -> Optional.of(settled.get()));
      return null;
    });
    renameReplacement();
    var renamed = AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS).getFirst();
    assertEquals(Optional.of("shelter"), renamed.element());
    assertEquals("Unsettled", edt(() -> AnnotationsTestHooks.link(panel, renamed)));
    assertFalse(
        AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS).getFirst().lostAssociation());

    settled.set(
        List.of(new LanguageServer.Element("shelter", "cells", "core", "a.ae", 0, 0, null)));
    awaitAnnotation(() ->
        edtUnchecked(() -> {
          panel.elementsChanged();
          return "Linked".equals(AnnotationsTestHooks.link(panel, renamed));
        }));
    // Once the design has the new name the rename is over, whatever takes the old name later.
    settled.set(List.of(new LanguageServer.Element("awning", "cells", "core", "a.ae", 0, 0, null)));
    awaitAnnotation(() ->
        edtUnchecked(() -> {
          panel.elementsChanged();
          return AnnotationsTestHooks.lost(panel, renamed);
        }));
    assertKept(note, renamed);
  }

  @Test
  void aDeletedElementLeavesTheNoteItsTextAndCoordinates() throws Exception {
    var design = new AnnotationDesign();
    var note = noteOnAwning(design);
    Files.writeString(root.resolve("a.ae"), "cells gutter {}\n");
    SwingUtilities.invokeAndWait(() -> {
      design.settle(new LanguageServer.Element("gutter", "cells", "core", "a.ae", 0, 0, null));
      assertEquals("Missing", AnnotationsTestHooks.link(panel, note));
      assertEquals(
          "Was on awning · a.ae. Link it to an element again.",
          AnnotationsTestHooks.linkText(panel, note));
    });
    awaitAnnotation(() -> edtUnchecked(() -> panel.notes().getFirst().lostAssociation()));
    var lost = Annotations.read(root).getFirst();
    assertKept(note, lost);
    assertEquals(Optional.of("awning"), lost.element());
  }

  /// The engine names declarations but gives them no identity that lasts from one check to the
  /// next. Its kind is the strongest evidence Studio has that a same-named element is another one.
  @Test
  void anElementDeletedAndRecreatedAsAnotherKindInOneUpdateLeavesTheLinkUncertain()
      throws Exception {
    var design = new AnnotationDesign();
    var note = noteOnAwning(design);
    Files.writeString(root.resolve("a.ae"), "road awning {}\n");
    SwingUtilities.invokeAndWait(() -> {
      // One settled reply: the cells awning is gone and a road of the same name is in its place.
      design.settle(
          new LanguageServer.Element("awning", "road", "example.road", "a.ae", 0, 0, null));
      assertEquals("Uncertain", AnnotationsTestHooks.link(panel, note));
      assertEquals(
          "On awning · a.ae? It is a road now, and the note was made on a cells element. Select the"
              + " element the note belongs to and link it.",
          AnnotationsTestHooks.linkText(panel, note));
      AnnotationsTestHooks.select(panel, note.id());
      view.selectElementForTest("awning");
    });
    // The doubt is saved, so reopening the site cannot attach the note silently.
    awaitAnnotation(() -> recordedLink(note).uncertain());
    assertKept(note, Annotations.read(root).getFirst());
    awaitAnnotation(() -> edtUnchecked(() -> view.unavailableReason("annotations.relink") == null));

    SwingUtilities.invokeAndWait(() -> view.run("annotations.relink"));
    awaitAnnotation(() -> edtUnchecked(() -> !panel.saving()));
    var linked = AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS).getFirst();
    assertKept(note, linked);
    assertFalse(recordedLink(note).uncertain());
    assertEquals(Optional.of("road"), recordedLink(note).kind());
    assertEquals("Linked", edt(() -> AnnotationsTestHooks.link(panel, linked)));
  }

  /// What cannot be detected: an element deleted and recreated with the same name, kind and file in
  /// one settled update leaves no trace in what the engine reports, so the note stays on it.
  @Test
  void aSameKindReplacementInOneUpdateCannotBeTold() throws Exception {
    var design = new AnnotationDesign();
    var note = noteOnAwning(design);
    Files.writeString(root.resolve("a.ae"), "cells awning { }\n");
    SwingUtilities.invokeAndWait(() -> {
      design.settle(new LanguageServer.Element("awning", "cells", "core", "a.ae", 0, 0, null));
      assertEquals("Linked", AnnotationsTestHooks.link(panel, note));
    });
  }

  /// Renames `awning` to `shelter` through the prompt. The site watcher reports the test's own
  /// writes whenever it gets to them, and the editor refuses a rename for as long as it takes to
  /// read them.
  private void renameReplacement() throws Exception {
    var prompt = new AtomicReference<DialogScaffold>();
    awaitAnnotation(() ->
        edtUnchecked(() -> {
          view.selectElementForTest("awning");
          // Asked and acted on in one turn of the event thread, so that no read comes between.
          if (view.unavailableReason(ElementRenameWorkflow.ACTION) != null) return false;
          standIns.renameDialog.set(prompt::set);
          view.run(ElementRenameWorkflow.ACTION);
          find(prompt.get(), JTextField.class).setText("shelter");
          assertTrue(prompt.get().primaryButton().isEnabled());
          prompt.get().primaryButton().doClick(0);
          return true;
        }));
    awaitAnnotation(() ->
        edtUnchecked(() -> {
          if (prompt.get().dismissed()) return true;
          // A read that arrives while the prompt opens the file sends it back to its draft, where
          // the builder presses Rename again.
          var rename = prompt.get().primaryButton();
          if (rename.isEnabled()
              && says(prompt.get(), "Wait for the current design edit to finish."))
            rename.doClick(0);
          return false;
        }));
  }

  private static boolean says(Component component, String text) {
    if (component instanceof JTextComponent shown && text.equals(shown.getText())) return true;
    if (component instanceof Container container)
      for (var child : container.getComponents()) if (says(child, text)) return true;
    return false;
  }

  private final class AnnotationDesign {
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile LanguageServer.Element declaration =
        new LanguageServer.Element("awning", "cells", "core", "a.ae", 0, 0, null);
    private final LanguageServer server = server();

    /// Runs while the rename looks for references, after it began and before it saves.
    private volatile Callable<Void> duringRename = () -> null;

    DemoSite site() {
      return DemoSiteFixture.localWithFakeLanguage(
          root, server, List.of(Path.of("site.ae"), Path.of("a.ae"), Path.of("b.ae")));
    }

    void settle(LanguageServer.Element checked) {
      declaration = checked;
      listeners.forEach(Runnable::run);
    }

    private LanguageServer server() {
      var fallback = new UnavailableLanguageServer();
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (proxy, method, args) -> {
                var element = declaration;
                var snapshot = element.path() + ":" + element.name();
                return switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elements" -> List.of(element);
                  case "elementsSnapshot" -> Optional.of(snapshot);
                  case "retainedTarget" ->
                      element.name().equals(args[0])
                          ? Optional.of(
                              new LanguageServer.ElementKey(element.path(), 0, 0, snapshot))
                          : Optional.empty();
                  case "onChange" -> listen((Runnable) args[0]);
                  case "request" -> {
                    if (!"textDocument/references".equals(args[0]))
                      yield InvocationHandler.invokeDefault(proxy, method, args);
                    duringRename.call();
                    yield CompletableFuture.completedFuture(List.of(reference(element)));
                  }
                  default ->
                      method.isDefault()
                          ? InvocationHandler.invokeDefault(proxy, method, args)
                          : method.invoke(fallback, args);
                };
              });
    }

    private Runnable listen(Runnable listener) {
      listeners.add(listener);
      return () -> listeners.remove(listener);
    }

    private Map<String, Object> reference(LanguageServer.Element element) {
      long start = element.kind().length() + 1L;
      return Map.of(
          "uri", root.resolve(element.path()).toUri().toString(),
          "range",
              Map.of(
                  "start", Map.of("line", 0L, "character", start),
                  "end", Map.of("line", 0L, "character", start + element.name().length())));
    }
  }

  private static ElementShapes.Shape shape(
      String member, int row, String field, long x1, long y1, long z1, long x2, long y2, long z2) {
    var box =
        new MemberValue.BoxValue(
            new Span(
                new org.assemblyengine.studio.serve.Point(x1, y1, z1),
                new org.assemblyengine.studio.serve.Point(x2, y2, z2)));
    return new ElementShapes.Shape(
        new ShapeId(member, row, field), member, 1, box, false, false, 0, false);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void emptyAnnotationsExplainTheirPurposeAndAddButtonOpensTheExistingPrompt(Theme theme)
      throws Exception {
    open(theme);
    ReviewScreenshotTest.shoot("annotations-empty", theme, panel, new Dimension(240, 340));
    var prompted = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(findNamed(panel, "annotations.add-by-click").isVisible());
      assertTrue(findNamed(panel, "annotations.add-box").isVisible());
      assertTrue(findNamed(panel, "annotations.add-at").isVisible());
      var message = emptyMessage(panel);
      assertTrue(message.getText().contains("Add a note"));
      assertTrue(
          message.getFontMetrics(message.getFont()).stringWidth(message.getText())
              <= message.getWidth(),
          "the empty hint fits at a narrow dock size");
      var add = findNamed(panel, "annotationsEmptyAction");
      assertEquals("Annotate on canvas", add.getText());
      assertTrue(add.isEnabled());
      add.doClick();
      assertTrue(view.view3dPane().annotationCanvas().isActive());
      assertFalse(view.view3dPane().annotationCanvas().isBoxMode());
      view.view3dPane().annotationCanvas().cancel();
      AnnotationsTestHooks.addPromptForTest(panel, form -> prompted.incrementAndGet());
      findNamed(panel, "annotations.add-at").doClick();
      assertEquals(1, prompted.get());
    });
  }

  @Test
  void unreadableAnnotationsOfferAWorkingRetryAndRecoverTheEmptyMessage() throws Exception {
    Files.createDirectories(Annotations.file(root).getParent());
    Files.writeString(Annotations.file(root), "not json");
    open();
    var refreshed = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      assertTrue(emptyMessage(panel).getText().contains("Check the annotations file"));
      panel.onChanged(() -> {
        if (emptyMessage(panel).getText().contains("Add a note")) refreshed.complete(null);
      });
    });
    Files.writeString(Annotations.file(root), "{\"version\":1,\"annotations\":[]}");
    SwingUtilities.invokeAndWait(() -> {
      var retry = findNamed(panel, "annotationsEmptyAction");
      assertTrue(retry.isVisible());
      assertTrue(retry.isEnabled());
      retry.doClick();
    });
    refreshed.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(
        () -> assertTrue(emptyMessage(panel).getText().contains("Add a note")));
  }

  private static JButton findNamed(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return (JButton) child;
      if (child instanceof Container nested) {
        var found = findNamed(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JLabel emptyMessage(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label && "annotations-empty".equals(label.getName()))
        return label;
      if (child instanceof Container nested) {
        var found = emptyMessage(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  @Test
  void addAtCoordinatesWritesAnOpenNoteAndRefreshesTheList() throws Exception {
    open();
    var save = new AtomicReference<CompletableFuture<Annotation>>();
    SwingUtilities.invokeAndWait(() ->
        save.set(
            AnnotationsTestHooks.addAt(
                panel, new Annotation.Position(72, 68, 33), "This ramp stops in midair.")));
    var added = save.get().get(5, TimeUnit.SECONDS);
    var stored = Annotations.read(root);
    assertEquals(List.of(added), stored);
    assertEquals(new Annotation.Position(72, 68, 33), added.at().orElseThrow());
    assertEquals(Annotation.Status.OPEN, added.status());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(stored, panel.notes());
      assertEquals(1, find(panel, JList.class).getModel().getSize());
      assertEquals(1, view.sceneLayers().annotations().count());
    });
  }

  @Test
  void listIncludesNonspatialNotesSelectsCoordinatesAndMarksDoneThroughTheFile() throws Exception {
    Files.createDirectories(Annotations.file(root).getParent());
    Files.writeString(
        Annotations.file(root),
        """
        {"version":1,"annotations":[
          {"id":"a1","at":[72,68,33],"note":"Ramp","status":"open"},
          {"id":"a2","note":"Review all findings","status":"open"}
        ]}
        """);
    open();
    var marked = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(2, find(panel, JList.class).getModel().getSize());
      var camera = view.view3dPane().camera();
      view.view3dPane()
          .moveTo(new Camera(camera.x(), camera.y(), camera.z(), camera.yaw(), -0.2, 2));
      AnnotationsTestHooks.select(panel, "a1");
      assertEquals(72, view.view3dPane().camera().x());
      assertEquals(68, view.view3dPane().camera().y());
      assertEquals(33, view.view3dPane().camera().z());
      assertEquals(24, view.view3dPane().camera().distance());
      assertTrue(
          view.view3dPane().camera().eye()[1] >= 80 - 1e-9,
          "selecting a note backs out and raises the eye above its cell");
      assertNull(view.unavailableReason("annotations.copy"));
      panel.onChanged(() -> {
        if (panel.notes().getFirst().status() == Annotation.Status.DONE) marked.complete(null);
      });
      view.run("annotations.mark-done");
    });
    marked.get(5, TimeUnit.SECONDS);
    var notes = Annotations.read(root);
    assertEquals(Annotation.Status.DONE, notes.getFirst().status());
    assertEquals(Annotation.Status.OPEN, notes.getLast().status());
    SwingUtilities.invokeAndWait(
        () -> assertEquals(2, panel.notes().size(), "done notes stay visible"));
  }

  @Test
  void frameReturnsThePreviewToTheSelectedNoteAndExplainsANoteWithoutCoordinates()
      throws Exception {
    Files.createDirectories(Annotations.file(root).getParent());
    Files.writeString(
        Annotations.file(root),
        """
        {"version":1,"annotations":[
          {"id":"a1","at":[72,68,33],"note":"Ramp","status":"open"},
          {"id":"a2","note":"Review all findings","status":"open"}
        ]}
        """);
    open();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Select an annotation first.", view.unavailableReason("annotations.frame"));
      AnnotationsTestHooks.select(panel, "a1");
      var camera = view.view3dPane().camera();
      view.view3dPane()
          .moveTo(new Camera(0, 0, 0, camera.yaw(), camera.pitch(), camera.distance()));
      assertNull(view.unavailableReason("annotations.frame"));
      view.run("annotations.frame");
      assertEquals(72, view.view3dPane().camera().x());
      assertEquals(33, view.view3dPane().camera().z());
      AnnotationsTestHooks.select(panel, "a2");
      assertEquals(
          "This annotation has no coordinates to frame.",
          view.unavailableReason("annotations.frame"));
    });
  }

  @Test
  void externalAtomicReplacementRefreshesTheListAndLayerWithoutAnExplicitReload() throws Exception {
    open();
    var changed = new CompletableFuture<List<Annotation>>();
    // The notes announce a change made by another process, so a listener needs no poll of its own.
    SwingUtilities.invokeAndWait(() ->
        panel.onNotesChanged(() -> {
          if (panel.notes().size() == 2) changed.complete(panel.notes());
        }));
    Files.createDirectories(Annotations.file(root).getParent());
    var replacement = Files.createTempFile(Annotations.file(root).getParent(), "agent-", ".json");
    Files.writeString(
        replacement,
        """
        {"version":1,"annotations":[
          {"id":"agent-1","at":[1,2,3],"note":"Agent note","status":"open"},
          {"id":"agent-2","note":"No coordinates","status":"open"}
        ]}
        """);
    Files.move(
        replacement,
        Annotations.file(root),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
    assertEquals("Agent note", changed.get(5, TimeUnit.SECONDS).getFirst().note());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(2, find(panel, JList.class).getModel().getSize());
      assertEquals(1, view.sceneLayers().annotations().count());
      view.run("annotations.toggle-through-terrain");
      assertFalse(view.sceneLayers().annotationsThroughTerrain());
      view.run("scene.toggle-annotations");
      assertFalse(view.sceneLayers().annotations().isVisible());
    });
  }

  @Test
  void copiesCoordinatesAndTextWithoutInventingCoordinatesForGeneralNotes() throws Exception {
    var notes =
        Annotations.parse(
            """
            {"version":1,"annotations":[
              {"id":"a1","at":[72,68,33],"note":"This ramp stops in midair...","status":"open"},
              {"id":"a2","note":"Review all findings","status":"open"}
            ]}
            """);
    assertEquals(
        "72 68 33: This ramp stops in midair...", AnnotationsPanel.copyText(notes.getFirst()));
    assertEquals("Review all findings", AnnotationsPanel.copyText(notes.getLast()));
    for (var id :
        List.of(
            "view.annotations",
            "scene.toggle-annotations",
            "annotations.toggle-through-terrain",
            "annotations.add-at",
            "annotations.add-by-click",
            "annotations.add-box",
            "annotations.copy",
            "annotations.edit",
            "annotations.remove",
            "annotations.mark-done",
            "annotations.reopen")) {
      assertEquals(StudioAction.WorldEffect.NONE, Actions.get(id).worldEffect());
      assertNull(Actions.get(id).command());
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void actionsFitOneCompactRowAndKeepKeyboardNames(Theme theme) throws Exception {
    Files.createDirectories(Annotations.file(root).getParent());
    Files.writeString(
        Annotations.file(root),
        """
        {"version":1,"annotations":[{"id":"a1","note":"Review the ramp","status":"open"}]}
        """);
    open(theme);
    SwingUtilities.invokeAndWait(() -> {
      var annotate = findNamed(panel, "annotations.add-by-click");
      var box = findNamed(panel, "annotations.add-box");
      var coords = findNamed(panel, "annotations.add-at");
      var copy = findNamed(panel, "annotations.copy");
      var noteActions = findNamed(panel, "annotations.note-actions");
      var row = annotate.getParent();
      panel.setSize(StudioTheme.px("dock-navigation-min-width"), 320);
      var body = row.getParent();
      panel.doLayout();
      body.getParent().doLayout();
      body.doLayout();
      row.doLayout();
      var start = SwingUtilities.convertPoint(row, 0, 0, panel);
      assertEquals(PaneContent.inset(), start.x);
      assertEquals(PaneContent.inset(), start.y);
      assertEquals("Annotate", annotate.getText());
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(annotate));
      assertEquals(annotate.getPreferredSize(), annotate.getSize());
      int right = annotate.getX() + annotate.getWidth();
      for (var button : List.of(box, coords, copy, noteActions)) {
        assertSame(row, button.getParent());
        assertEquals(
            annotate.getY() + annotate.getHeight() / 2, button.getY() + button.getHeight() / 2);
        assertTrue(button.getX() >= right);
        assertEquals(Buttons.Role.QUIET, Buttons.role(button));
        assertTrue(button.isFocusable());
        assertNotNull(button.getIcon());
        assertEquals(StudioTheme.px("control-height-compact"), button.getHeight());
        assertEquals(button.getHeight(), button.getWidth());
        assertTrue(
            button.getToolTipText().startsWith(button.getAccessibleContext().getAccessibleName()));
        right = button.getX() + button.getWidth();
      }
      assertTrue(right <= row.getWidth(), "all five controls fit without clipping");
      assertEquals("Copy", copy.getAccessibleContext().getAccessibleName());
      assertEquals("Annotation actions", noteActions.getAccessibleContext().getAccessibleName());
      assertEquals("Annotate box on canvas", box.getToolTipText());
      annotate.doClick();
      assertTrue(annotate.isSelected());
      assertFalse(box.isSelected());
      box.doClick();
      assertTrue(box.isSelected());
      assertFalse(annotate.isSelected());
      box.doClick();
      assertFalse(box.isSelected());
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void rowsShowCompactMetadataAndAVisibleSelectedState(Theme theme) throws Exception {
    var recording =
        """
        {"version":1,"annotations":[
          {"id":"a1","at":[72,68,33],"proposal":7,"note":"This ramp stops in midair. It should meet the upper road.","status":"open"},
          {"id":"a2","note":"Review all findings","status":"done"}
        ]}
        """;
    Files.createDirectories(Annotations.file(root).getParent());
    Files.writeString(Annotations.file(root), recording);
    var notes = Annotations.parse(recording);
    open(theme);
    SwingUtilities.invokeAndWait(() -> {
      @SuppressWarnings("unchecked")
      var list = (JList<Annotation>) find(panel, JList.class);
      int narrow = 8 * StudioTheme.px("space-32");
      int wide = 16 * StudioTheme.px("space-32");
      list.setSize(narrow, wide);
      int narrowHeight = list.getCellBounds(0, 0).height;
      list.setSize(wide, wide);
      assertTrue(
          list.getCellBounds(0, 0).height < narrowHeight,
          "widening the list remeasures wrapped rows instead of leaving empty gaps");
      var renderer = list.getCellRenderer();
      var row =
          (JPanel) renderer.getListCellRendererComponent(list, notes.getFirst(), 0, false, false);
      var normalBackground = StudioTheme.color("surface-panel");
      row.setSize(row.getPreferredSize());
      var image = new BufferedImage(row.getWidth(), row.getHeight(), BufferedImage.TYPE_INT_RGB);
      var graphics = image.createGraphics();
      graphics.setColor(normalBackground);
      graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
      row.printAll(graphics);
      graphics.dispose();
      var text = find(row, JTextArea.class);
      var context = find(row, JLabel.class);
      var metadata = context.getParent();
      var coordinates = (JLabel) metadata.getComponent(2);
      var at = SwingUtilities.convertRectangle(metadata, context.getBounds(), row);
      assertEquals(notes.getFirst().note(), text.getText());
      assertEquals("X 72  Y 68  Z 33", coordinates.getText());
      assertEquals("Open · Review comment", context.getText());
      assertEquals(text.getX(), at.x);
      assertTrue(
          row.getHeight() <= 4 * StudioTheme.px("row-height"),
          "a note and its metadata form a compact row");
      assertTrue(at.y >= text.getY() + text.getHeight());
      assertTrue(at.y + at.height <= row.getHeight(), "metadata is visible inside the row");
      assertTrue(
          text.getHeight() <= 3 * text.getFontMetrics(text.getFont()).getHeight(),
          "the note does not retain an oversized recycled renderer height");
      int metadataPixels = 0;
      for (int y = at.y; y < at.y + at.height; y++)
        for (int x = at.x; x < at.x + at.width; x++)
          if (image.getRGB(x, y) != normalBackground.getRGB()) metadataPixels++;
      assertTrue(
          metadataPixels > context.getText().length(),
          "the metadata actually paints, not just its row background");
      row = (JPanel) renderer.getListCellRendererComponent(list, notes.getFirst(), 0, true, false);
      var selected = new BufferedImage(row.getWidth(), row.getHeight(), BufferedImage.TYPE_INT_RGB);
      var selectionGraphics = selected.createGraphics();
      selectionGraphics.setColor(normalBackground);
      selectionGraphics.fillRect(0, 0, selected.getWidth(), selected.getHeight());
      row.printAll(selectionGraphics);
      selectionGraphics.dispose();
      assertEquals(
          ListRows.selectionColor(false).getRGB(),
          selected.getRGB(selected.getWidth() / 2, selected.getHeight() - 1));
      assertEquals(normalBackground.getRGB(), selected.getRGB(0, selected.getHeight() / 2));
      assertEquals(StudioTheme.color("text-primary"), text.getForeground());
      assertEquals(StudioTheme.color("text-secondary"), context.getForeground());
      renderer.getListCellRendererComponent(list, notes.getLast(), 1, false, false);
      assertEquals("Done", context.getText());
      assertEquals(StudioTheme.color("text-secondary"), context.getForeground());
    });
  }

  @Test
  void annotationMenuChecksAvailabilityAndActsOnClickedRowEvenIfSelectionChanges()
      throws Exception {
    Files.createDirectories(Annotations.file(root).getParent());
    Files.writeString(
        Annotations.file(root),
        """
        {"version":1,"annotations":[
          {"id":"a1","note":"Other open note","status":"open"},
          {"id":"a2","note":"Click this note","status":"open"},
          {"id":"a3","note":"Completed","status":"done"}
        ]}
        """);
    open();
    var changed = new CompletableFuture<Void>();
    SwingUtilities.invokeAndWait(() -> {
      var list = find(panel, JList.class);
      list.setSize(320, 420);
      AnnotationsTestHooks.select(panel, "a3");
      assertNotNull(view.unavailableReason("annotations.mark-done"));
      var clicked = list.getCellBounds(1, 1);
      var menu =
          AnnotationsTestHooks.contextMenuAt(
              panel, new java.awt.Point(5, clicked.y + clicked.height / 2));
      assertNotNull(menu);
      assertEquals("Edit annotation…", menuItem(menu, "annotations.edit").getText());
      assertTrue(menuItem(menu, "annotations.remove").isEnabled());
      var markDone = menuItem(menu, "annotations.mark-done");
      assertTrue(markDone.isEnabled());
      var done = list.getCellBounds(2, 2);
      var doneMenu =
          AnnotationsTestHooks.contextMenuAt(
              panel, new java.awt.Point(5, done.y + done.height / 2));
      assertTrue(menuItem(doneMenu, "annotations.reopen").isEnabled());
      assertNull(
          AnnotationsTestHooks.contextMenuAt(
              panel, new java.awt.Point(5, done.y + done.height + 5)));
      AnnotationsTestHooks.select(panel, "a1");
      panel.onChanged(() -> {
        if (panel.notes().get(1).status() == Annotation.Status.DONE) changed.complete(null);
      });
      markDone.doClick();
      assertEquals("a1", panel.selectedNote().id());
    });
    changed.get(5, TimeUnit.SECONDS);
    var saved = Annotations.read(root);
    assertEquals(Annotation.Status.OPEN, saved.getFirst().status());
    assertEquals(Annotation.Status.DONE, saved.get(1).status());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void invalidAnnotationMarksItsFieldsWithoutClosingTheForm(Theme theme) throws Exception {
    open(theme);
    var dialog =
        edt(() -> {
          var note = new JTextArea(4, 24);
          var draft = AnnotationsTestHooks.addForm(panel, note);
          var form = find(draft, FormLayout.Form.class);
          var x = (JTextField) form.fieldAt(0, 0);
          var y = (JTextField) form.fieldAt(1, 0);
          var z = (JTextField) form.fieldAt(2, 0);
          x.setText("west");
          z.setText("-2147483649");
          assertEquals("annotations.add-at", draft.defaultButton().getActionCommand());
          draft.defaultButton().doClick(0);
          assertFalse(draft.dismissed());
          assertEquals("error", x.getClientProperty("JComponent.outline"));
          assertEquals(
              "Enter a whole number for X, such as 64.",
              x.getAccessibleContext().getAccessibleDescription());
          assertNull(y.getClientProperty("JComponent.outline"));
          assertEquals(
              "Z is too low. The minimum is -2,147,483,648.",
              z.getAccessibleContext().getAccessibleDescription());
          assertEquals("Enter a note.", note.getAccessibleContext().getAccessibleDescription());
          return draft;
        });
    ReviewScreenshotTest.shoot(
        "annotation-inline-errors", theme, dialog, edt(dialog::getPreferredSize));
  }

  @Test
  void aDeclarationThatAppearsAfterOpeningNeedsAnExplicitRelink() throws Exception {
    var fixture = copyEarthworks();
    var target = new Annotations.Target("later", Optional.of("grade.ae"), Optional.empty());
    var note =
        Annotations.appendAt(
                fixture.site(),
                new Annotation.Position(6, -60, 7),
                "Check the edge",
                Optional.of(target))
            .note();
    openEarthworks(fixture, Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Uncertain", AnnotationsTestHooks.link(panel, note));
      var later =
          new LanguageServer.Element("bay.later", "cells", "core", "bay/grade.ae", 0, 0, null);
      AnnotationsTestHooks.settledDesign(panel, () -> Optional.of(List.of(later)));
      panel.elementsChanged();
      assertEquals("Uncertain", AnnotationsTestHooks.link(panel, note));
      AnnotationsTestHooks.selection(
          panel,
          () ->
              Optional.of(
                  new Annotations.Target(
                      "bay.later", Optional.of("bay/grade.ae"), Optional.empty())));
      AnnotationsTestHooks.select(panel, note.id());
      view.run("annotations.relink");
    });
    awaitAnnotation(() -> edtUnchecked(() -> !panel.saving()));
    var saved = edt(() -> panel.notes().getFirst());
    assertEquals(Optional.of("bay.later"), saved.element());
    assertEquals("Linked", edt(() -> AnnotationsTestHooks.link(panel, saved)));
    undoWithKeys(find(panel, JList.class), "Undo Link to selected element");
    awaitAnnotation(() -> edtUnchecked(() -> !panel.saving()));
    assertEquals("Uncertain", edt(() -> AnnotationsTestHooks.link(panel, note)));
    close();
    panel.writerShutdown().get(5, TimeUnit.SECONDS);
    view = null;
    // The declaration is already present when the next window first checks the design.
    var model = EarthworksWorkspaceFixture.world(fixture);
    var state = new StudioPreferences(root.resolve("state/preferences.json"));
    SwingUtilities.invokeAndWait(() -> {
      view = WorkspaceView.of(model).preferences(state).build();
      panel = find(view, AnnotationsPanel.class);
      var later =
          new LanguageServer.Element("bay.later", "cells", "core", "bay/grade.ae", 0, 0, null);
      AnnotationsTestHooks.settledDesign(panel, () -> Optional.of(List.of(later)));
    });
    WorkspaceTestSupport.awaitLoaded(view);
    assertEquals("Uncertain", edt(() -> AnnotationsTestHooks.link(panel, note)));
  }

  @Test
  void aWrongKindOnOpeningLeavesConversionUndoAvailable() throws Exception {
    var fixture = copyEarthworks();
    var file = Annotations.file(fixture.site());
    var target =
        new Annotations.Target(
            "grade", Optional.of("grade.ae"), Optional.empty(), Optional.of("cells"));
    var note =
        Annotations.appendAt(
                fixture.site(),
                new Annotation.Position(6, -60, 7),
                "Check the edge",
                Optional.of(target))
            .note();
    var original = Files.readAllBytes(file);
    // Isolate note handling from live preview jobs, which create their own world files.
    open(EarthworksWorkspaceFixture.world(fixture), Theme.DARK);
    SwingUtilities.invokeAndWait(() -> {
      var current =
          new LanguageServer.Element(
              "bay.grade", "earthwork", "example", "bay/grade.ae", 0, 0, null);
      AnnotationsTestHooks.settledDesign(panel, () -> Optional.of(List.of(current)));
      panel.elementsChanged();
      assertEquals("Uncertain", AnnotationsTestHooks.link(panel, note));
    });
    AnnotationsTestHooks.refresh(panel).get(5, TimeUnit.SECONDS);
    close();
    view = null;
    assertTrue(java.util.Arrays.equals(original, Files.readAllBytes(panel.file())));
    var undo = WorldServeFixture.undo(fixture.engine(), fixture.site());
    assertEquals(List.of(), undo.refusals());
    assertEquals("restored", undo.report().orElseThrow().status());
    assertTrue(java.util.Arrays.equals(original, Files.readAllBytes(file)));
  }

  @Test
  void convertedNotesNeedBothTheDeclarationAndItsFileBeforeLinking() throws Exception {
    var fixture = copyEarthworks();
    var site = fixture.site();
    var point = new Annotation.Position(6, -60, 7);
    var exact = new Annotations.Target("grade", Optional.of("grade.ae"), Optional.empty());
    var other = new Annotations.Target("grade", Optional.of("other.ae"), Optional.empty());
    var bare = new Annotations.Target("grade", Optional.empty(), Optional.empty());
    var linked = Annotations.appendAt(site, point, "Check the edge", Optional.of(exact)).note();
    var uncertain = Annotations.appendAt(site, point, "Check the slope", Optional.of(other)).note();
    var missingFile = Annotations.appendAt(site, point, "Check the step", Optional.of(bare)).note();
    var bytes = Files.readAllBytes(Annotations.file(site));
    openEarthworks(fixture, Theme.DARK);
    var notes = new Annotations(site, WorldServeFixture.scope(fixture.engine(), site).world());
    assertEquals(List.of(linked, uncertain, missingFile), notes.read());
    assertTrue(java.util.Arrays.equals(bytes, Files.readAllBytes(notes.file())));
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("Linked", AnnotationsTestHooks.link(panel, linked));
      assertEquals("bay.grade · bay/grade.ae", AnnotationsTestHooks.linkText(panel, linked));
      assertEquals("Uncertain", AnnotationsTestHooks.link(panel, uncertain));
      assertEquals("Uncertain", AnnotationsTestHooks.link(panel, missingFile));
      AnnotationsTestHooks.select(panel, uncertain.id());
      assertNull(view.unavailableReason("annotations.relink"));
      view.run("annotations.relink");
    });
    awaitAnnotation(() -> edtUnchecked(() -> !panel.saving()));
    var relinked = notes.read().get(1);
    assertKept(uncertain, relinked);
    assertEquals(Optional.of("bay.grade"), relinked.element());
    assertEquals(Optional.of("bay/grade.ae"), relinked.file());
    undoWithKeys(find(panel, JList.class), "Undo Link to selected element");
    awaitAnnotation(() -> edtUnchecked(() -> !panel.saving()));
    assertEquals(List.of(linked, uncertain, missingFile), notes.read());
    assertFalse(Files.exists(Annotations.file(site)));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void realWorkspaceRecordsTheSelectedShapeAndSharesUndoForTheWholeLifecycle(Theme theme)
      throws Exception {
    var fixture = copyEarthworks();
    openEarthworks(fixture, theme);
    var site = fixture.site();
    var notes = new Annotations(site, WorldServeFixture.scope(fixture.engine(), site).world());
    String design = Files.readString(site.resolve("bay/grade.ae"));
    var position = new Annotation.Position(6, -60, 7);
    var annotation = addGradeAnnotation(position);
    assertEquals(Optional.of("bay.grade"), annotation.element());
    assertEquals(Optional.of("bay/grade.ae"), annotation.file());
    assertEquals(Optional.of(position), annotation.at());
    assertEquals("bay.grade › Area 1", annotation.addressLabel());
    var part = annotation.memberAddress().orElseThrow().part();
    assertEquals("areas", part.member());
    assertEquals(0, part.row());
    assertEquals(List.of(annotation), notes.read());
    assertEquals(site.resolve(".ae-world/studio/bay/studio/annotations.json"), panel.file());
    assertFalse(Files.exists(Annotations.file(site)));

    var list =
        edt(() -> {
          view.run("view.annotations");
          AnnotationsTestHooks.select(panel, annotation.id());
          return find(panel, JList.class);
        });
    ReviewScreenshotTest.shoot("annotations-addressed", theme, panel, new Dimension(340, 320));
    var form =
        edt(() -> {
          var row = list.getAccessibleContext().getAccessibleChild(0).getAccessibleContext();
          assertEquals("Check grade level.", row.getAccessibleName());
          assertTrue(row.getAccessibleDescription().contains("grade › Area 1"));
          assertTrue(row.getAccessibleDescription().contains("X 6  Y -60  Z 7"));
          assertEquals("annotations.edit", list.getInputMap().get(KeyStroke.getKeyStroke("ENTER")));
          return AnnotationsTestHooks.editForm(
              panel, annotation, new JTextArea("Check the revised grade level.", 4, 24));
        });
    ReviewScreenshotTest.shoot("annotations-edit", theme, form, edt(form::getPreferredSize));
    SwingUtilities.invokeAndWait(form.primaryButton()::doClick);
    awaitAnnotation(() ->
        edtUnchecked(() ->
            !panel.saving()
                && "Check the revised grade level.".equals(panel.notes().getFirst().note())));
    assertEquals("Check the revised grade level.", notes.read().getFirst().note());
    undoWithKeys(list, "Undo Edit annotation");
    awaitAnnotation(() ->
        edtUnchecked(
            () -> !panel.saving() && "Check grade level.".equals(panel.notes().getFirst().note())));

    SwingUtilities.invokeAndWait(() -> view.run("annotations.mark-done"));
    awaitStatus(Annotation.Status.DONE);
    undoWithKeys(list, "Undo Mark annotation done");
    awaitStatus(Annotation.Status.OPEN);
    assertEquals(Optional.empty(), DesignEditUndoTest.replay(view, true));
    awaitStatus(Annotation.Status.DONE);
    SwingUtilities.invokeAndWait(() -> view.run("annotations.reopen"));
    awaitStatus(Annotation.Status.OPEN);
    undoWithKeys(list, "Undo Reopen annotation");
    awaitStatus(Annotation.Status.DONE);

    SwingUtilities.invokeAndWait(() -> {
      var id = list.getInputMap().get(KeyStroke.getKeyStroke("DELETE"));
      assertEquals("annotations.remove", id);
      list.getActionMap()
          .get(id)
          .actionPerformed(new ActionEvent(list, ActionEvent.ACTION_PERFORMED, id.toString()));
    });
    awaitAnnotation(() -> edtUnchecked(() -> !panel.saving() && panel.notes().isEmpty()));
    assertTrue(notes.read().isEmpty());
    undoWithKeys(findNamed(panel, "annotationsEmptyAction"), "Undo Remove annotation");
    awaitStatus(Annotation.Status.DONE);
    assertEquals("bay.grade › Area 1", notes.read().getFirst().addressLabel());
    assertEquals(design, Files.readString(site.resolve("bay/grade.ae")));

    reopen(fixture);
    editReopenedAnnotation(notes, annotation.id());
  }

  private void reopen(EarthworksSite fixture) throws Exception {
    SwingUtilities.invokeAndWait(view::dispose);
    view = null;
    var model = EarthworksWorkspaceFixture.world(fixture);
    // A world window without preferences can never check for an unfinished change, and holds every
    // note change.
    var preferences = fixture.preferences(root.resolve("state"));
    var reopened =
        edt(() -> {
          view = WorkspaceView.of(model).preferences(preferences).build();
          panel = find(view, AnnotationsPanel.class);
          return view;
        });
    WorkspaceTestSupport.awaitLoaded(reopened);
    // No note changes until the world is checked for unfinished changes.
    awaitAnnotation(
        () -> edtUnchecked(() -> reopened.unavailableReason("annotations.add-at") == null));
  }

  private void editReopenedAnnotation(Annotations notes, String id) throws Exception {
    var original = edt(() -> panel.notes().getFirst());
    assertEquals(id, original.id());
    assertEquals(Annotation.Status.DONE, original.status());
    var dialog =
        edt(() ->
            AnnotationsTestHooks.editForm(panel, original, new JTextArea(original.note(), 4, 24)));
    var x =
        edt(() -> {
          var form = find(dialog, FormLayout.Form.class);
          var field = (JTextField) form.fieldAt(0, 0);
          assertEquals("bay.grade › Area 1", dialog.introText().getText());
          assertEquals("6", field.getText());
          assertEquals("annotations.edit", dialog.defaultButton().getActionCommand());
          field.setText("-17.5");
          dialog.defaultButton().doClick(0);
          assertFalse(dialog.dismissed());
          assertEquals(
              "Enter a whole number for X, such as 64.",
              field.getAccessibleContext().getAccessibleDescription());
          return field;
        });
    assertEquals(List.of(original), notes.read());
    SwingUtilities.invokeAndWait(() -> {
      x.setText("-17");
      dialog.defaultButton().doClick(0);
    });
    awaitAnnotation(() -> edtUnchecked(dialog::dismissed));
    var saved = notes.read().getFirst();
    assertEquals(Optional.of(new Annotation.Position(-17, -60, 7)), saved.at());
    assertEquals(original.id(), saved.id());
    assertEquals(original.element(), saved.element());
    assertEquals(original.file(), saved.file());
    assertEquals(original.memberAddress(), saved.memberAddress());
    assertEquals(original.status(), saved.status());
    assertEquals(original.note(), saved.note());
  }

  private Annotation addGradeAnnotation(Annotation.Position at) throws Exception {
    var dialog =
        edt(() -> AnnotationsTestHooks.addForm(panel, new JTextArea("Check grade level.")));
    SwingUtilities.invokeAndWait(() -> {
      var form = find(dialog, FormLayout.Form.class);
      var x = (JTextField) form.fieldAt(0, 0);
      var y = (JTextField) form.fieldAt(1, 0);
      var z = (JTextField) form.fieldAt(2, 0);
      assertEquals(List.of("7", "-56", "7"), List.of(x.getText(), y.getText(), z.getText()));
      assertEquals("bay.grade › Area 1", dialog.introText().getText());
      x.setText(Integer.toString(at.x()));
      y.setText(Integer.toString(at.y()));
      z.setText(Integer.toString(at.z()));
      dialog.primaryButton().doClick(0);
    });
    awaitAnnotation(() -> edtUnchecked(dialog::dismissed));
    return edt(() -> panel.notes().getFirst());
  }

  private void undoWithKeys(Component target, String label) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(label, view.historyActionName(false, target));
      try (var focus = new DesignEditUndoTest.Focus()) {
        focus.press(target, "edit.undo");
      }
    });
  }

  private void awaitStatus(Annotation.Status status) throws Exception {
    awaitAnnotation(() ->
        edtUnchecked(() ->
            !panel.saving()
                && !panel.notes().isEmpty()
                && panel.notes().getFirst().status() == status));
  }

  private static boolean edtUnchecked(Callable<Boolean> condition) {
    try {
      return edt(condition);
    } catch (Exception failure) {
      throw new AssertionError(failure);
    }
  }

  private static void awaitAnnotation(BooleanSupplier ready) throws Exception {
    var until = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
    while (!ready.getAsBoolean()) {
      assertTrue(System.nanoTime() < until, "the annotation workspace did not settle");
      Thread.sleep(25);
    }
  }

  private EarthworksSite copyEarthworks() throws Exception {
    return EarthworksSite.copyTo(
        root.resolve("site"), EarthworksSite.Contents.SAVED_WITHOUT_STUDIO_STATE);
  }

  private void openEarthworks(EarthworksSite fixture, Theme theme) throws Exception {
    var model = EarthworksWorkspaceFixture.world(fixture);
    var preferences = fixture.preferences(root.resolve("state"));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      view = WorkspaceView.of(model).changeTheme(t -> {}).preferences(preferences).build();
      panel = find(view, AnnotationsPanel.class);
    });
    WorkspaceTestSupport.awaitLoaded(view);
    edt(view::extensionSession).ready().get(15, TimeUnit.SECONDS);
    var server = (LanguageServerSession) model.lsp();
    new EarthworksWorkspaceFixture(fixture, preferences).selectWorldInputs(server);
    EarthworksWorkspaceFixture.awaitWorldGrade(server, 60);
    SwingUtilities.invokeAndWait(() -> view.reveal("bay.grade"));
    awaitAnnotation(() ->
        edtUnchecked(() -> {
          ShapeId address = view.elementInspector().currentAddress();
          return address != null && address.member().equals("areas") && address.row() == 0;
        }));
  }

  private static JMenuItem menuItem(JPopupMenu menu, String id) {
    for (var component : menu.getComponents())
      if (component instanceof JMenuItem item && id.equals(item.getActionCommand())) return item;
    throw new AssertionError("Missing menu action " + id);
  }

  @Test
  void zoomAwayMenuAndKeyboardRoutesCanLeaveTheMinimumDistance() throws Exception {
    open();
    SwingUtilities.invokeAndWait(() -> {
      var base = view.view3dPane().camera();
      view.view3dPane().moveTo(new Camera(800, 70, 800, base.yaw(), base.pitch(), 2));
      for (int step = 0; step < 8; step++) {
        assertNull(view.unavailableReason("camera.zoom-out"));
        MenuBars.dispatch(view, "camera.zoom-out");
      }
      assertEquals(2 * Math.pow(1.25, 8), view.view3dPane().camera().distance(), 1e-9);
      var key = Actions.get("camera.zoom-out").keyStroke();
      var id = view.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).get(key);
      assertEquals("camera.zoom-out", id);
      view.getActionMap()
          .get(id)
          .actionPerformed(new ActionEvent(view, ActionEvent.ACTION_PERFORMED, id.toString()));
      assertEquals(2 * Math.pow(1.25, 9), view.view3dPane().camera().distance(), 1e-9);
    });
  }

  private static <T> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }
}
