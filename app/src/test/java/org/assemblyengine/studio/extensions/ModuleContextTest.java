package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.management.UnixOperatingSystemMXBean;
import java.awt.EventQueue;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.artifacts.WorldFormat;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@Timeout(10)
class ModuleContextTest {
  @TempDir Path root;

  @Test
  void contributionsAreRealImmutableSnapshotsAndRegistrationsOwnTheirRemoval() throws Exception {
    edt(() -> {
      var context = context();
      try {
        var pane = new Contributions.Pane("pane", "Pane", "left", JPanel::new);
        var action = action("action");
        var inspector = new Contributions.InspectorSection("inspector", "Inspector", JPanel::new);
        var toolbar = new Contributions.ToolbarGroup("toolbar", "Toolbar", List.of("action"));
        var overlay = new Viewport.Overlay(List.of());
        var paneRegistration = context.pane(pane);
        var actionRegistration = context.action(action);
        var inspectorRegistration = context.inspector(inspector);
        var toolbarRegistration = context.toolbar(toolbar);
        var overlayRegistration = context.overlay("overlay", () -> overlay);

        var snapshot = context.panes();
        assertEquals(List.of(pane), snapshot);
        assertNotNull(snapshot.getFirst().content().get());
        assertEquals(List.of(action), context.actions());
        assertEquals(List.of(inspector), context.inspectorSections());
        assertEquals(List.of(toolbar), context.toolbarGroups());
        assertSame(overlay, context.overlays().get("overlay").get());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.clear());
        assertThrows(UnsupportedOperationException.class, () -> context.overlays().clear());
        assertThrows(IllegalArgumentException.class, () -> context.pane(pane));
        assertThrows(IllegalArgumentException.class, () -> context.action(action("pane")));
        assertThrows(
            IllegalArgumentException.class, () -> context.overlay("action", () -> overlay));
        assertThrows(
            IllegalArgumentException.class,
            () -> context.toolbar(new Contributions.ToolbarGroup("second", "Second", List.of())));
        assertThrows(IllegalArgumentException.class, () -> context.action(action(" ")));

        paneRegistration.close();
        paneRegistration.close();
        assertTrue(context.panes().isEmpty());
        assertEquals(List.of(pane), snapshot);
        context.pane(pane);
        toolbarRegistration.close();
        context.toolbar(toolbar);
        actionRegistration.close();
        inspectorRegistration.close();
        overlayRegistration.close();
        assertTrue(context.actions().isEmpty());
        assertTrue(context.inspectorSections().isEmpty());
        assertTrue(context.overlays().isEmpty());
        context.action(action);
        context.inspector(inspector);
        context.overlay("overlay", () -> overlay);
        context.close();
        context.close();
        assertTrue(context.panes().isEmpty());
        assertTrue(context.actions().isEmpty());
        assertTrue(context.inspectorSections().isEmpty());
        assertTrue(context.toolbarGroups().isEmpty());
        assertTrue(context.overlays().isEmpty());
        assertThrows(IllegalStateException.class, () -> context.pane(pane));
        assertThrows(IllegalStateException.class, context::selection);
        assertThrows(IllegalStateException.class, context::background);
        assertThrows(IllegalStateException.class, context::jobs);
      } finally {
        context.close();
      }
      return null;
    });
  }

  @Test
  void controlsCommitValuesAndCloseTheirViewPickWithTheContext() throws Exception {
    var host = new Host();
    var services = new TestModuleServices();
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      var context =
          new ModuleContext(root, host.selection, host.camera, services.bindings(), ignored -> {});
      try {
        var controls = context.controls();
        assertSame(controls, context.controls());
        var number = controls.number("Height", 4, "blocks");
        var commits = new ArrayList<Long>();
        number.onCommit(value -> {
          commits.add(value);
          number.setValue(value);
        });
        var field = (NumberField) number.component();
        field.input().setText("8");
        field.input().postActionEvent();
        assertEquals(8L, number.value());
        assertEquals(List.of(8L), commits);
        number.setRange(0, 12);
        assertEquals("0 to 12", number.rangeText());

        var references = controls.referenceList("Landforms to fit");
        var picked = new Controls.Reference("hill", "landform", "landform in site.ae", false);
        var rejected = new Controls.Reference("grade", "earthwork", "earthwork in site.ae", false);
        references.setCandidates(List.of(picked, rejected));
        var referenceCommits = new ArrayList<List<Controls.Reference>>();
        var pickEvents = new ArrayList<Boolean>();
        references.onCommit(referenceCommits::add);
        references.onPick(pickEvents::add);
        references.setPickFilter(reference -> reference.kind().equals("landform"));
        references.setPicking(true);
        var request = services.picks.getFirst();
        assertEquals("Pick a landform.", request.prompt());
        assertFalse(request.accepts().test(rejected));
        assertTrue(request.accepts().test(picked));
        request.picked().accept(picked);
        assertEquals(List.of(picked), references.value());
        assertEquals(List.of(List.of(picked)), referenceCommits);
        assertEquals(List.of(true, false), pickEvents);
        assertTrue(services.picks.isEmpty());

        references.setPickFilter(reference -> true);
        references.setPicking(true);
        assertEquals(1, services.picks.size());
        assertEquals("Pick an element.", services.picks.getFirst().prompt());
        context.close();
        assertTrue(services.picks.isEmpty());
        assertThrows(IllegalStateException.class, () -> controls.referenceList("After close"));
      } finally {
        context.close();
      }
      return null;
    });
  }

  @Test
  void shapeToolContributionUsesHostAvailabilityAndDrawingFlow() throws Exception {
    var services = new TestModuleServices();
    edt(() -> {
      var host = new Host();
      var context =
          new ModuleContext(root, host.selection, host.camera, services.bindings(), ignored -> {});
      try {
        var tool =
            new Contributions.ShapeTool(
                "pad", "Pad", "Draw a pad footprint.", "area", Set.of("earthwork"), "pads");
        services.shapeToolUnavailable = Optional.of("Select an earthwork first");
        var registration = context.shapeTool(tool);
        var action = context.actions().getFirst();
        assertEquals("pad", action.id());
        assertEquals(Optional.of("Select an earthwork first"), action.unavailableReason().get());
        assertTrue(services.shapeDrawings.isEmpty());
        services.shapeToolUnavailable = Optional.empty();
        assertTrue(action.unavailableReason().get().isEmpty());
        action.run().run();
        assertEquals(List.of(tool), services.shapeDrawings);
        registration.close();
        assertTrue(context.actions().isEmpty());
      } finally {
        context.close();
      }
      return null;
    });
  }

  @Test
  void pickersReceiveOnlyBoundSettingsAndStopReceivingCancellationsOnUnload() throws Exception {
    var services = new TestModuleServices();
    var settings = new Contributions.LevelSettings(Map.of("slope", "1/4"), Map.of());
    var address = new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
    var corners = Optional.of(new Contributions.Footprint(-4, 5, 8, 9));
    var calls = new ArrayList<String>();
    edt(() -> {
      var host = new Host();
      var context =
          new ModuleContext(root, host.selection, host.camera, services.bindings(), ignored -> {});
      try {
        var handle =
            context.levelRanges(
                new Contributions.LevelRanges() {
                  @Override
                  public Optional<Contributions.ReachableLevels> levelRange(
                      Jobs.Subject asked, Optional<Contributions.Footprint> footprint) {
                    calls.add("unbound");
                    return Optional.empty();
                  }

                  @Override
                  public Optional<Contributions.ReachableLevels> levelRange(
                      Jobs.Subject asked,
                      Optional<Contributions.Footprint> footprint,
                      Contributions.LevelSettings supplied) {
                    assertEquals(address, asked);
                    assertEquals(corners, footprint);
                    assertSame(settings, supplied);
                    calls.add("bound");
                    return Optional.of(new Contributions.LevelRange(2, 4));
                  }

                  @Override
                  public void cancelLevelRange(
                      Jobs.Subject asked, Optional<Contributions.Footprint> footprint) {
                    assertEquals(address, asked);
                    assertEquals(corners, footprint);
                    calls.add("cancel");
                  }
                });
        assertTrue(context.levelRange(address, corners).isEmpty());
        services.levelSettings = Optional.of(settings);
        assertEquals(
            Optional.of(new Contributions.LevelRange(2, 4)), context.levelRange(address, corners));
        context.cancelLevelRange(address, corners);
        handle.close();
        context.cancelLevelRange(address, corners);
        assertEquals(List.of("unbound", "bound", "cancel"), calls);
      } finally {
        context.close();
      }
      return null;
    });
  }

  @Test
  void aPickerDiscardsAnAnswerIfItsProtectionsWereWithdrawnDuringTheRead() throws Exception {
    var services = new TestModuleServices();
    var host = new Host();
    var address = new Jobs.Subject("grade", "pads", OptionalInt.of(1), Optional.of("level"));
    var corners = Optional.of(new Contributions.Footprint(3, 5, 4, 6));
    Optional<Contributions.ReachableLevels> unchecked =
        Optional.of(new Contributions.UncheckedLevel("Protections are unavailable."));
    edt(() -> {
      try (var context =
          new ModuleContext(
              root, host.selection, host.camera, services.bindings(), ignored -> {})) {
        services.levelSettings =
            Optional.of(
                new Contributions.LevelSettings(Map.of(), Map.of(), Optional.of(List.of())));
        context.levelRanges(
            new Contributions.LevelRanges() {
              @Override
              public Optional<Contributions.ReachableLevels> levelRange(
                  Jobs.Subject asked, Optional<Contributions.Footprint> footprint) {
                return unchecked;
              }

              @Override
              public Optional<Contributions.ReachableLevels> levelRange(
                  Jobs.Subject asked,
                  Optional<Contributions.Footprint> footprint,
                  Contributions.LevelSettings settings) {
                assertEquals(Optional.of(List.of()), settings.protections());
                services.levelSettings = Optional.empty();
                return Optional.of(new Contributions.LevelRange(2, 4));
              }
            });
        var query = context.levelRangeQuery(address).orElseThrow();
        assertEquals(Optional.empty(), query.range(corners));
        assertEquals(unchecked, query.range(corners));
      }
      return null;
    });
  }

  @Test
  void aLevelRangeSourceAnswersUntilItIsClosedAndNeverBlocksAPick() throws Exception {
    edt(() -> {
      var context = context();
      try {
        var address = new Jobs.Subject("grade", "pads", OptionalInt.of(0), Optional.of("level"));
        assertEquals(Optional.empty(), context.levelRange(address, Optional.empty()));

        var registration =
            context.levelRanges((asked, footprint) -> {
              assertEquals(address, asked);
              return Optional.of(new Contributions.LevelRange(-61, -59));
            });
        assertEquals(
            Optional.of(new Contributions.LevelRange(-61, -59)),
            context.levelRange(address, Optional.empty()));
        registration.close();
        assertEquals(Optional.empty(), context.levelRange(address, Optional.empty()));

        context.levelRanges((asked, footprint) -> {
          throw new IllegalStateException("the source failed");
        });
        assertEquals(
            Optional.empty(),
            context.levelRange(address, Optional.empty()),
            "A failing source gives no range instead of blocking the pick");
      } finally {
        context.close();
      }
      return null;
    });
  }

  @Test
  void aFailedLevelRangeExplainsHowToRetry() throws Exception {
    var host = new Host();
    var failures = new ArrayList<ExtensionCalls.Notice>();
    edt(() -> {
      var context =
          new ModuleContext(
              root,
              host.selection,
              host.camera,
              new TestModuleServices().bindings(),
              failures::add);
      try {
        context.levelRanges((address, footprint) -> {
          throw new IndexOutOfBoundsException("draft");
        });
        var address = new Jobs.Subject("grade", "pads", OptionalInt.of(1), Optional.of("level"));
        assertEquals(Optional.empty(), context.levelRange(address, Optional.empty()));
        assertEquals(
            "Test.module couldn’t update Studio. Reopen the site to try again.",
            failures.getFirst().message());
        assertTrue(failures.getFirst().details().contains("draft"));
      } finally {
        context.close();
      }
      return null;
    });
  }

  @Test
  void registrationsAndUiServicesRequireTheEdt() throws Exception {
    var context = edt(this::context);
    try {
      assertThrows(IllegalStateException.class, () -> context.action(action("off-thread")));
      assertThrows(IllegalStateException.class, context::close);
      assertThrows(IllegalStateException.class, context::panes);
      var registration = edt(() -> context.action(action("owned")));
      assertThrows(IllegalStateException.class, registration::close);
      var background = edt(context::background);
      assertThrows(
          IllegalStateException.class, () -> background.submit(() -> 1, value -> {}, error -> {}));
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void aKitCommandAModuleAsksForRunsAfterTheCallReturnsAndNoOtherCommandCan() throws Exception {
    var services = new TestModuleServices();
    var host = new Host();
    var context =
        edt(() ->
            new ModuleContext(
                root, host.selection, host.camera, services.bindings(), message -> {}));
    try {
      edt(() -> {
        context.runHostAction("kit.new-section");
        assertEquals(List.of(), services.hostRuns, "not inside the module's own callback");
        assertEquals(Optional.empty(), context.hostActionUnavailableReason("kit.add-role"));
        services.hostReason = "Open a kit first.";
        assertEquals(
            Optional.of("Open a kit first."), context.hostActionUnavailableReason("kit.add-role"));
        for (var id : List.of("server.apply", "file.save", "kit.switch-view")) {
          assertThrows(IllegalArgumentException.class, () -> context.runHostAction(id), id);
          assertThrows(
              IllegalArgumentException.class, () -> context.hostActionUnavailableReason(id), id);
        }
        return null;
      });
      edt(() -> null);
      assertEquals(List.of("kit.new-section"), services.hostRuns);
      assertThrows(IllegalStateException.class, () -> context.runHostAction("kit.new"));
    } finally {
      var failures = new ArrayList<Throwable>();
      var handler = Thread.getDefaultUncaughtExceptionHandler();
      Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> failures.add(failure));
      try {
        edt(() -> {
          context.runHostAction("kit.new");
          context.close();
          return null;
        });
        edt(() -> null);
      } finally {
        Thread.setDefaultUncaughtExceptionHandler(handler);
      }
      assertEquals(List.of(), failures, "a module gone by then asks for nothing, quietly");
    }
    assertEquals(List.of("kit.new-section"), services.hostRuns);
  }

  @Test
  void aCommandOnANamedKitRunsAfterTheCallReturnsAndNotOnceTheModuleIsClosed() throws Exception {
    var services = new TestModuleServices();
    var host = new Host();
    var context =
        edt(() ->
            new ModuleContext(
                root, host.selection, host.camera, services.bindings(), message -> {}));
    var kit = "kits/stone.aekit";
    edt(() -> {
      context.runHostAction("kit.open", kit);
      context.runHostAction("kit.new-section", kit);
      assertEquals(List.of(), services.hostRuns, "not inside the module's own callback");
      services.hostReason = "There’s no kit.";
      assertEquals(
          Optional.of("There’s no kit."), context.hostActionUnavailableReason("kit.open", kit));
      for (var id : List.of("kit.new", "kit.add-role", "file.open-kit")) {
        assertThrows(IllegalArgumentException.class, () -> context.runHostAction(id, kit), id);
        assertThrows(
            IllegalArgumentException.class, () -> context.hostActionUnavailableReason(id, kit), id);
      }
      assertThrows(NullPointerException.class, () -> context.runHostAction("kit.open", null));
      return null;
    });
    edt(() -> null);
    var ran = List.of("kit.open " + kit, "kit.new-section " + kit);
    assertEquals(ran, services.hostRuns);
    assertThrows(IllegalStateException.class, () -> context.runHostAction("kit.open", kit));
    var failures = new ArrayList<Throwable>();
    var handler = Thread.getDefaultUncaughtExceptionHandler();
    Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> failures.add(failure));
    try {
      edt(() -> {
        context.runHostAction("kit.open", kit);
        context.close();
        return null;
      });
      edt(() -> null);
    } finally {
      Thread.setDefaultUncaughtExceptionHandler(handler);
    }
    assertEquals(List.of(), failures, "a module gone by then asks for nothing, quietly");
    assertEquals(ran, services.hostRuns);
  }

  @Test
  void aDataFileIsReadOnTheEventThreadAndNotOnceTheModuleIsClosed() throws Exception {
    var context = edt(this::context);
    var selection = edt(context::selection);
    try {
      edt(() -> selection.dataFile("yard_deck", "kit"));
      assertThrows(IllegalStateException.class, () -> selection.dataFile("yard_deck", "kit"));
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
    edt(() -> {
      assertThrows(IllegalStateException.class, () -> selection.dataFile("yard_deck", "kit"));
      return null;
    });
  }

  @Test
  void aSeeThroughRequestCarriesTheModulesIdAndEndsWithTheModule() throws Exception {
    var host = new Host();
    var requests = new ArrayList<String>();
    var camera =
        new AttributedCamera() {
          @Override
          public Workspace.CameraPlace current() {
            return host.place;
          }

          @Override
          public Registration listen(Consumer<Workspace.CameraPlace> listener) {
            return () -> {};
          }

          @Override
          public void requestMove(Workspace.CameraPlace next) {}

          @Override
          public Registration seeThrough(String element, String extension) {
            var request = extension + " " + element;
            requests.add(request);
            return () -> requests.remove(request);
          }
        };
    edt(() -> {
      var services = new TestModuleServices().bindings();
      var context = new ModuleContext(root, host.selection, camera, services, message -> {});
      var first = context.camera().seeThrough("tunnel");
      context.camera().seeThrough("adit");
      var module = services.componentId();
      assertEquals(List.of(module + " tunnel", module + " adit"), requests);
      first.close();
      assertEquals(List.of(module + " adit"), requests);
      context.close();
      assertEquals(List.of(), requests);
      return null;
    });
  }

  @Test
  void selectionAndCameraAreDelegatedButListenersBelongToTheContext() throws Exception {
    var host = new Host();
    var failures = new ArrayList<ExtensionCalls.Notice>();
    edt(() -> {
      var reporter = ExtensionCalls.listen("test.module", failures::add);
      var context =
          new ModuleContext(
              root,
              host.selection,
              host.camera,
              new TestModuleServices().bindings(),
              message -> {});
      try {
        assertSame(host.selected, context.selection().current());
        assertSame(host.place, context.camera().current());
        var next =
            new Workspace.CameraPlace(new Workspace.Point(1, 2, 3), new Workspace.Point(4, 5, 6));
        context.camera().requestMove(next);
        assertSame(next, host.requested);
        var heard = new AtomicInteger();
        var early = context.selection().listen(value -> heard.incrementAndGet());
        var staleSelection = host.selectionCallbacks.getFirst();
        context.camera().listen(value -> heard.incrementAndGet());
        var staleCamera = host.cameraCallbacks.getFirst();
        staleSelection.accept(host.selected);
        staleCamera.accept(host.place);
        assertEquals(2, heard.get());
        early.close();
        staleSelection.accept(host.selected);
        assertEquals(2, heard.get());
        context
            .selection()
            .listen(value -> {
              throw new IllegalArgumentException("listener failure");
            });
        host.selectionCallbacks.getLast().accept(host.selected);
        assertEquals(1, failures.size());
        assertTrue(failures.getFirst().details().contains("listener failure"));
        context.close();
        staleSelection.accept(host.selected);
        staleCamera.accept(host.place);
        assertEquals(2, heard.get());
        assertTrue(host.selectionCallbacks.isEmpty());
        assertTrue(host.cameraCallbacks.isEmpty());
      } finally {
        context.close();
        reporter.close();
      }
      return null;
    });
  }

  @Test
  void queuedHostNotificationsCannotOutliveTheirRegistration() throws Exception {
    var host = new Host();
    var heard = new AtomicInteger();
    edt(() -> {
      var context =
          new ModuleContext(
              root,
              host.selection,
              host.camera,
              new TestModuleServices().bindings(),
              message -> {});
      try {
        context.selection().listen(value -> heard.incrementAndGet());
        var callback = host.selectionCallbacks.getFirst();
        var queued = new CountDownLatch(1);
        Thread.ofVirtual()
            .start(() -> {
              callback.accept(host.selected);
              queued.countDown();
            });
        await(queued);
        context.close();
      } finally {
        context.close();
      }
      return null;
    });
    edt(() -> {
      assertEquals(0, heard.get());
      return null;
    });
  }

  @Test
  void oldStoreProbeIsConfinedToTheModulesOwnDirectory() throws Exception {
    var stores = Files.createDirectories(root.resolve(".ae/stores"));
    var unrelated = Files.createDirectory(stores.resolve("another_module"));
    var own = stores.resolve("test.module");
    var context = edt(this::context);
    var files = edt(context::siteFiles);
    try {
      assertFalse(files.legacyStorePresent());
      Files.createSymbolicLink(own, unrelated);
      assertTrue(files.legacyStorePresent(), "A blocked link never becomes readable");
      assertThrows(IllegalArgumentException.class, () -> files.list(".ae/stores/test.module"));
      Files.delete(own);
      Files.createDirectory(own);
      assertTrue(files.legacyStorePresent());
      assertThrows(IllegalArgumentException.class, () -> files.list(".ae/stores/test.module"));
      Files.move(own, root.resolve("moved"));
      assertFalse(files.legacyStorePresent());
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void readsUtf8AndListsSortedSiteRelativePathsWithoutLeakingSymlinks() throws Exception {
    Files.createDirectory(root.resolve("designs"));
    Files.writeString(root.resolve("designs/z.ae"), "élément λ", StandardCharsets.UTF_8);
    Files.writeString(root.resolve("designs/a.ae"), "first", StandardCharsets.UTF_8);
    Files.createSymbolicLink(root.resolve("inside"), Path.of("designs/z.ae"));
    var outside = Files.createTempDirectory(root.getParent(), "outside-");
    try {
      Files.writeString(outside.resolve("secret"), "not site content", StandardCharsets.UTF_8);
      Files.createSymbolicLink(root.resolve("outside"), outside);
      var context = edt(this::context);
      var files = edt(context::siteFiles);
      try {
        assertEquals("élément λ", files.readText("designs/z.ae"));
        assertEquals("élément λ", files.readText("inside"));
        assertEquals(List.of("designs/a.ae", "designs/z.ae"), files.list("designs"));
        assertEquals(List.of("designs", "inside"), files.list(""));
        assertThrows(UnsupportedOperationException.class, () -> files.list("").clear());
        assertThrows(IllegalArgumentException.class, () -> files.readText("../secret"));
        assertThrows(
            IllegalArgumentException.class,
            () -> files.readText(outside.resolve("secret").toString()));
        assertThrows(IllegalArgumentException.class, () -> files.readText("outside/secret"));
        assertThrows(IllegalArgumentException.class, () -> files.readBytes("outside/secret", 128));
        assertThrows(IllegalArgumentException.class, () -> files.readBytes("../outside", 128));
        assertThrows(
            IllegalArgumentException.class,
            () -> files.readBytes(outside.resolve("secret").toString(), 128));
        assertThrows(IllegalArgumentException.class, () -> files.list("outside"));
        assertThrows(IllegalArgumentException.class, () -> files.readText("designs\\z.ae"));
        assertThrows(IOException.class, () -> files.readText("missing.ae"));
      } finally {
        edt(() -> {
          context.close();
          return null;
        });
      }
      assertThrows(IllegalStateException.class, () -> files.readText("inside"));
      assertThrows(IllegalStateException.class, () -> files.list(""));
    } finally {
      Files.deleteIfExists(outside.resolve("secret"));
      Files.deleteIfExists(outside);
    }
  }

  // A module asks for a file's children to learn that it has none. Studio must answer without
  // handing the JDK that file to open as a directory (JDK-8392711), which closes one descriptor
  // twice, so whatever another thread opened in between is closed under it, and leaves a second
  // one open. The one left open is what can be counted.
  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void listingAFileLeavesNoDescriptorOpen() throws Exception {
    Files.createDirectory(root.resolve("data"));
    Files.writeString(root.resolve("data/heights.json"), "{}", StandardCharsets.UTF_8);
    Files.writeString(root.resolve("ae.lock"), "{}", StandardCharsets.UTF_8);
    var context = edt(this::context);
    var files = edt(context::siteFiles);
    try {
      var system = (UnixOperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
      long before = system.getOpenFileDescriptorCount();
      for (int i = 0; i < 100; i++) {
        assertThrows(NotDirectoryException.class, () -> files.list("ae.lock"));
        assertThrows(NotDirectoryException.class, () -> files.list("data/heights.json"));
      }
      long left = system.getOpenFileDescriptorCount() - before;
      // Without the check each of the 200 calls leaves one. The margin is for other threads.
      assertTrue(left < 100, "descriptors left open: " + left);
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void constructorDefersRootValidationAndResolutionToBackgroundReads() throws Exception {
    var missing = root.resolve("later");
    var host = new Host();
    var context =
        edt(() ->
            new ModuleContext(
                missing,
                host.selection,
                host.camera,
                new TestModuleServices().bindings(),
                message -> {}));
    var files = edt(context::siteFiles);
    try {
      edt(() -> {
        assertThrows(IllegalStateException.class, () -> files.readText("site.ae"));
        assertThrows(IllegalStateException.class, () -> files.list(""));
        return null;
      });
      assertThrows(IOException.class, () -> files.readText("site.ae"));
      assertThrows(IOException.class, () -> files.list(""));
      Files.createDirectory(missing);
      Files.writeString(
          missing.resolve("site.ae"), "created after construction", StandardCharsets.UTF_8);
      assertEquals("created after construction", files.readText("site.ae"));
      assertEquals(List.of("site.ae"), files.list(""));
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void deferredResolutionAcceptsASymlinkSiteRootWithoutPermittingEscape() throws Exception {
    var actual = Files.createDirectory(root.resolve("actual"));
    Files.writeString(actual.resolve("site.ae"), "site content", StandardCharsets.UTF_8);
    Files.writeString(root.resolve("outside.ae"), "outside", StandardCharsets.UTF_8);
    Files.createSymbolicLink(actual.resolve("escape.ae"), Path.of("../outside.ae"));
    var siteLink = Files.createSymbolicLink(root.resolve("site-link"), Path.of("actual"));
    var host = new Host();
    var context =
        edt(() ->
            new ModuleContext(
                siteLink,
                host.selection,
                host.camera,
                new TestModuleServices().bindings(),
                message -> {}));
    var files = edt(context::siteFiles);
    try {
      assertEquals("site content", files.readText("site.ae"));
      assertEquals(List.of("site.ae"), files.list(""));
      assertThrows(IllegalArgumentException.class, () -> files.readText("escape.ae"));
      assertThrows(IllegalArgumentException.class, () -> files.readText("../outside.ae"));
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void invalidUtf8IsAFailureNotReplacementText() throws Exception {
    Files.write(root.resolve("invalid.ae"), new byte[] {(byte) 0xc3, 0x28});
    var context = edt(this::context);
    SiteFiles files = edt(context::siteFiles);
    try {
      assertThrows(IOException.class, () -> files.readText("invalid.ae"));
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void tokensUseStudioThemeAndThemeListenersAreOwned() throws Exception {
    edt(() -> {
      var original = StudioTheme.current();
      StudioTheme.install(original);
      var context = context();
      try {
        Tokens tokens = context.tokens();
        assertEquals(StudioTheme.color("text-primary"), tokens.color("text-primary"));
        assertEquals(StudioTheme.font("ui-body"), tokens.type("ui-body"));
        assertEquals(StudioTheme.px("row-height"), tokens.size("row-height"));
        var heard = new AtomicInteger();
        var early = tokens.listen(heard::incrementAndGet);
        tokens.listen(heard::incrementAndGet);
        StudioTheme.switchTo(original == Theme.LIGHT ? Theme.DARK : Theme.LIGHT);
        assertEquals(2, heard.get());
        assertEquals(StudioTheme.color("text-primary"), tokens.color("text-primary"));
        early.close();
        StudioTheme.switchTo(original);
        assertEquals(3, heard.get());
        context.close();
        StudioTheme.switchTo(original);
        assertEquals(3, heard.get());
        assertThrows(IllegalStateException.class, () -> tokens.color("text-primary"));
      } finally {
        context.close();
        StudioTheme.switchTo(original);
      }
      return null;
    });
  }

  @Test
  void moduleServicesAndToolLeasesAreDelegatedNamespacedAndOwned() throws Exception {
    edt(() -> {
      var host = new Host();
      var services = new TestModuleServices();
      var context =
          new ModuleContext(root, host.selection, host.camera, services.bindings(), message -> {});
      try {
        Jobs jobs = context.jobs();
        ProposedEdits edits = context.proposedEdits();
        assertSame(services, jobs);
        assertSame(services, edits);
        var proposal = new ProposedEdits.Proposal("Local edit", List.of());
        var job = jobs.start(new Jobs.Request("job", Map.of()));
        edits.review(proposal);
        edits.oneUndoStep("tool", proposal);
        assertEquals(List.of(proposal), services.reviews);
        assertEquals(List.of(proposal), services.undoSteps);
        var tool =
            context.tool(
                new Viewport.Tool(
                    "tool",
                    "Tool",
                    "Edit the selected shape.",
                    "area",
                    "worker",
                    "activate",
                    Optional::empty,
                    true));
        var hostTool = services.tools.getFirst();
        assertEquals("extension.test.module.tool.tool", hostTool.declaration.id());
        assertEquals("extension.test.module.action.activate", hostTool.declaration.actionId());
        assertEquals("worker", hostTool.declaration.workerToolId());
        tool.requestActivation();
        assertEquals(1, hostTool.activations);
        assertThrows(
            IllegalArgumentException.class,
            () ->
                context.tool(
                    new Viewport.Tool(
                        "tool",
                        "Duplicate",
                        "Edit the selected shape.",
                        "area",
                        "worker",
                        "other",
                        Optional::empty,
                        true)));
        context.close();
        assertTrue(services.closed);
        assertEquals("cancelled", job.current().state());
        assertTrue(hostTool.closed);
        assertThrows(
            IllegalStateException.class, () -> jobs.start(new Jobs.Request("job", Map.of())));
        assertThrows(IllegalStateException.class, () -> edits.review(proposal));
      } finally {
        context.close();
      }
      return null;
    });
  }

  @Test
  void virtualWorkDeliversSuccessAndOriginalFailureOnTheEdt() throws Exception {
    var context = edt(this::context);
    var finished = new CountDownLatch(2);
    var failure = new IOException("background failure");
    var observedFailure = new AtomicReference<Throwable>();
    var virtual = new AtomicBoolean();
    var callbackEdt = new AtomicBoolean(true);
    var value = new AtomicReference<String>();
    try {
      edt(() -> {
        context
            .background()
            .submit(
                () -> {
                  virtual.set(Thread.currentThread().isVirtual() && !EventQueue.isDispatchThread());
                  return "done";
                },
                result -> {
                  callbackEdt.compareAndSet(true, EventQueue.isDispatchThread());
                  value.set(result);
                  finished.countDown();
                },
                error -> {
                  observedFailure.set(error);
                  finished.countDown();
                });
        context
            .background()
            .submit(
                () -> {
                  throw failure;
                },
                result -> finished.countDown(),
                error -> {
                  callbackEdt.compareAndSet(true, EventQueue.isDispatchThread());
                  observedFailure.set(error);
                  finished.countDown();
                });
        return null;
      });
      await(finished);
      assertTrue(virtual.get());
      assertTrue(callbackEdt.get());
      assertEquals("done", value.get());
      assertSame(failure, observedFailure.get());
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void taskAndContextCloseSuppressAlreadyQueuedResults() throws Exception {
    var executor = new ManualExecutor();
    var host = new Host();
    var heard = new AtomicInteger();
    edt(() -> {
      var context =
          new ModuleContext(
              root,
              host.selection,
              host.camera,
              new TestModuleServices().bindings(),
              message -> {},
              executor);
      try {
        Background background = context.background();
        var task =
            background.submit(
                () -> "success",
                value -> heard.incrementAndGet(),
                error -> heard.incrementAndGet());
        background.submit(
            () -> {
              throw new IOException("failure");
            },
            value -> heard.incrementAndGet(),
            error -> heard.incrementAndGet());
        var completed = new CountDownLatch(1);
        Thread.ofVirtual()
            .start(() -> {
              executor.runNext();
              executor.runNext();
              completed.countDown();
            });
        await(completed);
        task.close();
        task.close();
        context.close();
        assertTrue(executor.isShutdown());
      } finally {
        context.close();
      }
      return null;
    });
    edt(() -> {
      assertEquals(0, heard.get());
      return null;
    });
  }

  @Test
  void closeCancelsQueuedAndRunningWorkWithoutLateCallbacks() throws Exception {
    var executor = new ManualExecutor();
    var host = new Host();
    var ran = new AtomicBoolean();
    edt(() -> {
      try (var context =
          new ModuleContext(
              root,
              host.selection,
              host.camera,
              new TestModuleServices().bindings(),
              message -> {},
              executor)) {
        var queued =
            context
                .background()
                .submit(
                    () -> {
                      ran.set(true);
                      return 1;
                    },
                    value -> {},
                    error -> {});
        queued.close();
        executor.runNext();
        assertFalse(ran.get());
      }
      return null;
    });

    var context = edt(this::context);
    var started = new CountDownLatch(1);
    var interrupted = new CountDownLatch(1);
    var exited = new CountDownLatch(1);
    var hold = new CountDownLatch(1);
    var heard = new AtomicInteger();
    try {
      edt(() -> {
        context
            .background()
            .submit(
                () -> {
                  started.countDown();
                  try {
                    hold.await();
                  } catch (InterruptedException expected) {
                    interrupted.countDown();
                  } finally {
                    exited.countDown();
                  }
                  return "late";
                },
                value -> heard.incrementAndGet(),
                error -> heard.incrementAndGet());
        return null;
      });
      await(started);
      edt(() -> {
        context.close();
        return null;
      });
      await(interrupted);
      await(exited);
      edt(() -> {
        assertEquals(0, heard.get());
        return null;
      });
    } finally {
      hold.countDown();
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void binaryReadsAreCompleteBoundedAndConfinedToReadableContent() throws Exception {
    byte[] bytes = {0, -1, 3};
    var store = Files.createDirectories(root.resolve("data/stores/test.module"));
    Files.write(store.resolve("history"), bytes);
    var element = Files.createDirectories(store.resolve("earth"));
    Files.write(element.resolve("ground"), bytes);
    var nested = Files.createDirectories(element.resolve("nested"));
    Files.write(nested.resolve("secret"), bytes);
    var solved = Files.createDirectories(root.resolve("data/solved")).resolve("earth.solved");
    Files.write(solved, bytes);
    Files.write(root.resolve("empty"), new byte[0]);
    var jars = Files.createDirectories(root.resolve(".ae/components"));
    Files.write(jars.resolve("artifact"), bytes);
    var other = Files.createDirectories(root.resolve("data/stores/another"));
    Files.write(other.resolve("private"), bytes);
    var jobs = Files.createDirectories(root.resolve(".ae/jobs"));
    Files.write(jobs.resolve("solved"), bytes);
    Files.createSymbolicLink(root.resolve("outside"), root.getParent());
    Files.createSymbolicLink(root.resolve("public"), Path.of(".ae/components"));
    Files.createSymbolicLink(store.resolve("alias"), other.resolve("private"));
    Files.createSymbolicLink(root.resolve("allowed"), root.relativize(solved));
    Files.createSymbolicLink(root.resolve("store-link"), store);
    Files.createSymbolicLink(store.resolve("own-link"), Path.of("history"));
    Files.createSymbolicLink(store.resolve("outside-store-link"), solved);
    var context = edt(this::context);
    try {
      var files = edt(context::siteFiles);
      for (var path :
          List.of(
              "data/solved/earth.solved",
              "data/stores/test.module/history",
              "data/stores/test.module/earth/ground",
              "allowed")) {
        assertArrayEquals(bytes, files.readBytes(path, bytes.length));
        assertThrows(IOException.class, () -> files.readBytes(path, bytes.length - 1));
      }
      assertArrayEquals(new byte[0], files.readBytes("empty", 0));
      assertThrows(IllegalArgumentException.class, () -> files.readBytes("empty", -1));
      assertEquals(
          List.of("data/stores/test.module/earth/ground"),
          files.list("data/stores/test.module/earth"));
      assertThrows(IllegalArgumentException.class, () -> files.list("data/stores/another"));
      assertThrows(
          IllegalArgumentException.class, () -> files.readText("data/stores/another/private"));
      for (var path :
          List.of(
              ".ae/components/artifact",
              "../earth.solved",
              solved.toString(),
              "outside",
              ".ae/jobs/solved",
              "public/artifact",
              "data/stores/another/private",
              "data/stores/test.module/alias",
              "data/stores/test.module/own-link",
              "data/stores/test.module/outside-store-link",
              "data/stores/test.module/earth/nested/secret",
              "store-link/history"))
        assertThrows(IllegalArgumentException.class, () -> files.readBytes(path, bytes.length));
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void unreadableOwnStoreReportsTheRequestedSiteRelativePath() throws Exception {
    String directory = "data/stores/test.module/earth";
    String file = directory + "/ground";
    var store = root.resolve("data/stores/test.module");
    Files.createDirectories(root.resolve(directory));
    Files.writeString(root.resolve(file), "ground");
    assumeTrue(Files.getFileAttributeView(store, PosixFileAttributeView.class) != null);
    var permissions = Files.getPosixFilePermissions(store);
    var context = edt(this::context);
    try {
      var files = edt(context::siteFiles);
      assertThrows(NoSuchFileException.class, () -> files.list(directory + "_missing"));
      Files.setPosixFilePermissions(store, PosixFilePermissions.fromString("---------"));
      assumeTrue(!Files.isReadable(store), "the test process can bypass file permissions");
      for (var path : List.of(directory, file)) {
        var failure =
            assertThrows(
                IOException.class,
                () -> {
                  if (path.equals(directory)) files.list(path);
                  else files.readBytes(path, 64);
                });
        assertEquals(
            "Studio can’t read " + path + ". Check the folder’s permissions.",
            failure.getMessage());
        assertNull(failure.getCause(), "The underlying file exception contains the absolute path");
      }
      var textFailure = assertThrows(IOException.class, () -> files.readText(file));
      assertEquals(
          "Studio can’t read " + file + ". Check the folder’s permissions.",
          textFailure.getMessage());
    } finally {
      Files.setPosixFilePermissions(store, permissions);
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  private ModuleContext worldContext(
      LanguageServer server, TestModuleServices services, boolean mapped) throws Exception {
    root = root.toRealPath();
    var shared = Files.createDirectory(root.resolve(".ae-world"));
    var bay = Files.createDirectory(root.resolve("bay"));
    Files.writeString(
        root.resolve("world.ae"),
        "world hall { # uses = [\"decoy\"]\n format = 2 language = 1 uses = [\"test.module\"] }");
    Files.writeString(
        bay.resolve("assembly.ae"),
        "assembly bay { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,2,3] } }");
    var legacy =
        mapped
            ? ",\"legacy\":{\"acceptances\":0,\"archive\":\"sha256:"
                + "a".repeat(64)
                + "\",\"assembly\":\"bay\",\"design_paths\":{\"assembly.ae\":\"assembly_design_2.ae\"},"
                + "\"manifest\":null,\"plans\":{},\"receipts\":0}"
            : "";
    Files.writeString(
        shared.resolve("format.json"),
        "{\"features\":[],\"format\":2" + legacy + ",\"world\":\"hall\"}");
    var world = inspection();
    var host = new Host();
    host.selected =
        new Workspace.Selected(
            List.of(new Workspace.Element("bay.gate", Optional.of("bay/assembly_design_2.ae"))));
    return edt(() ->
        new ModuleContext(
            world, host.selection, host.camera, services.bindings(server), ignored -> {}));
  }

  @Test
  void worldModuleBindsLocalSelectionAndJobsToTheInspectedAssembly() throws Exception {
    try (var server = new LanguageServerSession()) {
      var services = new TestModuleServices();
      var context = worldContext(server, services, true);
      try {
        edt(() -> {
          var selected = context.selection().current().elements().getFirst();
          assertEquals("gate", selected.id());
          assertEquals(
              Optional.of("kits/stone.aekit"), context.selection().dataFile("gate", "kit"));
          assertEquals(
              Optional.of("library:kits/stone.aekit"),
              context.selection().dataFile("gate", "library_kit"));
          assertEquals(Optional.of("assembly.ae"), selected.file());
          var jobs = context.jobs();
          jobs.start(new Jobs.Request("build", Map.of("element", "gate")));
          jobs.start(
              new Jobs.Request(
                  "build", Map.of("path", "assembly.ae", "line", "0", "character", "2")));
          assertEquals(Map.of("element", "bay.gate"), services.requests.getFirst().arguments());
          assertEquals(
              Map.of("path", "bay/assembly_design_2.ae", "line", "0", "character", "2"),
              services.requests.getLast().arguments());
          assertThrows(
              IllegalArgumentException.class,
              () -> jobs.start(new Jobs.Request("build", Map.of("element", "other.gate"))));
          for (var path :
              List.of(
                  "../other/gate.ae",
                  "site.ae",
                  "assembly_design_2.ae",
                  "data/shape.ae",
                  "hidden//gate.ae",
                  ".ae/jobs/gate.ae"))
            assertThrows(
                IllegalArgumentException.class,
                () -> jobs.start(new Jobs.Request("build", Map.of("path", path))));
          assertEquals(2, services.requests.size());
          for (var file : List.of("world.ae", "assembly.ae", "new.ae")) {
            jobs.startSurvey(
                new Jobs.SurveyRequest("sample", Jobs.SurveyArea.DRAWN_BOX, Map.of(), file));
          }
          assertEquals(
              List.of("bay/world.ae", "bay/assembly_design_2.ae", "bay/new.ae"),
              services.surveys.stream().map(Jobs.SurveyRequest::path).toList());
          assertThrows(
              IllegalArgumentException.class,
              () ->
                  jobs.startSurvey(
                      new Jobs.SurveyRequest(
                          "sample", Jobs.SurveyArea.DRAWN_BOX, Map.of(), "assembly_design_2.ae")));
          return null;
        });
      } finally {
        edt(() -> {
          context.close();
          return null;
        });
      }
    }
  }

  @Test
  void worldDrawingTranslatesPicksAndBothSnapshotsAndPicturesUseLocalNames() throws Exception {
    try (var server = new LanguageServerSession()) {
      var services = new TestModuleServices();
      var context = worldContext(server, services, true);
      edt(() -> {
        try {
          var tool =
              context.tool(
                  new Viewport.Tool(
                      "tool",
                      "Tool",
                      "Edit the selected shape.",
                      "area",
                      "worker",
                      "activate",
                      Optional::empty,
                      true));
          var host = services.tools.getFirst();
          tool.requestActivation(Map.of("target", List.of("gate", "bay.post")));
          assertEquals(Map.of("target", List.of("bay.gate", "bay.post")), host.picks);
          assertThrows(
              IllegalArgumentException.class,
              () -> tool.requestActivation(Map.of("target", List.of("other.gate"))));
          assertEquals(1, host.activations);
          var results = new ArrayList<Viewport.Finished>();
          tool.listenFinished(results::add);
          var digest = "a".repeat(64);
          var library = "libraries/" + digest + "/site.ae";
          var before =
              new Workspace.Selected(
                  List.of(new Workspace.Element("bay.post", Optional.of(".ae-world/" + library))));
          var after =
              new Workspace.Selected(
                  List.of(
                      new Workspace.Element("bay.gate", Optional.of("bay/assembly_design_2.ae"))));
          host.listeners
              .getFirst()
              .accept(
                  new Viewport.Finished(
                      List.of(),
                      before,
                      after,
                      Optional.of(
                          new Viewport.DesignText(
                              "bay/assembly_design_2.ae", "unsaved bay.gate"))));
          var result = results.getFirst();
          assertEquals(
              new Workspace.Element("post", Optional.of(".ae/" + library)),
              result.before().elements().getFirst());
          assertEquals(context.selection().current(), result.after());
          assertEquals(
              Optional.of(new Viewport.DesignText("assembly.ae", "unsaved bay.gate")),
              result.design());
          var pictures = new ArrayList<String>();
          context.pictures(
              new Contributions.ElementPictures() {
                @Override
                public boolean pictures(String kind, String member) {
                  return true;
                }

                @Override
                public Optional<Contributions.Picture> picture(String element) {
                  pictures.add(element);
                  return Optional.empty();
                }
              });
          context.pictures("gate", "post").orElseThrow().apply("bay.post");
          assertEquals(List.of("post"), pictures);
          return null;
        } finally {
          context.close();
        }
      });
    }
  }

  @Test
  void worldModuleReadsLiveHeadersAndMappedDesignWithoutMaterializingASite() throws Exception {
    try (var server = new LanguageServerSession()) {
      var context = worldContext(server, new TestModuleServices(), true);
      try {
        var files = edt(context::siteFiles);
        var design = Path.of("bay/assembly_design_2.ae");
        Files.writeString(root.resolve(design), "saved");
        Files.writeString(root.resolve("bay/assembly_design.ae"), "other");
        Files.writeString(root.resolve("world.lock"), "locked");
        Files.writeString(root.resolve("bay/world.ae"), "local design");
        var header =
            "site hall {\n  language = 1\n  uses = [\"test.module\"]\n"
                + "  dimension = \"minecraft:overworld\"\n  bounds = { min = [0,0,0] max = [1,2,3] }\n}\n";
        assertEquals(header, files.readText("site.ae"));
        var bytes = header.getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(bytes, files.readBytes("site.ae", bytes.length));
        assertThrows(IOException.class, () -> files.readBytes("site.ae", bytes.length - 1));
        assertEquals(
            List.of(".ae", "ae.lock", "assembly.ae", "assembly_design.ae", "site.ae", "world.ae"),
            files.list("."));
        assertEquals("locked", files.readText("ae.lock"));
        assertEquals(
            "assembly.ae",
            assertThrows(NotDirectoryException.class, () -> files.list("assembly.ae")).getFile());
        assertEquals(
            "site.ae",
            assertThrows(NotDirectoryException.class, () -> files.list("site.ae")).getFile());
        assertThrows(IllegalArgumentException.class, () -> files.readText("assembly_design_2.ae"));
        server.openDocument(design, "unsaved");
        assertEquals("saved", files.readText("assembly.ae"));
        assertEquals("unsaved", files.readDesignText("assembly.ae", 7));
        assertThrows(IOException.class, () -> files.readDesignText("assembly.ae", 6));
        server.openDocument(Path.of("world.ae"), "world hall { format = 2 language = 1 }");
        server.openDocument(Path.of("bay/world.ae"), "local edit");
        assertEquals("local design", files.readText("world.ae"));
        assertEquals("local edit", files.readDesignText("world.ae"));
        assertEquals(
            header.replace("  uses = [\"test.module\"]\n", ""), files.readDesignText("site.ae"));
        assertEquals(header, files.readText("site.ae"));
        server.closeDocument(design);
        Files.writeString(root.resolve(design), "updated");
        assertEquals("updated", files.readDesignText("assembly.ae"));
        Files.delete(root.resolve(design));
        assertEquals(
            "assembly.ae",
            assertThrows(NoSuchFileException.class, () -> files.readDesignText("assembly.ae"))
                .getFile());
        assertFalse(files.list(".").contains("assembly.ae"));
        assertFalse(Files.exists(root.resolve("site.ae")));
        assertFalse(Files.exists(root.resolve("bay/site.ae")));
      } finally {
        edt(() -> {
          context.close();
          return null;
        });
      }
    }
  }

  private WorldInspection.World inspection() throws IOException {
    var point = new WorldInspection.Point(0, 0, 0);
    var scope =
        new WorldInspection.Assembly(
            "bay", "minecraft:overworld", point, new WorldInspection.Point(1, 2, 3));
    return new WorldInspection.World(WorldFormat.read(root, "hall", "bay"), scope, null);
  }

  private void checkLibraryPaths(String digest) throws IOException {
    var mapping = new WorldModuleFiles(inspection(), "test.module");
    assertThrows(
        IllegalArgumentException.class,
        () -> mapping.localPath(".ae-world/libraries/other/site.ae"));
    assertThrows(
        IllegalArgumentException.class,
        () -> mapping.localPath(".ae-world/libraries/" + digest + "/../site.ae"));
    assertThrows(
        IllegalArgumentException.class,
        () -> mapping.designPath(".ae/libraries/" + digest + "/site.ae", true));
  }

  @Test
  void worldModuleKeepsLibrariesKitsAndPrivateStoresWithinTheLogicalBoundary() throws Exception {
    try (var server = new LanguageServerSession()) {
      var services = new TestModuleServices();
      var context = worldContext(server, services, false);
      try {
        var files = edt(context::siteFiles);
        var digest = "a".repeat(64);
        checkLibraryPaths(digest);
        var library = Files.createDirectories(root.resolve(".ae-world/libraries/" + digest));
        Files.writeString(library.resolve("site.ae"), "library");
        var kit = Files.createDirectories(root.resolve("bay/data")).resolve("panels.aekit");
        Files.writeString(kit, "kit");
        var own = Files.createDirectories(root.resolve(".ae-world/studio/bay/test.module"));
        Files.writeString(own.resolve("state"), "private");
        Files.createDirectories(own.resolveSibling("other"));
        Files.createSymbolicLink(own.resolve("link"), kit);
        Files.createSymbolicLink(root.resolve("bay/alias"), own);
        assertEquals(List.of(".ae/libraries", ".ae/test.module"), files.list(".ae"));
        assertEquals(
            List.of(".ae/libraries/" + digest + "/site.ae"), files.list(".ae/libraries/" + digest));
        assertEquals("library", files.readText(".ae/libraries/" + digest + "/site.ae"));
        assertEquals(List.of("data/panels.aekit"), files.list("data"));
        assertEquals("kit", files.readText("data/panels.aekit"));
        assertEquals(List.of(".ae/test.module/state"), files.list(".ae/test.module"));
        assertEquals("private", files.readText(".ae/test.module/state"));
        for (var path :
            List.of(
                ".ae/other",
                ".ae/components",
                ".ae/jobs",
                ".ae-world/undo.pack",
                "world.lock",
                "alias/state",
                ".ae/test.module/link",
                "data/stores/other",
                "../world.ae"))
          assertThrows(IllegalArgumentException.class, () -> files.readText(path), path);
        for (var path :
            List.of("assembly.ae", "ae.lock", "data/missing.aekit", ".ae/test.module/missing"))
          assertEquals(
              path, assertThrows(NoSuchFileException.class, () -> files.readText(path)).getFile());
        assertEquals(
            "data/panels.aekit",
            assertThrows(NotDirectoryException.class, () -> files.list("data/panels.aekit"))
                .getFile());
        edt(() -> {
          context.checkpointStore(".ae/test.module");
          context.checkpointStore("data/stores/test.module");
          assertThrows(IllegalArgumentException.class, () -> context.checkpointStore(".ae/other"));
          return null;
        });
        assertEquals(
            List.of(".ae-world/studio/bay/test.module", "bay/data/stores/test.module"),
            services.checkpointStores);
        Files.writeString(root.resolve(".ae-world/format.json"), "{}");
        assertThrows(IOException.class, () -> files.readText("data/panels.aekit"));
      } finally {
        edt(() -> {
          context.close();
          return null;
        });
      }
    }
  }

  @Test
  void worldModuleRefusesHardLinksAndNestedWorldsAfterTheContextOpens() throws Exception {
    try (var server = new LanguageServerSession()) {
      var context = worldContext(server, new TestModuleServices(), false);
      try {
        var files = edt(context::siteFiles);
        var parts = Files.createDirectories(root.resolve("bay/inner/parts"));
        var alias = parts.resolve("alias.ae");
        var name = "inner/parts/alias.ae";
        Files.writeString(root.resolve(".ae-world/undo.pack"), "archive");
        for (var source : List.of("world.ae", "bay/assembly.ae", ".ae-world/undo.pack")) {
          Files.createLink(alias, root.resolve(source));
          assertThrows(IOException.class, () -> files.readText(name));
          assertThrows(IOException.class, () -> files.readBytes(name, 1024));
          assertThrows(IOException.class, () -> files.readDesignText(name));
          assertThrows(IOException.class, () -> files.list("inner/parts"));
          Files.delete(alias);
        }
        Files.writeString(alias, "saved");
        server.openDocument(Path.of("bay").resolve(name), "unsaved");
        assertEquals("unsaved", files.readDesignText(name));
        Files.createDirectory(root.resolve("bay/inner/.ae-world"));
        assertThrows(IOException.class, () -> files.readText(name));
        assertThrows(IOException.class, () -> files.readBytes(name, 1024));
        assertThrows(IOException.class, () -> files.readDesignText(name));
        assertThrows(IOException.class, () -> files.list("inner/parts"));
        assertThrows(IOException.class, () -> files.list("."));
        Files.delete(alias);
        assertThrows(IOException.class, () -> files.readDesignText(name));
      } finally {
        edt(() -> {
          context.close();
          return null;
        });
      }
    }
  }

  @Test
  void effectiveDesignReadsFollowOpenChangesAndCloseWithoutDiskWrites() throws Exception {
    var path = Path.of("site.ae");
    Files.writeString(root.resolve(path), "saved");
    try (var server = new LanguageServerSession()) {
      var context = edt(() -> context(server));
      try {
        var files = edt(context::siteFiles);
        var heard = new AtomicInteger();
        var sub =
            edt(() ->
                files.listenDesignChanges(() -> {
                  assertTrue(EventQueue.isDispatchThread());
                  heard.incrementAndGet();
                }));
        assertEquals("saved", files.readDesignText("site.ae"));
        server.openDocument(path, "opened");
        assertEquals("opened", files.readDesignText("site.ae"));
        server.changeDocument(path, "unsaved");
        assertEquals("unsaved", files.readDesignText("site.ae"));
        assertEquals("saved", Files.readString(root.resolve(path)));
        Files.delete(root.resolve(path));
        assertEquals("unsaved", files.readDesignText("site.ae"));
        Files.writeString(root.resolve(path), "saved");
        server.closeDocument(path);
        assertEquals("saved", files.readDesignText("site.ae"));
        edt(() -> {
          assertEquals(3, heard.get());
          sub.close();
          return null;
        });
        server.watchedFilesChanged();
        edt(() -> {
          assertEquals(3, heard.get());
          return null;
        });
      } finally {
        edt(() -> {
          context.close();
          return null;
        });
      }
    }
  }

  @Test
  void boundedDesignReadsCountUtf16AndPreferTheEntireEffectiveBuffer() throws Exception {
    var path = Path.of("site.ae");
    Files.writeString(root.resolve(path), "é🚧");
    Files.writeString(root.resolve("empty.ae"), "");
    Files.writeString(root.resolve("notes.txt"), "not a design");
    Files.createSymbolicLink(root.resolve("alias.ae"), path);
    try (var server = new LanguageServerSession()) {
      var context = edt(() -> context(server));
      try {
        var files = edt(context::siteFiles);
        assertEquals("", files.readDesignText("empty.ae", 0));
        assertEquals("é🚧", files.readDesignText("site.ae", 3));
        assertEquals("é🚧", files.readDesignText("site.ae", Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> files.readDesignText("site.ae", -1));
        assertThrows(IllegalArgumentException.class, () -> files.readDesignText("../site.ae", 3));
        assertThrows(IllegalArgumentException.class, () -> files.readDesignText("notes.txt", 3));
        var diskRefusal = assertThrows(IOException.class, () -> files.readDesignText("site.ae", 2));
        assertTrue(diskRefusal.getMessage().contains("site.ae"));
        assertTrue(diskRefusal.getMessage().contains("display limit of 2"));

        server.openDocument(path, "profile 🚧");
        assertEquals("profile 🚧", files.readDesignText("alias.ae", 10));
        var bufferRefusal =
            assertThrows(IOException.class, () -> files.readDesignText("alias.ae", 3));
        assertTrue(bufferRefusal.getMessage().contains("alias.ae"));
        assertTrue(bufferRefusal.getMessage().contains("display limit of 3"));
        server.changeDocument(path, "");
        assertEquals("", files.readDesignText("site.ae", 0));
        server.closeDocument(path);
        assertEquals("é🚧", files.readDesignText("alias.ae", 3));
        edt(() -> {
          assertThrows(IllegalStateException.class, () -> files.readDesignText("site.ae", 3));
          return null;
        });
      } finally {
        edt(() -> {
          context.close();
          return null;
        });
      }
    }
  }

  @Test
  void boundedDesignReadsStopBeforeTheTailButPropagateDecodingAndIoFailures() throws Exception {
    var large = root.resolve("large.ae");
    byte[] malformed = {(byte) 0xff};
    Files.writeString(large, "x".repeat(32_000));
    Files.write(large, malformed, StandardOpenOption.APPEND);
    Files.write(root.resolve("malformed.ae"), malformed);
    Files.write(root.resolve("beyond.ae"), new byte[] {'x', (byte) 0xff});
    Files.write(
        root.resolve("bad-pair.ae"),
        new byte[] {(byte) 0xf0, (byte) 0x90, (byte) 0x80, (byte) 0xff});
    var context = edt(this::context);
    try {
      var files = edt(context::siteFiles);
      var refusal = assertThrows(IOException.class, () -> files.readDesignText("large.ae", 8));
      assertTrue(refusal.getMessage().contains("display limit of 8"));
      var zero = assertThrows(IOException.class, () -> files.readDesignText("beyond.ae", 0));
      assertTrue(zero.getMessage().contains("display limit of 0"));
      assertThrows(CharacterCodingException.class, () -> files.readDesignText("large.ae", 40_000));
      assertThrows(CharacterCodingException.class, () -> files.readDesignText("malformed.ae", 1));
      assertThrows(CharacterCodingException.class, () -> files.readDesignText("bad-pair.ae", 0));
      assertThrows(IOException.class, () -> files.readDesignText("missing.ae", 0));
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  @Test
  void findingsFollowTheLiveDiagnosticSetByElementAndReleaseQueuedUpdates() throws Exception {
    var source = new FindingsSource();
    var failures = new ArrayList<ExtensionCalls.Notice>();
    var context = edt(() -> context(source.server()));
    try (var reports = ExtensionCalls.listen("test.module", failures::add)) {
      assertNotNull(reports);
      var received = new ArrayList<List<Workspace.Finding>>();
      var subscription =
          edt(() -> {
            var findings = context.findings();
            assertEquals(List.of(), findings.current("absent"));
            var snapshot = findings.current("bank");
            assertEquals(bankFindings(), snapshot);
            assertEquals(
                List.of(
                    new Workspace.Finding(
                        "AE1001",
                        "error",
                        "Other element.",
                        "ridge",
                        Optional.of(new Workspace.Range("plots.ae", 0, 0, 0, 2)))),
                findings.current("ridge"));
            assertThrows(UnsupportedOperationException.class, snapshot::clear);
            return findings.listen(
                "bank",
                next -> {
                  assertTrue(EventQueue.isDispatchThread());
                  received.add(next);
                });
          });
      Runnable notification = source.changed.get();
      assertNotNull(notification, "The findings listener must subscribe to the server");
      source.diagnostics.set(List.of());
      notification.run();
      edt(() -> {
        assertEquals(List.of(List.of()), received);
        // Hold this EDT turn until the server callback has queued another delivery.
        CompletableFuture.runAsync(notification).get(5, TimeUnit.SECONDS);
        subscription.close();
        return null;
      });
      assertNull(source.changed.get());
      notification.run();
      edt(() -> {
        assertEquals(
            List.of(List.of()), received, "Closed listeners must ignore queued and late updates");
        context.findings().listen("bank", received::add);
        var pending = source.changed.get();
        CompletableFuture.runAsync(pending).get(5, TimeUnit.SECONDS);
        context.close();
        return null;
      });
      assertNull(source.changed.get(), "Closing the module must release its remaining listener");
      edt(() -> {
        assertEquals(List.of(List.of()), received, "Module close must also discard queued updates");
        assertEquals(List.of(), failures, "Retired callbacks must not report extension failures");
        return null;
      });
    } finally {
      edt(() -> {
        context.close();
        return null;
      });
    }
  }

  private static List<Workspace.Finding> bankFindings() {
    return List.of(
        bankFinding("error", "Check the grade.", 2, 4, false),
        bankFinding("error", "The grade changed.", 5, 6, true),
        bankFinding("info", "No solve yet.", 7, 8, true),
        bankFinding("error", "Unreadable solve.", 9, 10, false),
        new Workspace.Finding("AE4090", "warning", "No support.", "bank", Optional.empty()));
  }

  private static Workspace.Finding bankFinding(
      String severity, String message, int start, int end, boolean needsSolve) {
    return new Workspace.Finding(
        "AE3005",
        severity,
        message,
        "bank",
        Optional.of(new Workspace.Range("plots.ae", 3, start, 3, end)),
        needsSolve);
  }

  private static final class FindingsSource {
    private final AtomicReference<Runnable> changed = new AtomicReference<>();
    private final AtomicReference<List<LanguageServer.Diagnostic>> diagnostics =
        new AtomicReference<>(
            List.of(
                new LanguageServer.Diagnostic(
                    "plots.ae", 3, 2, 4, 1, "AE3005", null, null, "Check the grade."),
                new LanguageServer.Diagnostic(
                    "plots.ae", 3, 5, 6, 1, "AE3005", null, "stale", "The grade changed."),
                new LanguageServer.Diagnostic(
                    "plots.ae",
                    3,
                    7,
                    8,
                    3,
                    "AE3005",
                    null,
                    "absent",
                    "No solve yet.",
                    null,
                    "",
                    "",
                    "bank",
                    true,
                    "pending"),
                new LanguageServer.Diagnostic(
                    "plots.ae", 3, 9, 10, 1, "AE3005", null, "invalid", "Unreadable solve."),
                new LanguageServer.Diagnostic(
                    "site.ae",
                    0,
                    0,
                    0,
                    2,
                    "AE4090",
                    null,
                    "",
                    "No support.",
                    null,
                    "",
                    "",
                    "bank",
                    false),
                new LanguageServer.Diagnostic(
                    "plots.ae", 0, 0, 2, 1, "AE1001", null, "", "Other element.")));

    private LanguageServer server() {
      return (LanguageServer)
          Proxy.newProxyInstance(
              LanguageServer.class.getClassLoader(),
              new Class<?>[] {LanguageServer.class},
              (owner, method, args) ->
                  switch (method.getName()) {
                    case "diagnostics" -> diagnostics.get();
                    case "elements" ->
                        List.of(
                            new LanguageServer.Element(
                                "bank", "bank", "test.module", "plots.ae", 2, 4, null),
                            new LanguageServer.Element(
                                "ridge", "ridge", "test.other", "plots.ae", 0, 1, null));
                    case "elementsStale" -> false;
                    case "designCurrent" -> true;
                    case "onChange" -> {
                      var listener = (Runnable) args[0];
                      assertTrue(
                          changed.compareAndSet(null, listener),
                          "Only one active listener expected");
                      yield (Runnable) () -> changed.compareAndSet(listener, null);
                    }
                    default -> throw new AssertionError(method);
                  });
    }
  }

  private ModuleContext context(LanguageServer server) {
    var host = new Host();
    return new ModuleContext(
        root,
        host.selection,
        host.camera,
        new TestModuleServices().bindings(server),
        message -> {});
  }

  private ModuleContext context() {
    var host = new Host();
    return new ModuleContext(
        root, host.selection, host.camera, new TestModuleServices().bindings(), message -> {});
  }

  private static Contributions.Action action(String id) {
    return new Contributions.Action(
        id,
        "Action",
        "Inspect the selection.",
        Optional.of("inspect"),
        Optional.empty(),
        Optional::empty,
        () -> {});
  }

  private static <T> T edt(Callable<T> body) throws Exception {
    var task = new FutureTask<>(body);
    EventQueue.invokeAndWait(task);
    return task.get();
  }

  private static void await(CountDownLatch latch) throws InterruptedException {
    assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out waiting for controlled work");
  }

  private static final class Host {
    private Workspace.Selected selected =
        new Workspace.Selected(List.of(new Workspace.Element("element", Optional.of("site.ae"))));
    private final Workspace.CameraPlace place =
        new Workspace.CameraPlace(new Workspace.Point(0, 0, 0), new Workspace.Point(1, 1, 1));
    private final List<Consumer<Workspace.Selected>> selectionCallbacks = new ArrayList<>();
    private final List<Consumer<Workspace.CameraPlace>> cameraCallbacks = new ArrayList<>();
    private Workspace.CameraPlace requested;

    private final Workspace.Selection selection =
        new Workspace.Selection() {
          @Override
          public Optional<String> dataFile(String element, String member) {
            if (!element.equals(selected.elements().getFirst().id())) return Optional.empty();
            return switch (member) {
              case "kit" -> Optional.of("kits/stone.aekit");
              case "library_kit" -> Optional.of("library:kits/stone.aekit");
              default -> Optional.empty();
            };
          }

          public Workspace.Selected current() {
            return selected;
          }

          @Override
          public Registration listen(Consumer<Workspace.Selected> listener) {
            selectionCallbacks.add(listener);
            return () -> selectionCallbacks.remove(listener);
          }
        };

    private final Workspace.Camera camera =
        new Workspace.Camera() {
          @Override
          public Workspace.CameraPlace current() {
            return place;
          }

          @Override
          public Registration listen(Consumer<Workspace.CameraPlace> listener) {
            cameraCallbacks.add(listener);
            return () -> cameraCallbacks.remove(listener);
          }

          @Override
          public void requestMove(Workspace.CameraPlace next) {
            requested = next;
          }
        };
  }

  private static final class ManualExecutor extends AbstractExecutorService {
    private final Queue<Runnable> queue = new ArrayDeque<>();
    private boolean shutdown;

    @Override
    public synchronized void execute(Runnable task) {
      if (shutdown) {
        throw new RejectedExecutionException();
      }
      queue.add(task);
    }

    void runNext() {
      Runnable task;
      synchronized (this) {
        task = queue.remove();
      }
      task.run();
    }

    @Override
    public synchronized void shutdown() {
      shutdown = true;
    }

    @Override
    public synchronized List<Runnable> shutdownNow() {
      shutdown = true;
      var pending = List.copyOf(queue);
      queue.clear();
      return pending;
    }

    @Override
    public synchronized boolean isShutdown() {
      return shutdown;
    }

    @Override
    public synchronized boolean isTerminated() {
      return shutdown && queue.isEmpty();
    }

    @Override
    public synchronized boolean awaitTermination(long timeout, TimeUnit unit) {
      return isTerminated();
    }
  }

  /// Every id a component contributes names that component, however many dots its id holds.
  @Test
  void everyContributedIdNamesItsComponent() {
    for (var id :
        List.of(
            ModuleContext.actionId("terrain.tools", "grade.flat"),
            ModuleContext.toolId("terrain.tools", "brush"),
            ModuleContext.paneActionId("terrain.tools", "layers"))) {
      assertTrue(ModuleContext.contributed(id), id);
      assertEquals(Optional.of("terrain.tools"), ModuleContext.contributor(id), id);
    }
    assertEquals(
        Optional.of("rail-kit"), ModuleContext.contributor(ModuleContext.toolId("rail_kit", "x")));
    assertFalse(ModuleContext.contributed("view.solve"));
    assertEquals(Optional.empty(), ModuleContext.contributor("view.solve"));
  }
}
