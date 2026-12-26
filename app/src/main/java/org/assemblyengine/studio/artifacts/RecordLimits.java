package org.assemblyengine.studio.artifacts;

import java.util.Locale;

/// The most of the records of applied changes, and of what grows with them, that Studio reads. A
/// record holds every cell of its transaction, so these follow [PlanLimits]: a plan Studio accepts
/// leaves records Studio reads.
///
/// The Engine's contracts limit a transaction's cells and a unit's cells and nothing else here, so
/// the byte limits are Studio's own, set where a file is past anything the cells can account for.
///
/// @param cells cells of one record's request, the most of one transaction (`R-SYNC-36`). A check
///   of the receipts also holds no more cells than this of the Applies that wait for their
///   rollbacks.
/// @param requestBytes bytes of `request.json`: a plan of the most bytes, whose cells say more than
///   a request's do, and room for the block masks
/// @param receiptBytes bytes of `receipt.json`. Its rollback order, supports, skipped cells and
///   left cells each follow the cells, and 2,000,000 left cells take about 90 MiB.
/// @param entryBytes bytes of one entry that is parsed whole, such as a cell with its payload
/// @param indexFiles files and folders of the ownership index, which has one file for each chunk
/// @param indexChunkBytes bytes of one chunk file of the index, which is read whole
/// @param indexBytes bytes of the whole index. It is read a chunk at a time, and keeps the cells of
///   every earlier change, so this bounds the time of a read.
/// @param siteBytes bytes of the files a review or a check of its result hashes. The receipts grow
///   with every change, and hashing this much takes about ten seconds.
/// @param stages stages of one command that Studio keeps for recovery: 2,000,000 cells in stages of
///   100
/// @param heldBytes about the bytes of memory the cells a check holds for later rollbacks may keep,
///   since a count alone lets cells with long payloads take gigabytes
/// @param outputBytes bytes of a command's output. A rollback lists each cell it left, and Studio
///   stops a command that says more than this.
public record RecordLimits(
    int cells,
    long requestBytes,
    long receiptBytes,
    int entryBytes,
    int indexFiles,
    int indexChunkBytes,
    long indexBytes,
    long siteBytes,
    int stages,
    int outputBytes,
    long heldBytes) {
  public static final RecordLimits DEFAULT =
      new RecordLimits(
          PlanLimits.DEFAULT.cells(),
          PlanLimits.DEFAULT.planBytes() + (16 << 20),
          256L << 20,
          PlanLimits.DEFAULT.documentBytes(),
          100_000,
          64 << 20,
          4L << 30,
          16L << 30,
          20_000,
          128 << 20,
          PlanLimits.DEFAULT.listedBytes());

  /// Starts the reason of every record refused only for its size.
  static final String TOO_LARGE = "Record is too large for Studio. ";

  static ArtifactJson.LimitException tooLarge(String detail, Object... values) {
    return new ArtifactJson.LimitException(TOO_LARGE + String.format(Locale.ROOT, detail, values));
  }

  /// These limits with a smaller record, for tests of each one.
  RecordLimits records(int cells, long requestBytes, long receiptBytes, int entryBytes) {
    return new RecordLimits(
        cells,
        requestBytes,
        receiptBytes,
        entryBytes,
        indexFiles,
        indexChunkBytes,
        indexBytes,
        siteBytes,
        stages,
        outputBytes,
        heldBytes);
  }

  /// These limits with less held for later rollbacks, for tests of it.
  RecordLimits holding(long bytes) {
    return new RecordLimits(
        cells,
        requestBytes,
        receiptBytes,
        entryBytes,
        indexFiles,
        indexChunkBytes,
        indexBytes,
        siteBytes,
        stages,
        outputBytes,
        bytes);
  }
}
