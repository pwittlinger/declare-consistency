package consistency.mitl;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;

/** Exact rational number, used for timestamps so interval checks at the bounds are exact. */
public record Rational(BigInteger numerator, BigInteger denominator) implements Comparable<Rational> {

  public static final Rational ZERO = of(0);

  public Rational {
    if (denominator.signum() == 0) {
      throw new ArithmeticException("zero denominator");
    }
    if (denominator.signum() < 0) {
      numerator = numerator.negate();
      denominator = denominator.negate();
    }
    BigInteger gcd = numerator.gcd(denominator);
    if (!gcd.equals(BigInteger.ONE) && gcd.signum() != 0) {
      numerator = numerator.divide(gcd);
      denominator = denominator.divide(gcd);
    }
  }

  public static Rational of(long value) {
    return new Rational(BigInteger.valueOf(value), BigInteger.ONE);
  }

  public static Rational of(BigInteger numerator, BigInteger denominator) {
    return new Rational(numerator, denominator);
  }

  public Rational add(Rational other) {
    return new Rational(numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
        denominator.multiply(other.denominator));
  }

  public Rational subtract(Rational other) {
    return new Rational(numerator.multiply(other.denominator).subtract(other.numerator.multiply(denominator)),
        denominator.multiply(other.denominator));
  }

  @Override
  public int compareTo(Rational other) {
    return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
  }

  public int compareTo(long value) {
    return compareTo(of(value));
  }

  /** Integer, terminating decimal, or fraction with a decimal approximation. */
  @Override
  public String toString() {
    if (denominator.equals(BigInteger.ONE)) {
      return numerator.toString();
    }
    BigDecimal decimal = new BigDecimal(numerator).divide(new BigDecimal(denominator), MathContext.DECIMAL64);
    BigInteger d = denominator;
    for (BigInteger p : new BigInteger[] {BigInteger.TWO, BigInteger.valueOf(5)}) {
      while (d.mod(p).signum() == 0) {
        d = d.divide(p);
      }
    }
    if (d.equals(BigInteger.ONE)) {
      return decimal.stripTrailingZeros().toPlainString();
    }
    return numerator + "/" + denominator + " (~" + decimal.round(new MathContext(6)).toPlainString() + ")";
  }
}
