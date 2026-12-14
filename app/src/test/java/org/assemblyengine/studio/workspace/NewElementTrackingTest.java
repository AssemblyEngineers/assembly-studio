package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.demo.ScriptedElementsSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewElementTrackingTest {
  /// Review of journey 13: a check that failed leaves the engine's last good one, and a new element
  /// it read from a file renamed since was dropped as gone, but marked known first. Once the engine
  /// read the file under its new name the element was not new any more, and it was never named.
  @Test
  void aNewElementOfARenamedFileIsNamedOnceTheEngineReadsItWhereItIs(@TempDir Path temp)
      throws Exception {
    var root = WorkspaceTestSupport.copyDemoSite(temp, "neotrains-east");
    var scripted = ScriptedElementsSite.open(root);
    var view =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          return new WorkspaceView(scripted.site());
        });
    try {
      WorkspaceTestSupport.awaitLoaded(view);
      var template = onEdt(() -> scripted.site().lsp().elements().getFirst());
      // The engine's first check of the design as it is gives the site's elements.
      SwingUtilities.invokeAndWait(() -> scripted.report(List.of(), true));
      assertFalse(Files.exists(root.resolve("posts.ae")));
      SwingUtilities.invokeAndWait(
          () -> scripted.report(List.of(post(template, "posts.ae")), false));
      // The report's listeners are told on this thread, and anything they hand on is queued before
      // this read.
      assertEquals(
          java.util.Set.of(),
          onEdt(() -> view.view3dPane().newElementsForTest()),
          "an element of a file that is gone was named");

      Files.writeString(root.resolve("east.ae"), "");
      SwingUtilities.invokeAndWait(() -> scripted.report(List.of(post(template, "east.ae")), true));
      assertEquals(
          java.util.Set.of("east_post"),
          onEdt(() -> view.view3dPane().newElementsForTest()),
          "the element was not named once the engine read it under its new file name");
    } finally {
      SwingUtilities.invokeAndWait(view::dispose);
    }
  }

  /// A post the engine reports in `file`.
  private static LanguageServer.Element post(LanguageServer.Element template, String file) {
    return new LanguageServer.Element(
        "east_post",
        template.kind(),
        template.component(),
        file,
        0,
        3,
        new LanguageServer.Box(90_000, -64, 2, 90_000, -62, 2));
  }

  private static <T> T onEdt(Supplier<T> operation) throws Exception {
    var result = new AtomicReference<T>();
    SwingUtilities.invokeAndWait(() -> result.set(operation.get()));
    return result.get();
  }
}
