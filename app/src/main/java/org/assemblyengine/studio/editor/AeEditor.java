package org.assemblyengine.studio.editor;

import com.formdev.flatlaf.FlatClientProperties;
import java.awt.Font;
import java.awt.Insets;
import java.awt.Point;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JPopupMenu;
import javax.swing.text.BadLocationException;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.lsp.TakenText;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Html;
import org.fife.ui.autocomplete.AutoCompletion;
import org.fife.ui.autocomplete.AutoCompletionEvent;
import org.fife.ui.autocomplete.Completion;
import org.fife.ui.autocomplete.DescWindowVisibility;
import org.fife.ui.rsyntaxtextarea.AbstractTokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.RSyntaxDocument;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.fife.ui.rsyntaxtextarea.SyntaxConstants;
import org.fife.ui.rsyntaxtextarea.SyntaxScheme;
import org.fife.ui.rsyntaxtextarea.Token;
import org.fife.ui.rsyntaxtextarea.TokenMakerFactory;
import org.fife.ui.rsyntaxtextarea.parser.AbstractParser;
import org.fife.ui.rsyntaxtextarea.parser.DefaultParseResult;
import org.fife.ui.rsyntaxtextarea.parser.DefaultParserNotice;
import org.fife.ui.rsyntaxtextarea.parser.ParseResult;
import org.fife.ui.rsyntaxtextarea.parser.ParserNotice;
import org.fife.ui.rtextarea.RTextScrollPane;
import org.jspecify.annotations.Nullable;

/// An `.ae` editor on one file.
///
/// It is an RSyntaxTextArea in the design system's colors and type, with squiggles, hover cards and
/// completion all coming from the language server. The editor never decides what a name or a
/// finding means: it paints what the server says, and repaints when the theme switches or
/// [#refresh()] is called.
public final class AeEditor {
  private static final int TAB_SIZE = 2;
  private static final int COMPLETION_DELAY_MILLIS = 250;

  static {
    // RSyntaxTextArea finds a token maker by its style name, so the `.ae` maker is registered
    // once for every editor.
    var factory = (AbstractTokenMakerFactory) TokenMakerFactory.getDefaultInstance();
    factory.putMapping(AeTokenMaker.STYLE, AeTokenMaker.class.getName());
  }

  private final Path file;
  private final @Nullable LanguageServer lsp;
  private final InlineSourceArea area;
  private final EditorScrollPane scroll;
  private final @Nullable DocumentationHover documentation;
  private final java.util.BitSet errorLines = new java.util.BitSet();
  private final String diskText;
  private final Runnable removeThemeListener;
  private @Nullable AutoCompletion completion;
  private @Nullable AeCompletionProvider completionProvider;
  private @Nullable ServerParser parser;
  // Whether the server is to hold the buffer of an editor built to work with one.
  private boolean served = true;

  /// Opens an editor on a file.
  ///
  /// @param file the file the editor shows; diagnostics and completions are asked of the server by
  ///   this path
  /// @param diskText the initial document text
  /// @param lsp the language server that supplies diagnostics and completions
  public AeEditor(Path file, String diskText, LanguageServer lsp) {
    this(file, diskText, lsp, true);
  }

  /// Uses the same editor, line numbers and history without a design language session.
  public static AeEditor plainText(Path file, String diskText) {
    return new AeEditor(file, diskText, null, false);
  }

  private AeEditor(Path file, String diskText, @Nullable LanguageServer lsp, boolean designFile) {
    this.file = file;
    this.lsp = lsp;
    this.diskText = diskText;

    area = new InlineSourceArea(diskText);
    area.getAccessibleContext().setAccessibleName(kind(file, designFile) + file);
    configureArea(designFile);
    scroll = new EditorScrollPane(area);
    // Keep the gutter lane in place so a new finding cannot shift the source sideways.
    scroll.setIconRowHeaderEnabled(designFile);
    scroll.setBorder(BorderFactory.createEmptyBorder());
    documentation =
        designFile
            ? new DocumentationHover(area, scroll.getViewport(), server()::connectionGeneration)
            : null;
    if (designFile) installDesignTools();

    area.addCaretListener(e -> updateCaretLineTint());
    restyle();
    // RSyntaxTextArea records its constructor's initial text as an undoable edit. Only later user
    // edits belong in the user's undo history.
    area.discardAllEdits();
    removeThemeListener = StudioTheme.onSwitch(this::restyle);
  }

