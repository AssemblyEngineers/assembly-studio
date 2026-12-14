package org.assemblyengine.studio.serve;

import java.math.BigInteger;
import java.util.regex.Pattern;

/// Bounded exact endpoints for numeric member ranges. Form is preserved in canonical text.
public final class ExactNumber implements Comparable<ExactNumber> {
  private static final Pattern SPELLING =
      Pattern.compile("(-?)(0|[1-9][0-9]*)(?:([.])([0-9]+)|(/)(0|[1-9][0-9]*))?");
  private static final BigInteger MIN = BigInteger.valueOf(Long.MIN_VALUE);
  private static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);

  private final BigInteger numerator;
  private final BigInteger denominator;
  private final String canonical;

  private ExactNumber(BigInteger numerator, BigInteger denominator, String canonical) {
    this.numerator = numerator;
    this.denominator = denominator;
    this.canonical = canonical;
  }

  /// Throws IllegalArgumentException for invalid spelling, digit limits, zero denominators or
  /// overflow.
  public static ExactNumber parse(String text) {
    // The largest valid decimal or fraction has two 256-digit parts and two punctuation characters.
    if (text == null || text.length() > 514) throw invalid();
    var match = SPELLING.matcher(text);
    if (!match.matches()) throw invalid();
    boolean negative = !match.group(1).isEmpty();
    String whole = match.group(2);
    String decimal = match.group(4);
    String fraction = match.group(6);
    if (decimal == null && fraction == null && whole.length() > 19) throw invalid();
    if (whole.length() > 256
        || (decimal != null && decimal.length() > 256)
        || (fraction != null && fraction.length() > 256)) throw invalid();
    BigInteger numerator = new BigInteger(whole + (decimal == null ? "" : decimal));
    if (negative) {
      if (numerator.signum() == 0) throw invalid();
      numerator = numerator.negate();
    }
    BigInteger denominator =
        decimal != null
            ? BigInteger.TEN.pow(decimal.length())
            : fraction != null ? new BigInteger(fraction) : BigInteger.ONE;
    if (denominator.signum() == 0) throw invalid();
    BigInteger gcd = numerator.gcd(denominator);
    numerator = numerator.divide(gcd);
    denominator = denominator.divide(gcd);
    if (numerator.compareTo(MIN) < 0
        || numerator.compareTo(MAX) > 0
        || denominator.compareTo(MAX) > 0) throw invalid();
    String canonical;
    if (decimal != null) {
      int end = decimal.length();
      while (end > 1 && decimal.charAt(end - 1) == '0') end--;
      canonical = match.group(1) + whole + "." + decimal.substring(0, end);
    } else if (fraction != null) {
      canonical = numerator + "/" + denominator;
    } else {
      canonical = numerator.toString();
    }
    return new ExactNumber(numerator, denominator, canonical);
  }

  public String canonical() {
    return canonical;
  }

  @Override
  public int compareTo(ExactNumber other) {
    return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid exact number");
  }
}
