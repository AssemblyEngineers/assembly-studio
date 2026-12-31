package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.UnavailableLanguageServer;
import org.assemblyengine.studio.workspace.inspector.DesignMessages;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NewDesignFileFindingTest {
  private static final String ID = "finding.move-block";

  @Test
  void theFindingForABlockInSiteAeOffersToMakeTheDesignFileItNames() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var asked = new ArrayList<String>();
      var opened = new ArrayList<Findings.Finding>();
      var messages =
          new DesignMessages(
              null,
              null,
              new UnavailableLanguageServer(),
              null,
              null,
              (address, id) -> {},
              null,
              null,
              opened::add);
      var misplaced =
          finding(
              "site.ae",
              "AE2002",
              "not_accepted",
              "Move this block to a design file, such as `platform.ae`.");
      // A window that creates no files, as in the recorded demo, keeps the way to the source.
      assertEquals("Go to source", messages.finding(misplaced).action().label());

      var listed = new ArrayList<Path>();
      var shown = new ArrayList<Path>();
      var moved = new ArrayList<Diagnostic>();
      messages.onNewDesignFile(
          (name, diagnostic) -> {
            asked.add(name);
            moved.add(diagnostic);
          },
          listed::contains,
          (file, diagnostic) -> {
            shown.add(file);
            moved.add(diagnostic);
          });
      var message = messages.finding(misplaced);
      assertEquals(ID, message.action().id());
      // The repair does what the engine's step says: it moves the block, not only makes a file.
      assertEquals("Move block…", message.action().label());
      assertEquals(
          "Move this block to a new design file, platform.ae", message.action().description());
      assertEquals("Go to source", message.secondary().label());
      message.action().run().run();
      assertEquals(List.of("platform.ae"), asked);
      assertEquals(List.of(misplaced.diagnostic()), moved);
      message.secondary().run().run();
      assertEquals(List.of(misplaced), opened);

      // Once the site has the file the engine names, the repair moves the block into it.
      listed.add(Path.of("platform.ae"));
      var there = messages.finding(misplaced);
      assertEquals(ID, there.action().id());
      assertEquals("Move block", there.action().label());
      assertEquals("Move this block to platform.ae", there.action().description());
      assertEquals("Go to source", there.secondary().label());
      there.action().run().run();
      assertEquals(List.of(Path.of("platform.ae")), shown);
      assertEquals(List.of(misplaced.diagnostic(), misplaced.diagnostic()), moved);
      assertEquals(List.of("platform.ae"), asked, "nothing new is asked for");
      // Another file of the site does not count as the one named.
      listed.set(0, Path.of("plots/platform.ae"));
      assertEquals(ID, messages.finding(misplaced).action().id());

      // A step that names no file still offers the move, with no name to start from.
      var unnamed =
          messages.finding(finding("site.ae", "AE2002", "not_accepted", "Move this block."));
      assertEquals("Move this block to a new design file", unnamed.action().description());
      unnamed.action().run().run();
      assertEquals(List.of("platform.ae", ""), asked);

      for (var other :
          List.of(
              finding("floor.ae", "AE2002", "not_accepted", "Add `x` to `uses` in `site.ae`."),
              finding("site.ae", "AE2002", "ambiguous", "Use one of them."),
              finding("site.ae", "AE2001", "several_site_blocks", "Remove this block.")))
        assertEquals("Go to source", messages.finding(other).action().label(), other.toString());
    });
  }

  @Test
  void onlyTheInspectedHeadersOfferMovesIntoTheSelectedAssembly(@TempDir Path root)
      throws Exception {
    root = root.toRealPath();
    Files.writeString(root.resolve("world.ae"), "world hall { format = 2 language = 1 }");
    Files.createDirectory(root.resolve("bay"));
    Files.createFile(root.resolve("bay/assembly.ae"));
    Files.createFile(root.resolve("bay/platform.ae"));
    Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(root.resolve(WorldFormat.FORMAT), WorldFormat.newDeclaration("hall", "bay"));
    var world =
        new WorldInspection.World(
            WorldFormat.read(root, "hall", "bay"),
            new WorldInspection.Assembly(
                "bay",
                "minecraft:overworld",
                new WorldInspection.Point(0, 0, 0),
                new WorldInspection.Point(1, 2, 3)),
            null);
    var site = DemoSite.openWorld(world);
    var messages =
        new DesignMessages(
            null,
            null,
            new UnavailableLanguageServer(),
            null,
            null,
            (address, id) -> {},
            null,
            null,
            f -> {});
    var moved = new ArrayList<Path>();
    var listed = new ArrayList<>(List.of(Path.of("other/platform.ae")));
    messages.onNewDesignFile(site, (name, d) -> {}, listed::contains, (file, d) -> moved.add(file));
    for (var header : List.of("world.ae", "bay/assembly.ae")) {
      var misplaced = finding(header, "AE2002", "not_accepted", "Move to `platform.ae`.");
      assertEquals("Move block…", messages.finding(misplaced).action().label());
      listed.add(Path.of("bay/platform.ae"));
      messages.finding(misplaced).action().run().run();
      assertEquals(List.of(Path.of("bay/platform.ae")), moved);
      moved.clear();
      listed.remove(Path.of("bay/platform.ae"));
    }
    for (var name :
        List.of(
            "site.ae",
            "other/assembly.ae",
            "bay/other/assembly.ae",
            "bay/world.ae",
            "bay/site.ae")) {
      var misplaced = finding(name, "AE2002", "not_accepted", "Move to `platform.ae`.");
      assertEquals("Go to source", messages.finding(misplaced).action().label(), name);
    }
    Files.createDirectory(root.resolve("other"));
    Files.createFile(root.resolve("other/assembly.ae"));
    for (var name : List.of("world.ae", "bay/assembly.ae")) {
      var misplaced = finding(name, "AE2002", "not_accepted", "Move to `platform.ae`.");
      assertEquals("Go to source", messages.finding(misplaced).action().label(), name);
    }
  }

  private static Findings.Finding finding(String file, String code, String cause, String step) {
    return Findings.fromDiagnostic(
        new Diagnostic(
            file, 4, 0, 5, 1, code, "name", cause, "A block cannot be here.", null, step, ""));
  }
}
