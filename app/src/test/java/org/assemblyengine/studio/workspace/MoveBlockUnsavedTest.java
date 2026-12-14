package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MoveBlockUnsavedTest {
  @TempDir Path root;

  /// Move block saves the files it changes. A file with other unsaved edits would have them saved
  /// with the move, unasked, so unless the builder agreed to that in the dialog the move is refused
  /// with the reason the dialog gives, and nothing changes: no new file is made.
  @Test
  void aFileWithOtherUnsavedEditsIsNotMovedFrom() throws Exception {
    var relative = Path.of("site.ae");
    String original = "site sample {\n  language = 1\n}\n\ncells platform {\n}\n";
    Files.writeString(root.resolve(relative), original);
    var site = DemoSite.openLocal(root);
    var opened = new CompletableFuture<Void>();
    var panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var editor = new EditorPanel(site, ignored -> {}, ignored -> null);
          editor.onStateChanged(() -> {
            if (relative.equals(editor.currentFile())) opened.complete(null);
          });
          editor.open(relative);
          return editor;
        });
    try {
      opened.get(5, TimeUnit.SECONDS);
      var refused = new ArrayList<String>();
      var done = new ArrayList<Object>();
      edt(() -> {
        panel.selectedEditor().area().insert("// note\n", 0);
        assertTrue(panel.currentDirty());
        panel.moveBlock(
            new LanguageServer.Diagnostic(
                "site.ae", 4, 0, 5, 1, "AE2002", "platform", "not_accepted", "Move.", null),
            Path.of("platform.ae"),
            true,
            false,
            () -> false,
            refused::add,
            notSaved -> fail("nothing was moved"),
            done::add);
        return null;
      });
      assertEquals(
          java.util.List.of(
              "site.ae has unsaved edits. Moving the block saves both files, so those edits are"
                  + " saved too."),
          refused);
      assertTrue(done.isEmpty());
      assertEquals(original, Files.readString(root.resolve(relative)));
      assertFalse(Files.exists(root.resolve("platform.ae")));
    } finally {
      edt(() -> {
        panel.dispose();
        return null;
      });
    }
  }

  /// The dialog promised the move saves both files. When a save fails after the move is made, that
  /// is said instead, and the move's step is not taken as saved.
  @Test
  void aSaveThatFailsAfterTheMoveIsSaid() throws Exception {
    var relative = Path.of("site.ae");
    Files.writeString(root.resolve(relative), "site sample {\n  language = 1\n}\n");
    var site = DemoSite.openLocal(root);
    var opened = new CompletableFuture<Void>();
    var panel =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          var editor = new EditorPanel(site, ignored -> {}, ignored -> null);
          editor.onStateChanged(() -> {
            if (relative.equals(editor.currentFile())) opened.complete(null);
          });
          editor.open(relative);
          return editor;
        });
    try {
      opened.get(5, TimeUnit.SECONDS);
      // The move is in the tab; meanwhile something else wrote the file.
      edt(() -> {
        panel.selectedEditor().area().append("\n# moved here\n");
        return null;
      });
      Files.writeString(root.resolve(relative), "site sample {}\n");
      var notSaved = new CompletableFuture<String>();
      var done = new CompletableFuture<Object>();
      edt(() -> {
        panel.saveMoved(null, java.util.List.of(relative), notSaved::complete, done::complete);
        return null;
      });
      done.get(5, TimeUnit.SECONDS);
      assertEquals(
          "The block was moved, but Studio couldn't save site.ae because it changed on disk. Its"
              + " tab holds the move. Save it to keep the move on disk.",
          notSaved.getNow(null));
      assertEquals("site sample {}\n", Files.readString(root.resolve(relative)));
    } finally {
      edt(() -> {
        panel.dispose();
        return null;
      });
    }
  }
}
