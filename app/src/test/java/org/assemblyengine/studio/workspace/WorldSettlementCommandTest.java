package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldInspection.Read;
import org.assemblyengine.studio.artifacts.WorldInspection.World;
import org.assemblyengine.studio.artifacts.WorldPlanFixtures;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.MutationReview;
import org.assemblyengine.studio.cli.MutationRuns;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.workspace.command.LocalCommandRuns;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.WorkspaceEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldSettlementCommandTest {
  private static final String CLEAR =
      """
      {"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,-1,0]},"dimension":"minecraft:overworld","name":"bay"}],"engine":{"features":[],"read":[2],"write":[2]},"features":[],"kind":"world","operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
      """;
  private static final String PENDING =
      CLEAR
          .replace(
              "\"operation\":null,\"path\":\"world.ae\"",
              "\"operation\":\"publish\",\"path\":\".ae-world/.publish-pending\"")
          .replace("\"settlement\":null", "\"settlement\":\"ae world settle\"");
  @TempDir Path temp;
  private Path root;
  private Path config;
  private Engine engine;
  private World initial;
  private final LocalCommandRuns runs = new LocalCommandRuns();
  private CommandBindings bindings;
  private final AtomicReference<String> prompt = new AtomicReference<>();
  private final AtomicReference<String> status = new AtomicReference<>();
  private final CountDownLatch finished = new CountDownLatch(1);
  private final AtomicReference<Read> session = new AtomicReference<>();
  private Runnable whenSubmitted = () -> {};
  private WorldSettlementCommand command;
  private boolean accept = true;

  @BeforeEach
  void setup() throws Exception {
    temp = temp.toRealPath();
    root = Files.createDirectory(temp.resolve("project"));
    Files.createFile(root.resolve("world.ae"));
    Files.createFile(Files.createDirectory(root.resolve("bay")).resolve("assembly.ae"));
    var store = Files.createDirectory(root.resolve(".ae-world"));
    Files.writeString(
        store.resolve("format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    Files.writeString(store.resolve(".publish-pending"), "pending");
    Files.writeString(temp.resolve("inspection"), PENDING);
    config = Files.writeString(temp.resolve("servers.json"), "{}");
    var executable =
        Files.writeString(
            temp.resolve("ae"),
            """
            #!/bin/sh
            case "$*" in
              'world inspect --json') cat ../inspection ;;
              *) echo "$*" >> ../log
                 if test -f ../after; then mv ../after ../inspection; fi
                 if test -f ../interrupted; then exit 1; fi
                 echo '{"event":"started","command":"world settle"}'
                 echo '{"event":"finished"}' ;;
            esac
            """);
    assertTrue(executable.toFile().setExecutable(true));
    engine = Engine.of(executable);
    initial = (World) new WorldInspect().read(engine, root);
    session.set(new Read(initial, System.nanoTime(), System.nanoTime()));
    bind(initial);
  }

  private void bind(World world) {
    command =
        new WorldSettlementCommand(
            new SiteScope(root, world),
            session::get,
            WorkspaceEngine.fixed(engine),
            () -> config,
            runs,
            () -> false,
            text -> {
              assertTrue(SwingUtilities.isEventDispatchThread());
              prompt.set(text);
              return accept;
            },
            text -> {
              status.set(text);
              if (text.equals("Settling world.")) whenSubmitted.run();
              if (!text.equals("Preparing world settlement for review.")
                  && !text.equals("Settling world.")) finished.countDown();
            },
            () -> {});
    bindings = new CommandBindings();
    command.bind(bindings);
  }

  private void invoke() throws Exception {
    SwingUtilities.invokeAndWait(() -> assertNull(bindings.dispatch("server.settle", null, null)));
    assertTrue(finished.await(10, TimeUnit.SECONDS), status.get());
    SwingUtilities.invokeAndWait(() -> {});
  }

  @Test
  void cancellingReviewNeverStartsTheCommand() throws Exception {
    accept = false;
    invoke();
    assertTrue(
        prompt.get().contains("publish at .ae-world/.publish-pending in world hall, assembly bay"));
    for (var item :
        new String[] {
          root.toString(),
          engine.executable().toString(),
          "world",
          "settle",
          "--servers",
          config.toString()
        }) assertTrue(prompt.get().contains(item), item);
    assertFalse(Files.exists(temp.resolve("log")));
    SwingUtilities.invokeAndWait(() -> assertTrue(command.reason().contains("ae world settle")));
  }

  @Test
  void verifiedSettlementSupersedesTheOldSessionEvenAfterDisconnect() throws Exception {
    Files.writeString(temp.resolve("after"), CLEAR);
    invoke();
    assertEquals("World settled.", status.get());
    assertEquals(
        "--json world settle --servers " + config + "\n", Files.readString(temp.resolve("log")));
    SwingUtilities.invokeAndWait(() -> {
      assertNull(command.reason());
      session.set(null);
      assertNull(command.reason());
      assertTrue(bindings.unavailableReason("server.settle").contains("no pending"));
      session.set(new Read(initial, System.nanoTime(), System.nanoTime()));
      assertTrue(command.reason().contains("publish"));
    });
  }

  @Test
  void aDelayedHandshakeCannotRestorePendingWorkAfterSettlement() throws Exception {
    var stale = new Read(initial, System.nanoTime(), System.nanoTime());
    Files.writeString(temp.resolve("after"), CLEAR);
    invoke();
    SwingUtilities.invokeAndWait(() -> {
      session.set(stale);
      assertNull(command.reason());
    });
  }

  @Test
  void aHandshakeDeliveredDuringSettlementCannotHideItsVerifiedResult() throws Exception {
    var stale =
        new Read(
            new World(initial.format(), initial.assembly(), initial.pending()),
            System.nanoTime(),
            System.nanoTime());
    whenSubmitted =
        () -> {
          session.set(stale);
          assertTrue(command.reason().contains("Wait"));
        };
    Files.writeString(temp.resolve("after"), CLEAR);
    invoke();
    SwingUtilities.invokeAndWait(() -> assertNull(command.reason()));
  }

  @Test
  void anOverlappingHandshakeRequiresAFreshReadBeforeChangingTheNotice() throws Exception {
    long started = System.nanoTime();
    Files.writeString(temp.resolve("after"), CLEAR);
    invoke();
    SwingUtilities.invokeAndWait(() -> {
      session.set(new Read(initial, started, System.nanoTime()));
      assertTrue(command.reason().contains("Checking"));
    });
    var checked = new CountDownLatch(1);
    SwingUtilities.invokeAndWait(() -> {
      var timer = new javax.swing.Timer(10, null);
      timer.addActionListener(event -> {
        if (command.reason() == null) {
          timer.stop();
          checked.countDown();
        }
      });
      timer.start();
    });
    assertTrue(checked.await(10, TimeUnit.SECONDS));
  }

  @Test
  void externalReceiptChangesRefreshSettlementUntilTheReceiptIsComplete() throws Exception {
    Files.delete(root.resolve(".ae-world/.publish-pending"));
    var path = ".ae-world/history/entries/r-000000000001/receipt.json";
    var receipt = root.resolve(path);
    Files.createDirectories(receipt.getParent());
    for (var operation : List.of("apply", "rollback")) {
      var pending =
          PENDING.replace(".ae-world/.publish-pending", path).replace("publish", operation);
      Files.writeString(temp.resolve("inspection"), pending);
      Files.writeString(receipt, "pending");
      SwingUtilities.invokeAndWait(() -> {
        command.historyChanged(List.of(receipt));
        assertTrue(command.reason().contains("Checking"));
      });
      awaitReason(operation);
      Files.writeString(temp.resolve("inspection"), CLEAR);
      Files.writeString(receipt, "completed");
      SwingUtilities.invokeAndWait(() -> {
        command.historyChanged(List.of(receipt));
        assertTrue(command.reason().contains("Checking"));
      });
      awaitReason(null);
    }
  }

  private void awaitReason(String expected) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    var reason = new AtomicReference<String>();
    do {
      SwingUtilities.invokeAndWait(() -> reason.set(command.reason()));
      var current = reason.get();
      if (expected == null ? current == null : current != null && current.contains(expected))
        return;
      Thread.sleep(10);
    } while (System.nanoTime() < deadline);
    throw new AssertionError("Expected " + expected + ", got " + reason.get());
  }

  @Test
  void interruptedApplyMakesSettlementAvailableWithoutReopening() throws Exception {
    Files.delete(root.resolve(".ae-world/.publish-pending"));
    Files.writeString(temp.resolve("inspection"), CLEAR);
    var clear = (World) new WorldInspect().read(engine, root);
    session.set(new Read(clear, System.nanoTime(), System.nanoTime()));
    bind(clear);
    Files.writeString(
        config,
        "{\"sandbox\":{\"key\":\"test-server-key\",\"port\":1,\"sandbox\":true,\"sites\":[\"/site\"]}}");
    var plan = WorldPlanFixtures.current(root);
    var review =
        MutationReview.captureWorld(
            MutationReview.Mode.APPLY, engine, clear, config, "sandbox", plan);
    Files.writeString(temp.resolve("after"), PENDING);
    Files.createFile(temp.resolve("interrupted"));
    var mutations = new MutationRuns();
    var stop =
        mutations.onCompletion(
            root, run -> SwingUtilities.invokeLater(() -> command.worldCommandFinished(run)));
    try {
      SwingUtilities.invokeAndWait(
          () -> assertTrue(bindings.unavailableReason("server.settle").contains("no pending")));
      mutations.submit(review);
      assertTrue(finished.await(10, TimeUnit.SECONDS), status.get());
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(command.reason().contains("publish"));
        assertNull(bindings.unavailableReason("server.settle"));
      });
    } finally {
      stop.run();
    }
  }

  @Test
  void aRefusalRefreshesPendingWorkWithoutLaunchingSettlement() throws Exception {
    Files.writeString(
        temp.resolve("inspection"),
        PENDING.replace("publish", "index").replace(".index-pending", "ownership/pending.json"));
    invoke();
    assertFalse(Files.exists(temp.resolve("log")));
    assertTrue(status.get().contains("pending operation changed"), status.get());
    SwingUtilities.invokeAndWait(
        () -> assertTrue(command.reason().contains("ownership/pending.json")));
  }

  @Test
  void anInterruptedCommandReportsTheFailureAndRefreshesTheNotice() throws Exception {
    Files.createFile(temp.resolve("interrupted"));
    Files.writeString(temp.resolve("after"), CLEAR);
    invoke();
    assertTrue(Files.exists(temp.resolve("log")));
    assertFalse(status.get().contains("World settled."));
    SwingUtilities.invokeAndWait(() -> assertNull(command.reason()));
  }
}
