package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Instant;
import java.time.ZoneId;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;

class DatesTest {
  @Test
  void oneFormatInTheZoneOfTheMachine() {
    var instant = Instant.parse("2026-11-15T07:58:00Z");
    assertEquals("15 Nov 2026, 07:58", Dates.format(instant, ZoneId.of("UTC")));
    assertEquals("15 Nov 2026, 18:58", Dates.format(instant, ZoneId.of("Australia/Sydney")));
    var previous = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
      assertEquals("14 Nov 2026, 23:58", Dates.format(instant));
    } finally {
      TimeZone.setDefault(previous);
    }
  }

  @Test
  void theSameMomentNeverReadsAsTwoDaysInOnePlace() {
    var instant = Instant.parse("2026-11-14T23:30:00Z");
    var zone = ZoneId.of("Australia/Sydney");
    assertEquals(Dates.format(instant, zone), Dates.format(instant, zone));
    assertEquals("15 Nov 2026, 10:30", Dates.format(instant, zone));
  }
}
