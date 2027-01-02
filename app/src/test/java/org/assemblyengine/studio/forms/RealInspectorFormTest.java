package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.lsp.EngineWaits;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.WorldServeFixture;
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
    var root = WorldServeFixture.convert(ae, buildSite());
    var site = DemoSite.openWorld(WorldServeFixture.scope(ae, root).inspection());
    try (var server = WorldServeFixture.connect(ae, root)) {
      for (var file : List.of(Path.of("world.ae"), Path.of("bay/assembly.ae")))
        server.openDocument(file, Files.readString(root.resolve(file)));
      EngineWaits.await(
          server,
          () ->
              server.completedDesignCheck().filter(LanguageServer.DesignCheck::bound).isPresent()
                  && server.designCurrent(),
          "the design to bind");
      var client = new WorkspaceClient(ServeChannel.over(server));

      var piece = elementForm(client, "bay/piece.ae");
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
              new WorkspaceClient.GroupTarget(settings.group()),
              "bay/settings.ae",
              settings.members());
      editAndUndo(site, client, siteSettings, "scale", "1/6");
      editAndUndo(site, client, elementForm(client, "bay/shed.ae"), "adopt", null);
    }
  }

  @Test
  void rowsWithRequiredFieldsAreAddedFilledInChangedAndRemovedWithoutAnIncompleteSave()
      throws Exception {
    var ae = RUNTIME.resolve("ae");
    assumeTrue(Files.isExecutable(ae), "pinned runtime absent at " + ae);
    var root = WorldServeFixture.convert(ae, buildSite());
    var file = root.resolve("bay/settings.ae");
    var before = Files.readString(file);
    var site = DemoSite.openWorld(WorldServeFixture.scope(ae, root).inspection());
    try (var server = WorldServeFixture.connect(ae, root)) {
      for (var each : List.of(Path.of("world.ae"), Path.of("bay/assembly.ae")))
        server.openDocument(each, Files.readString(root.resolve(each)));
      var page = new SettingsForm(site, server);
      page.read();

      page.choose("extras");
      page.press("add-extras");
      assertEquals(before, Files.readString(file), "An unfinished row writes nothing.");
      page.type("field-extras-0-block", "minecraft:stone");
      assertTrue(Files.readString(file).contains("block = \"minecraft:stone\""));
      page.type("field-extras-0-block", "minecraft:dirt");
      var oneRow = Files.readString(file);
      assertTrue(oneRow.contains("block = \"minecraft:dirt\""));
      assertFalse(oneRow.contains("minecraft:stone"));

      page.press("add-extras");
      assertEquals(oneRow, Files.readString(file));
      page.press("remove-extras-1");
      assertEquals(oneRow, Files.readString(file));

      page.choose("trims");
      page.press("add-trims");
      page.type("field-trims-0-block", "minecraft:stone");
      assertEquals(oneRow, Files.readString(file), "The second field is still missing.");
      page.type("field-trims-0-edge", "minecraft:andesite");
      var both = Files.readString(file);
      assertTrue(both.contains("edge = \"minecraft:andesite\""));
      page.press("remove-trims-0");
      assertFalse(Files.readString(file).contains("andesite"));
      assertEquals(List.of(), page.refusals);
    }
  }

  /// The form of Assembly settings over a real engine. Each save is printed, applied and read back
  /// before the next step, as the page does it.
  private static final class SettingsForm {
    private final DemoSite site;
    private final LanguageServer server;
    private final WorkspaceClient client;
    private final List<String> refusals = new java.util.ArrayList<>();
    private final java.util.concurrent.atomic.AtomicReference<MemberForm> form =
        new java.util.concurrent.atomic.AtomicReference<>();
    private CompletableFuture<Boolean> save;

    SettingsForm(DemoSite site, LanguageServer server) {
      this.site = site;
      this.server = server;
      client = new WorkspaceClient(ServeChannel.over(server));
    }

    void read() throws Exception {
      EngineWaits.await(
          server,
          () ->
              server.completedDesignCheck().filter(LanguageServer.DesignCheck::bound).isPresent()
                  && server.designCurrent(),
          "the design to bind");
      var group = client.settings().get(30, TimeUnit.SECONDS).groups().getFirst();
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        form.set(
            MemberForm.siteSettings(
                group.members(),
                new MemberForm.References(List.of()),
                null,
                (name, next, current, done) -> submit(group.group(), name, next, done),
                id -> form.get().runAction(id),
                MemberPresentation.from(group),
                group.effective(),
                List.of(),
                (values, current, done) -> {
                  throw new AssertionError("The group has no required setting.");
                },
                null,
                form.get(),
                true));
      });
    }

    private void submit(
        String group,
        String name,
        Optional<org.assemblyengine.studio.serve.MemberValue> next,
        java.util.function.Consumer<MemberForm.Submission> done) {
      var saved = new CompletableFuture<Boolean>();
      save = saved;
      client
          .print(
              new WorkspaceClient.PrintRequest(
                  new WorkspaceClient.GroupTarget(group), name, next, Optional.empty()))
          .thenApplyAsync(result ->
              new WorkspaceEditApplier(site, path -> Optional.empty(), new java.util.HashSet<>())
                  .apply(result.edit()))
          .whenComplete((outcome, failure) ->
              SwingUtilities.invokeLater(() -> {
                boolean applied = outcome instanceof WorkspaceEditApplier.Applied;
                if (!applied) refusals.add(name + " " + next + ": " + outcome + " " + failure);
                done.accept(
                    applied ? MemberForm.Submission.APPLIED : MemberForm.Submission.NOT_APPLIED);
                saved.complete(applied);
              }));
    }

    private void step(Runnable action) throws Exception {
      save = null;
      SwingUtilities.invokeAndWait(action);
      // A held edit rebuilds the rows on the next turn.
      SwingUtilities.invokeAndWait(() -> {});
      if (save == null) return;
      assertTrue(save.get(30, TimeUnit.SECONDS), () -> String.join("\n", refusals));
      server.watchedFilesChanged();
      read();
    }

    void choose(String setting) throws Exception {
      step(() -> {
        named(form.get(), "addSiteSetting", javax.swing.AbstractButton.class).doClick(0);
        var search = named(form.get(), "settingSearch", JTextField.class);
        search.setText(setting);
        named(form.get(), "unsetSettings", javax.swing.JList.class).setSelectedIndex(0);
        search.getActionMap().get("ENTER").actionPerformed(null);
      });
    }

    void press(String name) throws Exception {
      step(() -> {
        var button = named(form.get(), name, javax.swing.AbstractButton.class);
        assertNotNull(button, name);
        assertTrue(button.isEnabled(), name);
        button.doClick(0);
      });
    }

    void type(String name, String text) throws Exception {
      step(() -> {
        var field = named(form.get(), name, JTextField.class);
        assertNotNull(field, name);
        field.setText(text);
        field.postActionEvent();
      });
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

  private record PrintableForm(
      WorkspaceClient.PrintTarget target, String file, List<Member> members) {}

  private static PrintableForm elementForm(WorkspaceClient client, String file) throws Exception {
    var start = new WorkspaceEdit.Position(0, 0);
    var members = client.members(file, start).get(30, TimeUnit.SECONDS);
    return new PrintableForm(
        new WorkspaceClient.ElementTarget(file, start), file, members.members());
  }

  private static void editAndUndo(
      DemoSite site, WorkspaceClient client, PrintableForm printedForm, String member, String value)
      throws Exception {
    var file = printedForm.file();
    var original = Files.readString(site.root().resolve(file));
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
                                new WorkspaceEditApplier(
                                        site, path -> Optional.empty(), new java.util.HashSet<>())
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
    var result = applied.get(30, TimeUnit.SECONDS);
    var edit = assertInstanceOf(WorkspaceEditApplier.Applied.class, result, result::toString);
    assertEquals(Optional.ofNullable(value), printed.get().text());
    if (value == null)
      assertFalse(Files.readString(site.root().resolve(file)).contains(member + " ="));
    else assertTrue(Files.readString(site.root().resolve(file)).contains(member + " = " + value));
    if (value != null && value.matches("[a-z_]+"))
      assertFalse(Files.readString(site.root().resolve(file)).contains("\"" + value + "\""));
    assertTrue(edit.undo().isEmpty());
    assertEquals(original, Files.readString(site.root().resolve(file)));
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
