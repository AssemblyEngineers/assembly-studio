package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.assemblyengine.studio.artifacts.ReceiptStoreFiles.EntryFiles;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Failure;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.IndexReceipt;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Receipt;
import org.assemblyengine.studio.artifacts.ReceiptStoreInspection.Status;
import org.assemblyengine.studio.contracts.RollbackLeft;
import org.jspecify.annotations.Nullable;

/// A decoded receipt with its own request and transaction result bound to its identity. A null
/// request denotes an index-only receipt, whose dimension is on the receipt itself, or a request
/// past a limit, which `receipt` says.
///
/// The cells of a request are not kept: a store holds every change ever applied.
record ReceiptStoreEntry(
    Receipt receipt, @Nullable Request request, Optional<String> indexAfter, RollbackLeft left) {
  /// @param cells where the cells go as they are read, for a check against another receipt
  static ReceiptStoreEntry decode(String id, EntryFiles files, RecordLimits limits, Kept cells)
      throws IOException, Failure {
    return decode(id, files, limits, cells, null);
  }

  static ReceiptStoreEntry decode(
      String id, EntryFiles files, RecordLimits limits, Kept cells, @Nullable WorldFormat format)
      throws IOException, Failure {
    var header = header(files, limits, id, format);
    Map<?, ?> receipt = header.members();
    if (!id.equals(receipt.get("receipt_id"))) throw malformed("Receipt identity mismatch");
    var file = requestFile(id, receipt, files.request());
    var kept = file == null || !needsCells(receipt) ? null : new RecordedCells();
    Request request = null;
    String tooLarge = null;
    if (file != null) {
      try {
        request = Request.read(header, file, limits, kept);
      } catch (ArtifactJson.LimitException past) {
        // A limit is always raised with what to say about it.
        String reason = Objects.requireNonNull(past.getMessage());
        if (!reason.startsWith(RecordLimits.TOO_LARGE)) throw past;
        tooLarge = reason;
        kept = null;
      } catch (IOException failure) {
        throw unreadable(id, "request.json", failure);
      }
    }
    String dimension = (String) receipt.get("dimension");
    if (request != null) dimension = request.dimension();
    else if (tooLarge != null) {
      try {
        // Only a request file can be too large.
        dimension = RecordReader.dimension(Objects.requireNonNull(file), limits);
      } catch (IOException failure) {
        throw unreadable(id, "request.json", failure);
      }
    }
    Optional<String> indexAfter =
        receipt.get("index") instanceof Map<?, ?> index
            ? Optional.of(ReceiptSchema.required(index, "after"))
            : Optional.empty();
    cells.cells = kept;
    return new ReceiptStoreEntry(
        // A receipt with no request file has to state its dimension.
        summary(id, header, Objects.requireNonNull(dimension), files.reviewPresent(), tooLarge),
        request,
        indexAfter,
        header.left());
  }

  /// The cells a decoded entry kept, or null.
  static final class Kept {
    @Nullable RecordedCells cells;
  }

  /// A rollback is checked at once, and an Apply that says it was rolled back is checked by the
  /// rollback that comes after it. Any other Apply is read again if a rollback names it.
  private static boolean needsCells(Map<?, ?> receipt) {
    return "rollback".equals(receipt.get("kind")) || "rolled_back".equals(receipt.get("state"));
  }

  private static RecordReader.Header header(
      EntryFiles files, RecordLimits limits, String id, @Nullable WorldFormat format)
      throws IOException, Failure {
    try {
      return RecordReader.header(files.receipt(), limits, format);
    } catch (ArtifactJson.LimitException past) {
      throw new Failure(Status.REFUSED, id + ": " + past.getMessage());
    } catch (RecordReader.Malformed wrong) {
      throw malformed(Objects.requireNonNull(wrong.getMessage()));
    } catch (IOException failure) {
      throw unreadable(id, "receipt.json", failure);
    }
  }

  /// A file of a record that could not be read, named with the record. What the file says, a limit
  /// and a stopped read are thrown on as they are.
  private static Failure unreadable(String id, String file, IOException failure)
      throws IOException {
    if (failure instanceof InterruptedIOException
        || failure instanceof ArtifactJson.LimitException
        || RecordReader.wrongContent(failure)) throw failure;
    return new Failure(Status.UNREADABLE, id + ": Studio can’t read its " + file);
  }

  private static @Nullable Path requestFile(String id, Map<?, ?> receipt, @Nullable Path file)
      throws Failure {
    if (file == null) {
      if (receipt.containsKey("request"))
        throw new Failure(Status.PARTIAL, "Receipt " + id + " has no request file");
      return null;
    }
    if (!receipt.containsKey("request")) throw malformed("Unexpected receipt request");
    return file;
  }

  private static Receipt summary(
      String id,
      RecordReader.Header header,
      String dimension,
      boolean hasReview,
      @Nullable String tooLarge) {
    var receipt = header.members();
    return new Receipt(
        id,
        ReceiptSchema.required(receipt, "kind"),
        ReceiptSchema.required(receipt, "state"),
        ReceiptSchema.required(receipt, "plan_id"),
        ReceiptSchema.required(receipt, "server"),
        dimension,
        receipt.get("stage") instanceof Long stage ? OptionalLong.of(stage) : OptionalLong.empty(),
        hasReview,
        receipt.containsKey("request"),
        receipt.containsKey("index"),
        (String) receipt.get("rolls_back"),
        tooLarge,
        header.assembly(),
        (String) receipt.get("ae_version"));
  }

  IndexReceipt indexReceipt() {
    return new IndexReceipt(receipt.id(), receipt.kind(), receipt.state(), indexAfter);
  }

  private static Failure malformed(String reason) {
    return new Failure(Status.MALFORMED, reason);
  }

  /// Each unit is a nonempty list of cells. An Apply without a recorded order uses reverse order.
  ///
  /// @param rollbackOrder the recorded order of the units, or null for reverse order
  record Request(
      Path file,
      RecordLimits limits,
      String fingerprint,
      String dimension,
      Map<?, ?> masks,
      int units,
      long cellCount,
      Set<Object> overThemselves,
      @Nullable String originalTransaction,
      BitSet runningWater,
      int @Nullable [] rollbackOrder) {
    private static Request read(
        RecordReader.Header header, Path file, RecordLimits limits, @Nullable RecordedCells kept)
        throws IOException, Failure {
      Map<?, ?> receipt = header.members();
      String original = header.originalTransaction();
      var json =
          readRequest(
              file,
              limits,
              kept,
              ReceiptSchema.required(receipt, "request"),
              original,
              header.runningWater());
      String key = receipt.get("plan_id") + ":" + receipt.get("receipt_id");
      if (!key.equals(json.key())) throw malformed("Request identity mismatch");
      if (!ReceiptSchema.rollbackOrderMatchesUnits(header.rollbackOrder(), json.units()))
        throw malformed("Invalid rollback order");
      if (receipt.get("result") instanceof Map<?, ?> answer)
        checkResult(answer, key, json.cells(), json.fingerprint());
      return new Request(
          file,
          limits,
          json.fingerprint(),
          json.dimension(),
          json.masks(),
          json.units(),
          json.cells(),
          json.overThemselves(),
          original,
          header.runningWater(),
          header.rollbackOrder());
    }

    /// A file that is not the one its receipt names says so, whatever else is wrong with it.
    private static RecordReader.Request readRequest(
        Path file,
        RecordLimits limits,
        RecordReader.@Nullable Cells cells,
        String fingerprint,
        @Nullable String original,
        BitSet runningWater)
        throws IOException, Failure {
      try {
        var request =
            RecordReader.request(
                file,
                limits,
                cells == null ? RecordReader.Cells.NONE : cells,
                original,
                runningWater);
        if (!request.fingerprint().equals(fingerprint))
          throw malformed("Request fingerprint mismatch");
        return request;
      } catch (ArtifactJson.LimitException past) {
        if (RecordReader.changed(past, file, fingerprint, limits))
          throw malformed("Request fingerprint mismatch");
        throw past;
      } catch (IOException | IllegalArgumentException failure) {
        if (!RecordReader.wrongContent(failure)) throw failure;
        if (!RecordReader.fingerprint(file).equals(fingerprint))
          throw malformed("Request fingerprint mismatch");
        if (failure instanceof RecordReader.Malformed wrong)
          throw malformed(Objects.requireNonNull(wrong.getMessage()));
        if (failure instanceof PlanJsonStream.Mismatch)
          throw new IllegalArgumentException("JSON is not canonical");
        throw failure;
      }
    }

    private static void checkResult(
        Map<?, ?> result, String key, long cellCount, String fingerprint) throws Failure {
      if (!key.equals(result.get("key"))
          || !RecordReader.transactionId(key).equals(result.get("id"))
          || !Long.valueOf(cellCount).equals(result.get("cells"))
          || (result.containsKey("request") && !fingerprint.equals(result.get("request"))))
        throw malformed("Receipt result mismatch");
    }

    /// Reads the file again, refusing one that is no longer what was checked.
    void cells(RecordReader.Cells cells) throws IOException, Failure {
      try {
        readRequest(file, limits, cells, fingerprint, originalTransaction, runningWater);
      } catch (IOException failure) {
        // The file is in its record's folder.
        Path record = Objects.requireNonNull(file.getParent());
        throw unreadable(record.getFileName().toString(), "request.json", failure);
      }
    }

    RecordedCells recordedCells() throws IOException, Failure {
      var cells = new RecordedCells();
      cells(cells);
      return cells;
    }

    boolean changesElement(Set<List<?>> positions) throws IOException, Failure {
      if (positions.isEmpty()) return false;
      boolean[] changes = {false};
      cells(cell -> {
        if (!changes[0]
            && positions.contains(cell.get("at"))
            && !Objects.requireNonNull(cell.get("expect")).equals(cell.get("write")))
          changes[0] = true;
      });
      return changes[0];
    }

    /// Whether this request, with the cells `mine`, puts back what `original` wrote except the
    /// units left.
    boolean reverses(RecordedCells mine, Request original, RecordedCells theirs, BitSet unitsLeft) {
      if (!reversesMasks(original) || mine.units() != theirs.units() - unitsLeft.cardinality())
        return false;
      int next = 0;
      for (int i = 0; i < theirs.units(); i++) {
        int index = original.rollbackUnitIndex(i);
        if (unitsLeft.get(index)) continue;
        if (!theirs.reversedBy(index, mine, next++, original.runningWater())) return false;
      }
      return true;
    }

    private int rollbackUnitIndex(int position) {
      return rollbackOrder == null ? units - 1 - position : rollbackOrder[position];
    }

    private boolean reversesMasks(Request original) {
      var theirs = original.masks();
      if (!theirs.keySet().equals(masks().keySet())) return false;
      var appliedOver = original.overThemselves();
      var sentOver = overThemselves();
      for (Object block : theirs.keySet()) {
        boolean over = appliedOver.contains(block);
        // Both have the same blocks, and a checked request has a mask for each.
        if (!reversesMask(
            (Map<?, ?>) Objects.requireNonNull(theirs.get(block)),
            (Map<?, ?>) Objects.requireNonNull(masks().get(block)),
            over,
            over && !sentOver.contains(block))) return false;
      }
      return true;
    }

    /// A rollback's mask may add the post and corner properties of the site's block pack data to
    /// the apply's. A receipt keeps no pack data, so this holds only how many there may be, and
    /// where, to the Engine's rule.
    ///
    /// @param over whether the apply writes this block over itself
    /// @param reopened whether it does and the rollback does not
    private static boolean reversesMask(
        Map<?, ?> apply, Map<?, ?> rollback, boolean over, boolean reopened) {
      // The schema requires fields, transition and properties of every mask.
      if (!Objects.requireNonNull(apply.get("fields")).equals(rollback.get("fields"))
          || !Objects.requireNonNull(apply.get("transition")).equals(rollback.get("transition")))
        return false;
      List<?> owned = (List<?>) Objects.requireNonNull(apply.get("properties"));
      List<?> sent = (List<?>) Objects.requireNonNull(rollback.get("properties"));
      List<?> predicted = predicted(apply);
      List<?> sentPredicted = predicted(rollback);
      // A server that takes no predicted properties has them back among the owned ones, unless a
      // write of the block over itself already gives them.
      if (sentPredicted.isEmpty()) {
        var first = new ArrayList<Object>(owned);
        if (!over) first.addAll(predicted);
        return appended(sent, first, reopened ? 2 : 1);
      }
      return appended(sentPredicted, predicted, 2)
          && sent.equals(owned.stream().filter(name -> !sentPredicted.contains(name)).toList());
    }

    private static List<?> predicted(Map<?, ?> mask) {
      return mask.get("predicted") instanceof List<?> names ? names : List.of();
    }

    /// Whether `sent` is `first` with at most `most` names after it.
    private static boolean appended(List<?> sent, List<?> first, int most) {
      int added = sent.size() - first.size();
      return added >= 0 && added <= most && sent.subList(0, first.size()).equals(first);
    }
  }

  /// Every recorded left cell belongs to the Apply and every affected unit is left whole.
  static BitSet unitsLeft(RollbackLeft left, RecordedCells apply) throws Failure {
    if (left.isEmpty()) return new BitSet();
    var matched = new HashMap<PlanCellPosition, Boolean>();
    for (var cell : left.cells())
      matched.put(new PlanCellPosition(cell.x(), cell.y(), cell.z()), false);
    return apply.unitsLeft(matched);
  }
}
