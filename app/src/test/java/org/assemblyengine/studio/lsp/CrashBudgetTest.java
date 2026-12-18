package org.assemblyengine.studio.lsp;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class CrashBudgetTest {
  /// A clock a test moves by hand.
  private static final class MovedClock extends Clock {
    private Instant now = Instant.parse("2026-01-01T00:00:00Z");

    void advance(Duration time) {
      now = now.plus(time);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @Test
  void theThirdCrashInsideTheWindowRefuses() {
    var clock = new MovedClock();
    var budget = new CrashBudget(clock);
    assertTrue(budget.mayRetry());
    clock.advance(Duration.ofSeconds(20));
    assertTrue(budget.mayRetry());
    clock.advance(Duration.ofSeconds(20));
    assertFalse(budget.mayRetry());
  }

  @Test
  void aCrashOlderThanTheWindowIsForgotten() {
    var clock = new MovedClock();
    var budget = new CrashBudget(clock);
    assertTrue(budget.mayRetry());
    assertTrue(budget.mayRetry());
    clock.advance(Duration.ofSeconds(60));
    assertTrue(budget.mayRetry(), "the two earlier crashes left the window");
  }

  @Test
  void clearResets() {
    var budget = new CrashBudget(new MovedClock());
    assertTrue(budget.mayRetry());
    assertTrue(budget.mayRetry());
    budget.clear();
    assertTrue(budget.mayRetry());
    assertTrue(budget.mayRetry());
    assertFalse(budget.mayRetry());
  }
}
