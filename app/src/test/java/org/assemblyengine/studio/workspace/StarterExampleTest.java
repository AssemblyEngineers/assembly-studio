package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.studio.cli.ServerInfo;
import org.assemblyengine.studio.settings.SiteState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StarterExampleTest {
  @TempDir Path site;

  @Test
  void oneChunkAtTheOriginContainsTheWholeExample() throws Exception {
    var region = new SiteState.Region("minecraft:overworld", 0, 0, 1, 1);
    StarterExample.create(site, region, new ServerInfo.Dimension(region.dimension(), -64, 384));
    assertTrue(Files.readString(site.resolve("plots/post.ae")).contains("[13, 70, 13]"));
    assertTrue(Files.readString(site.resolve("plots/east.ae")).contains("[15, 88, 15]"));
  }

  @Test
  void negativeChunksContainTheExampleAndExistingFilesArePreserved() throws Exception {
    var region = new SiteState.Region("minecraft:overworld", -1, -1, 1, 1);
    var dimension = new ServerInfo.Dimension(region.dimension(), -64, 384);
    var example = StarterExample.create(site, region, dimension);
    var opened = example.firstView(SiteState.empty());
    assertEquals(-1.5, opened.view().camera().x());
    assertEquals(-1.5, opened.view().camera().z());
    assertEquals(opened, new StarterExample(13, 13).firstView(opened));
    var post = site.resolve("plots/post.ae");
    var before = Files.readString(post);
    assertTrue(before.contains("[-3, 70, -3]"));
    assertTrue(Files.readString(site.resolve("plots/east.ae")).contains("[-1, 88, -1]"));
    assertThrows(IOException.class, () -> StarterExample.create(site, region, dimension));
    assertEquals(before, Files.readString(post));
  }

  @Test
  void aDimensionWithoutEnoughHeightCannotCreateTheExample() throws Exception {
    var region = new SiteState.Region("minecraft:overworld", 0, 0, 1, 1);
    var dimension = new ServerInfo.Dimension(region.dimension(), 0, 80);
    assertNotNull(StarterExample.problem(region, dimension));
    assertThrows(IOException.class, () -> StarterExample.create(site, region, dimension));
    assertTrue(Files.notExists(site.resolve("plots")));
  }
}
