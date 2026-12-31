package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.demo.RecordedServe;
import org.assemblyengine.studio.json.Json;
import org.junit.jupiter.api.Test;

class TestExtensionContractTest {
  static final String COMPONENT = "fixture.test";
  static final Target TARGET = Target.of("piece.ae", new WorkspaceEdit.Position(0, 0));

  static Path fixture() {
    return StubChannel.root().resolve("fixtures/test-extension");
  }

  static void writeWorldRecording(Path world, Path directory, List<String> exchanges)
      throws IOException {
    // Keep the Engine's exact relative paths without capturing a machine-specific temporary root.
    String root = world.toRealPath().toUri().toString();
    Files.createDirectories(directory);
    Files.write(
        directory.resolve("observed.jsonl"),
        exchanges.stream().map(line -> line.replace(root, "file:///test_site/")).toList());
  }

  static <T> T get(CompletableFuture<T> future) throws Exception {
    return future.get(120, TimeUnit.SECONDS);
  }

  @Test
  void recordedResponsesUseTheSameClientsAndValidationAsTheRuntime() throws Exception {
    assertContract(new RecordedServe(fixture().resolve("recordings")), "");
  }

  @Test
  void recordedWorldResponsesUseQualifiedNamesAndAssemblyPaths() throws Exception {
    assertContract(new RecordedServe(fixture().resolve("recordings/world")), "bay/");
  }

  @Test
  void lockedComponentDeclaresItsIsolatedStudioPart() throws Exception {
    assertStudioPart(fixture().resolve("site"));
  }

