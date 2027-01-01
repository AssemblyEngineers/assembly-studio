// Copied from engine/logging in assembly-engine by update_pin.py. Change the original.
package org.assemblyengine.logging;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// The log files of one program in one folder, named like `ae-2027-01-31.1.log`. A day starts a new
/// file, and so does a file that is full.
///
/// Several processes write here at once without a lock. Each opens the newest file for every batch,
/// adds the batch with a single write at the end, which the operating system keeps whole, and
/// closes the file again. No file is ever renamed, and the one being written is the newest, which
/// is never deleted. A process that stops in the middle of a write leaves at most one unfinished
/// line, and the next batch starts on a new line.
final class LogFiles implements LogOutput {
  /// What a program may keep.
  ///
  /// @param fileBytes how large one file may become
  /// @param totalBytes how much all its files may take together
  /// @param days for how many days a file stays after its own
  record Limits(long fileBytes, long totalBytes, int days) {
    static final Limits STANDARD = new Limits(4_000_000, 50_000_000, 14);

    /// What the finished files may take when a new one begins. The room of two files stays free:
    /// one for the new file, and one for processes that pass a limit at the same moment.
    long finishedBytes() {
      return totalBytes - 2 * fileBytes;
    }
  }

  /// What a file's name says about it.
  private record LogFile(Path path, LocalDate day, int number) {}

  private final Path folder;
  private final String prefix;
  private final Limits limits;
  private final Pattern name;

  /// Keeps the files that start with this prefix within these limits. It touches nothing yet.
  LogFiles(Path folder, String prefix, Limits limits) {
    this.folder = folder;
    this.prefix = prefix;
    this.limits = limits;
    name =
        Pattern.compile(Pattern.quote(prefix) + "-(\\d{4}-\\d{2}-\\d{2})\\.([1-9]\\d{0,5})\\.log");
  }

  @Override
  public void append(LocalDate day, byte[] lines) throws IOException {
    if (!Files.isDirectory(folder)) Files.createDirectories(folder);
    List<LogFile> files = files();
    LogFile newest =
        files.stream()
            .filter(file -> file.day().equals(day))
            .reduce((_, later) -> later)
            .orElse(file(day, 1));
    boolean begins = !Files.exists(newest.path());
    if (!begins && !hasRoom(newest.path(), lines.length)) {
      newest = file(day, newest.number() + 1);
      begins = true;
    }
    if (begins) makeRoom(files, day);
    write(newest.path(), lines);
  }

  /// The program's files, oldest first. Everything else in the folder is left alone.
  private List<LogFile> files() throws IOException {
    var files = new ArrayList<LogFile>();
    try (var entries = Files.newDirectoryStream(folder)) {
      for (Path entry : entries) {
        parse(entry).ifPresent(files::add);
      }
    } catch (DirectoryIteratorException failed) {
      // The loop cannot throw a checked exception, so a read error arrives wrapped.
      throw failed.getCause();
    }
    files.sort(Comparator.comparing(LogFile::day).thenComparingInt(LogFile::number));
    return files;
  }

  /// Reads a name, which has to be exactly one that this class gives, since the file may be
  /// deleted.
  private Optional<LogFile> parse(Path path) {
    Matcher parts = name.matcher(path.getFileName().toString());
    if (!parts.matches()) return Optional.empty();
    try {
      LocalDate day = LocalDate.parse(parts.group(1));
      return Optional.of(new LogFile(path, day, Integer.parseInt(parts.group(2))));
    } catch (DateTimeParseException _) {
      // No such day, so the name is not one of ours.
      return Optional.empty();
    }
  }

  private LogFile file(LocalDate day, int number) {
    return new LogFile(folder.resolve(prefix + "-" + day + "." + number + ".log"), day, number);
  }

  /// Whether a file can take more. One that another user made, or a folder under its name, counts
  /// as full, so the program goes on with the next number.
  private boolean hasRoom(Path path, int bytes) {
    return Files.isRegularFile(path)
        && Files.isReadable(path)
        && Files.isWritable(path)
        && size(path) + bytes <= limits.fileBytes();
  }

  /// Deletes files that are too old, and the oldest ones until the rest leaves room for a new file.
  private void makeRoom(List<LogFile> files, LocalDate day) {
    LocalDate oldest = day.minusDays(limits.days());
    long total = 0;
    for (LogFile file : files) total += size(file.path());

    for (LogFile file : files) {
      boolean old = file.day().isBefore(oldest);
      if (!old && total <= limits.finishedBytes()) continue;
      if (!Files.isRegularFile(file.path())) continue;
      long size = size(file.path());
      if (delete(file.path())) total -= size;
    }
  }

  /// A file's size, or nothing when there is none. [java.io.File#length()] does not fail when
  /// another process deletes the file at this moment, as [Files#size(Path)] would.
  private static long size(Path path) {
    return Files.isRegularFile(path) ? path.toFile().length() : 0;
  }

  /// Deletes a file and says whether it is gone. Another process may have been faster, and one that
  /// cannot be deleted must not keep the program from logging.
  private static boolean delete(Path path) {
    try {
      Files.deleteIfExists(path);
      return true;
    } catch (IOException _) {
      return !Files.exists(path);
    }
  }

  /// Adds the lines in one piece, and starts on a new line if a write before was cut off. A process
  /// that looks while another one writes can take that for a cut, which leaves an empty line.
  private static void write(Path path, byte[] lines) throws IOException {
    boolean unfinished = endsInsideALine(path);
    var bytes = new ByteArrayOutputStream(lines.length + 1);
    if (unfinished) bytes.write('\n');
    bytes.write(lines);
    var buffer = ByteBuffer.wrap(bytes.toByteArray());
    try (var file = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
      while (buffer.hasRemaining()) file.write(buffer);
    }
  }

  /// Whether the last write to a file did not get to its end, as on a full disk or in a kill.
  private static boolean endsInsideALine(Path path) throws IOException {
    // Makes the file if need be. To look first whether there is one would leave a moment in which
    // another process can delete it.
    try (var file =
        FileChannel.open(
            path, StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE)) {
      var last = ByteBuffer.allocate(1);
      return file.size() > 0 && file.read(last, file.size() - 1) == 1 && last.get(0) != '\n';
    }
  }
}
