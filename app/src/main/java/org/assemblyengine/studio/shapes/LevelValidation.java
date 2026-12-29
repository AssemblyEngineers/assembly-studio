package org.assemblyengine.studio.shapes;

import org.assemblyengine.studio.api.Contributions.LevelRange;
import org.assemblyengine.studio.api.Contributions.NoLevel;
import org.assemblyengine.studio.api.Contributions.ReachableLevels;
import org.assemblyengine.studio.api.Contributions.UncheckedLevel;
import org.assemblyengine.studio.serve.ExactNumber;
import org.assemblyengine.studio.serve.MemberValue;
import org.jspecify.annotations.Nullable;

/// One reachable range and refusal for numeric fields, surface picks and drawing defaults.
public final class LevelValidation {
  public static final String UNCHECKED =
      "Reachable levels couldn’t be checked; Solve will confirm it.";

  private LevelValidation() {}

  /// Formats the extension's answer for a level pick or field.
  public static String text(ReachableLevels reach) {
    return switch (reach) {
      case LevelRange range ->
          "Reachable levels: "
              + (range.lowest() == range.highest()
                  ? range.lowest() + " only"
                  : range.lowest() + " to " + range.highest());
      case NoLevel none -> "No level is reachable here: " + none.reason();
      case UncheckedLevel unchecked -> unchecked.reason();
    };
  }

  /// Why `level` cannot be set, or null when nothing was checked or the level is reachable.
  public static @Nullable String refusal(long level, @Nullable ReachableLevels reach) {
    return switch (reach) {
      case null -> null;
      case UncheckedLevel _ -> null;
      case LevelRange range ->
          level >= range.lowest() && level <= range.highest()
              ? null
              : unreachable(Long.toString(level), range);
      case NoLevel none -> unreachable(Long.toString(level), none);
    };
  }

  public static @Nullable String refusal(
      @Nullable MemberValue value, @Nullable ReachableLevels reach) {
    if (reach == null) return null;
    return switch (value) {
      case MemberValue.IntegerValue integer -> refusal(integer.value(), reach);
      case MemberValue.NumberValue number ->
          switch (reach) {
            case NoLevel none -> unreachable(number.spelling(), none);
            case UncheckedLevel _ -> null;
            case LevelRange range -> {
              var exact = ExactNumber.parse(number.spelling());
              yield exact.compareTo(ExactNumber.parse(Long.toString(range.lowest()))) >= 0
                      && exact.compareTo(ExactNumber.parse(Long.toString(range.highest()))) <= 0
                  ? null
                  : unreachable(number.spelling(), range);
            }
          };
      case null, default -> null;
    };
  }

  private static String unreachable(String level, ReachableLevels reach) {
    return "Level "
        + level
        + " can’t be reached. "
        + text(reach)
        + (reach instanceof LevelRange ? "." : "");
  }
}
