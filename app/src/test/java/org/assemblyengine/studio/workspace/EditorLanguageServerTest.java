package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EditorLanguageServerTest {
  @TempDir Path root;

  @Test
  void syncAndGuardFormatting() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
    Files.writeString(root.resolve("site.ae"), "before\n");
    Files.writeString(root.resolve("other.ae"), "other\n");
    var calls = new ArrayList<String>();
    var replies = new ArrayDeque<CompletableFuture<Object>>();
    var fallback = new UnavailableLanguageServer();
    var connectionGeneration = new java.util.concurrent.atomic.AtomicLong();
    LanguageServer server =
        (LanguageServer)
            Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) -> {
                  switch (method.getName()) {
                    case "openDocument", "changeDocument", "saveDocument", "closeDocument" -> {
                      calls.add(method.getName() + ":" + (args.length > 1 ? args[1] : args[0]));
                      return null;
                    }
                    case "connectionGeneration" -> {
                      return connectionGeneration.get();
                    }
                    case "request" -> {
                      calls.add(args[0] + ":" + ((Map<?, ?>) args[1]).get("position"));
                      var future = new CompletableFuture<Object>();
                      replies.add(future);
                      return future;
                    }
                    default -> {
                      return method.invoke(fallback, args);
                    }
                  }
                });
    var operations = new SessionOperations();
    var ref = new AtomicReference<EditorPanel>();
    var opened = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          new EditorPanel(
              DemoSite.openLocal(root), ignored -> {}, ignored -> null, operations, server);
      ref.set(panel);
      panel.onStateChanged(() -> {
        if (panel.currentFile() != null) opened.countDown();
      });
      panel.open(Path.of("site.ae"));
    });
    assertTrue(opened.await(5, TimeUnit.SECONDS));
    var panel = ref.get();
    var area = find(panel, RSyntaxTextArea.class);
    assertNotNull(area);
    SwingUtilities.invokeAndWait(() -> {
      area.setCaretPosition(0);
      area.replaceSelection("x");
      panel.formatDocument();
      area.replaceSelection("y");
    });
    var edit =
        List.of(
            Map.of(
                "range",
                Map.of(
                    "start",
                    Map.of("line", 0, "character", 0),
                    "end",
                    Map.of("line", 1, "character", 0)),
                "newText",
                "formatted\n"));
    replies.remove().complete(edit);
    SwingUtilities.invokeAndWait(() -> assertEquals("xybefore\n", area.getText()));
    SwingUtilities.invokeAndWait(() -> {
      panel.formatDocument();
      operations.setFormatLocked(true);
    });
    replies.remove().complete(edit);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("xybefore\n", area.getText());
      operations.setFormatLocked(false);
    });
    SwingUtilities.invokeAndWait(() -> {
      panel.formatDocument();
      area.setEditable(false);
    });
    replies.remove().complete(edit);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("xybefore\n", area.getText());
      area.setEditable(true);
    });
    SwingUtilities.invokeAndWait(panel::formatDocument);
    replies.remove().complete(edit);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("formatted\n", area.getText());
      area.undoLastAction();
      assertEquals("xybefore\n", area.getText());
    });
    var partial =
        Map.of(
            "range",
            Map.of(
                "start",
                Map.of("line", 0, "character", 0),
                "end",
                Map.of("line", 0, "character", 1)),
            "newText",
            "bad");
    for (var bad :
        List.of(
            List.of(partial),
            List.of(edit.get(0), edit.get(0)),
            List.of(
                Map.of(
                    "range",
                    Map.of(
                        "start",
                        Map.of("line", 0, "character", 0),
                        "end",
                        Map.of("line", 1.5, "character", 0)),
                    "newText",
                    "bad")))) {
      SwingUtilities.invokeAndWait(panel::formatDocument);
      replies.remove().complete(bad);
      SwingUtilities.invokeAndWait(() -> assertEquals("xybefore\n", area.getText()));
    }
    SwingUtilities.invokeAndWait(() -> area.setText("😀\r\n"));
    for (int badColumn : List.of(1, 3)) {
      SwingUtilities.invokeAndWait(panel::formatDocument);
      replies
          .remove()
          .complete(
              List.of(
                  Map.of(
                      "range",
                      Map.of(
                          "start",
                          Map.of("line", 0, "character", 0),
                          "end",
                          Map.of("line", 0, "character", badColumn)),
                      "newText",
                      "bad")));
      SwingUtilities.invokeAndWait(() -> assertEquals("😀\r\n", area.getText()));
    }
    SwingUtilities.invokeAndWait(() -> area.setText("xybefore\n"));
    assertTrue(calls.stream().anyMatch(s -> s.equals("openDocument:before\n")));
    assertTrue(calls.stream().anyMatch(s -> s.equals("changeDocument:xybefore\n")));
    var shown = new AtomicReference<LanguageServer.Completions>();
    SwingUtilities.invokeAndWait(() -> {
      panel.completionDisplayForTest((editor, result) -> shown.set(result));
      panel.complete();
      assertNull(shown.get());
    });
    replies.remove().complete(List.of(Map.of("label", "example")));
    SwingUtilities.invokeAndWait(
        () -> assertEquals("example", shown.get().items().get(0).insert()));

    var delivery = new AtomicReference<Runnable>();
    var loading = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel.diagnosticDeliveryForTest(callback -> {
        delivery.set(callback);
        loading.countDown();
      });
      panel.definition();
    });
    replies
        .remove()
        .complete(
            Map.of(
                "uri",
                root.toRealPath().resolve("other.ae").toUri().toString(),
                "range",
                Map.of(
                    "start",
                    Map.of("line", 0, "character", 1),
                    "end",
                    Map.of("line", 0, "character", 2))));
    assertTrue(loading.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      area.setCaretPosition(0);
      delivery.get().run();
      assertEquals(Path.of("site.ae"), panel.currentFile());
    });
    var invalidDelivered = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      panel.diagnosticDeliveryForTest(callback -> {
        delivery.set(callback);
        invalidDelivered.countDown();
      });
      panel.definition();
    });
    replies
        .remove()
        .complete(
            Map.of(
                "uri",
                root.toRealPath().resolve("other.ae").toUri().toString(),
                "range",
                Map.of(
                    "start",
                    Map.of("line", 0, "character", 0),
                    "end",
                    Map.of("line", 0, "character", 99))));
    assertTrue(invalidDelivered.await(5, TimeUnit.SECONDS));
    SwingUtilities.invokeAndWait(() -> {
      delivery.get().run();
      assertEquals(Path.of("site.ae"), panel.currentFile());
    });
    SwingUtilities.invokeAndWait(panel::definition);
    replies
        .remove()
        .complete(
            Map.of(
                "uri",
                root.toRealPath().resolve("other.ae").toUri().toString(),
                "range",
                Map.of(
                    "start",
                    Map.of("line", 0.5, "character", 0),
                    "end",
                    Map.of("line", 0, "character", 1))));
    SwingUtilities.invokeAndWait(() -> assertEquals(Path.of("site.ae"), panel.currentFile()));
    SwingUtilities.invokeAndWait(() -> {
      panel.languageLocationChoiceForTest(choices -> {
        connectionGeneration.incrementAndGet();
        return choices[0];
      });
      panel.references();
    });
    var place =
        Map.of(
            "uri",
            root.toRealPath().resolve("other.ae").toUri().toString(),
            "range",
            Map.of(
                "start",
                Map.of("line", 0, "character", 0),
                "end",
                Map.of("line", 0, "character", 1)));
    replies.remove().complete(List.of(place, place));
    SwingUtilities.invokeAndWait(() -> assertEquals(Path.of("site.ae"), panel.currentFile()));

    var shownReference = new AtomicReference<Object>();
    SwingUtilities.invokeAndWait(() -> {
      panel.languageLocationChoiceForTest(choices -> {
        assertEquals(1, choices.length);
        var rendered = EditorPanel.languageLocationsList(choices);
        var row =
            rendered
                .getCellRenderer()
                .getListCellRendererComponent(rendered, choices[0], 0, false, false);
        assertEquals(
            "other.ae:1:1",
            ((javax.swing.JComponent) row).getAccessibleContext().getAccessibleName());
        shownReference.set(choices[0]);
        return null;
      });
      panel.references();
    });
    replies.remove().complete(List.of(place));
    SwingUtilities.invokeAndWait(() -> {
      assertNotNull(shownReference.get(), "a single reference still asks before navigating");
      assertEquals(Path.of("site.ae"), panel.currentFile());
    });
    Path outside = Files.createTempFile("studio-outside-", ".ae");
    try {
      SwingUtilities.invokeAndWait(panel::definition);
      replies
          .remove()
          .complete(
              Map.of(
                  "uri",
                  outside.toUri().toString(),
                  "range",
                  Map.of(
                      "start",
                      Map.of("line", 0, "character", 0),
                      "end",
                      Map.of("line", 0, "character", 0))));
      SwingUtilities.invokeAndWait(() -> assertEquals(Path.of("site.ae"), panel.currentFile()));
    } finally {
      Files.deleteIfExists(outside);
    }
    var contextMenu = new AtomicReference<JPopupMenu>();
    SwingUtilities.invokeAndWait(() -> {
      panel.bindActions(
          new ActionContext() {
            public void run(String id) {
              assertEquals("go.hover", id);
              panel.hover();
            }

            public String commandLine(String id) {
              return null;
            }

            public void status(String text) {}
          });
      area.select(0, 4);
      contextMenu.set(panel.contextMenuAt(panel.selectedEditor(), 2, new Point()));
    });
    for (var method : List.of("hover", "definition", "references")) {
      assertTrue(
          calls.stream()
              .anyMatch(s ->
                  s.startsWith("textDocument/" + method + ":")
                      && s.contains("character=2")
                      && s.contains("line=0")));
    }
    replies.remove().complete(place);
    replies.remove().complete(List.of());
    replies.remove().complete(Map.of("contents", Map.of("value", "Member documentation.")));
    SwingUtilities.invokeAndWait(() -> {
      var menu = contextMenu.get();
      assertTrue(item(menu, "go.definition").isEnabled());
      assertFalse(item(menu, "go.references").isEnabled());
      assertNotNull(item(menu, "go.references").getToolTipText());
      var hover = item(menu, "go.hover");
      assertTrue(hover.isEnabled());
      hover.doClick();
      assertEquals(4, area.getCaretPosition());
      assertEquals(0, area.getSelectionStart());
      assertTrue(replies.isEmpty(), "The context command should use the reply it already has");
    });

    var saved = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> panel.saveCurrent(outcome -> saved.countDown()));
    assertTrue(saved.await(5, TimeUnit.SECONDS));
    assertTrue(calls.stream().anyMatch(s -> s.startsWith("saveDocument:")));
    assertEquals("xybefore\n", Files.readString(root.resolve("site.ae")));
    SwingUtilities.invokeAndWait(panel::dispose);
    assertTrue(calls.stream().anyMatch(s -> s.startsWith("closeDocument:")));
  }

  private static JMenuItem item(JPopupMenu menu, String id) {
    return Arrays.stream(menu.getComponents())
        .filter(JMenuItem.class::isInstance)
        .map(JMenuItem.class::cast)
        .filter(item -> id.equals(item.getClientProperty("studio.actionId")))
        .findFirst()
        .orElseThrow();
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }
}
