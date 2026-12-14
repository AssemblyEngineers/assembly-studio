package org.assemblyengine.studio.ui;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/// The one way the interface writes a moment: `15 Nov 2026, 07:58` in the builder's local time.
///
/// The engine writes UTC. A builder compares a snapshot with the clock on the wall, so the
/// interface converts once, here, and never labels the zone. UTC appears only in raw engine output,
/// which stays as the engine wrote it.
public final class Dates {
  private static final DateTimeFormatter FORMAT =
      DateTimeFormatter.ofPattern("d MMM uuuu, HH:mm", Locale.ROOT);
  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ROOT);
  private static final DateTimeFormatter DAY_TIME =
      DateTimeFormatter.ofPattern("d MMM, HH:mm", Locale.ROOT);

  private Dates() {}

  /// The moment in the builder's local time zone.
  public static String format(Instant instant) {
    return format(instant, ZoneId.systemDefault());
  }

  /// The moment in a given zone, for callers and tests that must not depend on the machine's.
  public static String format(Instant instant, ZoneId zone) {
    return FORMAT.format(instant.atZone(zone));
  }

  /// The day and the time, without the year, for a label that tells apart several things of one
  /// day, such as the world snapshots of a day's fetches.
  public static String dayAndTime(Instant instant) {
    return DAY_TIME.format(instant.atZone(ZoneId.systemDefault()));
  }

  /// The day in a compact row whose tooltip shows the full moment.
  public static String day(Instant instant) {
    return DAY.format(instant.atZone(ZoneId.systemDefault()));
  }
}
