package org.assemblyengine.studio.shell;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/// The shape of the sample site, read from its recorded design files, for a small preview.
///
/// Only `cells` with a box and a block are read. A design the reader does not understand yields
/// fewer cells, never an error, because the preview is a hint and the sample opens regardless.
record SamplePlan(List<Cell> cells) {
  /// A box of blocks. Coordinates are inclusive, as in the design file.
  record Cell(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, String block) {}

  private static final Pattern CELL =
      Pattern.compile(
          "cells\\s+\\w+\\s*\\{\\s*box\\s*=\\s*\\{\\s*min\\s*=\\s*\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\]"
              + "\\s*max\\s*=\\s*\\[\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*,\\s*(-?\\d+)\\s*\\]\\s*\\}"
              + "\\s*block\\s*=\\s*\"([^\"]+)\"");

  /// Reads every design file in a site folder except `site.ae`. Call off the event thread.
  static SamplePlan read(Path site) throws IOException {
    var cells = new ArrayList<Cell>();
    try (Stream<Path> files = Files.list(site)) {
      var designs =
          files
              .filter(file -> file.getFileName().toString().endsWith(".ae"))
              .filter(file -> !file.getFileName().toString().equals("site.ae"))
              .sorted()
              .toList();
      for (var design : designs)
        cells.addAll(parse(Files.readString(design, StandardCharsets.UTF_8)));
    }
    cells.sort(Comparator.comparingInt(Cell::maxY));
    return new SamplePlan(List.copyOf(cells));
  }

  static List<Cell> parse(String text) {
    var found = new ArrayList<Cell>();
    var matcher = CELL.matcher(text);
    while (matcher.find()) {
      found.add(
          new Cell(
              Integer.parseInt(matcher.group(1)),
              Integer.parseInt(matcher.group(2)),
              Integer.parseInt(matcher.group(3)),
              Integer.parseInt(matcher.group(4)),
              Integer.parseInt(matcher.group(5)),
              Integer.parseInt(matcher.group(6)),
              matcher.group(7)));
    }
    return found;
  }
}
