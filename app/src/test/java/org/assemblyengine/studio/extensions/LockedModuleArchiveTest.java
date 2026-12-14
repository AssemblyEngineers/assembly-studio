package org.assemblyengine.studio.extensions;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class LockedModuleArchiveTest {
  private static final String STUDIO_JAR = "META-INF/assembly/studio.jar";
  private static final String STUDIO_CLASS = "fixture/test/studio/Studio.class";

  private enum Corruption {
    CHECKSUM("Jar entry CRC does not match"),
    EXPANDED_SIZE("Invalid deflated jar entry length"),
    SIZE_BUDGET("Invalid or oversized jar entry");

    private final String detail;

    Corruption(String detail) {
      this.detail = detail;
    }

    void changeDirectory(ByteBuffer zip) {
      // The fixture ZIP has one entry and no archive comment.
      int central = zip.getInt(zip.limit() - 22 + 16);
      switch (this) {
        case CHECKSUM -> zip.putInt(central + 16, zip.getInt(central + 16) ^ 1);
        case EXPANDED_SIZE -> zip.putInt(central + 24, zip.getInt(central + 24) - 1);
        case SIZE_BUDGET -> zip.putInt(central + 24, 1 << 27);
      }
    }
  }

  @ParameterizedTest
  @EnumSource(Corruption.class)
  void refusesAnInconsistentNestedEntryBeforeWritingTheCache(
      Corruption corruption, @TempDir Path temporary) throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var component = ExtensionFixtures.component(site);
    byte[] nested = ExtensionFixtures.archive(ExtensionFixtures.entries(component.get(STUDIO_JAR)));
    corruption.changeDirectory(ByteBuffer.wrap(nested).order(ByteOrder.LITTLE_ENDIAN));
    component.put(STUDIO_JAR, nested);
    ExtensionFixtures.pin(site, component);

    Path cache = temporary.resolve("cache");
    var snapshot = LockedModules.read(site, cache);
    assertTrue(snapshot.modules().isEmpty());
    assertEquals(1, snapshot.notices().size());
    assertTrue(snapshot.notices().getFirst().details().endsWith(corruption.detail));
    assertFalse(Files.exists(cache));
  }

  @Test
  void readsStoredEntriesWithTheSameContentAsDeflatedEntries(@TempDir Path temporary)
      throws Exception {
    Path site = ExtensionFixtures.copy(temporary.resolve("site"));
    var component = ExtensionFixtures.component(site);
    byte[] classBytes = ExtensionFixtures.entries(component.get(STUDIO_JAR)).get(STUDIO_CLASS);
    component.put(STUDIO_JAR, storedClass(classBytes));
    ExtensionFixtures.pin(site, component);

    var snapshot = LockedModules.read(site, temporary.resolve("cache"));
    assertTrue(snapshot.notices().isEmpty(), snapshot.notices()::toString);
    assertEquals(1, snapshot.modules().size());
    assertArrayEquals(classBytes, snapshot.modules().getFirst().entries().get(STUDIO_CLASS));
  }

  private static byte[] storedClass(byte[] contents) throws Exception {
    var checksum = new CRC32();
    checksum.update(contents);
    var entry = new ZipEntry(STUDIO_CLASS);
    entry.setMethod(ZipEntry.STORED);
    entry.setSize(contents.length);
    entry.setCrc(checksum.getValue());
    var buffer = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(buffer)) {
      zip.putNextEntry(entry);
      zip.write(contents);
      zip.closeEntry();
    }
    return buffer.toByteArray();
  }
}
