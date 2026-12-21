package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.theme.Tokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class MotionTest {
  // Long enough that a check made right after a start sees the value still moving.
  private static final int MILLIS = 400;

  @AfterEach
  void motionOff() throws Exception {
    SwingUtilities.invokeAndWait(() -> Motion.enable(false));
  }

  @Test
  void motionIsOffUnlessStudioTurnsItOn() throws Exception {
    // Tests and captures never run StudioMain, so what they paint is the end of every change.
    SwingUtilities.invokeAndWait(() -> {
      assertFalse(Motion.enabled());
      var value = new Motion.Value(new JPanel(), MILLIS, 0f, () -> true);
      value.animateTo(1f);
      assertEquals(1f, value.get());
      assertFalse(value.running());
    });
  }

  @Test
  void reducedMotionPropertyKeepsChangesInstant() throws Exception {
    System.setProperty(Motion.REDUCED, "true");
    try {
      SwingUtilities.invokeAndWait(() -> {
        Motion.enable(true);
        assertFalse(Motion.enabled());
        var value = new Motion.Value(new JPanel(), MILLIS, 0f, () -> true);
        value.animateTo(1f);
        assertEquals(1f, value.get());
        assertFalse(value.running());
      });
    } finally {
      System.clearProperty(Motion.REDUCED);
    }
  }

  @Test
  void aComponentThatIsNotShowingJumps() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      Motion.enable(true);
      // The public constructor asks the owner whether it is showing, and a bare panel is not.
      var value = new Motion.Value(new JPanel(), Motion.FAST, 0f);
      value.animateTo(1f);
      assertEquals(1f, value.get());
      assertFalse(value.running());
    });
  }

  @Test
  void reachesItsTargetAndStopsItsTimer() throws Exception {
    var value = new AtomicReference<Motion.Value>();
    SwingUtilities.invokeAndWait(() -> {
      Motion.enable(true);
      value.set(new Motion.Value(new JPanel(), MILLIS, 0f, () -> true));
      value.get().animateTo(1f);
      assertTrue(value.get().running());
      assertEquals(0f, value.get().get());
    });
    awaitStopped(value.get());
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(1f, value.get().get());
      assertEquals(1f, value.get().target());
    });
  }

  @Test
  void aNewTargetStartsFromWhereTheValueIs() throws Exception {
    var value = new AtomicReference<Motion.Value>();
    SwingUtilities.invokeAndWait(() -> {
      Motion.enable(true);
      value.set(new Motion.Value(new JPanel(), MILLIS, 0f, () -> true));
      value.get().animateTo(1f);
    });
    TimeUnit.MILLISECONDS.sleep(MILLIS / 4);
    var midway = new AtomicReference<Float>();
    SwingUtilities.invokeAndWait(() -> {
      midway.set(value.get().get());
      value.get().animateTo(0f);
      // Restarting reuses the running timer and does not snap back to an end.
      assertTrue(value.get().running());
      assertEquals(midway.get(), value.get().get());
    });
    assertTrue(midway.get() < 1f, "midway " + midway.get());
    awaitStopped(value.get());
    SwingUtilities.invokeAndWait(() -> assertEquals(0f, value.get().get()));
  }

  @Test
  void leavingTheScreenStopsTheTimerAtTheTarget() throws Exception {
    var showing = new AtomicBoolean(true);
    var value = new AtomicReference<Motion.Value>();
    SwingUtilities.invokeAndWait(() -> {
      Motion.enable(true);
      value.set(new Motion.Value(new JPanel(), MILLIS * 10, 0f, showing::get));
      value.get().animateTo(1f);
      assertTrue(value.get().running());
    });
    showing.set(false);
    // The next tick sees the owner gone and finishes at once, well before the long duration.
    awaitStopped(value.get());
    SwingUtilities.invokeAndWait(() -> assertEquals(1f, value.get().get()));
  }

  @Test
  void theCurveStartsQuicklyAndSettles() {
    assertEquals(0f, Motion.ease(0f));
    assertEquals(1f, Motion.ease(1f));
    float early = Motion.ease(0.25f);
    float late = Motion.ease(0.75f);
    assertTrue(early > 0.25f, "an ease-out curve leads at the start: " + early);
    assertTrue(late > early && late < 1f, "and keeps rising to the end: " + late);
    // A linear curve solves to itself, which checks the solver apart from the token.
    float[] linear = {0.25f, 0.25f, 0.75f, 0.75f};
    for (float x = 0.1f; x < 1f; x += 0.2f) assertEquals(x, Motion.bezier(linear, x), 1e-3f);
  }

  @Test
  void motionTokensAreReadFromTheDesignSystem() {
    assertTrue(Tokens.get().millis(Motion.FAST) < Tokens.get().millis(Motion.STANDARD));
    assertEquals(4, Tokens.get().curve("motion-ease-out").length);
  }

  @Test
  void aPressedButtonShowsItsPressAtOnceWithMotionOn() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      Motion.enable(true);
      var button = Buttons.quiet("Run");
      var level = Motion.pointer(button);
      button.getModel().setArmed(true);
      button.getModel().setPressed(true);
      assertEquals(2f, level.get());
      button.getModel().setPressed(false);
      // Not showing, so the release lands at once too.
      assertEquals(0f, level.get());
    });
  }

  private static void awaitStopped(Motion.Value value) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
    var running = new AtomicBoolean(true);
    while (System.nanoTime() < deadline) {
      SwingUtilities.invokeAndWait(() -> running.set(value.running()));
      if (!running.get()) return;
      TimeUnit.MILLISECONDS.sleep(20);
    }
    throw new AssertionError("the timer kept running");
  }
}
