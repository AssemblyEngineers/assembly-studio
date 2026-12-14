package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.SegmentedChoice;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class RealInspectorFormTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final Path RUNTIME = TestEngine.runtime();
  @TempDir Path temporary;

  @Test
  void generatedMemberAndSettingsFormsUseTheRealPrinterAndUndoItsEdits() throws Exception {
    var ae = RUNTIME.resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var site = buildSite();
    try (var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), site)) {
      server.openDocument(Path.of("site.ae"), Files.readString(site.resolve("site.ae")));
      awaitSourceCheck(server);
      var client = new WorkspaceClient(ServeChannel.over(server));

      var piece = elementForm(client, "piece.ae");
      assertEquals(
          "1/6",
          piece.members().stream()
              .filter(member -> member.name().equals("grade"))
              .findFirst()
              .orElseThrow()
              .written()
              .orElseThrow()
              .value()
              .toJson());
      editAndUndo(site, client, piece, "grade", "2/7");
      editAndUndo(site, client, piece, "mode", "tunnel");

      var settings = client.settings().get(30, TimeUnit.SECONDS).groups().getFirst();
      var siteSettings =
          new PrintableForm(
              new WorkspaceClient.GroupTarget(settings.group()), "settings.ae", settings.members());
      editAndUndo(site, client, siteSettings, "scale", "1/6");
      editAndUndo(site, client, elementForm(client, "shed.ae"), "adopt", null);
    }
  }

  private Path buildSite() throws Exception {
    var site = temporary.resolve("site");
    var log = temporary.resolve("build.log");
    var build =
        new ProcessBuilder(
                "python3",
                ROOT.resolve("fixtures/test-extension/build.py").toString(),
                "--runtime",
                RUNTIME.toString(),
                "--site",
                site.toString())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    try {
      assertTrue(build.waitFor(120, TimeUnit.SECONDS), "fixture build timed out");
      assertEquals(0, build.exitValue(), () -> read(log));
    } finally {
      build.destroyForcibly();
    }
    Files.writeString(
        site.resolve("shed.ae"),
        """
        cells shed {
          box = { min = [40, 0, 40] max = [41, 1, 41] }
          block = "minecraft:stone"
          adopt = in_place
        }
        """);
    return site;
  }

  private static void awaitSourceCheck(LiveLanguageServer server) throws Exception {
    EngineWaits.await(
        server,
        () -> {
          String source = server.status().map(status -> status.checks().get("source")).orElse("");
          if ("problems".equals(source)) fail("Fixture source failed: " + server.diagnostics());
          return "passed".equals(source);
        },
        Duration.ofSeconds(90),
        () -> "compile did not pass: " + server.status());
  }

  private record PrintableForm(
      WorkspaceClient.PrintTarget target, String file, List<Member> members) {}

  private static PrintableForm elementForm(WorkspaceClient client, String file) throws Exception {
    var start = new WorkspaceEdit.Position(0, 0);
    var members = client.members(file, start).get(30, TimeUnit.SECONDS);
    return new PrintableForm(
        new WorkspaceClient.ElementTarget(file, start), file, members.members());
  }

  private static void editAndUndo(
      Path site, WorkspaceClient client, PrintableForm printedForm, String member, String value)
      throws Exception {
    var file = printedForm.file();
    var original = Files.readString(site.resolve(file));
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var printed = new CompletableFuture<WorkspaceClient.PrintResult>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var active = new java.util.concurrent.atomic.AtomicReference<MemberForm>();
      var form =
          new MemberForm(
              printedForm.members(),
              List.of(),
              null,
              (name, next, current, done) ->
                  client
                      .print(
                          new WorkspaceClient.PrintRequest(
                              printedForm.target(), name, next, Optional.empty()))
                      .whenComplete((result, failure) -> {
                        if (failure != null) {
                          printed.completeExceptionally(failure);
                          applied.completeExceptionally(failure);
                          return;
                        }
                        printed.complete(result);
                        CompletableFuture.supplyAsync(() ->
                                new WorkspaceEditApplier(site, path -> Optional.empty())
                                    .apply(result.edit()))
                            .whenComplete((outcome, error) -> {
                              if (error != null) applied.completeExceptionally(error);
                              else applied.complete(outcome);
                            });
                      }),
              id -> active.get().runAction(id));
      active.set(form);
      if (value == null) {
        var remove = named(form, "remove-" + member + "--1", javax.swing.JButton.class);
        assertNotNull(remove);
        remove.doClick();
      } else if (named(form, "field-" + member, Component.class)
          instanceof SegmentedChoice<?> choice) {
        var button =
            buttons(choice).stream()
                .filter(candidate -> !candidate.isSelected())
                .filter(candidate -> candidate.getText().toLowerCase().contains(value))
                .findFirst()
                .orElseThrow();
        button.doClick();
      } else if (named(form, "field-" + member, Component.class)
          instanceof org.assemblyengine.studio.ui.kit.DescribedMenu<?> menu) {
        for (int index = 0; index < menu.combo().getItemCount(); index++)
          if (value.equals(menu.combo().getItemAt(index).value()))
            menu.combo().setSelectedIndex(index);
      } else {
        var field = named(form, "field-" + member, JTextField.class);
        assertNotNull(field, "The written value has a direct edit control.");
        field.setText(value);
        field.postActionEvent();
      }
    });
    var edit =
        assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(30, TimeUnit.SECONDS));
    assertEquals(Optional.ofNullable(value), printed.get().text());
    if (value == null) assertFalse(Files.readString(site.resolve(file)).contains(member + " ="));
    else assertTrue(Files.readString(site.resolve(file)).contains(member + " = " + value));
    if (value != null && value.matches("[a-z_]+"))
      assertFalse(Files.readString(site.resolve(file)).contains("\"" + value + "\""));
    assertTrue(edit.undo().isEmpty());
    assertEquals(original, Files.readString(site.resolve(file)));
  }

  private static List<javax.swing.AbstractButton> buttons(Component component) {
    var found = new java.util.ArrayList<javax.swing.AbstractButton>();
    if (component instanceof javax.swing.AbstractButton button) found.add(button);
    if (component instanceof Container container)
      for (var child : container.getComponents()) found.addAll(buttons(child));
    return found;
  }

  private static <T extends Component> T named(Component component, String name, Class<T> type) {
    if (type.isInstance(component) && name.equals(component.getName())) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    return null;
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (java.io.IOException exception) {
      throw new java.io.UncheckedIOException(exception);
    }
  }
}
