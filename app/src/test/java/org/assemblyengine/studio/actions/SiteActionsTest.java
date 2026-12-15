package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.EventQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SiteActionsTest {
  private static final Runnable NOTHING = () -> {};

  private static void onEventThread(Runnable body) throws Exception {
    SwingUtilities.invokeAndWait(body);
  }

  @Test
  void rejectsAnIdThatAlreadyNamesABuiltIn() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      assertThrows(
          IllegalStateException.class,
          () -> layer.register(SiteAction.of("file.save", "Save again", NOTHING)));
      assertTrue(layer.actions().isEmpty());
    });
  }

  @Test
  void rejectsADuplicateLayerIdAndKeepsTheFirstAction() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      layer.register(SiteAction.of("run.start", "Start", NOTHING));

      assertThrows(
          IllegalStateException.class,
          () -> layer.register(SiteAction.of("run.start", "Replacement", NOTHING)));
      assertEquals(List.of("Start"), layer.actions().stream().map(StudioAction::name).toList());
    });
  }

  @Test
  void lookupFollowsTheCurrentRegistrationWithoutCheckingAvailability() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      String id = "run.start";
      var original =
          SiteAction.of(id, "Start", NOTHING)
              .withKeys("meta alt shift K", "ctrl alt shift K")
              .availableWhen(() -> {
                throw new AssertionError("Lookup should only read command metadata");
              });
      var replacement = SiteAction.of(id, "Restart", NOTHING);

      assertTrue(layer.find(id).isEmpty());
      assertTrue(layer.find("file.save").isEmpty());
      layer.register(original);
      assertEquals(original.studioAction(), layer.find(id).orElseThrow());
      assertTrue(layer.remove(id));
      assertTrue(layer.find(id).isEmpty());
      layer.register(replacement);
      assertEquals(replacement.studioAction(), layer.find(id).orElseThrow());
      layer.close();
      assertTrue(layer.find(id).isEmpty());
    });
  }

  @Test
  void rejectsAKeystrokeThatABuiltInHasOnEitherPlatform() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      // file.save is meta S on macOS and ctrl S elsewhere.
      assertThrows(
          IllegalStateException.class,
          () ->
              layer.register(SiteAction.of("run.save", "Save", NOTHING).withKeys("meta S", null)));
      assertThrows(
          IllegalStateException.class,
          () ->
              layer.register(SiteAction.of("run.save", "Save", NOTHING).withKeys(null, "ctrl S")));
      assertTrue(layer.actions().isEmpty());
    });
  }

  @Test
  void rejectsAKeystrokeAnotherLayerActionHasButAllowsTheOtherPlatform() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      layer.register(SiteAction.of("run.one", "One", NOTHING).withKeys("meta alt shift K", null));

      assertThrows(
          IllegalStateException.class,
          () ->
              layer.register(
                  SiteAction.of("run.two", "Two", NOTHING)
                      .withKeys("meta alt shift K", "ctrl alt shift K")));
      layer.register(
          SiteAction.of("run.three", "Three", NOTHING).withKeys(null, "meta alt shift K"));
      assertEquals(2, layer.actions().size());
    });
  }

  @Test
  void rejectsAMalformedKeystrokeForEitherPlatform() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      assertThrows(
          IllegalStateException.class,
          () ->
              layer.register(SiteAction.of("run.bad", "Bad", NOTHING).withKeys("not a key", null)));
      assertThrows(
          IllegalStateException.class,
          () ->
              layer.register(SiteAction.of("run.bad", "Bad", NOTHING).withKeys(null, "not a key")));
      assertTrue(layer.actions().isEmpty());
    });
  }

  @Test
  void rejectsAKeyOnAServerActionOnEitherPlatform() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      assertThrows(
          IllegalStateException.class,
          () ->
              layer.register(
                  SiteAction.of("server.sync", "Sync", NOTHING)
                      .withKeys("meta alt shift K", null)));
      assertThrows(
          IllegalStateException.class,
          () ->
              layer.register(
                  SiteAction.of("server.sync", "Sync", NOTHING)
                      .withKeys(null, "ctrl alt shift K")));
      // Without a key it is an ordinary palette action.
      layer.register(SiteAction.of("server.sync", "Sync", NOTHING));
      assertEquals(1, layer.actions().size());
    });
  }

  @Test
  void spellingTheServerPrefixInCapitalsDoesNotGetPastTheIdRule() {
    assertThrows(
        IllegalArgumentException.class, () -> SiteAction.of("Server.sync", "Sync", NOTHING));
  }

  @Test
  void aLayerActionHasNoCommandAndNoWorldEffect() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      layer.register(SiteAction.of("run.start", "Start", NOTHING));

      var registered = layer.actions().getFirst();
      assertEquals(null, registered.command());
      assertEquals(StudioAction.WorldEffect.NONE, registered.worldEffect());
    });
  }

  @Test
  void rejectsMalformedFieldsAndUnknownMenus() throws Exception {
    assertThrows(IllegalArgumentException.class, () -> SiteAction.of("start", "Start", NOTHING));
    assertThrows(IllegalArgumentException.class, () -> SiteAction.of("run.start", " ", NOTHING));
    assertThrows(NullPointerException.class, () -> SiteAction.of("run.start", "Start", null));
    onEventThread(() -> {
      var layer = new SiteActions();
      assertThrows(
          IllegalStateException.class,
          () -> layer.register(SiteAction.of("run.start", "Start", NOTHING).inMenu("Demo")));
      assertTrue(layer.actions().isEmpty());
    });
  }

  @Test
  void registeringAndRemovingNeedTheEventThread() {
    var layer = new SiteActions();

    assertThrows(
        IllegalStateException.class,
        () -> layer.register(SiteAction.of("run.start", "Start", NOTHING)));
    assertThrows(IllegalStateException.class, () -> layer.remove("run.start"));
  }

  @Test
  void aRejectedRegistrationTellsNoListener() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      var heard = new ArrayList<String>();
      layer.subscribe(listener(heard));

      assertThrows(
          IllegalStateException.class,
          () -> layer.register(SiteAction.of("file.save", "Save again", NOTHING)));

      assertTrue(heard.isEmpty());
    });
  }

  @Test
  void aListenerHearsExistingAndLaterActionsAndRemovals() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      layer.register(SiteAction.of("run.one", "One", NOTHING));
      var heard = new ArrayList<String>();
      layer.subscribe(listener(heard));
      layer.register(SiteAction.of("run.two", "Two", NOTHING));
      assertTrue(layer.remove("run.one"));
      assertFalse(layer.remove("run.one"));

      assertEquals(List.of("+run.one", "+run.two", "-run.one"), heard);
    });
  }

  @Test
  void closingDropsActionsAndListenersAndRefusesLaterRegistration() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      layer.register(SiteAction.of("run.one", "One", NOTHING));
      var heard = new ArrayList<String>();
      layer.subscribe(listener(heard));
      heard.clear();

      layer.close();
      layer.close();

      assertEquals(List.of("-run.one"), heard);
      assertTrue(layer.actions().isEmpty());
      assertFalse(layer.has("run.one"));
      assertThrows(
          IllegalStateException.class,
          () -> layer.register(SiteAction.of("run.two", "Two", NOTHING)));
      layer.subscribe(listener(heard));
      assertEquals(List.of("-run.one"), heard);
    });
  }

  @Test
  void theSharedEmptyLayerIsClosed() throws Exception {
    onEventThread(() ->
        assertThrows(
            IllegalStateException.class,
            () -> SiteActions.NONE.register(SiteAction.of("run.start", "Start", NOTHING))));
  }

  @Test
  void anAvailabilityFunctionThatThrowsReadsAsUnavailable() throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      layer.register(
          SiteAction.of("run.start", "Start", NOTHING)
              .availableWhen(() -> {
                throw new IllegalStateException("no run profile");
              }));

      assertEquals("This extension action is unavailable.", layer.unavailableReason("run.start"));
      assertEquals("no run profile", layer.availabilityFailure("run.start").getMessage());
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anAvailabilityCheckAppliesOnlyToTheRegistrationItCalled(boolean throwsAfterReplacing)
      throws Exception {
    onEventThread(() -> {
      var layer = new SiteActions();
      var id = "run.start";
      var replacementFailure = new IllegalStateException("replacement profile missing");
      var replacement =
          SiteAction.of(id, "Replacement", NOTHING)
              .availableWhen(() -> {
                throw replacementFailure;
              });
      layer.register(
          SiteAction.of(id, "Start", NOTHING)
              .availableWhen(() -> {
                layer.remove(id);
                layer.register(replacement);
                layer.unavailableReason(id);
                if (throwsAfterReplacing)
                  throw new IllegalStateException("original profile missing");
                return null;
              }));

      assertEquals("This action is no longer available.", layer.unavailableReason(id));
      assertSame(replacementFailure, layer.availabilityFailure(id));
    });
  }

  @Test
  void aHandlerAlwaysRunsOnTheEventThreadEvenWhenRunFromAnother() throws Exception {
    var layer = new SiteActions();
    var ranOnEventThread = new AtomicReference<Boolean>();
    var done = new CountDownLatch(1);
    onEventThread(() ->
        layer.register(
            SiteAction.of(
                "run.start",
                "Start",
                () -> {
                  ranOnEventThread.set(EventQueue.isDispatchThread());
                  done.countDown();
                })));

    layer.run("run.start");

    assertTrue(done.await(5, TimeUnit.SECONDS));
    assertEquals(true, ranOnEventThread.get());
  }

  @Test
  void aQueuedRunDoesNothingOnceTheActionIsRemoved() throws Exception {
    var layer = new SiteActions();
    var runs = new ArrayList<String>();
    onEventThread(
        () -> layer.register(SiteAction.of("run.start", "Start", () -> runs.add("start"))));

    onEventThread(() -> {
      // The queued run cannot start until this block ends, so the removal always comes first.
      var caller = new Thread(() -> layer.run("run.start"));
      caller.start();
      try {
        caller.join();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      }
      layer.remove("run.start");
    });
    onEventThread(NOTHING);

    assertTrue(runs.isEmpty());
  }

  private static SiteActions.Listener listener(List<String> heard) {
    return new SiteActions.Listener() {
      @Override
      public void added(StudioAction action) {
        heard.add("+" + action.id());
      }

      @Override
      public void removed(StudioAction action) {
        heard.add("-" + action.id());
      }
    };
  }
}
