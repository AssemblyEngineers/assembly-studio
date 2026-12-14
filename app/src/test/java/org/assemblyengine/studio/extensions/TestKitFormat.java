package org.assemblyengine.studio.extensions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.assemblyengine.studio.api.Contributions;

/// The test extension's own kit file format. A `fill <id> <color token> <label>` line names a
/// paint, and `section <name> <width> <height> <bay>` is followed by one line per row, top row
/// first, of fill ids or `.` for an empty cell. Every other line is kept as it is when the kit is
/// written.
public final class TestKitFormat implements Contributions.KitFormat {
  @Override
  public String extension() {
    return "testkit";
  }

  @Override
  public Contributions.Kit read(String text) {
    var lines = text.lines().toList();
    var fills = new ArrayList<Contributions.Fill>();
    var sections = new ArrayList<Contributions.Section>();
    for (int i = 0; i < lines.size(); i++) {
      var words = lines.get(i).strip().split("\\s+", 4);
      if (words[0].equals("fill") && words.length == 4) {
        fills.add(new Contributions.Fill(words[1], words[3], words[2]));
      } else if (words[0].equals("section")) {
        var header = lines.get(i).strip().split("\\s+");
        if (header.length != 5)
          throw new IllegalArgumentException("Line " + (i + 1) + " is no section.");
        int width = Integer.parseInt(header[2]);
        int height = Integer.parseInt(header[3]);
        var cells = new ArrayList<String>();
        for (int row = 0; row < height; row++) {
          if (i + 1 + row >= lines.size())
            throw new IllegalArgumentException("The section " + header[1] + " is missing rows.");
          var cellWords = lines.get(i + 1 + row).strip().split("\\s+");
          if (cellWords.length != width)
            throw new IllegalArgumentException(
                "Row " + (row + 1) + " of " + header[1] + " needs " + width + " cells.");
          for (var cell : cellWords) cells.add(cell.equals(".") ? "" : cell);
        }
        sections.add(
            new Contributions.Section(
                header[1], width, height, Integer.parseInt(header[4]), cells));
        i += height;
      }
    }
    return new Contributions.Kit(fills, sections);
  }

  @Override
  public String write(String original, Contributions.Kit kit) {
    var lines = new ArrayList<>(original.lines().toList());
    for (var section : kit.sections()) {
      for (int i = 0; i < lines.size(); i++) {
        var header = lines.get(i).strip().split("\\s+");
        if (header.length == 5 && header[0].equals("section") && header[1].equals(section.name())) {
          for (int row = 0; row < section.height(); row++) {
            var words = new String[section.width()];
            for (int column = 0; column < section.width(); column++) {
              var cell = section.cell(column, row);
              words[column] = cell.isEmpty() ? "." : cell;
            }
            lines.set(i + 1 + row, String.join(" ", Arrays.asList(words)));
          }
          break;
        }
      }
    }
    return String.join("\n", lines) + (original.endsWith("\n") ? "\n" : "");
  }

  static List<String> rows(Contributions.Section section) {
    var rows = new ArrayList<String>();
    for (int row = 0; row < section.height(); row++) {
      var words = new ArrayList<String>();
      for (int column = 0; column < section.width(); column++) {
        var cell = section.cell(column, row);
        words.add(cell.isEmpty() ? "." : cell);
      }
      rows.add(String.join(" ", words));
    }
    return rows;
  }
}
