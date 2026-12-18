package org.assemblyengine.studio.workspace.inspector;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Dimension;
import java.awt.event.FocusEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.MemberPresentation;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.shapes.ShapeDrawing;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.DescribedMenu;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.workspace.ReviewScreenshotTest;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The current address survives the Inspector's own edits: a real choice change in a real form,
/// written through the print and apply path, reloaded, and read back from the shared model.
class InspectorAddressTest {
  private static final String SNAPSHOT = "a".repeat(64);
  private static final String DESIGN =
      """
      landform sample {
        shape = %s
        points = [[0,-60,0],[10,-60,0],[0,-60,10]]
        floor = -64
      }
      """;

  @TempDir Path directory;

  /// A landform whose members follow the text of piece.ae, as the engine's reply would.
  private final class Channel implements ServeChannel {
    final CompletableFuture<Object> print = new CompletableFuture<>();
    int prints;

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      return switch (method) {
        case "ae/workspace/print" -> {
          prints++;
          assertEquals("shape", params.get("member"));
          assertEquals("bowl", params.get("value"));
          yield print;
        }
        case "ae/workspace/members" -> CompletableFuture.completedFuture(members());
        case "ae/workspace/settings" ->
            CompletableFuture.completedFuture(
                Map.of(
                    "compile",
                    1L,
                    "snapshot",
                    SNAPSHOT,
                    "versions",
                    Map.of(),
                    "stale",
                    false,
                    "groups",
                    List.of()));
        default -> throw new AssertionError(method);
      };
    }

    @Override
    public boolean notify(String method, Map<String, Object> params, Object key) {
      return false;
    }

    @Override
    public Runnable subscribe(String method, Consumer<Map<String, Object>> listener) {
      return () -> {};
    }

    private Object members() {
      try {
        String source = Files.readString(directory.resolve("piece.ae"));
        var lines = source.lines().toList();
        String shape = lines.get(1).substring("  shape = ".length());
        assertEquals(DESIGN.formatted(shape), source, "The member reply uses these source spans");
        return Json.parse(
            """
            {"compile":1,"snapshot":"%s","versions":{},"stale":false,
              "element":{"name":"sample","kind":"landform","component":"earthworks"},
              "members":[
                {"name":"shape","type":"CHOICE","presence":"required",
                 "words":["hill","ridge","bowl","valley"],"fields":null,"value":"%s",
                 "range":{"start":{"line":1,"character":10},"end":{"line":1,"character":%d}}},
                {"name":"points","type":"POSITIONS","presence":"required","words":null,
                 "fields":null,"value":[[0,-60,0],[10,-60,0],[0,-60,10]],
                 "range":{"start":{"line":2,"character":11},"end":{"line":2,"character":%d}},
                 "closedWhen":{"member":"shape","words":["hill","bowl"]}},
                {"name":"floor","type":"INTEGER","presence":"optional","words":null,
                 "fields":null,"value":-64,"label":"Bowl floor","coordinate":"y",
                 "range":{"start":{"line":3,"character":10},"end":{"line":3,"character":%d}},
                 "appliesWhen":{"member":"shape","words":["bowl"]}}]}
            """
                .formatted(
                    SNAPSHOT,
                    shape,
                    lines.get(1).length(),
                    lines.get(2).length(),
                    lines.get(3).length()));
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
    }
  }