  /// Whether the language server holds this buffer: a design file's, or a kit's.
  public boolean isDesignFile() {
    return documentation != null && served;
  }

  /// Takes an editor built to work with the server out of its hands, or gives it back: a library's
  /// file is a document only while the lock names its library. Out of them it reads as plain text.
  /// The caller tells the server. Does nothing to a plain text editor.
  public void served(boolean taken) {
    if (documentation == null || taken == served) return;
    served = taken;
    area.setSyntaxEditingStyle(taken ? AeTokenMaker.STYLE : SyntaxConstants.SYNTAX_STYLE_NONE);
    area.getAccessibleContext().setAccessibleName(kind(file, taken) + file);
    scroll.setIconRowHeaderEnabled(taken);
    completion().setAutoCompleteEnabled(taken);
    if (taken) area.addParser(parser);
    else {
      documentation.dismiss();
      completion().hideChildWindows();
      hideCard();
      findingMarks(Map.of());
      area.removeParser(parser);
      area.removeAllLineHighlights();
      scroll.getGutter().removeAllTrackingIcons();
      errorLines.clear();
    }
    restyle();
  }

  private static String kind(Path file, boolean designFile) {
    if (!designFile) return "Text file ";
    return file.toString().endsWith(".aekit") ? "Kit file " : "Design file ";
  }

  // A design file has its server and its completion popup from the constructor on. Plain text has
  // neither, and nothing asks it for them.
  private LanguageServer server() {
    return Objects.requireNonNull(lsp);
  }

  private AutoCompletion completion() {
    return Objects.requireNonNull(completion);
  }

  private void installDesignTools() {
    installCompletion();
    // The popup only measures its anchor on opening.
    area.onGapChanged(() -> {
      var completion = completion();
      if (completion.isPopupVisible()) {
        completion.hideChildWindows();
        completion.doCompletion();
      }
    });
  }

  /// The scroll pane to put in a window; it holds the text area and the line number gutter.
  public RTextScrollPane component() {
    return scroll;
  }

  /// Makes this editor read-only for as long as it is open.
  public void lockReadOnly() {
    area.lockReadOnly();
  }

  /// The text area, for callers that move the caret or read the selection.
  public RSyntaxTextArea area() {
    return area;
  }

  /// An active input method draft makes this tab's linked Redo unavailable to the workspace.
  public @Nullable Object linkedEdit(boolean redo) {
    return area.linkedUndo().linkedEdit(redo);
  }

  /// Advances the text undo cursor after the workspace has already moved the files.
  public void completeLinkedEdit(boolean redo) {
    area.linkedUndo().complete(redo);
  }

  /// A workspace step changes its files itself; the editor stores only its chronological place.
  public void appendHistoryStep(Object step, String name, Consumer<Boolean> replay) {
    area.linkedUndo().append(step, name, replay);
  }

  /// Records a completed workspace replay at the source cursor. An applied step becomes the next
  /// Undo, and an undone step becomes the next Redo before the existing source Redo entries.
  public void insertReplayedHistoryStep(
      Object step, String name, Consumer<Boolean> replay, boolean applied) {
    area.linkedUndo().insertReplay(step, name, replay, applied);
  }

  public void forgetHistoryStep(Object step) {
    area.linkedUndo().forget(step);
  }

  /// Returns -1 when the workspace cannot rewind typing to the step, including during composition.
  public int typingAboveHistoryStep(Object step) {
    return area.linkedUndo().typingAbove(step);
  }

  /// Checks for native typing already on Redo immediately after this step. The step must be next on
  /// Undo, as it is after workspace Undo rewinds applied typing but before it moves the link.
  public boolean hasTypingRedoAfterHistoryStep(Object step) {
    return area.linkedUndo().hasTypingRedoAfter(step);
  }

  /// Returns true if exactly `count` native typing groups are applied above this workspace step and
  /// all can be undone in order. An empty tail requires the step to be next on Undo. Call on the
  /// event thread before rewinding the editors. The check leaves source and history intact, and
  /// refuses while input method composition or an atomic edit is in progress.
  public boolean canRewindTyping(Object step, int count) {
    return area.linkedUndo().canRewindTyping(step, count);
  }

