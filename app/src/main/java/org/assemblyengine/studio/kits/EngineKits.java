package org.assemblyengine.studio.kits;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.UnreadReply;

/// Reads and paints a kit through `ae serve`. Every request is given the text of the kit and no
/// file, so they work on unsaved text and Studio needs no reader of the format. A reply from a
/// connection that has since been replaced is never used.
///
/// Every method is called on the event thread and its future completes there.
public final class EngineKits implements KitPainting {
  private static final String READ = "ae/workspace/kit";
  private static final String PAINT = "ae/workspace/paint";
  private static final String SECTION = "ae/workspace/section";

  /// What a text reads as: exactly one of a kit's grids and its findings.
  public sealed interface Reading {}

  /// A text with no finding. The palette holds the roles, then the braces, in file order.
  public record Grids(Contributions.Kit kit, KitDetails details) implements Reading {}

  public record Findings(List<Finding> findings) implements Reading {}

  /// A kit the engine reads with a number past what Studio can hold.
  public record TooLarge(String reason) implements Reading {}

  /// @param line the 1-based line where the finding starts
  /// @param column the 1-based column where it starts, in UTF-16 units
  public record Finding(String code, String message, int line, int column) {}

  /// A block with its properties.
  record Block(String id, Map<String, String> properties) {
    /// The block a kit file writes as `text`, such as `minecraft:lantern[hanging=false]`.
    static Block written(String text) {
      int open = text.indexOf('[');
      if (open < 0) return new Block(text, Map.of());
      var properties = new LinkedHashMap<String, String>();
      for (var property : text.substring(open + 1, text.length() - 1).split(",")) {
        int equals = property.indexOf('=');
        properties.put(property.substring(0, equals), property.substring(equals + 1));
      }
      return new Block(text.substring(0, open), properties);
    }
  }

  private final LanguageServer engine;

  public EngineKits(LanguageServer engine) {
    this.engine = Objects.requireNonNull(engine);
  }

  /// Why a kit cannot be asked about in `state`, or null when it can.
  public static String unready(LanguageServer.State state) {
    return switch (state) {
      case READY, PAUSED -> null;
      case RELOADING -> "The engine is starting.";
      case STOPPED -> "The engine stopped.";
      case UNAVAILABLE -> "The engine isn’t running.";
    };
  }

  /// Fails when the engine gives no answer on the connection that was asked.
  public CompletableFuture<Reading> read(String text) {
    return read(text, engine.connectionGeneration());
  }

  private CompletableFuture<Reading> read(String text, long generation) {
    return ask(READ, Map.of("text", text), generation, EngineKits::reading);
  }

  /// How the blocks of a section connect.
  ///
  /// @param snapshot the engine's checked compile whose block list connected them, or null when it
  ///   had none, and then each block is as the kit writes it
  /// @param blocks the block of each cell, row by row from the top left, and null for a cell that
  ///   sets none. One grid answers for every station of the bay.
  record Shown(String snapshot, List<Block> blocks) {}

  /// A cell of a section, counted from 0 at the top left.
  public record Cell(String section, int column, int row) {}

  /// Where `cell` stands in `text`, which reads as `grids`, as an offset in UTF-16 units. Studio
  /// reads no kit, so it asks the engine to paint the cell otherwise: the edit that would replace
  /// its row says where the row is, and a row holds one character for each cell. The future is
  /// empty when the kit has no paint to try on an empty cell.
  public CompletableFuture<Optional<Integer>> offsetOf(String text, Grids grids, Cell cell) {
    var sections =
        grids.kit().sections().stream().filter(each -> each.name().equals(cell.section())).toList();
    int column = cell.column();
    return rows(text, grids, sections, (section, at) -> at == cell.row() * section.width() + column)
        .thenApply(rows -> rows.stream().findFirst().map(row -> row.start() + column));
  }

