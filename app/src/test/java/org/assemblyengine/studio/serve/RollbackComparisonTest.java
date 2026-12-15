package org.assemblyengine.studio.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assemblyengine.studio.serve.RollbackComparison.At;
import org.assemblyengine.studio.serve.RollbackComparison.Compared;
import org.assemblyengine.studio.serve.RollbackComparison.Query;
import org.assemblyengine.studio.serve.RollbackComparison.Receipt;
import org.assemblyengine.studio.serve.RollbackComparison.Unavailable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class RollbackComparisonTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String SERVER = "sandbox_2-east";
  private static final String SNAPSHOT = "ab".repeat(32);
  private static final Receipt FIRST = receipt(4, 2);
  private static final Receipt SECOND = receipt(3, 1);
  private static final At AT = new At(Integer.MIN_VALUE, -64, Integer.MAX_VALUE);

  @Test
  void queryCopiesReceiptsInExecutionOrder() {
    var source = new ArrayList<>(List.of(FIRST, SECOND));
    var query = new Query(PLAN, SERVER, SNAPSHOT, source);
    source.clear();
    assertEquals(List.of(FIRST, SECOND), query.receipts());
    assertThrows(UnsupportedOperationException.class, () -> query.receipts().clear());
  }

  @Test
  void queryBoundsReceiptCount() {
    var receipts = IntStream.range(0, 4097).mapToObj(i -> receipt(2 * i, 2 * i + 1)).toList();
    assertEquals(
        4096, new Query(PLAN, SERVER, SNAPSHOT, receipts.subList(0, 4096)).receipts().size());
    assertThrows(IllegalArgumentException.class, () -> new Query(PLAN, SERVER, SNAPSHOT, receipts));
    assertThrows(
        IllegalArgumentException.class, () -> new Query(PLAN, SERVER, SNAPSHOT, List.of()));
  }

  @ParameterizedTest
  @MethodSource("reusedReceiptIds")
  void queryRejectsReuseOnEitherSide(Receipt other) {
    assertThrows(
        IllegalArgumentException.class,
        () -> new Query(PLAN, SERVER, SNAPSHOT, List.of(FIRST, other)));
  }

  private static List<Receipt> reusedReceiptIds() {
    return List.of(receipt(4, 1), receipt(3, 2), receipt(2, 1), receipt(3, 4));
  }

  @ParameterizedTest
  @MethodSource("invalidIdentities")
  void queryRejectsNoncanonicalIdentities(String plan, String server, String snapshot) {
    assertThrows(
        IllegalArgumentException.class, () -> new Query(plan, server, snapshot, List.of(FIRST)));
  }

  private static Stream<Arguments> invalidIdentities() {
    return Stream.of(
        Arguments.of("p-0123456789abcdeF", SERVER, SNAPSHOT),
        Arguments.of("0123456789abcdef", SERVER, SNAPSHOT),
        Arguments.of(PLAN, "Sandbox", SNAPSHOT),
        Arguments.of(PLAN, "1sandbox", SNAPSHOT),
        Arguments.of(PLAN, "sandbox/east", SNAPSHOT),
        Arguments.of(PLAN, "a".repeat(65), SNAPSHOT),
        Arguments.of(PLAN, SERVER, "sha256:" + SNAPSHOT),
        Arguments.of(PLAN, SERVER, "AB".repeat(32)),
        Arguments.of(PLAN, SERVER, "ab".repeat(31)));
  }

  @ParameterizedTest
  @ValueSource(strings = {"r-00000000001", "r-0000000000001", "R-000000000001", "r-00000000000a"})
  void receiptRequiresExactIdsOnBothSides(String badId) {
    assertThrows(
        IllegalArgumentException.class,
        () -> new Receipt(badId, FIRST.rollsBack(), Optional.empty()));
    assertThrows(
        IllegalArgumentException.class, () -> new Receipt(FIRST.id(), badId, Optional.empty()));
  }

  @Test
  void receiptRequiresASeparateOriginalAndAnExactFingerprintWhenPresent() {
    assertThrows(IllegalArgumentException.class, () -> receipt(1, 1));
    for (String invalid : List.of(SNAPSHOT, "sha256:" + "AB".repeat(32), "sha256:abc")) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new Receipt(FIRST.id(), FIRST.rollsBack(), Optional.of(invalid)));
    }
    assertThrows(
        NullPointerException.class, () -> new Receipt(FIRST.id(), FIRST.rollsBack(), null));
  }

  @Test
  void comparedCopiesItsSampleInEngineOrder() {
    var other = new At(2, 3, 4);
    var examples = new ArrayList<>(List.of(other, AT));
    var compared = new Compared("minecraft:overworld", 20, 5, 3, 7, examples);
    examples.clear();
    assertEquals(List.of(other, AT), compared.examples());
    assertThrows(UnsupportedOperationException.class, () -> compared.examples().clear());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", " \t", "overworld", "Minecraft:overworld", "minecraft:", "my:two:colons"})
  void comparedRequiresADimensionResourceLocation(String dimension) {
    assertThrows(
        IllegalArgumentException.class, () -> new Compared(dimension, 0, 0, 0, 0, List.of()));
  }

  @Test
  void comparedAcceptsTheLongestEngineDimension() {
    var prefix = "example.mod-1:custom/realm_2/";
    var dimension = prefix + "a".repeat(256 - prefix.length());
    assertEquals(dimension, new Compared(dimension, 0, 0, 0, 0, List.of()).dimension());
    assertThrows(
        IllegalArgumentException.class, () -> new Compared(dimension + "a", 0, 0, 0, 0, List.of()));
  }

  @Test
  void combinedCountCanUseTheHostRangeAndTickKeepsLongPrecision() {
    var result =
        new Compared(
            "minecraft:overworld", Long.MAX_VALUE, Integer.MAX_VALUE - 1L, 0, 1, List.of());
    assertEquals(Integer.MAX_VALUE, Math.toIntExact(result.compared() + result.left()));
    assertEquals(Long.MAX_VALUE, result.tick());
  }

  @ParameterizedTest
  @MethodSource("invalidComparisons")
  void comparedRejectsInconsistentCountsOrExamples(
      long tick, long compared, long different, long left, List<At> examples) {
    assertThrows(
        IllegalArgumentException.class,
        () -> new Compared("minecraft:overworld", tick, compared, different, left, examples));
  }

  private static Stream<Arguments> invalidComparisons() {
    return Stream.of(
        Arguments.of(-1L, 1L, 0L, 0L, List.of()),
        Arguments.of(0L, -1L, 0L, 0L, List.of()),
        Arguments.of(0L, 1L, -1L, 0L, List.of()),
        Arguments.of(0L, 1L, 0L, -1L, List.of()),
        Arguments.of(0L, (long) Integer.MAX_VALUE, 0L, 1L, List.of()),
        Arguments.of(0L, 0L, 0L, Integer.MAX_VALUE + 1L, List.of()),
        Arguments.of(0L, Long.MAX_VALUE, 0L, Long.MAX_VALUE, List.of()),
        Arguments.of(0L, 1L, 2L, 0L, List.of(AT)),
        Arguments.of(0L, 1L, 1L, 0L, List.of()),
        Arguments.of(0L, 1L, 0L, 0L, List.of(AT)),
        Arguments.of(0L, 2L, 1L, 0L, List.of(AT, new At(0, 0, 0))),
        Arguments.of(0L, 2L, 2L, 0L, List.of(AT, AT)),
        Arguments.of(
            0L, 9L, 9L, 0L, IntStream.range(0, 9).mapToObj(i -> new At(i, 0, 0)).toList()));
  }

  @Test
  void requiredValuesCannotBeNull() {
    assertThrows(NullPointerException.class, () -> new Query(PLAN, SERVER, SNAPSHOT, null));
    assertThrows(NullPointerException.class, () -> new Compared(null, 0, 0, 0, 0, List.of()));
    assertThrows(
        NullPointerException.class, () -> new Compared("minecraft:overworld", 0, 0, 0, 0, null));
    assertThrows(NullPointerException.class, () -> new Unavailable(null));
  }

  private static Receipt receipt(int id, int original) {
    return new Receipt(
        String.format(Locale.ROOT, "r-%012d", id),
        String.format(Locale.ROOT, "r-%012d", original),
        Optional.empty());
  }
}
