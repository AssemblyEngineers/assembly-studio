package org.assemblyengine.studio.ui.kit;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.assemblyengine.studio.workspace.SwingTestSignals.onEdt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.event.ActionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
import org.assemblyengine.studio.schematic.SchematicView;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.ServeError;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.inspector.ElementInspector;
import org.assemblyengine.studio.workspace.site.ElementSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RealLibraryReferenceTest {
  @TempDir Path temp;

  @Test
  void installedElementsHaveAssemblyIdsAndTheInspectorPrintsTheirLocalNames() throws Exception {
    var ae = TestEngine.runtime().resolve("ae");
    assumeTrue(Files.isExecutable(ae), "Missing Engine runtime at " + ae);
    var site = buildWorld();
    try (var server = WorldServeFixture.connect(ae, site)) {
      server.openDocument(Path.of("world.ae"), Files.readString(site.resolve("world.ae")));
      EngineWaits.await(server, server::designCurrent, "the library and assembly to bind");
      var client = new WorkspaceClient(ServeChannel.over(server));
      var elements = server.elements();
      assertEquals(
          List.of("bay.imported", "bay.sample", "bay.target"),
          elements.stream().map(LanguageServer.Element::name).toList());
      assertTrue(elements.getFirst().path().startsWith(".ae-world/libraries/"));
      checkPrinter(client, elements);
      checkInspector(server, client, null);
      checkInspector(server, client, "imported");
      checkInspector(server, client, "bay.imported");
    }
  }

  private Path buildWorld() throws Exception {
    var site = temp.resolve("site");
    var library = Files.createDirectory(temp.resolve("library"));
    Files.writeString(library.resolve("library.json"), "{\"uses\":[\"fixture.test\"]}");
    Files.writeString(library.resolve("parts.ae"), "test_span imported {}\n");
    var log = temp.resolve("build.log");
    var build =
        new ProcessBuilder(
                "python3",
                TestEngine.projectRoot().resolve("fixtures/test-extension/build.py").toString(),
                "--runtime",
                TestEngine.runtime().toString(),
                "--world",
                "--site",
                site.toString(),
                "--library",
                library.toString())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    try {
      assertTrue(build.waitFor(120, TimeUnit.SECONDS), "Fixture build timed out");
      assertEquals(0, build.exitValue(), Files.readString(log));
    } finally {
      build.destroyForcibly();
    }
    Files.writeString(site.resolve("bay/target.ae"), "test_span target { carries = sample }\n");
    return site;
  }

  private static void checkPrinter(WorkspaceClient client, List<LanguageServer.Element> elements)
      throws Exception {
    var target =
        new WorkspaceClient.ElementTarget("bay/target.ae", new WorkspaceEdit.Position(0, 0));
    var members = client.members(target.path(), target.start()).get(20, TimeUnit.SECONDS);
    for (var element : elements) {
      var full =
          WorkspaceClient.PrintRequest.set(
                  target, "carries", new MemberValue.TextValue(element.name()))
              .at(members.retained().snapshot());
      var rejection =
          assertThrows(
              ExecutionException.class, () -> client.print(full).get(20, TimeUnit.SECONDS));
      assertInstanceOf(ServeError.Rejected.class, rejection.getCause());
      assertEquals("Invalid value", rejection.getCause().getMessage());
      var local = element.name().substring("bay.".length());
      var request =
          WorkspaceClient.PrintRequest.set(target, "carries", new MemberValue.TextValue(local))
              .at(members.retained().snapshot());
      assertEquals(Optional.of(local), client.print(request).get(20, TimeUnit.SECONDS).text());
    }
  }

  private static void checkInspector(LanguageServer server, WorkspaceClient client, String query)
      throws Exception {
    var proposal = new CompletableFuture<WorkspaceEdit>();
    var inspector =
        onEdt(() -> {
          StudioTheme.install(Theme.DARK);
          var selection = new ElementSelection();
          var pane =
              new ElementInspector(
                  server,
                  new SchematicView(),
                  selection,
                  client,
                  (edit, done) -> proposal.complete(edit),
                  action -> {},
                  false);
          pane.useAssemblySettings("bay");
          if (query == null)
            pane.elementPictures(
                (component, kind, member) -> Optional.of(name -> Optional.empty()));
          selection.select("bay.target");
          return pane;
        });
    try {
      awaitState(() -> named(inspector, "field-carries") != null, "the reference control");
      SwingUtilities.invokeAndWait(() -> {
        var control = named(inspector, "field-carries");
        if (query == null) {
          var tiles = assertInstanceOf(PicturePicker.class, control);
          assertEquals("bay.sample", tiles.value());
          assertEquals("bay.imported", tiles.choices().getFirst().name());
          tiles.tile(0).doClick();
        } else {
          var list = assertInstanceOf(ReferenceList.class, control);
          var search = (JTextField) list.createSearchPopup().getClientProperty("kit.search");
          search.setText(query);
          search.getActionMap().get("accept").actionPerformed(new ActionEvent(search, 0, ""));
        }
      });
      var edit = proposal.get(20, TimeUnit.SECONDS);
      var file = assertInstanceOf(WorkspaceEdit.FileEdit.class, edit.changes().getFirst());
      assertEquals("imported", file.edits().getFirst().newText());
    } finally {
      SwingUtilities.invokeAndWait(inspector::dispose);
    }
  }
}