  private Object printReply(String next) {
    var document = new LinkedHashMap<String, Object>();
    document.put("uri", directory.resolve("piece.ae").toUri().toString());
    document.put("version", null);
    return Map.of(
        "compile",
        1L,
        "snapshot",
        SNAPSHOT,
        "stale",
        false,
        "versions",
        Map.of(),
        "text",
        "bowl",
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
                                "start", Map.of("line", 0L, "character", 0L),
                                "end", Map.of("line", 4L, "character", 1L)),
                            "newText",
                            next.stripTrailing()))))));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void changingTheShapeChoiceKeepsTheCurrentAddress(Theme theme) throws Exception {
    var original = DESIGN.formatted("hill");
    var next = DESIGN.formatted("bowl");
    var file = directory.resolve("piece.ae");
    Files.writeString(file, original);

    var channel = new Channel();
    var shapes = new ElementShapes();
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var panel = edt(() -> openInspector(theme, channel, shapes, applied));
    var address = new ElementShapes.ShapeId("points", -1, null);
    try {
      SwingTestSignals.awaitState(() -> named(panel, "field-shape") != null, "the hill form");
      SwingUtilities.invokeAndWait(() -> {
        var floor = assertInstanceOf(JTextField.class, named(panel, "field-floor"));
        assertFalse(floor.isEnabled(), "A hill keeps the written floor inactive");
        chooseBowl(panel, shapes, address);
      });
      channel.print.complete(printReply(next));
      assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(5, TimeUnit.SECONDS));
      assertEquals(next, Files.readString(file));

      SwingUtilities.invokeAndWait(panel::refresh);
      SwingTestSignals.awaitState(
          () -> named(panel, "field-floor") instanceof JTextField floor && floor.isEnabled(),
          "the bowl floor field to become editable");
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(
            Optional.of(address), shapes.current(), "the address survives the choice change");
        assertNull(named(panel, "selection-addPoint"));
        assertNull(named(panel, "selection-redraw"));
        assertFloorRefusedBeforePrinting(panel, channel);
      });
      ReviewScreenshotTest.shoot(
          "address-kept-after-choice", theme, panel, new Dimension(340, 430));
    } finally {
      SwingUtilities.invokeAndWait(panel::dispose);
    }
  }

  private ElementInspector openInspector(
      Theme theme,
      Channel channel,
      ElementShapes shapes,
      CompletableFuture<WorkspaceEditApplier.Outcome> applied) {
    StudioTheme.install(theme);
    var selection = new ElementSelection();
    var applier = new WorkspaceEditApplier(directory, file -> Optional.empty());
    var panel =
        new ElementInspector(
            landformServer(),
            new SchematicView(),
            selection,
            new WorkspaceClient(channel),
            (edit, done) ->
                CompletableFuture.supplyAsync(() -> applier.apply(edit))
                    .whenComplete((outcome, failure) -> {
                      if (failure != null) {
                        applied.completeExceptionally(failure);
                        return;
                      }
                      SwingUtilities.invokeLater(() -> {
                        done.accept(outcome);
                        applied.complete(outcome);
                      });
                    }),
            id -> {});
    panel.configureShapes(shapes, new NoDrawing());
    panel.onMembers(selected -> {
      if (selected != null)
        shapes.rebuild(
            selected.members(), null, MemberPresentation.from(selected.members())::levelFields);
    });
    selection.select("sample");
    return panel;
  }

  private static LanguageServer landformServer() {
    var fallback = new UnavailableLanguageServer();
    var element =
        new LanguageServer.Element("sample", "landform", "earthworks", "piece.ae", 0, 12, null);
    return (LanguageServer)
        Proxy.newProxyInstance(
            LanguageServer.class.getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elements" -> List.of(element);
                  default -> method.invoke(fallback, args);
                });
  }

  private static void chooseBowl(
      ElementInspector panel, ElementShapes shapes, ElementShapes.ShapeId address) {
    assertEquals(Optional.of(address), shapes.current());
    DescribedMenu<?> choice = assertInstanceOf(DescribedMenu.class, named(panel, "field-shape"));
    var combo = choice.combo();
    var gained = new FocusEvent(combo, FocusEvent.FOCUS_GAINED);
    for (var listener : combo.getFocusListeners()) listener.focusGained(gained);
    assertEquals(Optional.of(address), shapes.current(), "focusing the picker moves nothing");
    assertNull(named(panel, "selection-addPoint"));
    DescribedMenu.Option<?> bowl = null;
    for (int index = 0; index < combo.getItemCount(); index++) {
      var option = combo.getItemAt(index);
      if ("bowl".equals(option.value())) bowl = option;
    }
    assertNotNull(bowl, "Bowl is offered by the shape picker");
    combo.setSelectedItem(bowl);
  }

  private static void assertFloorRefusedBeforePrinting(ElementInspector panel, Channel channel) {
    var floor = assertInstanceOf(JTextField.class, named(panel, "field-floor"));
    var refusal = assertInstanceOf(JTextComponent.class, named(panel, "refusal-floor"));
    for (var invalid : List.of("x", "y")) {
      floor.setText(invalid);
      floor.postActionEvent();
      assertEquals("Enter a whole number.", refusal.getText());
    }
    floor.setText("-58");
    floor.postActionEvent();
    assertEquals("Level -58 can’t be reached. Reachable levels: -64 to -60.", refusal.getText());
    var row = SwingUtilities.getAncestorOfClass(FormRow.class, floor);
    assertNotNull(row);
    assertFalse(
        Arrays.stream(row.getComponents())
            .anyMatch(child ->
                child instanceof JLabel label
                    && label.isVisible()
                    && label.getText().contains("Enter a value from")),
        "The reachable levels are already explained below this row");
    assertEquals(1, channel.prints, "Only the earlier choice change reached the printer");
  }

  private static final class NoDrawing implements ShapeDrawing {
    public void redraw(ElementShapes.ShapeId id) {}

    public void add(String member) {}

    public String pickReason(ElementShapes.ShapeId id) {
      return null;
    }

    public String addReason(String member) {
      return null;
    }

    public void pickLevel(ElementShapes.LevelId id) {}

    public String pickLevelReason(ElementShapes.LevelId id) {
      return null;
    }

    @Override
    public LevelCheck reachableLevels(ElementShapes.LevelId id) {
      assertEquals(new ElementShapes.LevelId("floor", -1, null), id);
      return new LevelCheck(true, new Contributions.LevelRange(-64, -60));
    }

    public void changeHeight(ElementShapes.ShapeId id) {}

    public String changeHeightReason(ElementShapes.ShapeId id) {
      return null;
    }

    public void addPoint(ElementShapes.ShapeId id) {}

    public String addPointReason(ElementShapes.ShapeId id) {
      return null;
    }
  }
}
