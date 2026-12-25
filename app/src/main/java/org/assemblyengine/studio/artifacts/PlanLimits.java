package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;

/// The most of a saved plan that Studio reads. The limits are of the whole plan and not of each
/// file, since one chunk of a large design holds many megabytes of cells.
///
/// The Engine's contracts give no limit for a whole plan: a staged plan can have any number of
/// stages. They do limit what one request applies, in cells and in bytes, so the defaults count the
/// most cells of a plan that can be applied without stages. Cells that say much reach the limit in
/// bytes far sooner, so a plan within these limits can still need stages.
///
/// @param listedCells cells kept one by one, for the Top and Side views and the plan comparison.
///   Every cell is counted, however many there are.
/// @param listedBytes about the bytes of memory those cells may keep, since a count alone lets
///   cells with long payloads or many properties take gigabytes. 92,416 cells with payloads of
///   1,000 characters keep 105 MB, which Studio shows with a heap of 1 GB; payloads of 8,000
///   characters keep 725 MB, which it does not.
/// @param cells cells in all the cell files, and separately in `floating.json`. 2,000,000 is the
///   most cells of one transaction request (`R-SYNC-36` in the Engine's
///   `sync-protocol.openapi.yaml`) and of one stage (`max_cells` in `plan-stages.schema.json`).
/// @param planBytes bytes of all the plan's files. A review checks no site with more than 1 GiB,
///   and a plan of 2,000,000 cells without payloads takes less than half of that.
/// @param documentBytes bytes of a file that is parsed whole: the manifest, the block list and the
///   other files that don't grow with the cells
/// @param files files and folders in the plan folder. There is one cell file for each chunk, and a
///   review stops at 50,000 files in the whole site.
/// @param requestBytes bytes of a request body the server takes (`R-SYNC-35`)
record PlanLimits(
    int listedCells,
    long listedBytes,
    int cells,
    long planBytes,
    int documentBytes,
    int files,
    long requestBytes) {
  static final PlanLimits DEFAULT =
      new PlanLimits(100_000, 128L << 20, 2_000_000, 1L << 30, 16 << 20, 32_768, 64L << 20);

  /// Starts the reason of every plan refused only for its size.
  static final String TOO_LARGE = "Plan is too large for Studio. ";

  static ArtifactJson.LimitException tooLarge(String detail, Object... values) {
    return new ArtifactJson.LimitException(TOO_LARGE + String.format(Locale.ROOT, detail, values));
  }

  /// The bytes of a file that is parsed whole, refused past [#documentBytes].
  byte[] document(Path file, String name) throws IOException {
    try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
      byte[] bytes = input.readNBytes(documentBytes + 1);
      if (bytes.length > documentBytes)
        throw tooLarge(
            "%s is %,d bytes, and Studio reads this file up to %,d.",
            name, Files.size(file), documentBytes);
      return bytes;
    }
  }
}
