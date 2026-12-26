package org.assemblyengine.studio.proposal;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.UnixOperatingSystemMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class StoreDiskTest {
  @TempDir Path site;

  // Someone can put a file where a saved folder was. Opening it must not reach the JDK's faulty
  // error path (JDK-8392711), which closes a descriptor twice and leaves another one open.
  @Test
  @EnabledOnOs({OS.MAC, OS.LINUX})
  void aFileWhereAFolderShouldBeLeavesNoDescriptorOpen() throws Exception {
    Files.writeString(site.resolve("data"), "not a folder");
    var disk = new StoreDisk(site);
    var system = (UnixOperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    long before = system.getOpenFileDescriptorCount();
    for (int i = 0; i < 200; i++)
      assertThrows(NotDirectoryException.class, () -> disk.directory(Path.of("data/stores")));
    long left = system.getOpenFileDescriptorCount() - before;
    // Without the check each call leaves one. The margin is for other threads.
    assertTrue(left < 100, "descriptors left open: " + left);
  }
}
