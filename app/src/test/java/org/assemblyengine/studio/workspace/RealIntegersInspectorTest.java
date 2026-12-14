package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.documents.WorkspaceEditApplier;
import org.assemblyengine.studio.forms.MemberForm;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LiveLanguageServer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;
import org.assemblyengine.studio.shapes.DesignAddress;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A list of whole numbers in the Inspector, against the real engine and Earthworks: a ridge's
/// `radius` reads as the list the design holds, an edit is printed by the engine, and the solve's
/// stops for a list of the wrong length and for a negative entry land on the field.
class RealIntegersInspectorTest {
  private static final Path ROOT = Path.of(System.getProperty("studio.root", "."));
  private static final String SPINE =
      """

      landform spine {
        shape = ridge
        points = [[4, 0, 5], [8, 0, 5], [8, 0, 9]]
        height = 1
        width = 2
        radius = [2, 3]
      }
      """;

  @TempDir Path temporary;

  @Test
  void aRidgesCornerRadiiReadEditAndStopAsTheEngineSays() throws Exception {
    var runtime = TestEngine.earthworksRuntime();
    var fixture =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AE_EARTHWORKS_FIXTURE",
                    ROOT.resolve("../assembly-earthworks/build/fixture").toString()));
    var ae = runtime.resolve("ae").toAbsolutePath().normalize();
    assumeTrue(
        Files.isExecutable(ae) && Files.isRegularFile(fixture.resolve("ae.lock")),
        "Build the Earthworks fixture using its pinned engine to read a ridge's radius");
    var site = temporary.resolve("site");
    copy(fixture, site);
    site = site.toRealPath();
    var grade = site.resolve("grade.ae");
    Files.writeString(
        grade, Files.readString(grade).replace("fits = [berm]", "fits = [berm, spine]") + SPINE);
    var original = Files.readString(grade);
    int line = original.lines().toList().indexOf("landform spine {");

    try (var server = new LiveLanguageServer(List.of(ae.toString(), "serve"), site)) {
      // The design file stays closed, so the printed edit is for the file on disk.
      server.openDocument(Path.of("site.ae"), Files.readString(site.resolve("site.ae")));
      long deadline = System.nanoTime() + Duration.ofSeconds(90).toNanos();
      while (server.status().isEmpty()
          || !"passed".equals(server.status().orElseThrow().checks().get("source"))) {
        if (server.status().filter(s -> "problems".equals(s.checks().get("source"))).isPresent())
          fail("The design did not compile: " + server.diagnostics());
        assertTrue(System.nanoTime() < deadline, () -> "compile did not pass: " + server.status());
        Thread.sleep(25);
      }
      var client = new WorkspaceClient(ServeChannel.over(server));
      var members =
          client.members("grade.ae", new WorkspaceEdit.Position(line, 0)).get(30, TimeUnit.SECONDS);
      var radius =
          members.members().stream()
              .filter(member -> member.name().equals("radius"))
              .findFirst()
              .orElseThrow();
      // Plant: dropping the engine's entries when the list is read fails here.
      assertEquals(MemberType.INTEGERS, radius.type());
      assertEquals(
          new MemberValue.IntegersValue(List.of(2L, 3L)), radius.written().orElseThrow().value());
      var facts = members.presentation().get("radius");
      assertEquals(Optional.of("Corner radius"), facts.singular());
      // Plant: parsing an INTEGERS bound as a list loses the per entry minimum.
      assertEquals(Optional.of(new MemberValue.IntegerValue(0)), facts.minimum());

      // The field shows the list as the design writes it, and an edit is printed by the engine.
      var target =
          new WorkspaceClient.ElementTarget("grade.ae", new WorkspaceEdit.Position(line, 0));
      assertEquals("[2, 3]", edit(site, client, target, members.members(), "[2]", "radius = [2]"));
      // Text that is not a list of whole numbers is refused at the field and never printed.
      var refusal = refused(members.members(), "[2, x]");
      assertEquals("Enter whole numbers separated by commas, such as [3, 0, 5].", refusal);

      // The solve's stops, as the engine reports them, go to the radius field.
      var wrongLength = solve(ae, site);
      assertTrue(wrongLength.subject().orElseThrow().row().isEmpty());
      assertTrue(
          wrongLength.reason().startsWith("Corner radii for spine hold 2 entries"),
          wrongLength.reason());
      Files.writeString(grade, original.replace("radius = [2, 3]", "radius = [-1]"));
      var negative = solve(ae, site);
      assertEquals(0, negative.subject().orElseThrow().row().getAsInt());
      assertTrue(
          negative.reason().startsWith("Corner radius 1 for spine is -1 blocks."),
          negative.reason());
      var negativeMembers =
          client.members("grade.ae", new WorkspaceEdit.Position(line, 0)).get(30, TimeUnit.SECONDS);
      var field = new DesignAddress("spine", new ShapeId("radius", -1, null));
      // Plant: treating an INTEGERS stop with no row as a collection drops it to the element.
      assertEquals(field, DesignMessages.stopAddress("spine", members, wrongLength));
      // Plant: addressing the entry's row, which the form has no control for, fails here.
      assertEquals(field, DesignMessages.stopAddress("spine", negativeMembers, negative));
    }
  }

  /// Types `text` into the radius field of a form over `members` and returns what the field showed
  /// before, once the engine's printed edit has been applied and undone.
  private static String edit(
      Path site,
      WorkspaceClient client,
      WorkspaceClient.PrintTarget target,
      List<org.assemblyengine.studio.serve.Member> members,
      String text,
      String written)
      throws Exception {
    var file = site.resolve("grade.ae");
    var before = Files.readString(file);
    var applied = new CompletableFuture<WorkspaceEditApplier.Outcome>();
    var shown = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var form =
          new MemberForm(
              members,
              List.of(),
              null,
              (name, next, current, done) ->
                  client
                      .print(new WorkspaceClient.PrintRequest(target, name, next, Optional.empty()))
                      .whenComplete((result, failure) -> {
                        if (failure != null) {
                          applied.completeExceptionally(failure);
                          return;
                        }
                        CompletableFuture.supplyAsync(() ->
                                new WorkspaceEditApplier(site, path -> Optional.empty())
                                    .apply(result.edit()))
                            .whenComplete((outcome, error) -> {
                              if (error != null) applied.completeExceptionally(error);
                              else applied.complete(outcome);
                            });
                      }),
              id -> {});
      var field = named(form, "field-radius", JTextField.class);
      assertNotNull(field, "a list of whole numbers has a direct edit control");
      shown.set(field.getText());
      field.setText(text);
      field.postActionEvent();
    });
    var edit =
        assertInstanceOf(WorkspaceEditApplier.Applied.class, applied.get(30, TimeUnit.SECONDS));
    assertTrue(Files.readString(file).contains(written), Files.readString(file));
    assertTrue(edit.undo().isEmpty());
    assertEquals(before, Files.readString(file));
    return shown.get();
  }

  private static String refused(List<org.assemblyengine.studio.serve.Member> members, String text)
      throws Exception {
    var printed = new ArrayList<String>();
    var said = new AtomicReference<String>();
    SwingUtilities.invokeAndWait(() -> {
      var form =
          new MemberForm(
              members, List.of(), null, (name, next, current, done) -> printed.add(name), id -> {});
      var field = named(form, "field-radius", JTextField.class);
      field.setText(text);
      field.postActionEvent();
      said.set(
          texts(form).stream().filter(t -> t.startsWith("Enter whole")).findFirst().orElse(null));
    });
    assertEquals(List.of(), printed, "refused text is never printed");
    return said.get();
  }

  /// The one stop of a solve of `grade` that stops, as the engine reports it.
  private static JobClient.Stop solve(Path ae, Path site) throws Exception {
    var process =
        new ProcessBuilder(
                ae.toString(),
                "--json",
                "solve",
                "grade",
                "--component",
                "earthworks",
                "--solver",
                "earthwork",
                "--snapshot",
                prefix(site.resolve(".ae/snapshots")),
                "--registry",
                prefix(site.resolve(".ae/registry")))
            .directory(site.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    try {
      var output = new String(process.getInputStream().readAllBytes());
      assertTrue(process.waitFor(180, TimeUnit.SECONDS));
      var last = output.strip().lines().reduce((a, b) -> b).orElseThrow();
      var event = Json.object(Json.parse(last));
      assertEquals("refused", event.get("event"), output);
      var result = JobClient.Result.ofStandalone(event.get("result"));
      assertEquals(JobClient.Outcome.STOPPED, result.outcome(), output);
      assertEquals(1, result.report().stops().size(), output);
      return result.report().stops().getFirst();
    } finally {
      process.destroyForcibly();
    }
  }

  private static List<String> texts(Component root) {
    var found = new ArrayList<String>();
    if (root instanceof javax.swing.JLabel label && label.getText() != null)
      found.add(label.getText());
    if (root instanceof javax.swing.text.JTextComponent text && !(root instanceof JTextField))
      found.add(text.getText());
    if (root instanceof Container container)
      for (var child : container.getComponents()) found.addAll(texts(child));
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

  private static String prefix(Path directory) throws Exception {
    try (Stream<Path> files = Files.list(directory)) {
      return files
          .map(p -> p.getFileName().toString())
          .filter(n -> n.endsWith(".json"))
          .findFirst()
          .orElseThrow()
          .substring(0, 8);
    }
  }

  private static void copy(Path from, Path to) throws Exception {
    try (Stream<Path> walk = Files.walk(from)) {
      for (var source : (Iterable<Path>) walk::iterator) {
        var relative = from.relativize(source);
        if (relative.startsWith(".ae/jobs") || relative.startsWith(".ae/plans")) continue;
        var target = to.resolve(relative.toString());
        if (Files.isDirectory(source)) Files.createDirectories(target);
        else Files.copy(source, target);
      }
    }
  }
}
