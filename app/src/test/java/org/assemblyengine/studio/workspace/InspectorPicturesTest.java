package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The window's picture lookup, given to an Inspector the test builds, asks a loaded extension for
/// pictures with the selected element's kind and the setting's name, never the element's name, and
/// the lookup is given the element's component. The Inspector is wired here as the window wires its
/// own, so the window's Inspector is not itself checked.
class InspectorPicturesTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));

  @TempDir Path temporary;

  @Test
  void aSpanTypeSettingIsAskedAboutByTheElementsKind() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    var view = opened.view();
    var asked = new ArrayList<String>();
    var components = new HashSet<String>();
    var loaded = new CompletableFuture<Void>();
    var inspector = new ElementInspector[1];
    try {
      ExtensionUiFixture.edt(() -> {
        // The fixture's own loaded module, so ExtensionWorkspace finds its pictures.
        var context = view.extensionSession().loadedModules().getFirst().context();
        context.pictures(
            new Contributions.ElementPictures() {
              @Override
              public boolean pictures(String kind, String member) {
                asked.add(kind + "." + member);
                return kind.equals("test_span") && member.equals("type");
              }

              @Override
              public Optional<Contributions.Picture> picture(String element) {
                return Optional.of(
                    new Contributions.Picture(
                        2,
                        1,
                        List.of(
                            new Contributions.Picture.Stroke(
                                List.of(
                                    new Contributions.Picture.Point(0, 0),
                                    new Contributions.Picture.Point(2, 1))))));
              }
            });
        var selection = new ElementSelection();
        inspector[0] =
            new ElementInspector(
                language(),
                new SchematicView(),
                selection,
                new WorkspaceClient(new Channel()),
                (edit, done) -> {},
                id -> {},
                true);
        inspector[0].elementPictures((component, kind, member) -> {
          components.add(component);
          return view.extensions().pictures(component, kind, member);
        });
        inspector[0].onMembers(members -> {
          if (members != null) loaded.complete(null);
        });
        selection.select("bridge");
        return null;
      });
      loaded.get(5, TimeUnit.SECONDS);
      ExtensionUiFixture.edt(() -> {
        assertTrue(asked.contains("test_span.type"), () -> "asked: " + asked);
        assertEquals(Set.of("fixture.test"), components);
        var picker = find(inspector[0], "field-type", PicturePicker.class);
        assertNotNull(picker, "the span's type is picked from pictures");
        assertEquals("flat_beam", picker.value());
        return null;
      });
    } finally {
      ExtensionUiFixture.edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private LanguageServer language() {
    var fallback = new UnavailableLanguageServer();
    var elements =
        List.of(
            new LanguageServer.Element(
                "bridge", "test_span", "fixture.test", "spans.ae", 0, 4, null),
            new LanguageServer.Element(
                "flat_beam", "test_span_type", "fixture.test", "types.ae", 0, 4, null),
            new LanguageServer.Element(
                "deep_haunch", "test_span_type", "fixture.test", "types.ae", 5, 9, null));
    return (LanguageServer)
        Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] {LanguageServer.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "state" -> LanguageServer.State.READY;
                  case "elements" -> elements;
                  default -> method.invoke(fallback, args);
                });
  }

  /// Answers the members of a `test_span` element named bridge, whose type is flat_beam.
  private static final class Channel implements ServeChannel {
    final RecordedServe recorded =
        new RecordedServe(ROOT.resolve("fixtures/test-extension/recordings"));

    @Override
    public CompletableFuture<Object> request(String method, Map<String, Object> params) {
      if (method.equals("ae/workspace/members")) {
        var type = new LinkedHashMap<String, Object>();
        type.put("fields", null);
        type.put("name", "type");
        type.put("presence", "required");
        type.put(
            "range",
            Map.of(
                "start", Map.of("line", 1L, "character", 9L),
                "end", Map.of("line", 1L, "character", 18L)));
        type.put("type", "ELEMENT");
        type.put("value", "flat_beam");
        type.put("words", null);
        var reply = new LinkedHashMap<String, Object>();
        reply.put("compile", 1L);
        reply.put(
            "element", Map.of("component", "fixture.test", "kind", "test_span", "name", "bridge"));
        reply.put("members", List.of(type));
        reply.put("snapshot", "a".repeat(64));
        reply.put("solved", Map.of("solution", "absent"));
        reply.put("stale", false);
        reply.put("versions", Map.of());
        return CompletableFuture.completedFuture(reply);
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

  private static <T extends Component> T find(Component component, String name, Class<T> type) {
    if (name.equals(component.getName()) && type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, name, type);
        if (found != null) return found;
      }
    return null;
  }
}
