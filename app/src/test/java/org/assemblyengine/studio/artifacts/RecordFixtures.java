package org.assemblyengine.studio.artifacts;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.RandomAccessFile;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/// Records as the Engine writes them, of any number of cells: canonical JSON, a unit for each cell,
/// stone written over air in rows of 256.
public final class RecordFixtures {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String STONE = "{\"block\":\"minecraft:stone\",\"properties\":{}}";

  private RecordFixtures() {}

  public static String id(int sequence) {
    return String.format("r-%012d", sequence);
  }

  /// Makes `file` this many bytes long without writing them.
  public static void sparse(Path file, long bytes) throws IOException {
    try (var access = new RandomAccessFile(file.toFile(), "rw")) {
      access.setLength(bytes);
    }
  }

  /// Writes a done apply of `cells` cells as record `sequence`, and returns its directory.
  public static Path apply(Path site, int sequence, int cells) throws IOException {
    return write(site, sequence, cells, null);
  }

  /// Writes record `sequence` as the done rollback of an apply of `cells` cells, and marks that
  /// apply rolled back.
  public static Path rollback(Path site, int sequence, int apply, int cells) throws IOException {
    Path receipt = site.resolve("receipts").resolve(id(apply)).resolve("receipt.json");
    String text = Files.readString(receipt);
    Files.writeString(receipt, text.replace("\"state\":\"done\"}", "\"state\":\"rolled_back\"}"));
    return write(site, sequence, cells, id(apply));
  }

  private static Path write(Path site, int sequence, int cells, String rollsBack)
      throws IOException {
    String id = id(sequence);
    String key = PLAN + ":" + id;
    Path directory = Files.createDirectories(site.resolve("receipts").resolve(id));
    String fingerprint = request(directory.resolve("request.json"), key, cells, rollsBack != null);
    try (var out = writer(directory.resolve("receipt.json"))) {
      out.write("{\"kind\":\"" + (rollsBack == null ? "apply" : "rollback"));
      out.write("\",\"plan_id\":\"" + PLAN + "\",\"receipt_id\":\"" + id);
      out.write("\",\"request\":\"" + fingerprint);
      out.write("\",\"result\":{\"cells\":" + cells + ",\"finished_tick\":100");
      out.write(",\"id\":\"tx-" + hex(sha256().digest(key.getBytes(StandardCharsets.UTF_8))));
      out.write("\",\"key\":\"" + key + "\",\"request\":\"" + fingerprint);
      out.write("\",\"state\":\"done\",\"written\":" + cells + "}");
      if (rollsBack == null) {
        out.write(",\"rollback_order\":[");
        for (int unit = cells - 1; unit >= 0; unit--) {
          out.write(Integer.toString(unit));
          if (unit > 0) out.write(',');
        }
        out.write(']');
      } else out.write(",\"rolls_back\":\"" + rollsBack + "\"");
      out.write(",\"server\":\"sandbox\",\"state\":\"done\"}");
    }
    return directory;
  }

  private static String request(Path file, String key, int cells, boolean reversed)
      throws IOException {
    var digest = sha256();
    try (var out =
        new OutputStreamWriter(
            new DigestOutputStream(
                new BufferedOutputStream(Files.newOutputStream(file), 1 << 16), digest),
            StandardCharsets.UTF_8)) {
      out.write("{\"dimension\":\"minecraft:overworld\",\"key\":\"" + key);
      out.write("\",\"masks\":{},\"not_after_tick\":1000,\"units\":[");
      for (int i = 0; i < cells; i++) {
        int cell = reversed ? cells - 1 - i : i;
        if (i > 0) out.write(',');
        out.write("[{\"at\":[" + cell % 256 + "," + cell / 65536 + "," + cell / 256 % 256);
        out.write("],\"expect\":" + (reversed ? STONE : AIR));
        out.write(",\"write\":" + (reversed ? AIR : STONE) + "}]");
      }
      out.write("]}");
    }
    return "sha256:" + hex(digest.digest());
  }

  private static Writer writer(Path file) throws IOException {
    return Files.newBufferedWriter(file);
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  private static String hex(byte[] bytes) {
    return HexFormat.of().formatHex(bytes);
  }
}
