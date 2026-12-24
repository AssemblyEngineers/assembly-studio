package org.assemblyengine.studio.serve;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.regex.Pattern;

/// Bounded exact endpoints for numeric member ranges. Form is preserved in canonical text.
public final class ExactNumber implements Comparable<ExactNumber> {
  private static final Pattern SPELLING =
      Pattern.compile(
          "(?<sign>-?)(?<whole>0|[1-9][0-9]*)(?:[.](?<decimal>[0-9]+)|/(?<divisor>0|[1-9][0-9]*))?");
  private static final int MAX_PART_DIGITS = 256;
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
    var spelling = Spelling.read(text);
    BigInteger numerator = spelling.numerator();
    BigInteger denominator = spelling.denominator();
    if (denominator.signum() == 0) throw invalid();
    // The signed bounds apply to the reduced ratio, even when its spelling has larger parts.
    BigInteger gcd = numerator.gcd(denominator);
    numerator = numerator.divide(gcd);
    denominator = denominator.divide(gcd);
    if (numerator.compareTo(MIN) < 0
        || numerator.compareTo(MAX) > 0
        || denominator.compareTo(MAX) > 0) throw invalid();
    return new ExactNumber(numerator, denominator, spelling.canonical(numerator, denominator));
  }

  private record Spelling(String sign, String whole, String decimal, String divisor) {
    static Spelling read(String text) {
      // The longest spelling has two digit parts, a sign and a separator.
      if (text == null || text.length() > 2 * MAX_PART_DIGITS + 2) throw invalid();
      var match = SPELLING.matcher(text);
      if (!match.matches()) throw invalid();
      var whole = match.group("whole");
      var decimal = match.group("decimal");
      var divisor = match.group("divisor");
      int wholeLimit = decimal == null && divisor == null ? 19 : MAX_PART_DIGITS;
      if (whole.length() > wholeLimit
          || (decimal != null && decimal.length() > MAX_PART_DIGITS)
          || (divisor != null && divisor.length() > MAX_PART_DIGITS)) throw invalid();
      return new Spelling(match.group("sign"), whole, decimal, divisor);
    }

    BigInteger numerator() {
      var magnitude = new BigInteger(decimal == null ? whole : whole + decimal);
      if (sign.isEmpty()) return magnitude;
      if (magnitude.signum() == 0) throw invalid();
      return magnitude.negate();
    }

    BigInteger denominator() {
      if (decimal != null) return BigInteger.TEN.pow(decimal.length());
      return divisor == null ? BigInteger.ONE : new BigInteger(divisor);
    }

    String canonical(BigInteger numerator, BigInteger denominator) {
      if (divisor != null) return numerator + "/" + denominator;
      if (decimal == null) return numerator.toString();
      int end = decimal.length();
      while (end > 1 && decimal.charAt(end - 1) == '0') end--;
      return sign + whole + "." + decimal.substring(0, end);
    }
  }

  public String canonical() {
    return canonical;
  }

  /// This number moved by `steps` whole numbers, spelled as this one is: a fraction stays a
  /// fraction and a decimal a decimal. Throws IllegalArgumentException when the sum is out of
  /// bounds.
  public ExactNumber plus(long steps) {
    if (canonical.indexOf('.') >= 0)
      return parse(new BigDecimal(canonical).add(BigDecimal.valueOf(steps)).toPlainString());
    var sum = numerator.add(denominator.multiply(BigInteger.valueOf(steps)));
    return parse(canonical.indexOf('/') >= 0 ? sum + "/" + denominator : sum.toString());
  }

  @Override
  public int compareTo(ExactNumber other) {
    return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
  }

  private static IllegalArgumentException invalid() {
    return new IllegalArgumentException("Invalid exact number");
  }
}
