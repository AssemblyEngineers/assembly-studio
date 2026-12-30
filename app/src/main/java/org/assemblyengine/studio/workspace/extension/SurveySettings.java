package org.assemblyengine.studio.workspace.extension;

import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.studio.serve.JobClient;
import org.jspecify.annotations.Nullable;

/// The settings a module gives a survey, held to what the survey declares before anything starts.
/// The engine refuses the same ones, naming only the setting.
final class SurveySettings {
  private static final Pattern WHOLE = Pattern.compile("0|-?[1-9][0-9]*");
  private static final Pattern EXACT = Pattern.compile("(0|-?[1-9][0-9]*)(?:/([1-9][0-9]*))?");
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Pattern RESOURCE = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
  private static final int LONGEST_RESOURCE = 256;

  private SurveySettings() {}

  /// Why the first wrong setting is wrong, in the order of the settings' names as the engine takes
  /// them, or empty when all of them will do.
  ///
  /// @param survey what the survey is called in the sentence
  static Optional<String> refused(
      String survey, List<JobClient.Setting> declared, Map<String, String> given) {
    var settings = new TreeMap<String, JobClient.Setting>();
    declared.forEach(setting -> settings.put(setting.name(), setting));
    var names = new TreeMap<String, String>(given);
    settings.keySet().forEach(name -> names.putIfAbsent(name, null));
    for (var entry : names.entrySet()) {
      var setting = settings.get(entry.getKey());
      if (setting == null)
        return Optional.of(survey + " has no setting called " + entry.getKey() + ".");
      var value = entry.getValue();
      if (value == null) {
        if (setting.required())
          return Optional.of(survey + " needs a value for " + setting.label() + ".");
        continue;
      }
      var why = wrong(setting, value);
      if (why != null) return Optional.of(setting.label() + " " + why + ".");
    }
    return Optional.empty();
  }

  /// Settings that [#refused] passes, as the engine reads them: an integer as a number, everything
  /// else as its text.
  static Map<String, Object> wire(List<JobClient.Setting> declared, Map<String, String> given) {
    var wire = new LinkedHashMap<String, Object>();
    for (var setting : declared) {
      var value = given.get(setting.name());
      if (value != null)
        wire.put(
            setting.name(),
            setting.type().equals("INTEGER") ? (Object) Long.valueOf(value) : value);
    }
    return wire;
  }

  /// The rest of a sentence that starts with the setting's label, or null.
  private static @Nullable String wrong(JobClient.Setting setting, String value) {
    return switch (setting.type()) {
      case "INTEGER" ->
          WHOLE.matcher(value).matches() && fits(value)
              ? outside(setting, value)
              : "must be a whole number";
      case "NUMBER" ->
          exact(value)
              ? outside(setting, value)
              : "must be a whole number or a fraction in lowest terms, such as 3/2";
      case "CHOICE" ->
          setting.words().contains(value)
              ? null
              : "must be one of " + String.join(", ", setting.words());
      case "RESOURCE_ID" ->
          value.length() <= LONGEST_RESOURCE && RESOURCE.matcher(value).matches()
              ? null
              : "must be a resource id, such as minecraft:stone";
      case "NAME" ->
          NAME.matcher(value).matches()
              ? null
              : "must be a name of lowercase letters, digits and underscores that starts with a letter";
      default -> throw new IllegalStateException("Unknown setting type: " + setting.type());
    };
  }

  private static boolean fits(String whole) {
    return new BigInteger(whole).bitLength() < Long.SIZE;
  }

  /// Whether a text is a number's one reduced spelling.
  private static boolean exact(String text) {
    var number = EXACT.matcher(text);
    if (!number.matches() || !fits(number.group(1))) return false;
    if (number.group(2) == null) return true;
    var denominator = new BigInteger(number.group(2));
    return !denominator.equals(BigInteger.ONE)
        && denominator.bitLength() < Long.SIZE
        && new BigInteger(number.group(1)).gcd(denominator).equals(BigInteger.ONE);
  }

  private static @Nullable String outside(JobClient.Setting setting, String value) {
    var low = setting.minimum();
    var high = setting.maximum();
    boolean under = low != null && compare(value, low.toString()) < 0;
    boolean over = high != null && compare(value, high.toString()) > 0;
    if (!under && !over) return null;
    if (low != null && high != null) return "must be from " + low + " to " + high;
    return under ? "must be at least " + low : "must be at most " + high;
  }

  /// Orders two exact numbers, each a whole number or a fraction, without overflow.
  private static int compare(String left, String right) {
    var a = parts(left);
    var b = parts(right);
    return a[0].multiply(b[1]).compareTo(b[0].multiply(a[1]));
  }

  private static BigInteger[] parts(String number) {
    int slash = number.indexOf('/');
    return slash < 0
        ? new BigInteger[] {new BigInteger(number), BigInteger.ONE}
        : new BigInteger[] {
          new BigInteger(number.substring(0, slash)), new BigInteger(number.substring(slash + 1))
        };
  }
}
