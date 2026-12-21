package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import org.assemblyengine.studio.ui.Buttons;
import org.junit.jupiter.api.Test;

class AvailabilityTest {
  private static final String DESIGN = "file.new-design";
  private static final String BLOCKED = "Wait for the site to open.";

  @Test
  void aReadyActionHasNoReason() {
    var availability = Availability.of(new Window(false, null), DESIGN);

    assertInstanceOf(Availability.Ready.class, availability);
    assertNull(availability.reason());
  }

  @Test
  void aBlockedActionKeepsItsReason() {
    assertEquals(
        new Availability.Blocked(BLOCKED), Availability.of(new Window(false, BLOCKED), DESIGN));
  }

  @Test
  void anActionForAnotherKindOfSiteIsHiddenEvenWhenItIsAlsoBlocked() {
    assertInstanceOf(Availability.Hidden.class, Availability.of(new Window(true, BLOCKED), DESIGN));
  }

  /// Apply on the sample once answered "This command is not available in this site." when asked for
  /// from a row listed earlier. The command's own reason says what to do instead.
  @Test
  void anActionLeftOutOfThisSiteReportsItsOwnReasonWhenAskedFor() {
    var reason = "Open a local site to apply a plan.";
    var window = new Window(true, reason);

    MenuBars.dispatch(window, DESIGN);

    assertEquals(List.of(), window.ran);
    assertEquals(reason, window.status);
    assertEquals(new Availability.Hidden(reason), Availability.of(window, DESIGN));
  }

  @Test
  void anActionLeftOutOfThisSiteWithNoReasonOfItsOwnKeepsTheGeneralOne() {
    assertEquals(
        "This command is not available in this site.",
        Availability.of(new Window(true, null), DESIGN).reason());
  }

  @Test
  void aRetiredActionIsHidden() {
    assertInstanceOf(
        Availability.Hidden.class, Availability.of(new Window(false, null), "extension.retired"));
  }

  @Test
  void dispatchReportsTheSameReasonAndRunsNothing() {
    for (var window : List.of(new Window(true, null), new Window(false, BLOCKED))) {
      MenuBars.dispatch(window, DESIGN);

      assertEquals(List.of(), window.ran);
      assertEquals(Availability.of(window, DESIGN).reason(), window.status);
    }
  }

  @Test
  void aSettingsButtonFollowsTheKindOfWindowItServes() {
    var button = new JButton();
    var agent = "agent.configure";

    SettingsDialog.setAvailability(new Window(true, null), agent, button);
    assertFalse(button.isVisible(), "a recorded site has no agent to configure");

    SettingsDialog.setAvailability(new Window(false, BLOCKED), agent, button);
    assertTrue(button.isVisible(), "a local window offers it again");
    assertTrue(Buttons.isBlocked((AbstractButton) button));
    assertEquals(BLOCKED, button.getAccessibleContext().getAccessibleDescription());
  }

  private static final class Window implements ActionContext {
    private final boolean demo;
    private final String blocked;
    private final List<String> ran = new ArrayList<>();
    private String status;

    private Window(boolean demo, String blocked) {
      this.demo = demo;
      this.blocked = blocked;
    }

    @Override
    public void run(String id) {
      ran.add(id);
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {
      status = text;
    }

    @Override
    public String unavailableReason(String id) {
      return blocked;
    }

    @Override
    public boolean demo() {
      return demo;
    }
  }
}