  /// Replays one adjacent native typing group on the event thread. Returns true only when the
  /// history cursor moved. A shared step, active composition or stale group leaves it in place.
  public boolean tryCompleteTyping(boolean redo) {
    return area.linkedUndo().tryCompleteTyping(redo);
  }

  /// Retires exactly the typing groups the workspace rewound just before undoing this step. The
  /// step must be next on Redo. Later groups remain available for source Redo.
  public void discardRedoAfterHistoryStep(Object step, int count) {
    area.linkedUndo().discardRedoAfter(step, count);
  }

  public @Nullable String historyName(boolean redo) {
    return area.linkedUndo().name(redo);
  }

  public void withoutHistory(Runnable write) {
    area.linkedUndo().withoutRecording(write);
  }

  public void onTypingRecorded(Runnable callback) {
    area.linkedUndo().typed = callback;
  }

  /// Runs `edit` on the text as one step of its history, which the history calls `name`.
  public void asStep(String name, Runnable edit) {
    area.linkedUndo()
        .named(
            name,
            () -> {
              area.beginAtomicEdit();
              try {
                edit.run();
              } finally {
                area.endAtomicEdit();
              }
            });
  }

  /// Sets who may take an undo or redo of this text to run later, as a kit does while painted cells
  /// are on their way into it: `deferred` is told whether it is a redo and given the step, and
  /// answers true when it has taken it.
  public void deferHistory(BiPredicate<Boolean, Runnable> deferred) {
    area.deferHistory(deferred);
  }

  /// Marks the checkpoint's position in native history through eviction, without retaining its
  /// editor.
  public sealed interface DraftMark permits LinkedUndo.Boundary {}

  public DraftMark historyBoundary() {
    return area.linkedUndo().boundary();
  }

  /// Marks where a Keep can be published in one tab, without retaining its document.
  public sealed interface AcceptanceMark permits LinkedUndo.Admission {}

  /// Seals the typing covered by a Keep at the point when the file worker admits it.
  public AcceptanceMark admitHistoryAcceptance() {
    return area.linkedUndo().admitAcceptance();
  }

  /// Installs the acceptance below typing recorded after admission and returns the shared history
  /// keys it replaced. Both boundaries belong to the editor that captured them.
  public List<Object> publishHistoryAcceptance(
      Object step,
      String name,
      Consumer<Boolean> replay,
      @Nullable DraftMark draft,
      @Nullable AcceptanceMark admission) {
    return area.linkedUndo().publishAcceptance(step, name, replay, draft, admission);
  }

  public void contextMenu(BiFunction<Integer, Point, JPopupMenu> build) {
    area.contextMenu((offset, point) -> {
      if (documentation != null) documentation.dismiss();
      return build.apply(offset, point);
    });
  }

  public void hoverRequests(IntFunction<@Nullable CompletableFuture<Object>> request) {
    Objects.requireNonNull(documentation).requests(request);
  }

  /// The guard is checked when the reply is about to be shown, on the event thread.
  public record HoverRequest(CompletableFuture<Object> reply, BooleanSupplier current) {}

  /// Takes what answers a hover. An editor built as plain text has none. One built for the server
  /// keeps it while the server does not hold its buffer, and is then given no request to make.
  public void guardedHoverRequests(@Nullable IntFunction<@Nullable HoverRequest> request) {
    if (documentation == null) return;
    documentation.guardedRequests(
        request == null
            ? null
            : offset -> completion().isPopupVisible() ? null : request.apply(offset));
  }

  public void showDocumentation(int offset) {
    showDocumentation(offset, null);
  }

  /// Reads help at the command's captured source position.
  public void showDocumentation(int offset, @Nullable Supplier<@Nullable HoverRequest> request) {
    completion().hideChildWindows();
    Objects.requireNonNull(documentation).askDetails(offset, request);
  }

  public void showDocumentation(@Nullable Object reply, Point point) {
    completion().hideChildWindows();
    Objects.requireNonNull(documentation).showDetails(reply, point);
  }

  public static boolean hasDocumentation(Object reply) {
    return LanguageDocumentation.read(reply) != null;
  }

  public boolean hasFindingAt(int line) {
    return area.findingMarkAt(line) != null;
  }

