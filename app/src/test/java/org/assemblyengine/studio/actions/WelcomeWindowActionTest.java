package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.KeyStroke;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class WelcomeWindowActionTest {
  @AfterEach
  void forget() {
    AppWindows.onWelcome(null);
  }

  @Test
  void theWindowMenuNamesTheWelcomeWindowAndGivesItAKey() {
    var action = Actions.get("window.welcome");
    assertEquals("Welcome to Assembly Studio", action.name());
    assertEquals(
        KeyStroke.getKeyStroke(StudioAction.MAC ? "shift meta 1" : "ctrl alt shift 1"),
        action.keyStroke());
    assertNotNull(action.keyText());
  }

  @Test
  void theActionShowsTheWelcomeWindowWheneverTheAppCanAndSaysWhyWhenItCannot() {
    assertEquals(
        "The welcome window is not available in this session.",
        AppWindows.welcomeUnavailableReason());
    var shown = new AtomicInteger();
    AppWindows.onWelcome(shown::incrementAndGet);
    assertNull(AppWindows.welcomeUnavailableReason());
    MenuBars.runWindowAction("window.welcome", new NoWindow());
    assertEquals(1, shown.get());
  }

  private static final class NoWindow implements ActionContext {
    @Override
    public void run(String id) {}

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
