package org.assemblyengine.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.EventQueue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.studio.lifecycle.MacApp;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class WelcomeReturnTest {
  private final AtomicBoolean onScreen = new AtomicBoolean();
  private final AtomicBoolean starting = new AtomicBoolean();
  private final AtomicInteger shown = new AtomicInteger();
  private final AtomicInteger helpers = new AtomicInteger();
  private final ReopenAfterQuit reopenAfterQuit = new ReopenAfterQuit(helpers::incrementAndGet);
  private final WelcomeReturn welcome =
      new WelcomeReturn(onScreen::get, starting::get, reopenAfterQuit, shown::incrementAndGet);

  @Test
  void closingTheLastWindowShowsTheWelcomeWindowAgain() throws Exception {
    welcome.windowClosed();
    settle();
    assertEquals(1, shown.get());
  }

  @Test
  void closingOneWindowOfSeveralLeavesTheOthersAlone() throws Exception {
    onScreen.set(true);
    welcome.windowClosed();
    settle();
    assertEquals(0, shown.get());
  }

  @Test
  void aWindowThatReplacesTheClosedOneIsSeenBeforeTheCheck() throws Exception {
    EventQueue.invokeAndWait(() -> {
      welcome.windowClosed();
      onScreen.set(true);
    });
    settle();
    assertEquals(0, shown.get());
  }

  @Test
  void reopeningDuringQuitWaitsForExitAndHandsOffOnlyOnce() throws Exception {
    EventQueue.invokeAndWait(() -> {
      reopenAfterQuit.beginQuit();
      welcome.windowClosed();
      welcome.dockClick().appReopened(null);
      welcome.dockClick().appReopened(null);
    });
    settle();
    assertEquals(0, shown.get());
    assertEquals(0, helpers.get());

    reopenAfterQuit.exiting();
    EventQueue.invokeAndWait(() -> welcome.dockClick().appReopened(null));
    reopenAfterQuit.exiting();
    assertEquals(1, helpers.get());
    assertEquals(0, shown.get());
  }

  @Test
  void aReopenDuringFinalShutdownStillHandsOffWithoutShowingAWindow() throws Exception {
    reopenAfterQuit.beginQuit();
    reopenAfterQuit.exiting();
    assertEquals(0, helpers.get());

    EventQueue.invokeAndWait(() -> welcome.dockClick().appReopened(null));
    assertEquals(1, helpers.get());
    assertEquals(0, shown.get());
  }

  @Test
  void cancellingQuitClearsThePendingReopen() throws Exception {
    reopenAfterQuit.beginQuit();
    EventQueue.invokeAndWait(() -> welcome.dockClick().appReopened(null));
    assertTrue(reopenAfterQuit.cancelQuit());

    reopenAfterQuit.beginQuit();
    reopenAfterQuit.exiting();
    assertEquals(0, helpers.get());
  }

  @Test
  void aQueuedQuitTakesOverTheReopenBeforeWelcomeCanShow() throws Exception {
    EventQueue.invokeAndWait(() -> {
      EventQueue.invokeLater(reopenAfterQuit::beginQuit);
      welcome.dockClick().appReopened(null);
    });
    settle();
    assertEquals(0, shown.get());
    assertEquals(0, helpers.get());
    reopenAfterQuit.exiting();
    assertEquals(1, helpers.get());
  }

  @Test
  void aReopenDoesNotInterruptSavedSiteStartup() throws Exception {
    starting.set(true);
    EventQueue.invokeAndWait(() -> welcome.dockClick().appReopened(null));
    settle();
    assertEquals(0, shown.get());
    assertEquals(0, helpers.get());
  }

  @Test
  void clickingTheDockIconWithNoWindowsShowsTheWelcomeWindow() throws Exception {
    EventQueue.invokeAndWait(() -> welcome.dockClick().appReopened(null));
    settle();
    assertEquals(1, shown.get());
    onScreen.set(true);
    EventQueue.invokeAndWait(() -> welcome.dockClick().appReopened(null));
    settle();
    assertEquals(1, shown.get(), "with a window on screen the Dock click changes nothing");
  }

  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void helperWaitsForTheExactPidBeforeOpeningTheLocalBundle(@TempDir Path temp) throws Exception {
    helperOpens(temp, Optional.empty(), List.of("-b", "io.assemblyengine.studio.local"));
  }

  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void helperOpensTheDownloadedAppWhereItIs(@TempDir Path temp) throws Exception {
    var bundle = Path.of("/Applications/Assembly Studio.app");
    helperOpens(temp, Optional.of(new MacApp(bundle)), List.of(bundle.toString()));
  }

  private static void helperOpens(Path temp, Optional<MacApp> app, List<String> expected)
      throws Exception {
    var open = temp.resolve("record open");
    Files.writeString(open, "#!/bin/sh\nprintf '%s\\n' \"$@\" > \"$0.args\"\n");
    assertTrue(open.toFile().setExecutable(true));
    var arguments = temp.resolve("record open.args");
    var old = new ProcessBuilder("/bin/cat").start();
    try {
      var helper = ReopenAfterQuit.waitAndOpen(old.pid(), open.toString(), app).start();
      try {
        assertFalse(helper.waitFor(300, TimeUnit.MILLISECONDS), "helper did not wait");
        assertFalse(Files.exists(arguments), "open ran before the tracked process exited");

        old.getOutputStream().close();
        assertTrue(old.waitFor(5, TimeUnit.SECONDS));
        assertTrue(helper.waitFor(5, TimeUnit.SECONDS));
        assertEquals(0, helper.exitValue());
        assertEquals(expected, Files.readAllLines(arguments));
      } finally {
        helper.destroyForcibly();
      }
    } finally {
      old.destroyForcibly();
    }
  }

  private static void settle() throws Exception {
    EventQueue.invokeAndWait(() -> {});
  }
}