  /// The cell of `text` that stands on the line of `offset`, nearest to it, or empty when that line
  /// is no row of a section. It is found as [#offsetOf] finds a cell, with every row tried at once:
  /// the edits are one for each row, in the order of the file.
  public CompletableFuture<Optional<Cell>> cellAt(String text, Grids grids, int offset) {
    var sections = grids.kit().sections();
    return rows(text, grids, sections, (section, at) -> true)
        .thenApply(rows -> {
          if (rows.size() != sections.stream().mapToInt(Contributions.Section::height).sum())
            return Optional.empty();
          var lines = lines(text);
          int line = lineOf(lines, offset);
          int next = 0;
          for (var section : sections)
            for (int row = 0; row < section.height(); row++) {
              int start = rows.get(next++).start();
              if (lineOf(lines, start) == line)
                return Optional.of(
                    new Cell(
                        section.name(), Math.clamp(offset - start, 0, section.width() - 1), row));
            }
          return Optional.empty();
        });
  }

  /// The edits of the rows that painting the cells `changes` picks in `sections` would replace.
  private CompletableFuture<List<KitPainting.Edit>> rows(
      String text,
      Grids grids,
      List<Contributions.Section> sections,
      BiPredicate<Contributions.Section, Integer> changes) {
    var fills = grids.kit().fills();
    // Emptying a cell needs no letter. An empty one takes a paint, best one that has its letter.
    var paint =
        fills.stream()
            .map(Contributions.Fill::id)
            .filter(id -> grids.details().letter(id).isPresent())
            .findFirst()
            .or(() -> fills.stream().map(Contributions.Fill::id).findFirst())
            .orElse("");
    var tried = new ArrayList<Contributions.Section>();
    for (var section : sections) {
      var cells = new ArrayList<>(section.cells());
      for (int at = 0; at < cells.size(); at++)
        if (changes.test(section, at)) cells.set(at, cells.get(at).isEmpty() ? paint : "");
      tried.add(
          new Contributions.Section(
              section.name(), section.width(), section.height(), section.bay(), cells));
    }
    var params = Map.of("text", text, "sections", sections(new Contributions.Kit(fills, tried)));
    return ask(
        PAINT,
        params,
        engine.connectionGeneration(),
        // A letter the paint needs is inserted into the legend, which replaces nothing.
        reply -> edits(text, reply).stream().filter(edit -> edit.start() < edit.end()).toList());
  }

  private static int lineOf(List<Line> lines, int offset) {
    int line = 0;
    while (line + 1 < lines.size() && lines.get(line + 1).start() <= offset) line++;
    return line;
  }

  /// How the blocks of the section `name` connect. Fails as [#read] does, and with the engine's
  /// refusal when it refuses or does not know the request.
  CompletableFuture<Shown> section(String text, String name) {
    return ask(
        SECTION,
        Map.of("text", text, "section", name),
        engine.connectionGeneration(),
        EngineKits::connected);
  }

  private static Shown connected(Object reply) {
    var result = Json.object(reply);
    var blocks = new ArrayList<Block>();
    for (var row : Json.array(result.get("rows")))
      for (var cell : Json.array(row))
        blocks.add(cell == null ? null : connectedBlock(Json.object(cell)));
    return new Shown((String) result.get("snapshot"), Collections.unmodifiableList(blocks));
  }

  private static Block connectedBlock(Map<String, Object> block) {
    var properties = new LinkedHashMap<String, String>();
    Json.object(block.get("properties"))
        .forEach((name, value) -> properties.put(name, String.valueOf(value)));
    return new Block(Objects.requireNonNull((String) block.get("block")), properties);
  }

  @Override
  public CompletableFuture<Painted> paint(String original, Grids painted) {
    var unready = unready(engine.state());
    if (unready != null) return CompletableFuture.completedFuture(Painted.refused(unready));
    long generation = engine.connectionGeneration();
    var params = Map.of("text", original, "sections", sections(painted.kit()));
    return ask(PAINT, params, generation, reply -> edits(original, reply))
        .thenCompose(edits -> {
          var text = edited(original, edits);
          return read(text, generation)
              .thenApply(UnreadReply.reading(PAINT, back -> checked(back, painted, text, edits)));
        })
        .exceptionally(failure -> Painted.refused(reason(failure)));
  }

