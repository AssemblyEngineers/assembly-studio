package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SavedRenderCameraTest {
  private static final String PLAN = "p-5160af9d302b9546";
  @TempDir Path site;

  @Test
  void movedCameraImagesAreNotOfferedForNotes() throws Exception {
    Path dir = Files.createDirectories(site.resolve(".ae/plans").resolve(PLAN).resolve("renders"));
    try (var input = getClass().getResourceAsStream("/contracts/render/camera-view.json")) {
      Files.copy(input, dir.resolve("renders.json"));
    }
    Files.write(dir.resolve("iso.after.png"), new byte[] {1});
    Files.write(dir.resolve("iso.after.camera.png"), new byte[] {2});
    var listed = SavedRender.listed(site, PLAN);
    assertEquals(List.of("iso.after.png"), listed.stream().map(r -> r.entry().filename()).toList());
  }
}
