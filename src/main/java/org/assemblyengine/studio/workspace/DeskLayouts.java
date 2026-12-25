package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.theme.StudioTheme.px;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.dock.PaneLayout;

/// Owns the desktop arrangement, including its divider sizes. Shares the classic workspace's
/// per-site key and write queue.
final class DeskLayouts {
  private static final Duration READ_LIMIT = Duration.ofSeconds(10);

  private final StudioDesk desk;
  private final LayoutStore base;
  private final Consumer<String> status;
  private final Executor readers;
  private long request;
  // The remembered arrangement, or the shared sizes without one, has been read and taken.
  private boolean loaded;
  // The read ended with a file it could not use. One that ran out of time has not ended.
  private boolean unreadable;
  private boolean disposed;

  DeskLayouts(StudioDesk desk, LayoutStore base, Consumer<String> status, Executor readers) {
    this.desk = desk;
    this.base = base;
    this.status = status;
    this.readers = readers;
  }

  LayoutStore file(String suffix) {
    if (base.file() == null) return LayoutStore.NONE;
    var path = base.file();
    return new LayoutStore(path.resolveSibling(path.getFileName() + ".desk-" + suffix + ".xml"));
  }

  private String prefix() {
    return base.file().getFileName() + ".desk-named-";
  }

  private LayoutStore named(String name) {
    return file("named-" + HexFormat.of().formatHex(name.getBytes(StandardCharsets.UTF_8)));
  }

  private List<String> names() throws IOException {
    var dir = base.file().getParent();
    if (!Files.isDirectory(dir)) return List.of();
    try (var files = Files.list(dir)) {
      var result = new ArrayList<String>();
      var prefix = prefix();
      for (var path : files.toList()) {
        var name = path.getFileName().toString();
        if (!name.startsWith(prefix) || !name.endsWith(".xml")) continue;
        try {
          String text =
              new String(
                  HexFormat.of().parseHex(name.substring(prefix.length(), name.length() - 4)),
                  StandardCharsets.UTF_8);
          if (valid(text)) result.add(text);
        } catch (IllegalArgumentException ignored) {
          // Ignore files that another version named differently.
        }
      }
      result.sort(String.CASE_INSENSITIVE_ORDER);
      return result;
    }
  }

  private boolean valid(String name) {
    return !name.isBlank()
        && name.getBytes(StandardCharsets.UTF_8).length <= 48
        && name.codePoints().noneMatch(Character::isISOControl);
  }

  private <T> void read(Callable<T> read, Consumer<T> use) {
    long ticket = ++request;
    long version = desk.revision();
    new BackgroundRead<>(readers, READ_LIMIT, read)
        .result()
        .whenComplete((result, error) ->
            SwingUtilities.invokeLater(() -> {
              if (disposed || ticket != request || version != desk.revision()) return;
              if (error != null) status.accept("Studio couldn’t read the layout for this site.");
              else use.accept(result);
            }));
  }

  /// Reads apart from [#read], whose answer is dropped once the desk changes: a person who changes
  /// something while this read is out keeps that, and gets the rest as remembered.
  void reopen() {
    if (base.file() == null) return;
    desk.choices().clear();
    var last = file("last");
    Callable<Reopening> remembered =
        () ->
            last.exists()
                ? new Reopening.Arrangement(decode(last.read()))
                : new Reopening.SharedSizes(base.readRememberedSizes());
    new BackgroundRead<>(readers, READ_LIMIT, remembered)
        .result()
        .whenComplete(
            (saved, failure) -> SwingUtilities.invokeLater(() -> reopened(saved, failure)));
  }

  private void reopened(Reopening saved, Throwable failure) {
    if (disposed) return;
    if (failure == null) {
      // Not under a held divider, which this would move.
      desk.whenDividersFree(() -> applyReopening(saved));
      return;
    }
    unreadable =
        !(failure instanceof CompletionException && failure.getCause() instanceof TimeoutException);
    if (!desk.choices().all()) status.accept("Studio couldn’t read the layout for this site.");
  }

  private sealed interface Reopening {
    record Arrangement(Map<String, Object> fields) implements Reopening {}

    record SharedSizes(PaneLayout.Sizes sizes) implements Reopening {}
  }

  private void applyReopening(Reopening saved) {
    if (disposed) return;
    try {
      // A reset or a named layout opened in the meantime replaced the whole arrangement.
      if (!desk.choices().all())
        switch (saved) {
          case Reopening.Arrangement arrangement -> desk.takeRemembered(arrangement.fields());
          case Reopening.SharedSizes shared -> {
            if (shared.sizes() != null) desk.takeShared(shared.sizes());
          }
        }
      loaded = true;
    } catch (IllegalArgumentException failure) {
      unreadable = true;
      status.accept("Studio couldn’t restore that layout. Try Reset layout.");
    }
  }