  public void openFindingAt(int line) {
    var mark = area.findingMarkAt(line);
    if (mark != null) mark.open().run();
  }

  /// A finding title and its gutter mark share one navigation callback.
  public record FindingMark(String title, String description, Icon icon, Runnable open) {}

  /// Displays findings without adding text or opening a card.
  public void findingMarks(Map<Integer, FindingMark> marks) {
    area.findingMarks(Map.copyOf(marks));
  }

  public void showCard(int line, javax.swing.JComponent card, boolean focus) {
    try {
      area.showAfter(line, card);
      if (focus) {
        area.scrollRectToVisible(card.getBounds());
        card.requestFocusInWindow();
      }
    } catch (BadLocationException e) {
      throw new IllegalArgumentException("Invalid finding line", e);
    }
  }

  public boolean cardOpen() {
    return area.hasCard();
  }

  public void hideCard() {
    area.removeCard();
  }

  public void closeCard() {
    area.closeCard();
  }

  /// The file this editor shows.
  public Path file() {
    return file;
  }

  /// Whether the buffer differs from the text it opened with.
  public boolean unsaved() {
    return !area.getText().equals(diskText);
  }

  /// Refreshes engine findings without resetting the theme or replacing the document buffer.
  public void refresh() {
    if (isDesignFile()) {
      highlightErrorLines();
      area.forceReparsing(0);
    }
  }

  public void dispose() {
    scroll.dispose();
    removeThemeListener.run();
    if (documentation != null) {
      documentation.dispose();
      completion().uninstall();
      area.removeParser(parser);
    }
  }

  private void configureArea(boolean designFile) {
    if (designFile) area.setSyntaxEditingStyle(AeTokenMaker.STYLE);
    area.setCodeFoldingEnabled(false);
    area.setWrapStyleWord(true);
    area.setAntiAliasingEnabled(true);
    area.setAutoIndentEnabled(designFile);
    // The pairs that let a typed } find its { would also have the area paint the bracket beside the
    // caret and its pair in colors no token names. It painted nothing before, as it had no pairs.
    area.setBracketMatchingEnabled(false);
    if (designFile) {
      area.setTabSize(TAB_SIZE);
      area.setTabsEmulated(true);
      // A } is not added for the builder: one typed or pasted with the block would be a second.
      area.setCloseCurlyBraces(false);
      TypedIndent.install(area);
      parser = new ServerParser();
      area.addParser(parser);
    }
    area.setCaretPosition(0);
  }

  private void installCompletion() {
    var provider = new AeCompletionProvider(server(), file);
    var completion =
        new AutoCompletion(provider) {
          @Override
          protected void insertCompletion(Completion choice, boolean parameterList) {
            if (choice instanceof AeCompletionProvider.Item
                && area.entering()
                && choice.getReplacementText().equals(provider.getAlreadyEnteredText(area))) {
              dismissCompletions();
              area.insertLineBreak();
              return;
            }
            super.insertCompletion(choice, parameterList);
          }
        };
    completionProvider = provider;
    this.completion = completion;
    completion.setDescWindowVisibility(DescWindowVisibility.ALWAYS);
    completion.setAutoCompleteSingleChoices(false);
    completion.setAutoActivationEnabled(true);
    completion.setAutoActivationDelay(COMPLETION_DELAY_MILLIS);
    completion.setListCellRenderer(new AeCompletionProvider.Renderer());
    completion.addAutoCompletionListener(event -> {
      if (event.getEventType() == AutoCompletionEvent.Type.POPUP_SHOWN)
        Objects.requireNonNull(documentation).dismiss();
    });
    completion.install(area);
    area.addCaretListener(event -> provider.invalidate());
    area.getDocument()
        .addDocumentListener(
            new javax.swing.event.DocumentListener() {
              public void insertUpdate(javax.swing.event.DocumentEvent event) {
                provider.invalidate();
              }

              public void removeUpdate(javax.swing.event.DocumentEvent event) {
                provider.invalidate();
              }

              public void changedUpdate(javax.swing.event.DocumentEvent event) {
                provider.invalidate();
              }
            });
  }

