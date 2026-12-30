package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.jspecify.annotations.Nullable;

/// Reads the two files of a record an entry at a time, so that a read holds the facts it keeps and
/// not the file. Every part of a file is checked against its schema and as canonical JSON, and the
/// fingerprint is of every byte.
final class RecordReader {
  // The schema's most of left cells.
  private static final int MAX_LEFT = 2_000_000;

  /// A file that is not what a record holds, which the reason says.
  static final class Malformed extends IOException {
    Malformed(String reason) {
      super(reason);
    }
  }

  /// What `receipt.json` says.
  ///
  /// @param members its members, with each long array replaced by the [ReceiptSchema.Listed] count
  ///   of its entries, which were checked as they were read
  /// @param rollbackOrder the order the Apply's units are undone in, or null when none is recorded
  record Header(
      Map<?, ?> members,
      RollbackLeft left,
      int @Nullable [] rollbackOrder,
      BitSet runningWater,
      String fingerprint,
      @Nullable String assembly) {
    /// The store also checks that this names an earlier completed Apply and reverses its cells.
    @Nullable String originalTransaction() {
      if (!"rollback".equals(members.get("kind"))) return null;
      return transactionId(members.get("plan_id") + ":" + members.get("rolls_back"));
    }
  }

  static String transactionId(String key) {
    return "tx-" + ArtifactSha256.hexDigest(key.getBytes(StandardCharsets.UTF_8));
  }

  /// What `request.json` says of its cells, without the cells.
  ///
  /// @param overThemselves the blocks that a cell writes over the same block
  record Request(
      String dimension,
      String key,
      Map<?, ?> masks,
      int units,
      long cells,
      long clears,
      Set<Object> overThemselves,
      String fingerprint) {}

  /// Takes each cell of a request as it is read.
  interface Cells {
    Cells NONE = cell -> {};

    void cell(Map<?, ?> cell);

    default void endUnit() {}
  }

  private RecordReader() {}

  static Header header(Path file, RecordLimits limits) throws IOException {
    return header(file, limits, null);
  }

  static Header header(Path file, RecordLimits limits, @Nullable WorldFormat format)
      throws IOException {
    var digest = sha256();
    try (var input = open(file, "receipt.json", limits.receiptBytes())) {
      var stream = stream(input, digest, "receipt.json", limits.receiptBytes(), limits);
      requireObject(stream, "Receipt must be an object");
      var header = new HeaderRead(stream);
      stream.object(header::member);
      stream.end();
      ReceiptSchema.validate(header.members, format);
      return new Header(
          header.members,
          header.left.isEmpty() ? RollbackLeft.NONE : new RollbackLeft(header.left),
          header.order,
          header.runningWater,
          hex(digest),
          format == null ? null : format.assembly());
    }
  }

  static Request request(Path file, RecordLimits limits, Cells cells) throws IOException {
    return request(file, limits, cells, null, new BitSet());
  }

  static Request request(
      Path file, RecordLimits limits, Cells cells, @Nullable String original, BitSet runningWater)
      throws IOException {
    var digest = sha256();
    try (var input = open(file, "request.json", limits.requestBytes())) {
      var stream = stream(input, digest, "request.json", limits.requestBytes(), limits);
      requireObject(stream, "Receipt request must be an object");
      var request = new RequestRead(stream, limits, cells, original, runningWater);
      stream.object(request::member);
      stream.end();
      ReceiptRequestSchema.validate(request.members);
      if (runningWater.length() > request.cells)
        throw new Malformed("Invalid running water ordinal");
      // The schema check above requires these members.
      return new Request(
          (String) Objects.requireNonNull(request.members.get("dimension")),
          (String) Objects.requireNonNull(request.members.get("key")),
          (Map<?, ?>) Objects.requireNonNull(request.members.get("masks")),
          request.units,
          request.cells,
          request.clears,
          request.overThemselves,
          hex(digest));
    }
  }