  private void apply(LayoutStore.Layout data) {
    try {
      desk.open(decode(data));
    } catch (IOException | IllegalArgumentException failure) {
      status.accept("Studio couldn’t restore that layout. Try Reset layout.");
    }
  }

  void close() {
    disposed = true;
    // Until the read ends, the file may hold what the screen does not, so it stays. A file that
    // cannot be used is replaced only by what the person has arranged since. A reset or a named
    // layout takes nothing from the file, so it is saved whatever became of the read.
    var choices = desk.choices();
    if (base.file() != null && (loaded || choices.all() || unreadable && choices.any()))
      file("last").save(desk.captureLayout());
  }

  void choose(boolean saving) {
    read(
        this::names,
        names -> {
          if (!saving && names.isEmpty()) {
            status.accept("Save a named layout for this site first.");
            return;
          }
          var combo = new JComboBox<>(names.toArray(String[]::new));
          combo.setEditable(saving);
          if (saving) combo.setSelectedItem("");
          var label = new JLabel("Layout name");
          label.setLabelFor(combo);
          var view = new JCheckBox("Include view, layers and cutaway");
          var fields = Ui.stack(px("space-8"), label, combo, view);
          view.setVisible(saving);
          var dialog =
              new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
          dialog
              .heading(saving ? "Name this arrangement" : "Choose an arrangement")
              .body(fields)
              .initialFocus(combo);
          if (!confirm(
              dialog, saving ? "Save named layout" : "Open named layout", saving ? "Save" : "Open"))
            return;
          String name =
              Objects.toString(saving ? combo.getEditor().getItem() : combo.getSelectedItem(), "")
                  .strip();
          if (!valid(name)) {
            status.accept("Enter a short layout name.");
            return;
          }
          var store = named(name);
          if (!saving) {
            read(store::read, this::apply);
            return;
          }
          if (names.contains(name)) {
            var replace =
                new DialogScaffold(
                    DialogScaffold.Width.COMPACT, DialogScaffold.Risk.LOCAL_DESTRUCTIVE);
            replace
                .heading("Replace this arrangement?")
                .intro("This saves the current layout over “" + name + "”.");
            if (!confirm(replace, "Replace saved layout", "Replace")) return;
          }
          store
              .save(encode(desk.snapshot(view.isSelected())))
              .whenCompleteAsync(
                  (ignored, failure) -> {
                    if (!disposed)
                      status.accept(
                          failure == null
                              ? "Saved layout " + name + "."
                              : "Studio couldn’t save this layout.");
                  },
                  SwingUtilities::invokeLater);
        });
  }

  private boolean confirm(DialogScaffold dialog, String title, String action) {
    boolean[] accepted = {false};
    dialog.closeLabel("Cancel");
    dialog
        .primary(action)
        .addActionListener(event -> {
          accepted[0] = true;
          dialog.dismiss();
        });
    dialog.showModal(desk, title);
    return accepted[0] && !disposed;
  }

  static LayoutStore.Layout encode(Map<String, Object> fields) {
    try {
      var output = new ByteArrayOutputStream();
      var xml = XMLOutputFactory.newFactory().createXMLStreamWriter(output, "UTF-8");
      xml.writeStartElement("app-layout");
      xml.writeAttribute("host", "desk-1");
      xml.writeCharacters(Json.encode(fields));
      xml.writeEndElement();
      xml.close();
      return new LayoutStore.Layout(output.toByteArray());
    } catch (XMLStreamException failure) {
      throw new IllegalStateException(failure);
    }
  }

  static Map<String, Object> decode(LayoutStore.Layout data) throws IOException {
    var factory = XMLInputFactory.newFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    try {
      var xml = factory.createXMLStreamReader(data.input());
      try {
        xml.nextTag();
        if (!"app-layout".equals(xml.getLocalName())
            || !"desk-1".equals(xml.getAttributeValue(null, "host")))
          throw new IOException("Unrecognized layout.");
        var parsed = Json.parse(xml.getElementText());
        if (!(parsed instanceof Map<?, ?> fields) || !(fields.get("preview") instanceof Boolean))
          throw new IOException("Invalid layout.");
        return Json.object(fields);
      } finally {
        xml.close();
      }
    } catch (XMLStreamException | IllegalArgumentException failure) {
      throw new IOException("Invalid layout.", failure);
    }
  }
}
