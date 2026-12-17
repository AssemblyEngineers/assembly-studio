package org.assemblyengine.studio.workspace.site;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Each command window opens once, comes forward when asked again, and closes with the site, so
/// none outlives the window that opened it.
class CommandWindowsTest {
  private final List<String> said = new ArrayList<>();
  private final CommandWindows windows = new CommandWindows();

  private final class Fake {
    final String name;
    boolean open = true;

    Fake(String name) {
      this.name = name;
    }
  }

  private CommandWindows.Slot<Fake> slot() {
    return windows.slot(
        window -> window.open,
        window -> said.add("front " + window.name),
        window -> {
          said.add("close " + window.name);
          window.open = false;
        });
  }

  @Test
  void anOpenWindowComesForwardAndAClosedOneOpensAgain() {
    var recovery = slot();
    var first = recovery.show(() -> new Fake("recovery"), opened -> said.add("opened"));
    assertSame(first, recovery.show(() -> new Fake("second"), opened -> said.add("opened")));
    first.open = false;
    var reopened = recovery.show(() -> new Fake("again"), opened -> said.add("opened"));
    assertEquals("again", reopened.name);
    assertEquals(List.of("opened", "front recovery", "opened"), said);
  }

  @Test
  void closingClosesEachOpenWindowOnceInTheOrderTheyWereMade() {
    var servers = slot();
    var format = slot();
    var plan = slot();
    format.show(() -> new Fake("format"), opened -> {});
    servers.show(() -> new Fake("servers"), opened -> {});
    plan.show(() -> null, opened -> said.add("a cancelled choice opens nothing"));
    windows.close();
    windows.close();
    assertEquals(List.of("close servers", "close format"), said);
    assertNull(servers.window());
  }

  @Test
  void nothingOpensAfterTheSiteCloses() {
    var servers = slot();
    windows.close();
    assertNull(servers.show(() -> new Fake("late"), opened -> said.add("opened")));
    assertEquals(List.of(), said);
  }
}
