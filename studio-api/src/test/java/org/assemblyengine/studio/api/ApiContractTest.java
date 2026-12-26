package org.assemblyengine.studio.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.jar.JarFile;
import org.junit.jupiter.api.Test;

class ApiContractTest {
  @Test
  void levelSettingsKeepMembersAndSiteGroupsIndependentOfFurtherEdits() {
    var values = new HashMap<>(Map.of("slope", "1/3"));
    var groups = new HashMap<String, Map<String, String>>();
    groups.put("terrain", values);
    var settings = new Contributions.LevelSettings(Map.of("slope", "2"), groups);
    values.clear();
    groups.clear();
    assertEquals(Map.of("slope", "2"), settings.members());
    assertEquals(Map.of("slope", "1/3"), settings.groups().get("terrain"));
    assertEquals(Optional.empty(), settings.protections());
    assertThrows(UnsupportedOperationException.class, settings.members()::clear);
    assertThrows(UnsupportedOperationException.class, settings.groups().get("terrain")::clear);
  }

  @Test
  void levelSettingsSnapshotKnownProtectionsIncludingAnEmptyList() {
    var cell = new Jobs.Cell(-2, 5, 7);
    var box = new Jobs.Box(cell, cell);
    var boxes = new ArrayList<>(List.of(box));
    var present = new Contributions.LevelSettings(Map.of(), Map.of(), Optional.of(boxes));
    var absent = new Contributions.LevelSettings(Map.of(), Map.of(), Optional.of(List.of()));
    boxes.clear();
    assertEquals(Optional.of(List.of(box)), present.protections());
    assertThrows(UnsupportedOperationException.class, present.protections().orElseThrow()::clear);
    assertEquals(Optional.of(List.of()), absent.protections());
  }

  @Test
  void aLevelProviderCanStillAnswerTheOriginalCallback() {
    Contributions.LevelRanges provider =
        (address, footprint) -> Optional.of(new Contributions.LevelRange(4, 6));
    var address =
        new Jobs.Subject("path", "pads", java.util.OptionalInt.of(0), Optional.of("level"));
    var settings = new Contributions.LevelSettings(Map.of(), Map.of());
    assertEquals(
        provider.levelRange(address, Optional.empty()),
        provider.levelRange(address, Optional.empty(), settings));
    provider.cancelLevelRange(address, Optional.empty());
  }

