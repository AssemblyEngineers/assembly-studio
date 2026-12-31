package org.assemblyengine.studio.workspace.setup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.ConvertedWorld;
import org.assemblyengine.studio.TreeSnapshot;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.serve.ColumnProbeClient.Answer;
import org.assemblyengine.studio.serve.ColumnProbeClient.Block;
import org.assemblyengine.studio.serve.ColumnProbeClient.Column;
import org.assemblyengine.studio.serve.ColumnProbeClient.Hit;
import org.assemblyengine.studio.serve.ColumnProbeClient.Query;
import org.assemblyengine.studio.serve.ColumnProbeClient.Result;
import org.assemblyengine.studio.serve.ColumnProbeClient.Status;
import org.assemblyengine.studio.settings.SiteState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class StarterExampleTest {
  private static final String OVERWORLD = "minecraft:overworld";
  @TempDir Path site;

  @Test
  void theProbeCoversThePostAndEveryRoofCellWithinOneChunk() throws Exception {
    var query = query(atOrigin(-64, 384));
    assertEquals("sha256:" + "a".repeat(64), query.snapshot());
    assertEquals("sha256:" + "b".repeat(64), query.registry());
    assertEquals(List.of("minecraft:stone", "minecraft:glass"), query.blockIds());
    assertEquals(
        List.of(
            new Column(13, 13, -64, 87),
            new Column(13, 13, 88, 88),
            new Column(13, 14, 88, 88),
            new Column(13, 15, 88, 88),
            new Column(14, 13, 88, 88),
            new Column(14, 14, 88, 88),
            new Column(14, 15, 88, 88),
            new Column(15, 13, 88, 88),
            new Column(15, 14, 88, 88),
            new Column(15, 15, 88, 88)),
        query.columns());
  }

  @Test
  void deepDimensionsKeepTheProbeWithin512Cells() throws Exception {
    var fit = atOrigin(-1_000, 2_000);
    assertEquals(new Column(13, 13, -424, 87), query(fit).columns().getFirst());
    assertThrows(IOException.class, () -> fit.query(null, "b".repeat(64)));
  }

  @Test
  void negativeChunksContainTheExampleAndExistingFilesArePreserved() throws Exception {
    var region = new SiteState.Region(OVERWORLD, -1, -1, 1, 1);
    var dimension = new ServerInfo.Dimension(region.dimension(), -64, 384);
    var fit = StarterFit.in(region, dimension);
    var query = query(fit);
    var example = fit.fit(query, flatGround(query, 69), StarterExampleTest::unexpectedRetry);
    example.write(site);
    var opened = example.firstView(SiteState.empty());
    assertEquals(-1.5, opened.view().camera().x());
    assertEquals(-1.5, opened.view().camera().z());
    assertEquals(opened, new StarterExample(13, 13, 64, 88).firstView(opened));
    var post = site.resolve("plots/post.ae");
    var canopy = site.resolve("plots/east.ae");
    assertTrue(Files.readString(post).contains("[-3, 70, -3]"));
    assertTrue(Files.readString(canopy).contains("[-1, 88, -1]"));
    Files.delete(post);
    Files.writeString(canopy, "# builder's file\n");
    assertThrows(IOException.class, () -> example.write(site));
    assertEquals("# builder's file\n", Files.readString(canopy));
    assertTrue(Files.notExists(post));
  }

  @Test
  void aDimensionWithoutEnoughHeightCannotCreateTheExample() throws Exception {
    assertThrows(IOException.class, () -> atOrigin(0, 2));
  }

  @Test
  void theCheckedRoofFitsAtEitherEndOfTheDimensionWithoutChangingTheFallback() throws Exception {
    var shortFit = atOrigin(0, 80);
    var shortQuery = query(shortFit);
    var shortExample =
        shortFit.fit(shortQuery, flatGround(shortQuery, 63), StarterExampleTest::unexpectedRetry);
    assertEquals(new StarterExample(13, 13, 64, 79), shortExample);
    assertEquals(72, shortExample.firstView(SiteState.empty()).view().camera().y());
    assertTrue(
        shortExample
            .description("bay/")
            .startsWith("Added bay/plots/post.ae and bay/plots/east.ae."));
    assertTrue(shortExample.description("bay/").contains("canopy is at Y 79"));
    assertFalse(shortFit.hasRoomAtFixedHeight());
    assertThrows(IOException.class, shortFit::fixedHeight);

    var highFit = atOrigin(100, 384);
    var highQuery = query(highFit);
    assertEquals(
        new StarterExample(13, 13, 101, 102),
        highFit.fit(highQuery, flatGround(highQuery, 100), StarterExampleTest::unexpectedRetry));
    assertFalse(highFit.hasRoomAtFixedHeight());
    assertEquals(new StarterExample(13, 13, 70, 88), atOrigin(-64, 384).fixedHeight());
  }

  @Test
  void aSupportedOneBlockPostStillFitsBelowTheRoof() throws Exception {
    var fit = atOrigin(85, 4);
    var query = query(fit);
    assertFalse(fit.hasRoomAtFixedHeight());
    assertEquals(
        87, fit.fit(query, flatGround(query, 86), StarterExampleTest::unexpectedRetry).postMinY());
    assertThrows(
        IOException.class,
        () -> fit.fit(query, flatGround(query, 87), retry -> flatGround(retry, 87)));
  }

  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"CLEAR", "BLOCKED", "UNKNOWN"})
  void aPostWithoutConfirmedSupportIsRefused(Status status) throws Exception {
    var fit = atOrigin(-64, 384);
    var query = query(fit);
    var ground = flatGround(query, 63);
    var hit =
        status == Status.BLOCKED
            ? Optional.of(new Hit(70, "minecraft:water"))
            : Optional.<Hit>empty();
    var failure =
        assertThrows(
            IOException.class,
            () ->
                fit.fit(
                    query,
                    replacingColumn(ground, 0, status, hit),
                    retry -> {
                      if (status == Status.UNKNOWN) return unexpectedRetry(retry);
                      return flatGround(retry, Long.MIN_VALUE);
                    }));
    assertTrue(failure.getMessage().contains("post"));
  }

  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"STURDY", "BLOCKED", "UNKNOWN"})
  void theEntireCanopyNeedsKnownAir(Status status) throws Exception {
    var fit = atOrigin(-64, 384);
    var query = query(fit);
    var ground = flatGround(query, 63);
    var hit =
        status == Status.UNKNOWN
            ? Optional.<Hit>empty()
            : Optional.of(new Hit(88, "minecraft:oak_log"));
    var failure =
        assertThrows(
            IOException.class,
            () ->
                fit.fit(
                    query,
                    replacingColumn(ground, 9, status, hit),
                    retry -> {
                      if (status == Status.UNKNOWN) return unexpectedRetry(retry);
                      return flatGround(retry, 88);
                    }));
    assertTrue(failure.getMessage().contains("canopy"));
  }

  @Test
  void aDifferentDimensionOrMissingMaterialIsRefused() throws Exception {
    var fit = atOrigin(-64, 384);
    var query = query(fit);
    var ground = flatGround(query, 63);
    assertThrows(
        IOException.class,
        () ->
            fit.fit(
                query,
                new Result(
                    ground.snapshot(),
                    ground.registry(),
                    "minecraft:the_nether",
                    ground.columns(),
                    ground.blocks()),
                StarterExampleTest::unexpectedRetry));
    assertThrows(
        IOException.class,
        () ->
            fit.fit(
                query,
                new Result(
                    ground.snapshot(),
                    ground.registry(),
                    ground.dimension(),
                    ground.columns(),
                    List.of(
                        new Block("minecraft:stone", true), new Block("minecraft:glass", false))),
                StarterExampleTest::unexpectedRetry));
  }

  @ParameterizedTest(name = "unknown column {0}, obstructed column {1}")
  @CsvSource({"1, 9", "9, 1", "1, 0"})
  void aConfirmedObstructionPermitsRetryDespiteUnknownCanopyCells(
      int unknownIndex, int obstructedIndex) throws Exception {
    var fit = atOrigin(0, 80);
    var query = query(fit);
    var unknown =
        replacingColumn(flatGround(query, 63), unknownIndex, Status.UNKNOWN, Optional.empty());
    long obstructionY = query.columns().get(obstructedIndex).maxY();
    var mixed =
        replacingColumn(
            unknown,
            obstructedIndex,
            Status.STURDY,
            Optional.of(new Hit(obstructionY, "minecraft:oak_log")));
    var reads = new ArrayList<Query>();
    var example =
        fit.fit(
            query,
            mixed,
            retry -> {
              reads.add(retry);
              return flatGround(retry, 63);
            });
    assertEquals(new StarterExample(10, 13, 64, 79), example);
    assertEquals(1, reads.size());
  }

  @ParameterizedTest
  @EnumSource(
      value = Status.class,
      names = {"STURDY", "UNKNOWN"})
  void theSecondFootprintCanBeUsedFromTheSameBoundedRead(Status firstOnlyStatus) throws Exception {
    var fit = atOrigin(0, 80);
    var query = query(fit);
    var log = Optional.of(new Hit(79, "minecraft:oak_log"));
    var first = replacingColumn(flatGround(query, 63), 1, Status.STURDY, log);
    StarterFit.AlternativeRead read =
        retry -> {
          assertEquals(query.snapshot(), retry.snapshot());
          assertEquals(query.registry(), retry.registry());
          assertEquals(query.blockIds(), retry.blockIds());
          assertEquals(16, retry.columns().size());
          assertEquals(16, retry.columns().stream().distinct().count());
          assertTrue(
              retry.columns().stream()
                  .allMatch(column ->
                      column.x() >= 0 && column.x() < 16 && column.z() >= 0 && column.z() < 16));
          int firstOnly = retry.columns().indexOf(new Column(10, 15, 79, 79));
          var hit = firstOnlyStatus == Status.STURDY ? log : Optional.<Hit>empty();
          return replacingColumn(flatGround(retry, 63), firstOnly, firstOnlyStatus, hit);
        };
    var example = fit.fit(query, first, read);
    assertEquals(new StarterExample(9, 12, 64, 79), example);
    var repeated = atOrigin(0, 80);
    assertEquals(query, query(repeated));
    assertEquals(example, repeated.fit(query, first, read));
  }

  private static Result unexpectedRetry(Query query) {
    return fail("Unexpected alternative footprint probe: " + query);
  }

  private static StarterFit atOrigin(int minY, int height) throws IOException {
    return StarterFit.in(
        new SiteState.Region(OVERWORLD, 0, 0, 1, 1),
        new ServerInfo.Dimension(OVERWORLD, minY, height));
  }

  private static Query query(StarterFit fit) throws IOException {
    return fit.query("a".repeat(64), "b".repeat(64));
  }

  static Result flatGround(Query query, long y) {
    return flatGround(query, y, OVERWORLD);
  }

  static Result flatGround(Query query, long y, String dimension) {
    var columns =
        query.columns().stream()
            .map(column ->
                y >= column.minY()
                    ? new Answer(
                        column,
                        Status.STURDY,
                        Optional.of(new Hit(Math.min(y, column.maxY()), "minecraft:grass_block")))
                    : new Answer(column, Status.CLEAR, Optional.empty()))
            .toList();
    return new Result(
        query.snapshot(),
        query.registry(),
        dimension,
        columns,
        query.blockIds().stream().map(id -> new Block(id, true)).toList());
  }

  private static Result replacingColumn(
      Result ground, int index, Status status, Optional<Hit> hit) {
    var columns = new ArrayList<>(ground.columns());
    columns.set(index, new Answer(columns.get(index).column(), status, hit));
    return new Result(
        ground.snapshot(), ground.registry(), ground.dimension(), columns, ground.blocks());
  }

  @Test
  void noExampleIsWrittenIntoAConvertedFolder() throws Exception {
    ConvertedWorld.convert(site);
    var before = TreeSnapshot.of(site);

    assertThrows(NewerWorld.Refused.class, () -> new StarterExample(13, 13, 64, 79).write(site));

    assertEquals(before, TreeSnapshot.of(site));
  }
}