  private static Painted checked(
      Reading back, Grids painted, String text, List<KitPainting.Edit> edits) {
    return back instanceof Grids grids
            && grids.kit().equals(painted.kit())
            && grids.details().follows(painted.details(), painted.kit())
        ? Painted.of(text, edits, grids.details())
        : Painted.refused("The engine reads the painted kit differently from your painting.");
  }

  private <T> CompletableFuture<T> ask(
      String method, Map<String, Object> params, long generation, Function<Object, T> parse) {
    var answered = new CompletableFuture<T>();
    // The reply arrives on the reader thread, which parses it before the event thread takes it.
    engine
        .request(method, params, generation)
        .thenApply(UnreadReply.reading(method, parse))
        .whenComplete((value, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (engine.connectionGeneration() != generation)
                answered.completeExceptionally(new LanguageServer.EngineRestartedException());
              else if (failure != null) answered.completeExceptionally(failure);
              else answered.complete(value);
            }));
    return answered;
  }

  /// What a request failed with, out of what its future wraps that in.
  static Throwable cause(Throwable failure) {
    var cause = failure;
    while (cause instanceof CompletionException && cause.getCause() != null)
      cause = cause.getCause();
    return cause;
  }

  /// A sentence for why a request failed.
  public static String reason(Throwable failure) {
    var cause = cause(failure);
    if (cause instanceof ServeRefusal refusal) {
      if ("No letter left".equals(refusal.getMessage())) {
        var paint = refusal.data().get("paint");
        return "The legend already uses all 26 letters, so "
            + paint
            + " can’t have one. Free a letter in the legend, in the kit’s text.";
      }
      return refusal.describe();
    }
    if (cause instanceof LanguageServer.EngineRestartedException) return "The engine restarted.";
    if (cause instanceof IllegalArgumentException || cause instanceof ClassCastException)
      return "Studio couldn’t use the engine’s reply.";
    return cause.getMessage() == null ? "The engine couldn’t answer." : cause.getMessage();
  }

  private static Reading reading(Object reply) {
    var result = Json.object(reply);
    if (result.get("kit") == null)
      return new Findings(
          Json.array(result.get("findings")).stream().map(EngineKits::finding).toList());
    var kit = Json.object(result.get("kit"));
    var tooLong = tooLong(Json.array(kit.get("sections")));
    if (tooLong != null) return tooLong;
    var fills = new ArrayList<Contributions.Fill>();
    var paints = new ArrayList<KitDetails.Paint>();
    for (var group : List.of("roles", "braces"))
      for (var value : Json.array(kit.get(group))) {
        var paint = paint(Json.object(value), group.equals("braces"));
        paints.add(paint);
        fills.add(
            new Contributions.Fill(paint.name(), paint.name(), KitColors.token(fills.size())));
      }
    var sections = Json.array(kit.get("sections"));
    return new Grids(
        new Contributions.Kit(fills, sections.stream().map(EngineKits::section).toList()),
        new KitDetails(
            paints,
            Json.array(kit.get("legend")).stream().map(EngineKits::letter).toList(),
            sections.stream().map(EngineKits::spot).toList()));
  }

  private static KitDetails.Paint paint(Map<String, Object> paint, boolean brace) {
    var slopes = brace ? List.of("flat", "gentle", "diagonal", "steep") : List.of("block");
    var blocks = slopes.stream().map(slope -> block(Json.object(paint.get(slope)))).toList();
    return new KitDetails.Paint((String) paint.get("name"), brace, blocks);
  }

  /// A block as a kit file writes it, such as `minecraft:lantern[hanging=false]`.
  private static String block(Map<String, Object> block) {
    var states =
        Json.object(block.get("properties")).entrySet().stream()
            .map(property -> property.getKey() + "=" + property.getValue())
            .collect(Collectors.joining(","));
    var id = (String) block.get("id");
    return states.isEmpty() ? id : id + "[" + states + "]";
  }

  private static KitDetails.Letter letter(Object value) {
    var letter = Json.object(value);
    return new KitDetails.Letter((String) letter.get("letter"), (String) letter.get("paint"));
  }

  private static KitDetails.Spot spot(Object section) {
    var at = Json.array(Json.object(section).get("at"));
    return new KitDetails.Spot(number(at.get(0)), number(at.get(1)));
  }

  /// The engine sets no limit on a bay.
  private static TooLarge tooLong(List<Object> sections) {
    for (var value : sections) {
      var section = Json.object(value);
      var bay = (Long) section.get("bay");
      if (bay > Integer.MAX_VALUE)
        return new TooLarge(
            "The section "
                + section.get("name")
                + " has a bay of "
                + bay
                + " cells, which is more than Studio can show.");
    }
    return null;
  }

  private static Finding finding(Object value) {
    var finding = Json.object(value);
    var start = Json.object(Json.object(finding.get("range")).get("start"));
    return new Finding(
        (String) finding.get("code"),
        (String) finding.get("message"),
        number(start.get("line")) + 1,
        number(start.get("character")) + 1);
  }

  private static Contributions.Section section(Object value) {
    var section = Json.object(value);
    var cells = new ArrayList<String>();
    for (var row : Json.array(section.get("cells")))
      for (var cell : Json.array(row)) cells.add(cell == null ? "" : (String) cell);
    return new Contributions.Section(
        (String) section.get("name"),
        number(section.get("width")),
        number(section.get("height")),
        number(section.get("bay")),
        cells);
  }

  private static int number(Object value) {
    return Math.toIntExact((Long) value);
  }

  /// Every section's whole grid. A cell that keeps its paint keeps its letter, so naming a section
  /// that was not painted changes nothing in it.
  private static List<Object> sections(Contributions.Kit kit) {
    var sections = new ArrayList<>();
    for (var section : kit.sections()) {
      var rows = new ArrayList<>();
      for (int row = 0; row < section.height(); row++) {
        var cells = new ArrayList<>();
        for (int column = 0; column < section.width(); column++) {
          var cell = section.cell(column, row);
          cells.add(cell.isEmpty() ? null : cell);
        }
        rows.add(cells);
      }
      sections.add(Map.of("name", section.name(), "cells", rows));
    }
    return sections;
  }

  private record Line(int start, int end) {}

  /// The edits of a reply for `text`, which are in ascending order, do not overlap and count UTF-16
  /// units, as the connection agreed.
  private static List<KitPainting.Edit> edits(String text, Object reply) {
    var lines = lines(text);
    var edits = new ArrayList<KitPainting.Edit>();
    int at = 0;
    for (var value : Json.array(Json.object(reply).get("edits"))) {
      var edit = Json.object(value);
      var range = Json.object(edit.get("range"));
      int start = offset(lines, Json.object(range.get("start")));
      int end = offset(lines, Json.object(range.get("end")));
      if (start < at || end < start)
        throw new IllegalArgumentException("The edits overlap or run backwards.");
      edits.add(new KitPainting.Edit(start, end, (String) edit.get("newText")));
      at = end;
    }
    return edits;
  }

  private static String edited(String text, List<KitPainting.Edit> edits) {
    var result = new StringBuilder(text);
    // From the last, so that the offsets of the earlier edits still hold.
    for (int i = edits.size() - 1; i >= 0; i--) {
      var edit = edits.get(i);
      result.replace(edit.start(), edit.end(), edit.text());
    }
    return result.toString();
  }

  private static int offset(List<Line> lines, Map<String, Object> position) {
    var line = lines.get(Objects.checkIndex(number(position.get("line")), lines.size()));
    int offset = line.start() + number(position.get("character"));
    if (offset < line.start() || offset > line.end())
      throw new IllegalArgumentException("An edit does not fit its line.");
    return offset;
  }

  /// The lines of `text` as the engine counts them, ended by a line feed, a carriage return or the
  /// pair.
  private static List<Line> lines(String text) {
    var lines = new ArrayList<Line>();
    int start = 0;
    for (int i = 0; i < text.length(); i++) {
      char next = text.charAt(i);
      if (next != '\n' && next != '\r') continue;
      lines.add(new Line(start, i));
      if (next == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
      start = i + 1;
    }
    lines.add(new Line(start, text.length()));
    return lines;
  }
}