  @Test
  void aQuestionNeedsEverythingItShowsAndRuns() {
    var content = new javax.swing.JPanel();
    java.util.function.Supplier<Optional<String>> free = Optional::empty;
    Runnable nothing = () -> {};
    for (var blank : List.of("", "  ")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new Contributions.Question(blank, content, "Copy", free, nothing));
      assertThrows(
          IllegalArgumentException.class,
          () -> new Contributions.Question("Name it", content, blank, free, nothing));
    }
    assertThrows(
        NullPointerException.class,
        () -> new Contributions.Question("Name it", null, "Copy", free, nothing));
    assertThrows(
        NullPointerException.class,
        () -> new Contributions.Question("Name it", content, "Copy", null, nothing));
    assertThrows(
        NullPointerException.class,
        () -> new Contributions.Question("Name it", content, "Copy", free, null));
  }

  // A host that does nothing would leave the module waiting for an answer that never comes.
  @Test
  void aHostThatCantAskOrShowATextFieldSaysSo() {
    var content = new javax.swing.JPanel();
    var question =
        new Contributions.Question("Name it", content, "Copy", Optional::empty, () -> {});
    assertThrows(
        UnsupportedOperationException.class, () -> defaults(StudioContext.class).ask(question));
    assertThrows(
        UnsupportedOperationException.class, () -> defaults(Controls.class).text("Name", ""));
  }

  /// An implementation that has only what the interface gives by default.
  private static <T> T defaults(Class<T> type) {
    return type.cast(
        java.lang.reflect.Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, method, arguments) ->
                java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, arguments)));
  }

  @Test
  void levelOnePublishesNoWorldOrRawEngineCapabilities() throws Exception {
    assertEquals(2, StudioModule.API_LEVEL);
    assertEquals("2.2.0", StudioModule.API_VERSION);
    List<Class<?>> published = publishedTypes();
    assertFalse(published.isEmpty());
    Set<String> forbidden =
        Set.of("apply", "rollback", "fetch", "serverkey", "rawserve", "serve", "rpc", "command");
    for (Class<?> type : published) {
      // An enum is a closed set of values and carries no behavior, like a record.
      assertTrue(type.isInterface() || type.isRecord() || type.isEnum(), type::getName);
      for (var method : type.getMethods()) {
        // This record accessor exposes display text, not an operation or execution handle.
        if (method.getDeclaringClass() == SiteFiles.Applied.class
            && method.getName().equals("rollbackCommand")
            && method.getParameterCount() == 0
            && method.getReturnType() == Optional.class) continue;
        String name = method.getName().replace("_", "").toLowerCase(Locale.ROOT);
        for (String capability : forbidden) {
          assertFalse(name.contains(capability), () -> type.getName() + "." + method.getName());
        }
      }
      for (var field : type.getFields()) {
        String name = field.getName().replace("_", "").toLowerCase(Locale.ROOT);
        for (String capability : forbidden) {
          assertFalse(name.contains(capability), () -> type.getName() + "." + field.getName());
        }
      }
    }
    assertTrue(published.contains(StudioContext.class));
    assertTrue(published.contains(Viewport.ShadedColumn.class));
    assertTrue(published.contains(Viewport.LegendEntry.class));
    assertTrue(published.contains(ProfileSource.Line.class));
    assertTrue(published.contains(Workspace.Finding.class));
    assertTrue(published.contains(Workspace.SolveState.class));
    assertTrue(published.contains(Jobs.Report.class));
    assertTrue(published.contains(Jobs.StopAge.class));
    assertTrue(published.contains(Jobs.Preview.class));
    assertTrue(published.contains(Controls.class));
    assertTrue(published.contains(Controls.NumberField.class));
    assertTrue(published.contains(Controls.RatioField.class));
    assertTrue(published.contains(Controls.CoordinateField.class));
    assertTrue(published.contains(Controls.BoxField.class));
    assertTrue(published.contains(Controls.ValueSource.class));
    assertTrue(published.contains(Controls.SegmentedChoice.class));
    assertTrue(published.contains(Controls.DescribedMenu.class));
    assertTrue(published.contains(Controls.ReferenceList.class));
    assertTrue(published.contains(Controls.FormRow.class));
    assertTrue(published.contains(Contributions.ShapeTool.class));
    assertTrue(published.contains(Controls.PickRequest.class));
  }

  @Test
  void contributedValuesSnapshotCollections() {
    var actions = new ArrayList<>(List.of("open"));
    var group = new Contributions.ToolbarGroup("tools", "Tools", actions);
    actions.clear();
    assertEquals(List.of("open"), group.actionIds());
    assertThrows(UnsupportedOperationException.class, () -> group.actionIds().clear());

    var elements = new ArrayList<Workspace.Element>();
    var selection = new Workspace.Selected(elements);
    elements.add(new Workspace.Element("road", java.util.Optional.empty()));
    assertTrue(selection.elements().isEmpty());

    var solved = new java.util.HashMap<>(Map.of("grade", Workspace.SolveState.CURRENT));
    var element = new Workspace.Element("road", java.util.Optional.empty(), solved);
    solved.clear();
    assertEquals(Map.of("grade", Workspace.SolveState.CURRENT), element.solved());
    assertThrows(UnsupportedOperationException.class, () -> element.solved().clear());
    assertTrue(new Workspace.Element("road", java.util.Optional.empty()).solved().isEmpty());

    var point = new Workspace.Point(0, 0, 0);
    var primitive = new Viewport.ShadedColumn(point, point, "earth-cut");
    var entry = new Viewport.LegendEntry("Cut", "earth-cut");
    var primitives = new ArrayList<Viewport.Primitive>(List.of(primitive));
    var legend = new ArrayList<>(List.of(entry));
    var overlay = new Viewport.Overlay(primitives, legend, "Before");
    primitives.clear();
    legend.clear();
    assertEquals(List.of(primitive), overlay.primitives());
    assertEquals(List.of(entry), overlay.legend());
    assertEquals("Before", overlay.caption());
    assertThrows(UnsupportedOperationException.class, () -> overlay.primitives().clear());
    assertThrows(UnsupportedOperationException.class, () -> overlay.legend().clear());
    assertTrue(new Viewport.Overlay(List.of(primitive)).legend().isEmpty());
    var vertices = new ArrayList<>(List.of(point));
    var shape = new Viewport.Shape(vertices, "accent");
    vertices.clear();
    assertEquals(List.of(point), shape.vertices());

    var changes = new ArrayList<ProposedEdits.Change>();
    var proposal = new ProposedEdits.Proposal("Change road", changes);
    changes.add(new ProposedEdits.Rename("old.ae", "new.ae", true));
    assertTrue(proposal.changes().isEmpty());

    var arguments = new java.util.HashMap<>(Map.of("length", "12"));
    var request = new Jobs.Request("road", arguments);
    arguments.clear();
    assertEquals(Map.of("length", "12"), request.arguments());
    assertThrows(UnsupportedOperationException.class, () -> request.arguments().clear());
    var kinds = new java.util.LinkedHashSet<>(List.of("earthwork"));
    var shapeTool = new Contributions.ShapeTool("pad", "Pad", "Draw a pad.", "pad", kinds, "pads");
    kinds.clear();
    assertEquals(Set.of("earthwork"), shapeTool.elementKinds());
    assertThrows(UnsupportedOperationException.class, () -> shapeTool.elementKinds().clear());
    assertEquals(
        List.of("id", "title", "description", "icon", "elementKinds", "member"),
        java.util.Arrays.stream(Contributions.ShapeTool.class.getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName)
            .toList());
  }

  @Test
  void appliedReceiptExposesThreeStatesAndOptionalCommand() throws Exception {
    assertEquals(
        SiteFiles.AppliedReceipt.class,
        SiteFiles.class.getMethod("appliedReceipt", String.class).getReturnType());
    assertEquals(
        boolean.class, SiteFiles.class.getMethod("openReceipt", String.class).getReturnType());
    assertTrue(SiteFiles.AppliedReceipt.class.isSealed());
    assertEquals(
        java.util.Set.of(
            SiteFiles.Applied.class, SiteFiles.NotApplied.class, SiteFiles.Unknown.class),
        java.util.Set.of(SiteFiles.AppliedReceipt.class.getPermittedSubclasses()));
    assertEquals(
        Optional.class, SiteFiles.Applied.class.getMethod("rollbackCommand").getReturnType());
  }

  @Test
  void aCameraBuiltBeforeSeeThroughIgnoresARequestForIt() {
    var camera =
        new Workspace.Camera() {
          @Override
          public Workspace.CameraPlace current() {
            return null;
          }

          @Override
          public Registration listen(java.util.function.Consumer<Workspace.CameraPlace> listener) {
            return () -> {};
          }

          @Override
          public void requestMove(Workspace.CameraPlace place) {}
        };
    var request = camera.seeThrough("tunnel");
    request.close();
    request.close();
    org.junit.jupiter.api.Assertions.assertThrows(
        NullPointerException.class, () -> camera.seeThrough(null));
  }

  @Test
  void amendedApiKeepsExistingOverloads() throws Exception {
    assertEquals(
        String.class, SiteFiles.class.getMethod("readDesignText", String.class).getReturnType());
    var bounded = SiteFiles.class.getMethod("readDesignText", String.class, int.class);
    assertEquals(String.class, bounded.getReturnType());
    assertEquals(List.of(Exception.class), List.of(bounded.getExceptionTypes()));
    assertEquals(
        void.class, StudioContext.class.getMethod("refreshActionAvailability").getReturnType());
    assertEquals(List.class, Viewport.Overlay.class.getMethod("legend").getReturnType());
    assertEquals(String.class, Viewport.LegendEntry.class.getMethod("label").getReturnType());
    assertEquals(
        Registration.class,
        StudioContext.class.getMethod("shapeTool", Contributions.ShapeTool.class).getReturnType());
    assertEquals(Controls.class, StudioContext.class.getMethod("controls").getReturnType());
    assertEquals(String.class, Viewport.LegendEntry.class.getMethod("colorToken").getReturnType());
    assertEquals(
        Registration.class,
        Viewport.ToolRegistration.class
            .getMethod("listenFinished", java.util.function.Consumer.class)
            .getReturnType());
    assertEquals(
        List.of(
            "id",
            "title",
            "description",
            "icon",
            "workerToolId",
            "actionId",
            "unavailableReason",
            "editsDesign",
            "resultLabel"),
        java.util.Arrays.stream(Viewport.Tool.class.getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName)
            .toList());
    assertNull(
        new Viewport.Tool("area", "Grade area", "", "area", "grade", "grade", Optional::empty, true)
            .resultLabel());
    assertEquals(
        List.of("id", "title", "description", "icon", "shortcut", "unavailableReason", "run"),
        java.util.Arrays.stream(Contributions.Action.class.getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName)
            .toList());
    assertEquals(
        List.of("points", "before", "after", "design"),
        java.util.Arrays.stream(Viewport.Finished.class.getRecordComponents())
            .map(java.lang.reflect.RecordComponent::getName)
            .toList());
  }

  private static List<Class<?>> publishedTypes() throws Exception {
    Path location =
        Path.of(StudioModule.class.getProtectionDomain().getCodeSource().getLocation().toURI());
    List<String> names;
    if (Files.isDirectory(location)) {
      try (var files = Files.walk(location)) {
        names =
            files
                .filter(path -> path.toString().endsWith(".class"))
                .map(location::relativize)
                .map(path -> path.toString().replace(path.getFileSystem().getSeparator(), "."))
                .toList();
      }
    } else {
      try (var jar = new JarFile(location.toFile())) {
        names =
            jar.stream()
                .map(entry -> entry.getName().replace('/', '.'))
                .filter(name -> name.endsWith(".class"))
                .toList();
      }
    }
    List<Class<?>> result = new ArrayList<>();
    for (String name : names) {
      if (name.endsWith("package-info.class")) continue;
      Class<?> type =
          Class.forName(
              name.substring(0, name.length() - ".class".length()),
              false,
              StudioModule.class.getClassLoader());
      if (Modifier.isPublic(type.getModifiers())) result.add(type);
    }
    return result;
  }
}