  /// Live editors use the workspace's asynchronous requests. The demo keeps its local provider.
  public void useLiveCompletion(Runnable typed, Runnable dismissed) {
    completion().setAutoActivationEnabled(false);
    Objects.requireNonNull(completionProvider).useAsyncReplies();
    area.onWordTyped(typed);
    area.addKeyListener(
        new KeyAdapter() {
          @Override
          public void keyPressed(KeyEvent event) {
            // Escape can arrive before there is a popup for the library to dismiss.
            if (event.getKeyCode() == KeyEvent.VK_ESCAPE) dismissed.run();
          }
        });
    area.addFocusListener(
        new FocusAdapter() {
          @Override
          public void focusLost(FocusEvent event) {
            dismissed.run();
          }
        });
    area.addPropertyChangeListener(
        "editable",
        event -> {
          dismissed.run();
          if (!area.isEditable()) dismissCompletions();
        });
    // The library posts POPUP_HIDDEN for the previous list after a new keystroke. Cancel
    // on the actual dismissal or source change so that event cannot cancel a newer request.
  }

  public void dismissCompletions() {
    Objects.requireNonNull(completionProvider).invalidate();
    completion().hideChildWindows();
  }

  @Nullable AeCompletionProvider completionProviderForTest() {
    return completionProvider;
  }

  public void showCompletions(LanguageServer.Completions result) {
    Objects.requireNonNull(completionProvider).supplied(result);
    completion().doCompletion();
  }

  /// Applies the current theme's colors and the server's current diagnostics.
  private void restyle() {
    style(area);
    refresh();
    styleGutter();
  }

  private void highlightErrorLines() {
    area.removeAllLineHighlights();
    var gutter = scroll.getGutter();
    gutter.removeAllTrackingIcons();
    var marked = new java.util.BitSet();
    errorLines.clear();
    var elements = server().elements();
    var diagnostics = server().diagnostics();
    var text = repairText(diagnostics);
    for (var diagnostic : diagnostics) {
      if (!SolveStanding.sourceError(diagnostic)
          || !isInThisFile(diagnostic)
          || text != null && !diagnostic.matchesSource(text)) {
        continue;
      }

      int line = diagnostic.displayRange(text).line();
      if (line < 0 || line >= area.getLineCount()) {
        continue;
      }
      try {
        area.addLineHighlight(line, StudioTheme.color("danger-bg"));
        errorLines.set(line);
        int first = line, last = line;
        for (var element : elements) {
          if (element.path().equals(diagnostic.file())
              && element.first() <= diagnostic.line()
              && element.last() >= diagnostic.line()) {
            first = Math.max(0, element.first());
            last = Math.min(area.getLineCount() - 1, element.last());
            break;
          }
        }
        marked.set(first, last + 1);
      } catch (BadLocationException e) {
        throw new IllegalStateException("diagnostic outside its file: " + diagnostic, e);
      }
    }
    updateCaretLineTint();
    var mark = new RangeMark(area.getLineHeight());
    for (int line = marked.nextSetBit(0); line >= 0; line = marked.nextSetBit(line + 1)) {
      try {
        gutter.addLineTrackingIcon(line, mark);
      } catch (BadLocationException e) {
        throw new IllegalStateException(e);
      }
    }
    markTakenElements(elements);
  }

  /// Marks the first line of each element in this file that lost cells to a later element, with the
  /// same sentence the inspector shows as its tooltip.
  private void markTakenElements(List<LanguageServer.Element> elements) {
    var gutter = scroll.getGutter();
    var mark = new TakenMark(area.getLineHeight());
    for (var element : elements) {
      if (element.taken().isEmpty() || !element.path().equals(file.toString())) continue;
      if (element.first() < 0 || element.first() >= area.getLineCount()) continue;
      try {
        gutter.addLineTrackingIcon(element.first(), mark, TakenText.sentence(element));
      } catch (BadLocationException e) {
        throw new IllegalStateException("element outside its file: " + element, e);
      }
    }
  }

  /// A solid bar over the first line, in the color Top and Side give cells an element lost. Its
  /// width is a token so it stays findable beside the line numbers.
  record TakenMark(int height) implements Icon {
    public int getIconHeight() {
      return height;
    }

    public int getIconWidth() {
      return StudioTheme.px("gutter-mark-width");
    }

    public void paintIcon(java.awt.Component component, java.awt.Graphics g, int x, int y) {
      g.setColor(StudioTheme.color("cad-plan-taken"));
      g.fillRect(x, y, getIconWidth(), height);
    }
  }