  static void assertStudioPart(Path site) throws Exception {
    boolean world = Files.exists(site.resolve("world.ae"));
    var lock = Json.object(Json.read(site.resolve(world ? "world.lock" : "ae.lock")));
    var digest = (String) Json.object(lock.get("components")).get(COMPONENT);
    var jar =
        site.resolve(
            (world ? ".ae-world" : ".ae")
                + "/components/"
                + digest.substring("sha256:".length())
                + ".jar");
    assertEquals(
        digest,
        "sha256:"
            + HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar))));
    try (var component = new ZipFile(jar.toFile())) {
      var metadata =
          Json.object(
              Json.parse(
                  new String(
                      component.getInputStream(component.getEntry("component.json")).readAllBytes(),
                      StandardCharsets.UTF_8)));
      assertEquals("fixture.test.Entry", metadata.get("entry"));
      assertEquals(
          "fixture.test.authoring.Tools", Json.object(metadata.get("authoring")).get("entry"));
      // The fixture asks for the solve of everything out of date, which is new in 2.0.0.
      // LockedModulesTest keeps a copy compiled against 1.6.0.
      assertEquals(
          java.util.Map.of("api", "2.0.0", "entry", "fixture.test.studio.Studio"),
          Json.object(metadata.get("studio")));
      assertNotNull(component.getEntry("META-INF/assembly/authoring.jar"));
      var studio = component.getEntry("META-INF/assembly/studio.jar");
      assertNotNull(studio);
      var names = new ArrayList<String>();
      try (var nested = new ZipInputStream(component.getInputStream(studio))) {
        for (var entry = nested.getNextEntry(); entry != null; entry = nested.getNextEntry())
          names.add(entry.getName());
      }
      assertEquals(List.of("fixture/test/studio/Studio.class"), names);
      assertNull(component.getEntry("fixture/test/studio/Studio.class"));
    }
  }

  static ToolClient.Session assertContract(ServeChannel channel, String prefix) throws Exception {
    var workspace = new WorkspaceClient(channel);
    var members = get(workspace.members(prefix + "piece.ae", new WorkspaceEdit.Position(0, 0)));
    assertMembers(members, prefix);
    assertSettings(get(workspace.settings()), prefix);
    assertPrintedBox(workspace, members.retained().snapshot(), prefix);
    var tools = new ToolClient(channel);
    assertToolCatalog(get(tools.list()));
    assertEquals(
        List.of(
            new JobClient.Solver(COMPONENT, "link", List.of("test_link")),
            new JobClient.Solver(COMPONENT, "trace", List.of("test_piece"))),
        get(new JobClient(channel).list()));
    var session =
        get(
            tools.begin(
                COMPONENT,
                "reshape",
                Target.of(prefix + "piece.ae", new WorkspaceEdit.Position(0, 0))));
    assertReshapeSession(session);
    return session;
  }

  private static void assertMembers(WorkspaceClient.Members members, String prefix) {
    assertEquals(
        new WorkspaceClient.ElementRef(
            prefix.isEmpty() ? "sample" : "bay.sample", "test_piece", COMPONENT),
        members.element());
    assertFalse(members.retained().stale());
    assertEquals(64, members.retained().snapshot().length());
    assertEquals(
        List.of("box", "points", "mode", "grade", "supports", "clearance"),
        members.members().stream().map(Member::name).toList());
    assertEquals(
        List.of(
            MemberType.BOX,
            MemberType.POSITIONS,
            MemberType.CHOICE,
            MemberType.NUMBER,
            MemberType.RECORDS,
            MemberType.INTEGER),
        members.members().stream().map(Member::type).toList());
    assertEquals(
        new MemberValue.BoxValue(new Span(new Point(2, 3, 4), new Point(6, 3, 8))),
        value(members.members(), "box"));
    assertEquals(
        new MemberValue.PositionsValue(List.of(new Point(2, 4, 4), new Point(6, 4, 8))),
        value(members.members(), "points"));
    assertEquals(new MemberValue.TextValue("bridge"), value(members.members(), "mode"));
    assertEquals(new MemberValue.NumberValue("1/6"), value(members.members(), "grade"));
    assertEquals(List.of("surface", "tunnel", "bridge"), members.members().get(2).words());
    var records = (MemberValue.RecordsValue) value(members.members(), "supports");
    assertEquals(2, records.rows().size());
    assertEquals(new MemberValue.IntegerValue(4), records.rows().get(1).get("height"));
    assertEquals(new MemberValue.TextValue("ribbed"), records.rows().get(1).get("style"));
    assertEquals(java.util.Map.of("solution", SolveState.ABSENT), members.solved());
    assertEquals(
        List.of("placement", "support_details"),
        members.groups().stream().map(WorkspaceClient.PresentationGroup::id).toList());
    assertEquals(Optional.of("Route type"), members.presentation().get("mode").label());
    assertEquals(
        Optional.of(new MemberValue.IntegerValue(4)),
        members.presentation().get("clearance").defaultValue());
    assertEquals(Optional.of("Support post"), members.presentation().get("supports").singular());
    assertEquals(
        Optional.of("Footing depth"),
        members.presentation().get("supports").fields().get("depth").label());
  }

  private static void assertSettings(WorkspaceClient.Settings settings, String prefix) {
    assertEquals(
        List.of("test_settings"),
        settings.groups().stream().map(WorkspaceClient.SettingsGroup::group).toList());
    var group = settings.groups().getFirst();
    assertEquals(prefix + "settings.ae", group.block().orElseThrow().path());
    assertEquals(new MemberValue.NumberValue("0.5"), value(group.members(), "scale"));
    assertEquals(new MemberValue.TextValue("smooth"), value(group.members(), "finish"));
  }

  private static void assertPrintedBox(WorkspaceClient workspace, String snapshot, String prefix)
      throws Exception {
    var printed =
        get(
            workspace.print(
                WorkspaceClient.PrintRequest.set(
                        new WorkspaceClient.ElementTarget(
                            prefix + "piece.ae", new WorkspaceEdit.Position(0, 0)),
                        "box",
                        new MemberValue.BoxValue(new Span(new Point(2, 3, 4), new Point(6, 4, 8))))
                    .at(snapshot)));
    var printedFile =
        assertInstanceOf(WorkspaceEdit.FileEdit.class, printed.edit().changes().getFirst());
    assertEquals(1L, printedFile.version());
    assertTrue(printedFile.edits().getFirst().newText().contains("max = [6, 4, 8]"));
  }

  private static void assertToolCatalog(List<ToolClient.ToolInfo> tools) {
    assertEquals(
        List.of(
            new ToolClient.ToolInfo(
                COMPONENT,
                "reshape",
                List.of("test_piece"),
                List.of(
                    new ToolClient.HandleSpec(
                        "points", List.of(ToolClient.Axis.X, ToolClient.Axis.Z), 1000)),
                List.of(new ToolClient.PickSpec("anchors", List.of("test_piece"), 1, 2)),
                List.of(new ToolClient.RangeSpec("height"))),
            // Handles-only: the Engine supplies its session from the BOX member alone.
            new ToolClient.ToolInfo(
                COMPONENT,
                "resize",
                List.of("test_piece"),
                List.of(
                    new ToolClient.HandleSpec(
                        "box", List.of(ToolClient.Axis.X, ToolClient.Axis.Z), 1000)),
                List.of(),
                List.of()),
            // Nothing to drag: a road and two stations along it.
            new ToolClient.ToolInfo(
                COMPONENT,
                "span",
                List.of("test_span"),
                List.of(),
                List.of(new ToolClient.PickSpec("road", List.of("test_piece"), 1, 1)),
                List.of(new ToolClient.RangeSpec("deck")))),
        tools);
  }

  private static void assertReshapeSession(ToolClient.Session session) {
    assertFalse(session.session().isBlank());
    assertEquals(
        List.of("points", "points"),
        session.handles().stream().map(ToolClient.HandlePoint::handle).toList());
    assertEquals(
        List.of(0L, 1L), session.handles().stream().map(ToolClient.HandlePoint::index).toList());
    assertEquals(
        List.of(new Point(2000, 4000, 4000), new Point(6000, 4000, 8000)),
        session.handles().stream().map(ToolClient.HandlePoint::position).toList());
    assertEquals(
        List.of(
            new ToolClient.OverlayOutline(
                List.of(
                    new Point(2, 3, 4), new Point(6, 3, 4), new Point(6, 3, 8), new Point(2, 3, 8)),
                true,
                ToolClient.OverlayStyle.GUIDE),
            new ToolClient.OverlayLine(
                List.of(new Point(2, 4, 4), new Point(6, 4, 8)), ToolClient.OverlayStyle.PROPOSED)),
        session.overlay());
    assertEquals(
        List.of(new ToolClient.PickState("anchors", List.of("test_piece"), 1, 2, List.of())),
        session.picks());
    assertEquals(
        List.of(new ToolClient.RangeState("height", java.util.Optional.empty())), session.ranges());
  }

  private static MemberValue value(List<Member> members, String name) {
    return members.stream()
        .filter(member -> name.equals(member.name()))
        .findFirst()
        .orElseThrow()
        .written()
        .orElseThrow()
        .value();
  }
}