  /// The dimension of a request that is not read further. Canonical order puts it first.
  static String dimension(Path file, RecordLimits limits) throws IOException {
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var stream = stream(input, null, "request.json", Long.MAX_VALUE, limits);
      stream.expect("{\"dimension\":");
      return stream.value() instanceof String dimension ? dimension : "";
    }
  }

  /// The fingerprint of a file's bytes, which a record states of its request.
  static String fingerprint(Path file) throws IOException {
    var digest = sha256();
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      var buffer = new byte[1 << 16];
      for (int read; (read = input.read(buffer)) >= 0; ) {
        if (Thread.currentThread().isInterrupted())
          throw new InterruptedIOException("Reading the record was stopped");
        digest.update(buffer, 0, read);
      }
    }
    return hex(digest);
  }

  /// Whether a request given up as too large turns out not to be the file its record names. Damage,
  /// such as a lost quote, can run one entry to the end of a file, so a file within the size Studio
  /// reads is only too large when its bytes are the ones recorded.
  static boolean changed(
      ArtifactJson.LimitException past,
      Path file,
      @Nullable Object fingerprint,
      RecordLimits limits)
      throws IOException {
    // A limit is always raised with what to say about it.
    return Objects.requireNonNull(past.getMessage()).startsWith(RecordLimits.TOO_LARGE)
        && Files.size(file) <= limits.requestBytes()
        && !fingerprint(file).equals(fingerprint);
  }

  private static InputStream open(Path file, String name, long maximum) throws IOException {
    long size =
        Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).size();
    if (size > maximum)
      throw RecordLimits.tooLarge(
          "%s is %,d bytes, and Studio reads this file up to %,d.", name, size, maximum);
    return Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
  }

  private static PlanJsonStream stream(
      InputStream input,
      @Nullable MessageDigest digest,
      String name,
      long maximum,
      RecordLimits limits) {
    return new PlanJsonStream(
        input, digest, name, maximum, limits.entryBytes(), RecordLimits::tooLarge);
  }

  private static void requireObject(PlanJsonStream stream, String reason) throws IOException {
    if (stream.startsWith('{')) return;
    // Read it anyway, so that a file past a limit says which.
    stream.value();
    throw new Malformed(reason);
  }

  private static Object value(PlanJsonStream stream, String file) throws IOException {
    Object value = stream.value();
    if (value == null || ArtifactJson.hasNull(value))
      throw new Malformed("Null " + file + " value");
    return value;
  }

  private static final class HeaderRead {
    private final PlanJsonStream stream;
    final Map<String, Object> members = new LinkedHashMap<>();
    final List<RollbackLeft.Cell> left = new ArrayList<>();
    final BitSet runningWater = new BitSet();
    int @Nullable [] order;

    HeaderRead(PlanJsonStream stream) {
      this.stream = stream;
    }

    void member(String name) throws IOException {
      switch (name) {
        case "confirm_chunks", "release_chunks" ->
            members.put(name, listed(ReceiptSchema.chunks()));
        case "supports" -> members.put(name, listed(ReceiptSchema.supports()));
        case "rollback_order" -> members.put(name, order());
        case "running_water" -> members.put(name, listed(ReceiptSchema.runningWater(runningWater)));
        case "left" -> members.put(name, left());
        case "result" -> members.put(name, result());
        default -> members.put(name, value(stream, "receipt"));
      }
    }

    private ReceiptSchema.Listed listed(ReceiptSchema.Entries check) throws IOException {
      int count = stream.array(() -> check.entry(value(stream, "receipt")));
      check.end();
      return new ReceiptSchema.Listed(count);
    }

    private ReceiptSchema.Listed order() throws IOException {
      var check = ReceiptSchema.order();
      var kept = new int[][] {new int[1024]};
      var size = new int[1];
      stream.array(() -> {
        var value = value(stream, "receipt");
        check.entry(value);
        if (size[0] == kept[0].length) kept[0] = Arrays.copyOf(kept[0], 2 * size[0]);
        kept[0][size[0]++] = ((Long) value).intValue();
      });
      order = Arrays.copyOf(kept[0], size[0]);
      return new ReceiptSchema.Listed(size[0]);
    }

    private ReceiptSchema.Listed left() throws IOException {
      int count =
          stream.array(() -> {
            if (left.size() >= MAX_LEFT) throw new Malformed("Too many left cells");
            try {
              left.add(RollbackLeft.cell(value(stream, "receipt")));
            } catch (RollbackLeft.UnsupportedMember unknown) {
              throw new ReceiptSchema.Unsupported();
            }
          });
      if (count == 0) throw new Malformed("Expected a nonempty left array");
      return new ReceiptSchema.Listed(count);
    }

    /// The transaction's answer, whose skipped cells are one for each it did not write.
    private Map<String, Object> result() throws IOException {
      var result = new LinkedHashMap<String, Object>();
      stream.object(name -> {
        if (!name.equals("skipped")) {
          result.put(name, value(stream, "receipt"));
          return;
        }
        result.put(name, listed(ReceiptSchema.skipped()));
      });
      return result;
    }
  }

  private static final class RequestRead {
    private final PlanJsonStream stream;
    private final RecordLimits limits;
    private final Cells sink;
    private final @Nullable String original;
    private final BitSet runningWater;
    final Map<String, Object> members = new LinkedHashMap<>();
    final Set<Object> overThemselves = new HashSet<>();
    int units;
    long cells;
    long clears;

    RequestRead(
        PlanJsonStream stream,
        RecordLimits limits,
        Cells sink,
        @Nullable String original,
        BitSet runningWater) {
      this.stream = stream;
      this.limits = limits;
      this.sink = sink;
      this.original = original;
      this.runningWater = runningWater;
    }

    void member(String name) throws IOException {
      if (!name.equals("units")) {
        members.put(name, value(stream, "request"));
        return;
      }
      units = stream.array(this::unit);
      members.put(name, new ReceiptSchema.Listed(units));
    }

    private void unit() throws IOException {
      int count = stream.array(this::cell);
      if (count == 0 || count > ReceiptRequestSchema.MAX_UNIT_CELLS)
        throw new Malformed("Invalid receipt request");
      sink.endUnit();
    }

    private void cell() throws IOException {
      if (++cells > limits.cells())
        throw RecordLimits.tooLarge(
            "request.json has more than %,d cells, the most Studio reads.", limits.cells());
      if (!(value(stream, "request") instanceof Map<?, ?> cell))
        throw new Malformed("Invalid receipt request");
      ReceiptRequestSchema.cell(cell, original);
      // A checked cell has both contents, and each content names its block.
      var write = (Map<?, ?>) Objects.requireNonNull(cell.get("write"));
      var written = Objects.requireNonNull(write.get("block"));
      if ("minecraft:air".equals(written)) clears++;
      else if (runningWater.get((int) cells - 1))
        throw new Malformed("Running water must mark a write of minecraft:air");
      if (written.equals(((Map<?, ?>) Objects.requireNonNull(cell.get("expect"))).get("block")))
        overThemselves.add(written);
      sink.cell(cell);
    }
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException("SHA-256 is unavailable", impossible);
    }
  }

  private static String hex(MessageDigest digest) {
    return "sha256:" + HexFormat.of().formatHex(digest.digest());
  }

  /// Whether a failure to read a file says its content is wrong, and not that it could not be read.
  static boolean wrongContent(Exception failure) {
    return failure instanceof IllegalArgumentException
        || failure instanceof Malformed
        || failure instanceof PlanJsonStream.Mismatch
        || failure instanceof CharacterCodingException;
  }
}