  private void updateCaretLineTint() {
    // The diagnostic already tints its row, so the caret must not draw a second error tint.
    area.setHighlightCurrentLine(!errorLines.get(area.getCaretLineNumber()));
  }

  record RangeMark(int height) implements Icon {
    public int getIconHeight() {
      return height;
    }

    public int getIconWidth() {
      return StudioTheme.px("stroke-selection");
    }

    public void paintIcon(java.awt.Component component, java.awt.Graphics g, int x, int y) {
      paintRows(g, x, y, height);
    }

    void paintRows(java.awt.Graphics g, int x, int y, int height) {
      g.setColor(StudioTheme.color("danger-text"));
      g.fillRect(x, y, getIconWidth(), height);
    }
  }

  /// Marks the lines of the element selected on the site. A negative `first` marks none.
  public void selectedLines(int first, int last) {
    area.selectedLines(first, last);
  }

  private void styleGutter() {
    var gutter = scroll.getGutter();
    // The marks column and the scrollbar tracks keep the panel color otherwise, which frames the
    // text in two bands.
    for (var part : gutter.getComponents()) part.setBackground(StudioTheme.color("surface-editor"));
    for (var bar : List.of(scroll.getVerticalScrollBar(), scroll.getHorizontalScrollBar())) {
      bar.setBackground(StudioTheme.color("surface-editor"));
      bar.putClientProperty(FlatClientProperties.STYLE, slimScrollBar());
    }
    gutter.setBackground(StudioTheme.color("surface-editor"));
    // The marks lane takes the panel color again whenever the look and feel refreshes it, and
    // that can land after this styling. Reading the gutter's color instead keeps one band.
    gutter.setIconRowHeaderInheritsGutterBackground(true);
    // Numbers stay quieter than the source, and the caret's number takes the source's own ink so
    // the eye finds its row without a second highlight in the gutter.
    gutter.setLineNumberColor(StudioTheme.color("editor-line-number"));
    gutter.setLineNumberFont(StudioTheme.font("code"));
    gutter.setBorderColor(StudioTheme.color("surface-editor"));
    gutter.setCurrentLineNumberColor(StudioTheme.color("text-primary"));
  }

  /// A pill thumb on a track the color of the source, with no arrow buttons. The bar then reads as
  /// floating over the text rather than as a frame beside it.
  private static Map<String, Object> slimScrollBar() {
    int inset = StudioTheme.px("space-2");
    int width = StudioTheme.px("editor-scrollbar-width");
    var surface = StudioTheme.color("surface-editor");
    return Map.of(
        "width", width,
        "thumbInsets", new Insets(inset, inset, inset, inset),
        "thumbArc", width,
        "track", surface,
        "hoverTrackColor", surface,
        "pressedTrackColor", surface,
        "showButtons", false);
  }

  private boolean isInThisFile(Diagnostic diagnostic) {
    return diagnostic.file().equals(file.toString());
  }

  private @Nullable String repairText(List<Diagnostic> diagnostics) {
    int length = area.getDocument().getLength();
    for (var diagnostic : diagnostics) {
      if (!diagnostic.related().isEmpty() || diagnostic.endLine() != diagnostic.line())
        return area.getText();
      var repair = diagnostic.repairLocation();
      if (repair != null && repair.sourceLength() == length && isInThisFile(diagnostic))
        return area.getText();
    }
    return null;
  }

  /// Paints a text area in the design system's editor colors, type and syntax scheme.
  ///
  /// The diff view uses it too, so it reads like the editor.
  public static void style(RSyntaxTextArea area) {
    var font = StudioTheme.font("code");
    area.setFont(font);
    area.setBackground(StudioTheme.color("surface-editor"));
    area.setForeground(StudioTheme.color("text-primary"));
    area.setCaretColor(StudioTheme.color("text-primary"));
    area.setCurrentLineHighlightColor(StudioTheme.color("editor-current-line"));
    area.setSelectionColor(StudioTheme.color("surface-selected-focus"));
    area.setMarginLineEnabled(false);
    area.setBorder(
        BorderFactory.createEmptyBorder(
            StudioTheme.px("space-8"),
            StudioTheme.px("space-4"),
            StudioTheme.px("space-8"),
            StudioTheme.px("space-4")));
    area.setSyntaxScheme(syntaxScheme(font));
  }

