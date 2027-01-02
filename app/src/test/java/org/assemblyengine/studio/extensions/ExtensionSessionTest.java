package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.awt.Component;
import java.awt.Container;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionSession.Recovery;
import org.assemblyengine.studio.extensions.ExtensionSession.UnavailableExtension;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.SwingTestSignals;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(20)
class ExtensionSessionTest {
  @TempDir Path temporary;
  private final List<ExtensionSession> sessions = new ArrayList<>();
  private final List<Notice> notices = new ArrayList<>();

  @BeforeEach
  void installTheme() throws Exception {
    edt(() -> {
      StudioTheme.install(Theme.DARK);
      return null;
    });
  }

  @AfterEach
  void closeSessions() throws Exception {
    edt(() -> {
      for (var session : sessions) session.close();
      return null;
    });
  }

  @Test
  void aLegacySiteWithEitherDeclarationCannotStartEvenItsPreapprovedPeer() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    var state = temporary.resolve("state");
    var first = session(site, state, (name, digest) -> true, () -> {});
    first.ready().get(5, TimeUnit.SECONDS);
    assertEquals(List.of("fixture.test"), edt(() -> names(first)));
    SwingUtilities.invokeAndWait(first::close);
    StandInComponent.pinEngineOnly(site, "pulse", List.of());
    StandInComponent.pinEngineOnly(site, "chime", List.of("pulse"));
    ExtensionFixtures.replace(site, "pulse", Map.of("compatibleSince", "1.0.0"), "1.0.0");
    assertLegacyRefused(site, state);
    StandInComponent.pinEngineOnly(site, "pulse", List.of());
    ExtensionFixtures.replace(
        site, "chime", Map.of("minimumVersions", Map.of("pulse", "1.0.0")), "1.0.0");
    assertLegacyRefused(site, state);
  }

  private void assertLegacyRefused(Path site, Path state) throws Exception {
    var starts = new AtomicInteger();
    var refused =
        edt(() -> {
          var session =
              new ExtensionSession(
                  site,
                  state,
                  host(site, starts::incrementAndGet),
                  (name, digest) -> fail("No consent before a verdict"),
                  notices::add,
                  notices::add);
          sessions.add(session);
          session.start();
          return session;
        });
    refused.ready().get(5, TimeUnit.SECONDS);
    assertEquals(0, starts.get());
    assertTrue(edt(() -> refused.loadedModules().isEmpty()));
    assertTrue(edt(() -> notices.getLast().message().contains("Convert it to a world")));
    SwingUtilities.invokeAndWait(refused::close);
  }

  @Test
  void aQueuedSavedApprovalCannotStartAfterTheWatcherDetectsNewBytes() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    var state = temporary.resolve("state");
    var first = session(site, state, (name, digest) -> true, () -> {});
    first.ready().get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(first::close);
    var tasks = new LinkedBlockingQueue<Runnable>();
    var consent = new ExtensionConsent(state.resolve("extension-consent"), tasks::add);
    var starts = new AtomicInteger();
    var session =
        edt(() -> {
          var opening =
              new ExtensionSession(
                  site,
                  state,
                  host(site, starts::incrementAndGet),
                  (name, digest) -> fail("The consent was saved"),
                  notices::add,
                  notices::add,
                  consent);
          sessions.add(opening);
          opening.start();
          return opening;
        });
    var lookup = tasks.poll(5, TimeUnit.SECONDS);
    assertNotNull(lookup);
    var blocked = new CountDownLatch(1);
    var resume = new CountDownLatch(1);
    SwingUtilities.invokeLater(() -> {
      blocked.countDown();
      try {
        resume.await(5, TimeUnit.SECONDS);
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
      }
    });
    try {
      assertTrue(blocked.await(5, TimeUnit.SECONDS));
      lookup.run();
      Files.writeString(site.resolve("ae.lock"), "\n", StandardOpenOption.APPEND);
      session.lockObsolete().get(4, TimeUnit.SECONDS);
    } finally {
      resume.countDown();
    }
    session.ready().get(5, TimeUnit.SECONDS);
    assertEquals(0, starts.get());
    assertTrue(edt(() -> session.loadedModules().isEmpty()));
  }

  @Test
  void aMalformedWorldLockRequestsTheEngineFindingAndRejectsAnUnexpectedApproval()
      throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("ae.lock"), "{\"components\":");
    var engine = new ComponentCompatibilityTest.Engine();
    var asks = new AtomicInteger();
    var session = openWorld(site, engine, asks);
    var request = engine.next();
    assertEquals(
        LockedModules.digest(Files.readAllBytes(site.resolve("world.lock"))), request.lock());
    request
        .reply()
        .complete(
            Map.of(
                "state",
                "unavailable",
                "finding",
                Map.of(
                    "code",
                    "AE8005",
                    "message",
                    "Invalid world.lock.",
                    "help",
                    "Repair the lock.")));
    session.ready().get(5, TimeUnit.SECONDS);
    assertEquals(
        "AE8005 Invalid world.lock.\nRepair the lock.", edt(() -> notices.getFirst().message()));
    assertTrue(edt(session::canRetry));
    SwingUtilities.invokeAndWait(session::retry);
    engine.next().compatible();
    SwingTestSignals.awaitState(session::canRetry, "the malformed lock to stay unavailable");
    assertEquals(0, asks.get());
    assertTrue(edt(() -> session.loadedModules().isEmpty()));
  }

  @Test
  void refusedWorldStartsNothingAndALockRepairNeedsNoReopen() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    StandInComponent.pin(site, "pulse", List.of());
    StandInComponent.pin(site, "chime", List.of("pulse"));
    ExtensionFixtures.replace(
        site, "chime", Map.of("minimumVersions", Map.of("pulse", "2.0.0")), "1.0.0");
    ExtensionFixtures.replace(site, "pulse", Map.of("compatibleSince", "1.0.0"), "1.9.0");
    var engine = new ComponentCompatibilityTest.Engine();
    var asks = new AtomicInteger();
    var session = openWorld(site, engine, asks);
    var request = engine.next();
    assertEquals(
        LockedModules.digest(Files.readAllBytes(site.resolve("world.lock"))), request.lock());
    assertEquals(0, asks.get());
    var message = "chime requires pulse 2.0.0 or later, but the world locks pulse 1.9.0.";
    var help = "Run ae component add chime pulse --distribution <file> --replace.";
    request
        .reply()
        .complete(
            Map.of(
                "state",
                "refused",
                "lock",
                request.lock(),
                "findings",
                List.of(Map.of("code", "AE8006", "message", message, "help", help))));
    session.ready().get(5, TimeUnit.SECONDS);
    assertTrue(edt(() -> session.loadedModules().isEmpty()));
    assertEquals(0, asks.get());
    assertEquals("AE8006 " + message + "\n" + help, edt(() -> notices.getFirst().message()));

    ExtensionFixtures.replace(site, "pulse", Map.of("compatibleSince", "1.0.0"), "2.0.0");
    var next = engine.next();
    assertEquals(LockedModules.digest(Files.readAllBytes(site.resolve("world.lock"))), next.lock());
    next.compatible();
    SwingTestSignals.awaitState(() -> session.loadedModules().size() == 3, "the repaired modules");
    assertEquals(List.of("fixture.test", "pulse", "chime"), edt(() -> names(session)));
    assertEquals(3, asks.get());
  }

  @Test
  void aProviderFloorAndMissingReleaseKeepAllPartsOffWithEachFindingIntact() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    StandInComponent.pin(site, "pulse", List.of());
    StandInComponent.pin(site, "chime", List.of("pulse"));
    StandInComponent.pin(site, "echo", List.of());
    StandInComponent.pin(site, "note", List.of("echo"));
    ExtensionFixtures.replace(site, "pulse", Map.of("compatibleSince", "2.0.0"), "2.1.0");
    ExtensionFixtures.replace(
        site, "chime", Map.of("minimumVersions", Map.of("pulse", "1.0.0")), "1.0.0");
    ExtensionFixtures.replace(
        site, "note", Map.of("minimumVersions", Map.of("echo", "1.0.0")), "1.0.0");
    var engine = new ComponentCompatibilityTest.Engine();
    var asks = new AtomicInteger();
    var session = openWorld(site, engine, asks);
    var request = engine.next();
    var first = "pulse 2.1.0 supports consumers from 2.0.0, but chime asks for 1.0.0.";
    var second = "note requires echo 1.0.0, but echo has no release.";
    var help = "Replace the locked components.";
    request
        .reply()
        .complete(
            Map.of(
                "state",
                "refused",
                "lock",
                request.lock(),
                "findings",
                List.of(
                    Map.of("code", "AE8006", "message", first, "help", help),
                    Map.of("code", "AE8006", "message", second, "help", help))));
    session.ready().get(5, TimeUnit.SECONDS);
    assertEquals(0, asks.get());
    assertTrue(edt(() -> session.loadedModules().isEmpty()));
    assertEquals(
        List.of("AE8006 " + first + "\n" + help, "AE8006 " + second + "\n" + help),
        edt(() -> notices.stream().map(Notice::message).toList()));
  }

  @Test
  void aMissingPartBlocksItsDependentButNotTheIndependentModule() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    var digest = StandInComponent.pin(site, "pulse", List.of());
    StandInComponent.pin(site, "chime", List.of("pulse"));
    Files.delete(site.resolve(".ae/components/" + digest + ".jar"));
    var engine = new ComponentCompatibilityTest.Engine();
    var asks = new AtomicInteger();
    var session = openWorld(site, engine, asks);
    var request = engine.next();
    var missing = Map.of("code", "AE8006", "message", "Missing pulse.", "help", "Restore pulse.");
    var dependent =
        Map.of("code", "AE8006", "message", "chime requires pulse.", "help", "Restore pulse.");
    request
        .reply()
        .complete(
            Map.of(
                "state",
                "compatible",
                "lock",
                request.lock(),
                "blocked",
                List.of(
                    Map.of("id", "chime", "finding", dependent),
                    Map.of("id", "pulse", "finding", missing))));
    session.ready().get(5, TimeUnit.SECONDS);
    assertEquals(List.of("fixture.test"), edt(() -> names(session)));
    assertEquals(1, asks.get());
    assertEquals(
        List.of(
            "AE8006 chime requires pulse.\nRestore pulse.",
            "AE8006 Missing pulse.\nRestore pulse."),
        edt(() -> notices.stream().map(Notice::message).toList()));
  }

  @Test
  void changedTwiceRequiresAnExplicitRetryAndAClosedWindowCancelsIt() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    var engine = new ComponentCompatibilityTest.Engine();
    var asks = new AtomicInteger();
    var session = openWorld(site, engine, asks);
    engine.next().reply().complete(Map.of("state", "changed"));
    engine.next().reply().complete(Map.of("state", "changed"));
    session.ready().get(5, TimeUnit.SECONDS);
    assertTrue(edt(session::canRetry));
    assertTrue(engine.idle());
    assertEquals(0, asks.get());
    SwingUtilities.invokeAndWait(session::retry);
    var pending = engine.next();
    SwingUtilities.invokeAndWait(session::close);
    SwingTestSignals.awaitState(pending.reply()::isCancelled, "the withdrawn request");
    assertEquals(0, asks.get());
  }

  @Test
  void repeatedLockEventsAtTheRetryLimitWaitForAnExplicitRetry() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    var engine = new ComponentCompatibilityTest.Engine();
    var asks = new AtomicInteger();
    var session = openWorld(site, engine, asks);
    var lock = site.resolve("world.lock");
    var first = engine.next();
    Files.writeString(lock, "\n", StandardOpenOption.APPEND);
    var second = engine.next();
    assertFalse(first.lock().equals(second.lock()));
    var obsolete = session.lockObsolete();
    Files.writeString(lock, "\n", StandardOpenOption.APPEND);
    obsolete.get(5, TimeUnit.SECONDS);
    Files.writeString(lock, "\n", StandardOpenOption.APPEND);
    Files.writeString(lock, "\n", StandardOpenOption.APPEND);
    session.ready().get(5, TimeUnit.SECONDS);
    second.compatible();
    assertTrue(edt(session::canRetry));
    assertTrue(engine.idle());
    assertEquals(0, asks.get());
    SwingUtilities.invokeAndWait(session::retry);
    var retry = engine.next();
    assertEquals(LockedModules.digest(Files.readAllBytes(lock)), retry.lock());
    retry.compatible();
    SwingTestSignals.awaitState(() -> session.loadedModules().size() == 1, "the manual retry");
    assertEquals(1, asks.get());
    assertTrue(engine.idle());
  }

  @Test
  void aChangedLockWithdrawsTheOldRequestBeforeConsent() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    var engine = new ComponentCompatibilityTest.Engine();
    var asks = new AtomicInteger();
    var session = openWorld(site, engine, asks);
    var previous = engine.next();
    Files.writeString(site.resolve("world.lock"), "\n", StandardOpenOption.APPEND);
    var next = engine.next();
    assertFalse(previous.lock().equals(next.lock()));
    previous.compatible();
    assertEquals(0, asks.get());
    next.compatible();
    session.ready().get(5, TimeUnit.SECONDS);
    assertEquals(1, asks.get());
    assertEquals(List.of("fixture.test"), edt(() -> names(session)));
  }

  @Test
  void aLockChangedInsideThePromptCannotSaveOrUseThatAnswer() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    var world = ExtensionFixtures.world(site);
    var engine = new ComponentCompatibilityTest.Engine();
    var session =
        edt(() -> {
          var opening =
              new ExtensionSession(
                  site,
                  world,
                  engine.server(),
                  temporary.resolve("state"),
                  (name, fingerprint, reply) -> {
                    var loop =
                        java.awt.Toolkit.getDefaultToolkit()
                            .getSystemEventQueue()
                            .createSecondaryLoop();
                    Thread.startVirtualThread(() -> {
                      try {
                        Files.writeString(
                            site.resolve("world.lock"), "\n", StandardOpenOption.APPEND);
                        engine.next().reply().complete(Map.of("state", "unavailable"));
                      } catch (Exception failure) {
                        throw new IllegalStateException(failure);
                      } finally {
                        SwingUtilities.invokeLater(loop::exit);
                      }
                    });
                    loop.enter();
                    return LoadChoice.LOAD;
                  },
                  notices::add,
                  notices::add);
          sessions.add(opening);
          opening.start(host(site));
          return opening;
        });
    engine.next().compatible();
    session.ready().get(5, TimeUnit.SECONDS);
    assertTrue(edt(session::canRetry));
    assertTrue(edt(() -> session.loadedModules().isEmpty()));
    assertTrue(edt(session::rememberedDecisions).get(5, TimeUnit.SECONDS).isEmpty());
  }

  @Test
  void aWorldWithoutComponentsNeedsNoAnswer() throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve("site")).toRealPath();
    Files.writeString(site.resolve("ae.lock"), "{\"components\":{},\"libraries\":{}}");
    var engine = new ComponentCompatibilityTest.Engine();
    var asks = new AtomicInteger();
    var session = openWorld(site, engine, asks);
    session.ready().get(5, TimeUnit.SECONDS);
    assertTrue(engine.idle());
    assertEquals(0, asks.get());
    assertFalse(edt(session::canRetry));
  }

  private ExtensionSession openWorld(
      Path site, ComponentCompatibilityTest.Engine engine, AtomicInteger asks) throws Exception {
    var world = ExtensionFixtures.world(site);
    return edt(() -> {
      var session =
          new ExtensionSession(
              site,
              world,
              engine.server(),
              temporary.resolve("state"),
              (name, fingerprint, reply) -> {
                asks.incrementAndGet();
                return LoadChoice.LOAD;
              },
              notices::add,
              notices::add);
      sessions.add(session);
      session.start(host(site));
      return session;
    });
  }

  @Test
  void realFixtureStartsWithOwnedContributionsAndClosesWithItsSite() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var asks = new AtomicInteger();
    var session =
        session(
            site,
            temporary.resolve("state"),
            (name, fingerprint) -> {
              assertTrue(SwingUtilities.isEventDispatchThread());
              assertEquals("fixture.test", name);
              assertTrue(fingerprint.matches("sha256:[0-9a-f]{64}"));
              asks.incrementAndGet();
              return true;
            },
            () -> fail("Lock did not change"));
    session.ready().get(10, TimeUnit.SECONDS);
    assertTrue(edt(() -> session.availability().unavailable().isEmpty()));
    ModuleContext context = edt(() -> session.loadedModules().getFirst().context());
    JLabel label = edt(() -> label(context.panes().getFirst().content().get()));
    assertEquals("Studio module started", edt(label::getText));
    edt(() -> {
      context.actions().getFirst().run().run();
      return null;
    });
    assertEquals("Action invoked 1", edt(label::getText));
    edt(() -> {
      session.close();
      session.close();
      return null;
    });
    assertEquals("Studio module closed", edt(label::getText));
    assertFalse(edt(label::isEnabled));
    assertTrue(edt(() -> context.panes().isEmpty() && context.actions().isEmpty()));
    assertEquals(1, asks.get());
    assertTrue(edt(() -> notices.isEmpty()), notices::toString);
  }

  @Test
  void aSessionMadeWithoutItsHostLoadsNothingUntilStartGivesIt() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Path state = temporary.resolve("state");
    var session =
        edt(() ->
            new ExtensionSession(
                site, state, (name, fingerprint) -> true, notices::add, notices::add));
    sessions.add(session);
    assertTrue(
        edt(() -> {
          try {
            session.start();
            return false;
          } catch (IllegalStateException refused) {
            return session.loadedModules().isEmpty();
          }
        }));
    edt(() -> {
      session.start(host(site));
      return null;
    });
    session.ready().get(10, TimeUnit.SECONDS);
    assertEquals(1, edt(() -> session.loadedModules().size()));
    assertTrue(edt(() -> notices.isEmpty()), notices::toString);
  }

  @Test
  void consentIsSharedAcrossWindowsAndRememberedAcrossSitesAndStoreInstances() throws Exception {
    Path firstSite = ExtensionFixtures.copy(temporary.resolve("first"));
    Path secondSite = ExtensionFixtures.copy(temporary.resolve("second"));
    Path state = temporary.resolve("state");
    var asks = new AtomicInteger();
    BiPredicate<String, String> approve =
        (name, fingerprint) -> {
          asks.incrementAndGet();
          return true;
        };
    var first = session(firstSite, state, approve, () -> fail("Lock did not change"));
    var second = session(secondSite, state, approve, () -> fail("Lock did not change"));
    first.ready().get(10, TimeUnit.SECONDS);
    second.ready().get(10, TimeUnit.SECONDS);
    assertEquals(1, asks.get());
    assertEquals(1, edt(() -> first.loadedModules().size()));
    assertEquals(1, edt(() -> second.loadedModules().size()));
    Path freshState = temporary.resolve("fresh-state");
    Files.createDirectories(freshState.resolve("extension-consent"));
    try (var decisions = Files.list(state.resolve("extension-consent"))) {
      for (Path file : decisions.toList())
        Files.copy(file, freshState.resolve("extension-consent").resolve(file.getFileName()));
    }
    var restarted =
        session(
            firstSite,
            freshState,
            (name, fingerprint) -> {
              fail("Saved consent should be read without asking again");
              return false;
            },
            () -> fail("Lock did not change"));
    restarted.ready().get(10, TimeUnit.SECONDS);
    assertEquals(1, edt(() -> restarted.loadedModules().size()));
  }

  @Test
  void declineIsRememberedAndApiMismatchNeverAsksOrLoads() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Path state = temporary.resolve("state");
    var asks = new AtomicInteger();
    var declined =
        session(
            site,
            state,
            (name, fingerprint) -> {
              asks.incrementAndGet();
              return false;
            },
            () -> {});
    declined.ready().get(10, TimeUnit.SECONDS);
    var again =
        session(
            site,
            state,
            (name, fingerprint) -> {
              fail("Decline must be remembered");
              return true;
            },
            () -> {});
    again.ready().get(10, TimeUnit.SECONDS);
    assertTrue(edt(() -> declined.loadedModules().isEmpty() && again.loadedModules().isEmpty()));
    assertEquals(1, asks.get());
    var entries = ExtensionFixtures.component(site);
    var descriptor =
        Json.object(Json.parse(new String(entries.get("component.json"), StandardCharsets.UTF_8)));
    Json.object(descriptor.get("studio")).put("api", "9.0.0");
    entries.put("component.json", Json.encode(descriptor).getBytes(StandardCharsets.UTF_8));
    ExtensionFixtures.pin(site, entries);
    var mismatch =
        session(
            site,
            temporary.resolve("mismatch-state"),
            (name, fingerprint) -> {
              fail("Incompatible API must not ask for consent");
              return true;
            },
            () -> {});
    mismatch.ready().get(10, TimeUnit.SECONDS);
    assertTrue(edt(() -> mismatch.loadedModules().isEmpty()));
    assertEquals(
        List.of(new UnavailableExtension(Optional.empty(), Recovery.REVIEW_NOTICE)),
        edt(() -> mismatch.availability().unavailable()));
    assertTrue(
        edt(() ->
            notices.stream()
                .anyMatch(
                    problem -> problem.details() != null && problem.details().contains("9.0.0"))));
  }

  @Test
  void changedLockClosesModulesAndAsksToReopenInsteadOfReloading() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var reopen = new CountDownLatch(1);
    var asks = new AtomicInteger();
    var session =
        session(
            site,
            temporary.resolve("state"),
            (name, fingerprint) -> {
              asks.incrementAndGet();
              return true;
            },
            reopen::countDown);
    session.ready().get(10, TimeUnit.SECONDS);
    JLabel label =
        edt(() ->
            label(session.loadedModules().getFirst().context().panes().getFirst().content().get()));
    Files.writeString(site.resolve("ae.lock"), "\n", StandardOpenOption.APPEND);
    assertTrue(reopen.await(10, TimeUnit.SECONDS), "Lock watcher did not request reopen");
    assertTrue(edt(() -> session.loadedModules().isEmpty()));
    assertEquals("Studio module closed", edt(label::getText));
    assertEquals(1, asks.get());
    assertTrue(
        edt(() ->
            notices.stream().anyMatch(problem -> problem.message().contains("ae.lock changed"))));
  }

  @Test
  void siteClosedDuringConsentNeverStartsModuleAfterAnswer() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var reference = new AtomicReference<ExtensionSession>();
    ExtensionSession session =
        edt(() -> {
          var created =
              create(
                  site,
                  temporary.resolve("state"),
                  (name, fingerprint) -> {
                    reference.get().close();
                    return true;
                  },
                  () -> {});
          reference.set(created);
          created.start();
          return created;
        });
    session.ready().get(10, TimeUnit.SECONDS);
    assertTrue(edt(() -> session.loadedModules().isEmpty()));
  }

  @Test
  void closingBeforeQueuedConsentNeitherAsksNorRecordsAnAnswer() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Path state = temporary.resolve("state");
    var tasks = new LinkedBlockingQueue<Runnable>();
    var consent = new ExtensionConsent(state.resolve("extension-consent"), tasks::add);
    var asked = new AtomicInteger();
    var session =
        edt(() -> {
          var opening =
              create(
                  site,
                  state,
                  (name, fingerprint) -> {
                    asked.incrementAndGet();
                    return false;
                  },
                  () -> {},
                  consent);
          opening.start();
          return opening;
        });
    var readDecision = nextConsentTask(tasks);
    SwingUtilities.invokeAndWait(() -> {
      readDecision.run();
      session.close();
    });
    SwingUtilities.invokeAndWait(() -> assertEquals(0, asked.get()));
    assertTrue(tasks.isEmpty(), "Closing cannot save a refusal for another site");
  }

  @Test
  void disablingLoadedBytesPreventsTheNextSiteOpenFromLoadingThem() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Path state = temporary.resolve("state");
    var first = session(site, state, (name, fingerprint) -> true, () -> {});
    first.ready().get(10, TimeUnit.SECONDS);
    String fingerprint = edt(() -> first.loadedModules().getFirst().fingerprint());
    first.disable(fingerprint).get(5, TimeUnit.SECONDS);
    edt(() -> {
      first.close();
      return null;
    });
    var next =
        session(site, state, (name, digest) -> fail("Disabled extension must not ask"), () -> {});
    next.ready().get(10, TimeUnit.SECONDS);
    assertTrue(edt(() -> next.loadedModules().isEmpty()));
    assertTrue(edt(notices::isEmpty));
  }

  @Test
  void disablingFromAnotherSiteRetiresAnOlderAllowWaitingToWrite() throws Exception {
    Path firstSite = ExtensionFixtures.copy(temporary.resolve("first"));
    Path secondSite = ExtensionFixtures.copy(temporary.resolve("second"));
    Path state = temporary.resolve("state");
    var first = session(firstSite, state, (name, fingerprint) -> true, () -> {});
    first.ready().get(10, TimeUnit.SECONDS);
    String fingerprint = edt(() -> first.loadedModules().getFirst().fingerprint());
    edt(() -> first.forgetDecision(fingerprint)).get(5, TimeUnit.SECONDS);
    assertEquals(1, edt(() -> first.loadedModules().size()));

    var consentTasks = new LinkedBlockingQueue<Runnable>();
    var gated = new ExtensionConsent(state.resolve("extension-consent"), consentTasks::add);
    var second =
        edt(() -> {
          var opening = create(secondSite, state, (name, digest) -> true, () -> {}, gated);
          opening.start();
          return opening;
        });
    nextConsentTask(consentTasks).run();
    Runnable saveAllow = nextConsentTask(consentTasks);

    edt(() -> first.disable(fingerprint)).get(5, TimeUnit.SECONDS);
    saveAllow.run();
    second.ready().get(10, TimeUnit.SECONDS);

    assertFalse(
        edt(first::rememberedDecisions).get(5, TimeUnit.SECONDS).getFirst().allowed(),
        "The older allow must not overwrite Disable on disk");
    assertEquals(1, edt(() -> first.loadedModules().size()));
    assertTrue(edt(() -> second.loadedModules().isEmpty()));
    SwingUtilities.invokeAndWait(second::close);
    var reopened =
        session(
            secondSite, state, (name, digest) -> fail("Disabled extension must not ask"), () -> {});
    reopened.ready().get(10, TimeUnit.SECONDS);
    assertTrue(edt(() -> reopened.loadedModules().isEmpty()));
    assertTrue(edt(notices::isEmpty));
  }

  // Consent is shared by every window of the process, so the second joins the first's question.
  @Test
  void anOpenQuestionInOneWindowDoesNotHoldBackASavedExtensionInAnother() throws Exception {
    Path oneSite = ExtensionFixtures.copy(temporary.resolve("one"));
    Path bothSite = ExtensionFixtures.copy(temporary.resolve("both"));
    String saved = StandInComponent.pin(bothSite, "zeta", List.of());
    Path state = temporary.resolve("state");
    var decisions = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(decisions.resolve(saved + ".decision"), "allowed\n");
    var question = new HeldQuestion();
    var first = session(oneSite, state, (name, fingerprint) -> question.ask(), () -> {});
    try {
      question.awaitOpen();
      var second =
          session(bothSite, state, (name, fingerprint) -> fail("Already being asked"), () -> {});
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (!edt(() -> names(second)).equals(List.of("zeta"))) {
        assertTrue(System.nanoTime() < deadline, "the saved extension waited for the question");
        Thread.sleep(10);
      }
      assertFalse(second.ready().isDone(), "the question is still open");

      question.answer();
      first.ready().get(10, TimeUnit.SECONDS);
      second.ready().get(10, TimeUnit.SECONDS);
      assertEquals(List.of("fixture.test"), edt(() -> names(first)));
      assertEquals(List.of("fixture.test", "zeta"), edt(() -> names(second)));
      assertTrue(edt(notices::isEmpty));
    } finally {
      question.answer();
    }
  }

  private static List<String> names(ExtensionSession session) {
    return session.loadedModules().stream().map(ExtensionSession.LoadedModule::name).toList();
  }

  private static Runnable nextConsentTask(LinkedBlockingQueue<Runnable> tasks) throws Exception {
    Runnable task = tasks.poll(5, TimeUnit.SECONDS);
    assertNotNull(task, "Expected background consent work");
    return task;
  }

  @Test
  void forgettingARefusalListsItsIdentityAndAsksAgainOnTheNextOpen() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Path state = temporary.resolve("state");
    var questions = new AtomicInteger();
    var refused =
        session(
            site,
            state,
            (name, fingerprint) -> {
              questions.incrementAndGet();
              return false;
            },
            () -> {});
    refused.ready().get(10, TimeUnit.SECONDS);
    assertTrue(edt(() -> refused.loadedModules().isEmpty()));
    var decision = edt(refused::rememberedDecisions).get(5, TimeUnit.SECONDS).getFirst();
    assertEquals("fixture.test", decision.name());
    assertTrue(decision.fingerprint().matches("sha256:[0-9a-f]{64}"));
    assertFalse(decision.allowed());
    assertFalse(decision.loaded());
    Path otherSite = ExtensionFixtures.copy(temporary.resolve("other"));
    var other = session(otherSite, state, (name, digest) -> fail("Refusal is saved"), () -> {});
    other.ready().get(10, TimeUnit.SECONDS);
    assertEquals(
        List.of(new UnavailableExtension(Optional.of(decision.name()), Recovery.FORGET_DECISION)),
        edt(() -> other.availability().unavailable()));
    var refresh = new CompletableFuture<List<UnavailableExtension>>();
    edt(() -> {
      other.onAvailabilityChanged(() -> refresh.complete(other.availability().unavailable()));
      return null;
    });
    refused.forgetDecision(decision.fingerprint()).get(5, TimeUnit.SECONDS);
    assertEquals(
        List.of(new UnavailableExtension(Optional.of(decision.name()), Recovery.REOPEN_SITE)),
        refresh.get(5, TimeUnit.SECONDS));
    assertTrue(edt(() -> other.loadedModules().isEmpty()));
    assertTrue(edt(refused::rememberedDecisions).get(5, TimeUnit.SECONDS).isEmpty());
    edt(() -> {
      refused.close();
      assertTrue(refused.availability().unavailable().isEmpty());
      assertFalse(refused.availability().checking());
      return null;
    });
    var reopened =
        session(
            site,
            state,
            (name, fingerprint) -> {
              assertEquals(decision.name(), name);
              assertEquals(decision.fingerprint(), fingerprint);
              questions.incrementAndGet();
              return true;
            },
            () -> {});
    reopened.ready().get(10, TimeUnit.SECONDS);
    assertEquals(2, questions.get());
    assertEquals(1, edt(() -> reopened.loadedModules().size()));
    assertTrue(edt(() -> reopened.availability().unavailable().isEmpty()));
    var allowed = edt(reopened::rememberedDecisions).get(5, TimeUnit.SECONDS).getFirst();
    assertTrue(allowed.allowed());
    assertTrue(allowed.loaded());
    assertEquals("fixture.test", allowed.name());
    assertEquals(
        List.of(new ExtensionConsent.Remembered("fixture.test", decision.fingerprint(), true)),
        new ExtensionConsent(state.resolve("extension-consent")).remembered());
  }

  @Test
  void retiredDecisionRefreshesThisPreferencesDirectoryBeforeForgetFinishes() throws Exception {
    Path state = temporary.resolve("state");
    var refused = declinedSession("refused", state);
    var independent = declinedSession("independent", temporary.resolve("other-state"));
    var decision = edt(refused::rememberedDecisions).get(5, TimeUnit.SECONDS).getFirst();
    var refresh = new CompletableFuture<List<UnavailableExtension>>();
    var unrelatedRefreshes = new AtomicInteger();
    SwingUtilities.invokeAndWait(() -> {
      refused.onAvailabilityChanged(() -> refresh.complete(refused.availability().unavailable()));
      independent.onAvailabilityChanged(unrelatedRefreshes::incrementAndGet);
    });

    var tasks = new LinkedBlockingQueue<Runnable>();
    var store = new ExtensionConsent(state.resolve("extension-consent"), tasks::add);
    var forget = store.forget(decision.fingerprint());
    var write = nextConsentTask(tasks);
    try {
      assertEquals(
          List.of(new UnavailableExtension(Optional.of(decision.name()), Recovery.REOPEN_SITE)),
          refresh.get(5, TimeUnit.SECONDS));
      assertFalse(forget.isDone());
      assertEquals(
          List.of(new UnavailableExtension(Optional.of(decision.name()), Recovery.FORGET_DECISION)),
          edt(() -> independent.availability().unavailable()));
    } finally {
      write.run();
    }
    forget.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> assertEquals(0, unrelatedRefreshes.get()));
  }

  @Test
  void closingDuringForgetCancelsTheQueuedRefresh() throws Exception {
    Path state = temporary.resolve("state");
    var refused = declinedSession("refused", state);
    String fingerprint =
        edt(refused::rememberedDecisions).get(5, TimeUnit.SECONDS).getFirst().fingerprint();
    var tasks = new LinkedBlockingQueue<Runnable>();
    var store = new ExtensionConsent(state.resolve("extension-consent"), tasks::add);
    var refreshes = new AtomicInteger();
    var forget =
        edt(() -> {
          refused.onAvailabilityChanged(refreshes::incrementAndGet);
          var pending = store.forget(fingerprint);
          refused.close();
          return pending;
        });

    SwingUtilities.invokeAndWait(() -> assertEquals(0, refreshes.get()));
    assertFalse(forget.isDone());
    nextConsentTask(tasks).run();
    forget.get(5, TimeUnit.SECONDS);
    SwingUtilities.invokeAndWait(() -> assertEquals(0, refreshes.get()));
    assertTrue(store.remembered().isEmpty());
  }

  @Test
  void forgettingDuringTheInitialPromptRetiresItsReply() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    Path state = temporary.resolve("state");
    var tasks = new LinkedBlockingQueue<Runnable>();
    var store = new ExtensionConsent(state.resolve("extension-consent"), tasks::add);
    var forgotten = new AtomicReference<CompletableFuture<Void>>();
    var opening =
        edt(() -> {
          var session =
              create(
                  site,
                  state,
                  (name, fingerprint) -> {
                    forgotten.set(store.forget(fingerprint));
                    return true;
                  },
                  () -> {},
                  store);
          session.start();
          return session;
        });
    nextConsentTask(tasks).run();
    var forget = nextConsentTask(tasks);
    var saveReply = nextConsentTask(tasks);
    opening.ready().get(10, TimeUnit.SECONDS);
    assertFalse(forgotten.get().isDone());
    assertTrue(edt(() -> opening.loadedModules().isEmpty()));
    assertEquals(
        List.of(new UnavailableExtension(Optional.of("fixture.test"), Recovery.REOPEN_SITE)),
        edt(() -> opening.availability().unavailable()));
    forget.run();
    forgotten.get().get(5, TimeUnit.SECONDS);
    saveReply.run();
    assertTrue(store.remembered().isEmpty());
  }

  private ExtensionSession declinedSession(String folder, Path state) throws Exception {
    var site = ExtensionFixtures.copy(temporary.resolve(folder));
    var refused = session(site, state, (name, fingerprint) -> false, () -> {});
    refused.ready().get(10, TimeUnit.SECONDS);
    return refused;
  }

  @Test
  void olderRefusalsRetainTheirAnswerAndAcquireTheirExtensionName() throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var lock = Json.object(Json.read(site.resolve("ae.lock")));
    String fingerprint = (String) Json.object(lock.get("components")).get("fixture.test");
    Path state = temporary.resolve("state");
    Path decisions = Files.createDirectories(state.resolve("extension-consent"));
    Files.writeString(decisions.resolve(fingerprint.substring(7) + ".decision"), "declined\n");
    var session =
        session(site, state, (name, digest) -> fail("Must preserve the older refusal"), () -> {});
    session.ready().get(10, TimeUnit.SECONDS);
    var decision = edt(session::rememberedDecisions).get(5, TimeUnit.SECONDS).getFirst();
    assertEquals("fixture.test", decision.name());
    assertEquals(fingerprint, decision.fingerprint());
    assertFalse(decision.allowed());
    assertFalse(decision.loaded());
  }

  private ExtensionSession session(
      Path site, Path state, BiPredicate<String, String> prompt, Runnable reopen) throws Exception {
    return edt(() -> {
      var session = create(site, state, prompt, reopen);
      session.start();
      return session;
    });
  }

  private ExtensionSession create(
      Path site, Path state, BiPredicate<String, String> prompt, Runnable reopen) {
    return create(
        site, state, prompt, reopen, new ExtensionConsent(state.resolve("extension-consent")));
  }

  private ExtensionSession create(
      Path site,
      Path state,
      BiPredicate<String, String> prompt,
      Runnable reopen,
      ExtensionConsent consent) {
    var host = host(site);
    var session =
        new ExtensionSession(
            site,
            state,
            host,
            prompt,
            notices::add,
            problem -> {
              notices.add(problem);
              reopen.run();
            },
            consent);
    sessions.add(session);
    return session;
  }

  private ExtensionSession.Host host(Path site) {
    return host(site, () -> {});
  }

  private ExtensionSession.Host host(Path site, Runnable started) {
    List<Consumer<Workspace.Selected>> selectedListeners = new ArrayList<>();
    Workspace.Selection selection =
        new Workspace.Selection() {
          public Workspace.Selected current() {
            return new Workspace.Selected(List.of());
          }

          public Registration listen(Consumer<Workspace.Selected> listener) {
            selectedListeners.add(listener);
            return () -> selectedListeners.remove(listener);
          }
        };
    List<Consumer<Workspace.CameraPlace>> cameraListeners = new ArrayList<>();
    Workspace.Camera camera =
        new Workspace.Camera() {
          private Workspace.CameraPlace current =
              new Workspace.CameraPlace(
                  new Workspace.Point(10, 10, 10), new Workspace.Point(0, 0, 0));

          public Workspace.CameraPlace current() {
            return current;
          }

          public Registration listen(Consumer<Workspace.CameraPlace> listener) {
            cameraListeners.add(listener);
            return () -> cameraListeners.remove(listener);
          }

          public void requestMove(Workspace.CameraPlace place) {
            current = place;
            for (var listener : List.copyOf(cameraListeners)) listener.accept(place);
          }
        };
    List<ExtensionSession.LoadedModule> mounted = new ArrayList<>();
    return new ExtensionSession.Host() {
      public ModuleContext createContext(String componentId) {
        return new ModuleContext(
            site, selection, camera, new TestModuleServices().bindings(), notices::add);
      }

      public void started(ExtensionSession.LoadedModule module) {
        started.run();
        mounted.add(module);
      }

      public void stopped(ExtensionSession.LoadedModule module) {
        mounted.remove(module);
      }

      public void loadNotices(List<Notice> messages) {
        notices.addAll(messages);
      }
    };
  }

  private static JLabel label(Component component) {
    if (component instanceof JLabel label && "fixture.test.status".equals(label.getName()))
      return label;
    if (component instanceof Container container) {
      for (Component child : container.getComponents()) {
        JLabel found = label(child);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }
}
