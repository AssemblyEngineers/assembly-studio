package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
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
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The current address survives the Inspector's own edits: a real choice change in a real form,
/// written through the print and apply path, reloaded, and read back from the shared model.
class InspectorAddressTest {
  @TempDir Path directory;

  /// A landform whose members follow the text of piece.ae, as the engine's reply would.
  private final class Channel implements ServeChannel {
    CompletableFuture<Object> print = new CompletableFuture<>();
    int prints;

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      if (method.equals("ae/workspace/print")) {
        prints++;
        return print;
      }
      if (method.equals("ae/workspace/members"))
        return CompletableFuture.completedFuture(members());
      return CompletableFuture.completedFuture(
          Json.parse(
              "{\"compile\":1,\"snapshot\":\""
                  + "a".repeat(64)
                  + "\",\"versions\":{},\"stale\":false}"));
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
        boolean bowl = Files.readString(directory.resolve("piece.ae")).contains("bowl");
        return Json.parse(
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
                    bowl ? "bowl" : "hill",
                    bowl ? "-64" : "null",
                    bowl
                        ? "{\"start\":{\"line\":0,\"character\":0},\"end\":{\"line\":0,\"character\":1}}"
                        : "null"));
      } catch (java.io.IOException failure) {
        throw new java.io.UncheckedIOException(failure);
      }
    }
  }

  private Object printReply(String original, String next) {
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
                                "end", Map.of("line", 1L, "character", 0L)),
                            "newText",
                            next))))));
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void changingTheShapeChoiceKeepsTheCurrentAddress(Theme theme) throws Exception {
    var original = "landform sample { shape = \"hill\" }\n";
    var next = "landform sample { shape = \"bowl\" floor = -64 }\n";
    Files.writeString(directory.resolve("piece.ae"), original);
    var channel = new Channel();
    var shapes = new ElementShapes();
    var loaded = new CompletableFuture<Void>();
    var inspector = new CompletableFuture<ElementInspector>();
    var fallback = new UnavailableLanguageServer();
    var element =
        new LanguageServer.Element("sample", "landform", "earthworks", "piece.ae", 0, 12, null);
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
    var applied = new CompletableFuture<Void>();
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
                            done.accept(outcome);
                            applied.complete(null);
                          })),
              id -> {});
      panel.configureShapes(shapes, new NoDrawing());
      panel.onMembers(selected -> {
        if (selected == null) return;
        shapes.rebuild(
            selected.members(), null, MemberPresentation.from(selected.members())::levelFields);
        loaded.complete(null);
      });
      inspector.complete(panel);
      selection.select("sample");
    });
    loaded.get(5, TimeUnit.SECONDS);
    var panel = inspector.get();
    var before = new ElementShapes.ShapeId("points", -1, null);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Optional.of(before), shapes.current());
      var choice = (DescribedMenu<?>) find(panel, "field-shape");
      var combo = choice.combo();
      var gained = new java.awt.event.FocusEvent(combo, java.awt.event.FocusEvent.FOCUS_GAINED);
      for (var listener : combo.getFocusListeners()) listener.focusGained(gained);
      assertEquals(Optional.of(before), shapes.current(), "focusing the picker moves nothing");
      assertNull(findOrNull(panel, "selection-addPoint"));
      DescribedMenu.Option<?> bowl = null;
      for (int index = 0; index < combo.getItemCount(); index++) {
        var option = combo.getItemAt(index);
        if ("bowl".equals(option.value())) bowl = option;
      }
      assertNotNull(bowl);
      combo.setSelectedItem(bowl);
    });
    channel.print.complete(printReply(original, next));
    applied.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(panel::refresh);
    Thread.sleep(500);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(Optional.of(before), shapes.current(), "the address survives the choice change");
      assertNull(findOrNull(panel, "selection-addPoint"));
      assertNull(findOrNull(panel, "selection-redraw"));
      var floor = (javax.swing.JTextField) find(panel, "field-floor");
      floor.setText("-58");
      floor.postActionEvent();
      var refusal = (javax.swing.text.JTextComponent) find(panel, "refusal-floor");
      assertEquals("Level -58 can't be reached. Reachable levels: -64 to -60.", refusal.getText());
      assertEquals(1, channel.prints, "Only the earlier choice change reached the printer");
    });
    ReviewScreenshotTest.shoot(
        "address-kept-after-choice", theme, panel, new java.awt.Dimension(340, 430));
    SwingUtilities.invokeAndWait(panel::dispose);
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
      return new LevelCheck(
          true, new org.assemblyengine.studio.api.Contributions.LevelRange(-64, -60));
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

  private static Component find(Component root, String name) {
    var found = findOrNull(root, name);
    assertNotNull(found, name);
    return found;
  }

  private static Component findOrNull(Component root, String name) {
    if (name.equals(root.getName())) return root;
    if (root instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findOrNull(child, name);
        if (found != null) return found;
      }
    return null;
  }
}
