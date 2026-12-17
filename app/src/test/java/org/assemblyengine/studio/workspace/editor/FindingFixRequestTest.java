package org.assemblyengine.studio.workspace.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class FindingFixRequestTest {
  private static final Diagnostic FINDING =
      new Diagnostic(
          "site.ae",
          0,
          0,
          5,
          1,
          "AE3003",
          "wall",
          "invalid",
          "Unknown block",
          null,
          "Use a declared block.",
          "Replace block");

  enum StaleCause {
    DOCUMENT_VERSION,
    DIAGNOSTIC_REMOVED
  }

  @ParameterizedTest
  @EnumSource(StaleCause.class)
  void staleCodeActionsNeverStartAWorkspaceEdit(StaleCause cause, @TempDir Path directory)
      throws Exception {
    var root = directory.toRealPath();
    var file = root.resolve("site.ae");
    Files.writeString(file, "block\n");
    var versions = new AtomicReference<>(Map.of("site.ae", 1));
    var diagnostics = new AtomicReference<>(List.of(FINDING));
    var requested = new AtomicInteger();
    var response = new CompletableFuture<Object>();
    var fallback = new UnavailableLanguageServer();
    var server =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    switch (method.getName()) {
                      case "fileVersions" -> versions.get();
                      case "diagnostics" -> diagnostics.get();
                      case "request" -> {
                        assertEquals("textDocument/codeAction", args[0]);
                        requested.incrementAndGet();
                        yield response;
                      }
                      default -> method.invoke(fallback, args);
                    });

    var operations = new SessionOperations();
    var opened = new CountDownLatch(1);
    var editor = new AtomicReference<EditorPanel>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var panel =
          new EditorPanel(
              DemoSite.openLocal(root), ignored -> {}, ignored -> null, operations, server);
      editor.set(panel);
      panel.onStateChanged(() -> {
        if (panel.currentFile() != null && !panel.isBusy()) opened.countDown();
      });
      panel.open(Path.of("site.ae"));
    });
    try {
      assertTrue(opened.await(5, TimeUnit.SECONDS));
      var writes = new AtomicInteger();
      SwingUtilities.invokeAndWait(() -> {
        operations.onAvailabilityChanged(() -> {
          if (operations.writing()) writes.incrementAndGet();
        });
        editor.get().applyFindingFix(FINDING);
      });
      assertEquals(1, requested.get());
      if (cause == StaleCause.DOCUMENT_VERSION) versions.set(Map.of("site.ae", 2));
      else diagnostics.set(List.of());

      response.complete(List.of(validOffer(file)));
      SwingUtilities.invokeAndWait(() -> {
        assertEquals(0, writes.get());
        assertEquals("block\n", editor.get().selectedEditor().area().getText());
      });
      assertEquals("block\n", Files.readString(file));
    } finally {
      SwingUtilities.invokeAndWait(editor.get()::dispose);
    }
  }

  private static Map<String, Object> validOffer(Path file) {
    var range = FindingFix.range(FINDING);
    return Map.of(
        "kind", "quickfix",
        "title", FINDING.fixTitle(),
        "diagnostics",
            List.of(Map.of("code", FINDING.code(), "message", FINDING.message(), "range", range)),
        "edit",
            Map.of(
                "changes",
                Map.of(
                    file.toUri().toString(), List.of(Map.of("range", range, "newText", "stone")))));
  }
}