  private static SyntaxScheme syntaxScheme(Font font) {
    var scheme = new SyntaxScheme(font);
    colorToken(scheme, Token.IDENTIFIER, "text-primary", Font.PLAIN, font);
    // A bare word is a choice or an element name: the color of a name, without its weight.
    colorToken(scheme, AeTokenMaker.WORD, "syn-name", Font.PLAIN, font);
    colorToken(scheme, Token.WHITESPACE, "text-primary", Font.PLAIN, font);
    colorToken(scheme, Token.RESERVED_WORD, "syn-keyword", Font.PLAIN, font);
    colorToken(scheme, Token.FUNCTION, "syn-name", Font.BOLD, font);
    colorToken(scheme, Token.VARIABLE, "syn-member", Font.PLAIN, font);
    colorToken(scheme, Token.LITERAL_STRING_DOUBLE_QUOTE, "syn-string", Font.PLAIN, font);
    colorToken(scheme, Token.LITERAL_NUMBER_DECIMAL_INT, "syn-number", Font.PLAIN, font);
    colorToken(scheme, Token.COMMENT_EOL, "syn-comment", Font.ITALIC, font);
    colorToken(scheme, Token.SEPARATOR, "syn-punct", Font.PLAIN, font);
    return scheme;
  }

  private static void colorToken(
      SyntaxScheme scheme, int tokenType, String colorToken, int fontStyle, Font font) {
    var style = scheme.getStyle(tokenType);
    style.foreground = StudioTheme.color(colorToken);
    style.background = null;
    style.font = font.deriveFont(fontStyle);
  }

  /// Hands RSyntaxTextArea the server's diagnostics for this file, with a hover card for each.
  private final class ServerParser extends AbstractParser {
    @Override
    public ParseResult parse(RSyntaxDocument doc, String style) {
      var result = new DefaultParseResult(this);
      var root = doc.getDefaultRootElement();
      var diagnostics = server().diagnostics();
      var text = repairText(diagnostics);

      for (var diagnostic : diagnostics) {
        // The server can report a line the editor's text has not caught up to yet.
        if (SolveStanding.of(diagnostic).needed()) continue;
        for (var link : diagnostic.related()) {
          if (!file.equals(link.file()) || text == null || !link.matches(text)) continue;
          var range = link.range();
          int start = range.offsetIn(text);
          var mark =
              new DefaultParserNotice(
                  this, link.label(), range.line(), start, range.endOffsetIn(text) - start);
          mark.setLevel(ParserNotice.Level.INFO);
          mark.setColor(StudioTheme.color("text-secondary"));
          mark.setToolTipText(Html.literal(link.label()));
          result.addNotice(mark);
        }
        if (!isInThisFile(diagnostic) || text != null && !diagnostic.matchesSource(text)) continue;
        var range = diagnostic.displayRange(text);
        if (range.endLine() != range.line()) {
          if (text == null) continue;
          int start = range.offsetIn(text);
          if (start >= 0)
            result.addNotice(
                notice(diagnostic, range.line(), start, range.endOffsetIn(text) - start));
          continue;
        }
        int line = range.line();
        if (line < 0 || line >= root.getElementCount()) continue;
        var row = root.getElement(line);
        int lineStart = row.getStartOffset();
        int length = Math.min(doc.getLength(), row.getEndOffset()) - lineStart;
        int start = Math.clamp(range.start(), 0, length);
        int end = Math.clamp(range.end(), start, length);
        result.addNotice(notice(diagnostic, line, lineStart + start, end - start));
      }
      return result;
    }

    private ParserNotice notice(Diagnostic diagnostic, int line, int offset, int length) {
      var notice =
          new DefaultParserNotice(this, HoverCard.headline(diagnostic), line, offset, length);
      notice.setLevel(diagnostic.error() ? ParserNotice.Level.ERROR : ParserNotice.Level.WARNING);
      notice.setColor(StudioTheme.color(diagnostic.error() ? "danger-text" : "warning-text"));
      notice.setToolTipText(HoverCard.html(diagnostic, server().catalog(diagnostic.code()), file));
      return notice;
    }
  }
}
