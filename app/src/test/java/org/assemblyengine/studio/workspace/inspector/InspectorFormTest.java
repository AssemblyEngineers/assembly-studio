package org.assemblyengine.studio.workspace.inspector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.ExtensionUiFixture;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class InspectorFormTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final WorkspaceClient.ElementRef TEST_PIECE =
      new WorkspaceClient.ElementRef("sample", "test_piece", "fixture.test");
  private static final WorkspaceClient.ElementRef LANDFORM =
      new WorkspaceClient.ElementRef("sample", "landform", "earthworks");
  @TempDir Path directory;

  private static final class Channel implements ServeChannel {
    final WorkspaceClient.ElementRef element;
    final RecordedServe recorded =
        new RecordedServe(ROOT.resolve("fixtures/test-extension/recordings"));
    final AtomicInteger prints = new AtomicInteger();
    final CompletableFuture<Object> printed = new CompletableFuture<>();
    Map<String, Object> params;
    Supplier<Object> members;
    CompletableFuture<Object> retryPrint;
    boolean failSettings;
    final AtomicInteger settingsLoads = new AtomicInteger();
    final AtomicInteger memberLoads = new AtomicInteger();

    Channel() {
      this(TEST_PIECE);
    }

    Channel(WorkspaceClient.ElementRef element) {
      this.element = element;
    }

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      if (method.equals("ae/workspace/print")) {
        this.params = params;
        int attempt = prints.incrementAndGet();
        return attempt == 1 || retryPrint == null ? printed : retryPrint;
      }
      // Count inspector refreshes where the opt-in is first sent, including refreshes that fall
      // back to the legacy reply.
      if (method.equals("ae/workspace/settings") && params.containsKey("protections")) {
        settingsLoads.incrementAndGet();
        if (failSettings) {
          failSettings = false;
          return CompletableFuture.failedFuture(new ServeRefusal(-32012, "rpc fault", Map.of()));
        }
      }
      if (method.equals("ae/workspace/members")) {
        memberLoads.incrementAndGet();
        return members == null
            ? recorded.request(
                method, Map.of("path", "piece.ae", "start", Map.of("line", 0L, "character", 0L)))
            : CompletableFuture.completedFuture(members.get());
      }
      return recorded.request(method, params);
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }
  }

  private record Fixture(ElementInspector inspector, ElementSelection selection) {}

  private Fixture inspector(
      Channel channel, String path, Consumer<WorkspaceEditApplier.Outcome> applied)
      throws Exception {
    return inspector(channel, path, applied, id -> {});
  }

  private Fixture inspector(
      Channel channel,
      String path,
      Consumer<WorkspaceEditApplier.Outcome> applied,
      Consumer<String> action)
      throws Exception {
    return inspector(channel, path, applied, action, Theme.DARK);
  }

  private Fixture inspector(
      Channel channel,
      String path,
      Consumer<WorkspaceEditApplier.Outcome> applied,
      Consumer<String> action,
      Theme theme)
      throws Exception {
    var result = new CompletableFuture<Fixture>();
    var loaded = new CompletableFuture<Void>();
    var fallback = new UnavailableLanguageServer();
    var ref = channel.element;
    var element =
        new LanguageServer.Element(ref.name(), ref.kind(), ref.component(), path, 0, 12, null);
    var lsp =
        (LanguageServer)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "state" -> LanguageServer.State.READY;
                      case "elements" -> List.of(element);
                      default -> method.invoke(fallback, args);
                    });
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var selection = new ElementSelection();
      var panel =
          new ElementInspector(
              lsp,
              new SchematicView(),
              selection,
              new WorkspaceClient(channel),
              (edit, done) ->
                  CompletableFuture.supplyAsync(() ->
                          new WorkspaceEditApplier(directory, file -> Optional.empty()).apply(edit))
                      .thenAccept(outcome ->
                          SwingUtilities.invokeLater(() -> {
                            applied.accept(outcome);
                            done.accept(outcome);
                          })),
              action);
      panel.onMembers(members -> {
        if (members != null) loaded.complete(null);
      });
      result.complete(new Fixture(panel, selection));
      selection.select("sample");
    });
    loaded.get(5, TimeUnit.SECONDS);
    return result.get();
  }

  private Object printReply(String original, String next, String valueText) {
    var document = new LinkedHashMap<String, Object>();
    document.put("uri", directory.resolve("piece.ae").toUri().toString());
    document.put("version", null);
    return Map.of(
        "compile",
        1L,
        "snapshot",
        "a".repeat(64),
        "stale",
        false,
        "versions",
        Map.of(),
        "text",
        valueText,
        "edit",
        Map.of(
            "documentChanges",
            List.of(
                Map.of(
                    "textDocument",
                    document,
                    "edits",
                    List.of(
                        Map.of(
                            "range",
                            Map.of(
                                "start",
                                Map.of("line", 0L, "character", 0L),
                                "end",
                                Map.of("line", original.lines().count(), "character", 0L)),
                            "newText",
                            next))))));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void ordinaryPositionsAndPostHeightFitAtMinimumDockWidth(Theme theme) throws Exception {
    // The recording predates footprint declarations and its points have an editable Y.
    var fixture = inspector(new Channel(), "piece.ae", outcome -> fail(), id -> fail(id), theme);
    var panel = fixture.inspector();
    try {
      ReviewScreenshotTest.shoot(
          "inspector-ordinary-xyz",
          theme,
          panel,
          new Dimension(StudioTheme.px("dock-properties-min-width"), 1000),
          () -> {
            assertOrdinaryPoint(panel, 1, List.of("2", "4", "4"));
            assertOrdinaryPoint(panel, 2, List.of("6", "4", "8"));
            assertDockedNumber(panel, "field-supports-0-height", "2");
            assertDockedNumber(panel, "field-supports-1-height", "4");
          });
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  private static void assertOrdinaryPoint(ElementInspector panel, int point, List<String> written) {
    for (int axis = 0; axis < written.size(); axis++) {
      String letter = String.valueOf("XYZ".charAt(axis));
      var input =
          assertDockedNumber(panel, "Points Point " + point + " " + letter, written.get(axis));
      var caption =
          assertInstanceOf(JLabel.class, input.getClientProperty("JTextField.leadingComponent"));
      assertEquals(letter, caption.getText());
      assertTrue(input.getWidth() > caption.getWidth(), input.getName());
    }
    assertNull(ExtensionUiFixture.named(panel, "source-y-points-" + (point - 1)));
  }

  private static JFormattedTextField assertDockedNumber(
      ElementInspector panel, String name, String written) {
    var input =
        assertInstanceOf(JFormattedTextField.class, ExtensionUiFixture.named(panel, name), name);
    assertEquals(written, input.getText(), name);
    assertTrue(input.isVisible() && input.isEnabled() && input.isEditable(), name);
    var scroll =
        assertInstanceOf(
            JScrollPane.class, SwingUtilities.getAncestorOfClass(JScrollPane.class, input));
    assertFalse(scroll.getHorizontalScrollBar().isVisible(), name);
    var viewport = scroll.getViewport();
    assertTrue(
        new Rectangle(viewport.getExtentSize())
            .contains(
                SwingUtilities.convertRectangle(input.getParent(), input.getBounds(), viewport)),
        name);
    return input;
  }

  @Test
  void detachedInspectorCardsFollowEveryThemeTransition() throws Exception {
    var fixture = inspector(new Channel(), "piece.ae", outcome -> fail());
    try {
      SwingUtilities.invokeAndWait(() -> {
        var inspector = fixture.inspector();
        var grade = named(inspector, "field-grade", JTextField.class);
        assertNotNull(grade);
        var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, grade);
        assertNotNull(viewport);
        var title = named(inspector, "inspectorElementName", JLabel.class);
        for (var from : Theme.values()) {
          for (var to : Theme.values()) {
            if (from == to) continue;
            fixture.selection().select("sample");
            StudioTheme.switchTo(from);
            fixture.selection().select(null);
            StudioTheme.switchTo(to);
            fixture.selection().select("sample");
            assertEquals(StudioTheme.color("surface-panel"), inspector.getBackground());
            assertEquals(StudioTheme.color("surface-panel"), viewport.getBackground());
            assertEquals(StudioTheme.color("text-primary"), title.getForeground());
          }
        }
      });
    } finally {
      SwingUtilities.invokeAndWait(fixture.inspector()::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void bowlFloorRowOnlyAppearsForBowls(Theme theme) throws Exception {
    for (String shape : List.of("hill", "bowl")) {
      boolean bowl = shape.equals("bowl");
      Files.writeString(
          directory.resolve("piece.ae"),
          "landform sample { shape = \"" + shape + "\"" + (bowl ? " floor = -64" : "") + " }");
      var channel = new Channel(LANDFORM);
      channel.members =
          () ->
              Json.parse(
                  """
                  {"compile":1,"snapshot":"%s","versions":{},"stale":false,
                    "element":{"name":"sample","kind":"landform","component":"earthworks"},
                    "members":[
                      {"name":"shape","type":"CHOICE","presence":"required",
                       "words":["hill","ridge","bowl","valley"],"fields":null,"value":"%s",
                       "range":{"start":{"line":0,"character":0},"end":{"line":0,"character":1}}},
                      {"name":"points","type":"POSITIONS","presence":"required","words":null,
                       "fields":null,"value":[[0,-60,0],[10,-60,0],[0,-60,10]],
                       "range":{"start":{"line":0,"character":0},"end":{"line":0,"character":1}},
                       "closedWhen":{"member":"shape","words":["hill","bowl"]}},
                      {"name":"floor","type":"INTEGER","presence":"optional","words":null,
                       "fields":null,"value":%s,"range":%s,"label":"Bowl floor","coordinate":"y",
                       "appliesWhen":{"member":"shape","words":["bowl"]}}]}
                  """
                      .formatted(
                          "a".repeat(64),
                          shape,
                          bowl ? "-64" : "null",
                          bowl
                              ? """
                              {"start":{"line":0,"character":0},"end":{"line":0,"character":1}}
                              """
                              : "null"));
      var panel = inspector(channel, "piece.ae", outcome -> fail()).inspector();
      try {
        ReviewScreenshotTest.shoot(
            "conditional-landform-inspector-" + shape, theme, panel, new Dimension(340, 430));
        SwingUtilities.invokeAndWait(
            () -> assertEquals(bowl, named(panel, "field-floor", JTextField.class) != null));
      } finally {
        SwingUtilities.invokeAndWait(panel::dispose);
      }
    }
  }

  @Test
  void changePrintsAgainstItsSnapshotAndAppliesThePrintersTextAsOneUndoStep() throws Exception {
    var original = Files.readString(ROOT.resolve("fixtures/test-extension/site/piece.ae"));
    Files.writeString(directory.resolve("piece.ae"), original);
    var next = original.replace("1/6", "2/7");
    var channel = new Channel();
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var fixture = inspector(channel, "piece.ae", applied::complete);
    SwingUtilities.invokeAndWait(() -> {
      var grade = named(fixture.inspector(), "field-grade", JTextField.class);
      // An unrelated server notification starts another read of the same source.
      fixture.inspector().refresh();
      grade.setText("2/7");
      grade.postActionEvent();
    });
    assertEquals(1, channel.prints.get());
    assertEquals("2/7", channel.params.get("value"));
    assertEquals("grade", channel.params.get("member"));
    assertEquals(
        Map.of("path", "piece.ae", "start", Map.of("line", 0L, "character", 0L)),
        channel.params.get("target"));
    assertEquals(64, ((String) channel.params.get("snapshot")).length());
    assertEquals(original, Files.readString(directory.resolve("piece.ae")));
    SwingUtilities.invokeAndWait(fixture.inspector()::refresh);
    channel.printed.complete(printReply(original, next, "2/7"));
    var edit =
        assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
    assertEquals(next, Files.readString(directory.resolve("piece.ae")));
    assertTrue(edit.undo().isEmpty());
    assertEquals(original, Files.readString(directory.resolve("piece.ae")));
    assertTrue(edit.redo().isEmpty());
    assertEquals(next, Files.readString(directory.resolve("piece.ae")));
    SwingUtilities.invokeAndWait(fixture.inspector()::dispose);
  }

  @Test
  void undoAndRedoInACommittedLevelFieldChangeTheDesignAndRefreshTheField() throws Exception {
    var file = directory.resolve("piece.ae");
    String original = "landform sample {\n  floor = -60\n}\n";
    String next = original.replace("-60", "-61");
    Files.writeString(file, original);
    var level = new AtomicInteger(-60);
    var channel = new Channel(LANDFORM);
    channel.members =
        () ->
            Json.parse(
                """
                {"compile":1,"snapshot":"%s","versions":{},"stale":false,
                  "element":{"name":"sample","kind":"landform","component":"earthworks"},
                  "members":[{"name":"floor","type":"INTEGER","presence":"required","words":null,
                    "fields":null,"value":%d,"range":{"start":{"line":1,"character":10},
                    "end":{"line":1,"character":13}},"label":"Bowl floor","coordinate":"y"},
                    {"name":"interval","type":"INTEGER","presence":"optional","words":null,
                    "fields":null,"value":null,"range":null,"label":"Bench interval",
                    "inherits":"bench_every","inheritedValue":6}]}
                """
                    .formatted("a".repeat(64), level.get()));
    var applied = new CompletableFuture<WorkspaceEditApplier.Applied>();
    var inspector = new AtomicReference<ElementInspector>();
    var form =
        inspector(
                channel,
                "piece.ae",
                outcome ->
                    applied.complete(assertInstanceOf(WorkspaceEditApplier.Applied.class, outcome)),
                id -> {
                  var edit = applied.getNow(null);
                  assertNotNull(edit, "The design edit must have been applied first");
                  switch (id) {
                    case "edit.undo-workspace-edit" -> {
                      assertTrue(edit.undo().isEmpty());
                      level.set(-60);
                    }
                    case "edit.redo-workspace-edit" -> {
                      assertTrue(edit.redo().isEmpty());
                      level.set(-61);
                    }
                    default -> fail(id);
                  }
                  inspector.get().refresh();
                })
            .inspector();
    inspector.set(form);
    channel.printed.complete(printReply(original, next, "-61"));
    try {
      SwingUtilities.invokeAndWait(() -> {
        var field = named(form, "field-floor", JTextField.class);
        field.selectAll();
        field.replaceSelection("-59");
        key(field, "edit.undo");
        assertEquals(0, channel.prints.get(), "Uncommitted typing never goes to design undo");
        field.setText("-61");
        field.postActionEvent();
      });
      applied.get(5, TimeUnit.SECONDS);
      assertEquals(next, Files.readString(file));
      assertEquals(-61L, channel.params.get("value"));
      level.set(-61);
      SwingUtilities.invokeAndWait(() -> fieldHistoryKey(form, "floor", "-61", "edit.undo"));
      assertEquals(original, Files.readString(file));
      SwingUtilities.invokeAndWait(() -> roundTripFloorDraft(form));
      assertEquals(original, Files.readString(file), "The design redo is still available");
      SwingUtilities.invokeAndWait(() -> fieldHistoryKey(form, "interval", "6", "edit.redo"));
      assertEquals(next, Files.readString(file));
      SwingUtilities.invokeAndWait(() -> fieldHistoryKey(form, "interval", "6", "edit.undo"));
      assertEquals(original, Files.readString(file));
      SwingUtilities.invokeAndWait(() -> fieldHistoryKey(form, "floor", "-60", "edit.redo"));
      assertEquals(next, Files.readString(file));
      SwingUtilities.invokeAndWait(
          () -> assertEquals("-61", named(form, "field-floor", JTextField.class).getText()));
      assertEquals(1, channel.prints.get());
    } finally {
      SwingUtilities.invokeAndWait(form::dispose);
    }
  }

  private static void fieldHistoryKey(
      ElementInspector form, String member, String spelling, String action) {
    var field = named(form, "field-" + member, JTextField.class);
    assertEquals(spelling, field.getText());
    key(field, action);
  }

  private static void roundTripFloorDraft(ElementInspector form) {
    var floor = named(form, "field-floor", JTextField.class);
    assertEquals("-60", floor.getText());
    floor.setCaretPosition(floor.getText().length());
    floor.replaceSelection("0");
    key(floor, "edit.undo");
    assertEquals("-60", floor.getText());
    key(floor, "edit.redo");
    assertEquals("-600", floor.getText());
    key(floor, "edit.undo");
    assertEquals("-60", floor.getText());
  }

  private static void key(JTextField field, String id) {
    var stroke = Actions.get(id).keyStroke();
    assertTrue(
        SwingUtilities.processKeyBindings(
            new KeyEvent(
                field, KeyEvent.KEY_PRESSED, 0, stroke.getModifiers(), stroke.getKeyCode(), 'z')));
  }

  @Test
  void refusalAppearsAtTheEditedFieldAndLockedLibrariesNeverSendPrint() throws Exception {
    var channel = new Channel();
    var fixture = inspector(channel, "piece.ae", outcome -> fail());
    SwingUtilities.invokeAndWait(() -> {
      var grade = named(fixture.inspector(), "field-grade", JTextField.class);
      grade.setText("1/7");
      grade.postActionEvent();
    });
    assertEquals(1, channel.prints.get());
    channel.printed.completeExceptionally(
        new ServeRefusal(-32602, "Invalid value", Map.of("member", "grade", "type", "NUMBER")));
    SwingUtilities.invokeAndWait(() -> {
      var message = fixture.inspector().recoveryDetails();
      assertNotNull(message);
      var action = named(message, "designMessageAction", JButton.class);
      assertEquals("Go to setting", action.getText());
      assertEquals("inspector.recover-setting", action.getActionCommand());
      assertEquals("1/7", named(fixture.inspector(), "field-grade", JTextField.class).getText());
      action.doClick(0);
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("sample", fixture.selection().current());
      assertEquals("1/6", named(fixture.inspector(), "field-grade", JTextField.class).getText());
      assertEquals(1, channel.prints.get());
      fixture.inspector().dispose();
    });
    var lockedChannel = new Channel();
    var locked =
        inspector(
            lockedChannel, ".ae/libraries/" + "a".repeat(64) + "/piece.ae", outcome -> fail());
    var refusal = new CompletableFuture<String>();
    SwingUtilities.invokeAndWait(() -> {
      var grade = named(locked.inspector(), "field-grade", JTextField.class);
      assertNotNull(grade);
      assertFalse(grade.isEnabled());
      assertEquals("1/6", grade.getText());
      assertFalse(locked.inspector().canRunFormAction("inspector.addSetting"));
      assertFalse(locked.inspector().canRunFormAction("inspector.redraw"));
      assertFalse(locked.inspector().canRunFormAction("inspector.pickLevel"));
      locked
          .inspector()
          .commit(
              new ShapeId("grade", -1, null),
              new MemberValue.NumberValue("2/7"),
              () -> true,
              refusal::complete);
      locked.inspector().dispose();
    });
    assertEquals("piece.ae is in a locked library and can’t be edited here.", refusal.get());
    assertEquals(0, lockedChannel.prints.get());
  }

  @Test
  void changedDragTextIsRefusedBeforeAndAfterPrintAndLateSelectionCannotApply() throws Exception {
    for (int scenario = 0; scenario < 3; scenario++) {
      var channel = new Channel();
      var applies = new AtomicInteger();
      var fixture = inspector(channel, "piece.ae", outcome -> applies.incrementAndGet());
      var unchanged = new AtomicBoolean(scenario != 0);
      var done = new CompletableFuture<String>();
      SwingUtilities.invokeAndWait(() ->
          fixture
              .inspector()
              .commit(
                  new ShapeId("grade", -1, null),
                  new MemberValue.NumberValue("2/7"),
                  unchanged::get,
                  done::complete));
      if (scenario != 0) {
        if (scenario == 1) unchanged.set(false);
        else SwingUtilities.invokeAndWait(() -> fixture.selection().select(null));
        channel.printed.complete(printReply("original\n", "printed\n", "2/7"));
      }
      assertNotNull(done.get(5, TimeUnit.SECONDS));
      assertEquals(scenario == 0 ? 0 : 1, channel.prints.get());
      assertEquals(0, applies.get());
      SwingUtilities.invokeAndWait(fixture.inspector()::dispose);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void prepareFailureKeepsTheInputAndRetriesOnlyTheMatchingValue(Theme theme) throws Exception {
    var channel = new Channel();
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var fixture = inspector(channel, "piece.ae", applied::complete, id -> fail(id), theme);
    Files.writeString(directory.resolve("piece.ae"), "original\n");
    channel.retryPrint = new CompletableFuture<>();
    SwingUtilities.invokeAndWait(() -> {
      var grade = named(fixture.inspector(), "field-grade", JTextField.class);
      grade.setText("2/7");
      grade.postActionEvent();
      assertNull(named(fixture.inspector(), "inspectorSavingEdit", JTextArea.class));
    });
    channel.printed.completeExceptionally(
        new ServeRefusal(-32012, "Raw worker failure <raw>", Map.of("attempt", 1L)));
    SwingUtilities.invokeAndWait(() -> {
      var inspector = fixture.inspector();
      assertNull(named(inspector, "inspectorSavingEdit", JTextArea.class));
      assertEquals("2/7", named(inspector, "field-grade", JTextField.class).getText());
      var message = inspector.recoveryDetails();
      assertNotNull(message);
      var headline = named(message, "designMessageText", JTextArea.class);
      assertFalse(headline.getText().contains("Raw worker failure"));
      var raw = named(message, "designMessageRaw", JTextArea.class);
      assertFalse(raw.isVisible());
      var retry = named(message, "designMessageAction", JButton.class);
      assertEquals("Retry", retry.getText());
      assertEquals("inspector.retry-edit", retry.getActionCommand());
      named(message, "designMessageDetails", JToggleButton.class).doClick(0);
      assertTrue(raw.isVisible());
      assertEquals(
          "Raw worker failure <raw>", Json.object(Json.parse(raw.getText())).get("message"));
      var copy = named(message, "designMessageCopy", JButton.class);
      assertTrue(copy.isFocusable());
      assertEquals("edit.copy", copy.getActionCommand());
      capture(inspector, "inspector-edit-retry-" + theme.id() + ".png");

      retry.doClick(0);
      assertEquals(2, channel.prints.get());
      assertEquals("2/7", channel.params.get("value"));
    });
    channel.retryPrint.complete(printReply("original\n", "printed\n", "2/7"));
    assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(fixture.inspector()::dispose);
  }

  @Test
  void editingARefusedValueMakesTheOldRetryInert() throws Exception {
    var channel = new Channel();
    var fixture = inspector(channel, "piece.ae", outcome -> fail());
    SwingUtilities.invokeAndWait(() -> {
      var grade = named(fixture.inspector(), "field-grade", JTextField.class);
      grade.setText("2/7");
      grade.postActionEvent();
    });
    channel.printed.completeExceptionally(new ServeRefusal(-32012, "Refused", Map.of()));
    SwingUtilities.invokeAndWait(() -> {
      var inspector = fixture.inspector();
      var oldRetry = named(inspector.recoveryDetails(), "designMessageAction", JButton.class);
      named(inspector, "field-grade", JTextField.class).setText("3/7");
      oldRetry.doClick(0);
      assertEquals(1, channel.prints.get());
      assertNotNull(inspector.recoveryUnavailable("inspector.retry-edit"));
      assertNull(inspector.recoveryUnavailable("inspector.recover-setting"));
      inspector.dispose();
    });
  }

  @Test
  void unrelatedEngineUpdatesDoNotRefetchOrReplaceTheForm() throws Exception {
    var channel = new Channel();
    var fixture = inspector(channel, "piece.ae", outcome -> fail());
    try {
      var panel = fixture.inspector();
      var field = ExtensionUiFixture.edt(() -> named(panel, "field-grade", JTextField.class));
      int members = channel.memberLoads.get(), settings = channel.settingsLoads.get();
      SwingUtilities.invokeAndWait(() -> {
        for (int i = 0; i < 20; i++) panel.refreshFromLanguage();
        assertEquals(members, channel.memberLoads.get());
        assertEquals(settings, channel.settingsLoads.get());
        assertSame(field, named(panel, "field-grade", JTextField.class));
        panel.refresh();
      });
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(members + 1, channel.memberLoads.get());
        assertSame(
            field,
            named(panel, "field-grade", JTextField.class),
            "Equal returned values should not replace live controls");
      });
    } finally {
      SwingUtilities.invokeAndWait(fixture.inspector()::dispose);
    }
  }

  @Test
  void siteSettingsRetryReloadsTheFailedTabWithoutOpeningTheElementChooser() throws Exception {
    var channel = new Channel();
    var fixture = inspector(channel, "piece.ae", outcome -> fail(), id -> fail(id));
    SwingUtilities.invokeAndWait(() -> {
      channel.failSettings = true;
      named(fixture.inspector(), "inspectorTabs", JTabbedPane.class).setSelectedIndex(1);
      fixture.inspector().refresh();
    });
    SwingUtilities.invokeAndWait(() -> {
      var inspector = fixture.inspector();
      var action = named(inspector.recoveryDetails(), "designMessageAction", JButton.class);
      assertEquals("Retry", action.getText());
      assertEquals("inspector.retry-settings", action.getActionCommand());
      int requests = channel.settingsLoads.get();
      action.doClick(0);
      assertEquals(requests + 1, channel.settingsLoads.get());
      assertEquals("sample", fixture.selection().current());
    });
    SwingUtilities.invokeAndWait(() -> {
      assertNull(fixture.inspector().recoveryDetails());
      fixture.inspector().dispose();
    });
  }

  private static void capture(ElementInspector inspector, String filename) {
    try {
      var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(output);
      var image = new BufferedImage(420, 360, BufferedImage.TYPE_INT_ARGB);
      inspector.setSize(image.getWidth(), image.getHeight());
      layout(inspector);
      var grade = named(inspector, "field-grade", JTextField.class);
      var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, grade);
      var gradePosition = SwingUtilities.convertPoint(grade, 0, 0, viewport.getView());
      viewport.setViewPosition(
          new Point(0, Math.max(0, gradePosition.y - viewport.getHeight() / 2)));
      var graphics = image.createGraphics();
      try {
        inspector.printAll(graphics);
      } finally {
        graphics.dispose();
      }
      ImageIO.write(image, "png", output.resolve(filename).toFile());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  private static void layout(Container parent) {
    parent.doLayout();
    for (var child : parent.getComponents()) if (child instanceof Container nested) layout(nested);
  }

  private static <T extends Component> T named(Component component, String name, Class<T> type) {
    if (name.equals(component.getName()) && type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    return null;
  }
}
