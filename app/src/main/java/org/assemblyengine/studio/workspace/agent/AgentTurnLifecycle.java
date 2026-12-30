package org.assemblyengine.studio.workspace.agent;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentProtocol.PromptResult;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.agent.AgentReceipts;
import org.assemblyengine.studio.agent.AgentReviewMessage;
import org.assemblyengine.studio.checkpoint.LeftAlone;
import org.assemblyengine.studio.proposal.Annotation;
import org.assemblyengine.studio.workspace.review.AgentReview;
import org.assemblyengine.studio.workspace.review.ProposalController;
import org.jspecify.annotations.Nullable;

/// Admits one outgoing turn before calling the save, checkpoint or prompt operations. The EDT owns
/// admission and all phase changes. A conversation can end while its turn still owns a site
/// checkpoint. Only that turn releases it, and the next conversation waits for that release.
final class AgentTurnLifecycle implements AutoCloseable {
  static final class Conversation {
    private final long connection;
    private final AgentClient client;
    private final Session session;
    private final List<Path> excludedServers;
    private final String instructions;
    private final AgentReviewQueue reviews = new AgentReviewQueue();
    private boolean serversChanged;
    private boolean instructed;

    private Conversation(
        long connection,
        AgentClient client,
        Session session,
        List<Path> excludedServers,
        String instructions) {
      this.connection = connection;
      this.client = client;
      this.session = session;
      this.excludedServers = List.copyOf(excludedServers);
      this.instructions = instructions;
    }
  }

  record Attachment(Annotation annotation, String text) {}

  /// What one message carries, in the order the agent reads it: the site details, each attachment
  /// as it was when attached, then the builder's words. The first prompt of a session also carries
  /// the site instructions ahead of all of these.
  record Outgoing(Conversation conversation, String text, List<Attachment> attachments) {
    Outgoing {
      attachments = List.copyOf(attachments);
    }

    private List<String> blocks(String subject) {
      var blocks = new ArrayList<String>();
      blocks.add(subject);
      for (var attachment : attachments) blocks.add(attachment.text());
      blocks.add(text);
      return blocks;
    }
  }

  sealed interface Event {}

  enum Progress implements Event {
    CHECKPOINTING,
    CANCELLING,
    FINISHING,
    IDLE
  }

  enum SendStep {
    SAVE,
    SERVER_FILES,
    CHECKPOINT,
    INVENTORY,
    PROMPT
  }

  record Saving(boolean review) implements Event {}

  record SaveRefused(boolean review, String reason) implements Event {}

  record ServersChanged(boolean review) implements Event {}

  record SendFailed(Conversation conversation, boolean review, SendStep step, Throwable problem)
      implements Event {}

  /// @param shown the builder's words for the conversation, which for review comments are not the
  ///   fields the agent was sent
  /// @param instructed whether this prompt carried the site instructions, which only the first
  ///   prompt handed to a session does
  record Sent(Outgoing outgoing, String shown, boolean review, boolean instructed)
      implements Event {}

  record CancelFailed(Throwable problem) implements Event {}

  record PromptEnded(@Nullable Throwable problem, boolean stopped) implements Event {}

  record ReceiptsChecked(
      List<String> ids,
      @Nullable Throwable problem,
      boolean retryResolved,
      boolean latestConversation)
      implements Event {}

  record Completed(
      @Nullable String message, @Nullable Throwable problem, boolean latestConversation)
      implements Event {}

  enum ReceiptRetry {
    NONE,
    READY,
    CHECKING
  }

  private enum Phase {
    SAVING,
    CHECKING_SERVERS,
    CHECKPOINT,
    INVENTORY,
    PROMPT,
    CANCELLING,
    WAITING_FOR_EXIT,
    FINISHING
  }

  private static final class Turn {
    private final Outgoing outgoing;
    private final AgentReviewQueue.@Nullable Message review;
    private @Nullable String subject;
    private Phase phase = Phase.SAVING;
    private ProposalController.@Nullable AgentTurn checkpoint;
    private @Nullable ReceiptObservation receipts;

    private Turn(Outgoing outgoing, AgentReviewQueue.@Nullable Message review) {
      this.outgoing = outgoing;
      this.review = review;
    }

    private Conversation conversation() {
      return outgoing.conversation();
    }
  }

  /// A receipt retry can outlive its turn and only needs the site's inventory and its origin.
  private static final class ReceiptObservation {
    private final long connection;
    private final AgentReceipts inventory;
    private boolean scanning;
    private boolean failed;

    private ReceiptObservation(long connection, AgentReceipts inventory) {
      this.connection = connection;
      this.inventory = inventory;
    }
  }

  private final Path site;
  private final AgentPanel.SaveTabs saveTabs;
  private final Supplier<String> context;
  private final @Nullable AgentReview proposals;
  private final BooleanSupplier openReview;
  private final Consumer<Event> event;
  private final ExecutorService receiptWorker =
      Executors.newSingleThreadExecutor(Thread.ofVirtual().name("agent-receipts").factory());
  private final Timer receiptTimer = new Timer(500, ignored -> pollReceipts());
  private Supplier<List<Path>> knownServers = List::of;
  private @Nullable Conversation conversation;
  private long latestConnection;
  private @Nullable Turn active;
  private @Nullable ReceiptObservation receiptRetry;
  private boolean closed;

  AgentTurnLifecycle(
      Path site,
      AgentPanel.SaveTabs saveTabs,
      Supplier<String> context,
      @Nullable AgentReview proposals,
      BooleanSupplier openReview,
      Consumer<Event> event) {
    this.site = site;
    this.saveTabs = saveTabs;
    this.context = context;
    this.proposals = proposals;
    this.openReview = openReview;
    this.event = event;
  }

  /// @param instructions the first text block of the session's first prompt
  void connect(
      long connection,
      AgentClient client,
      Session session,
      List<Path> excludedServers,
      String instructions) {
    latestConnection = connection;
    conversation = new Conversation(connection, client, session, excludedServers, instructions);
  }

  void knownServers(Supplier<List<Path>> source) {
    knownServers = source;
  }

  Supplier<List<Path>> knownServers() {
    return knownServers;
  }

  @Nullable Conversation conversation() {
    return conversation;
  }

  boolean isCurrent(@Nullable Conversation origin) {
    return origin != null && origin == conversation;
  }

  @Nullable Session session() {
    return conversation == null ? null : conversation.session;
  }

  boolean serversChanged() {
    return conversation != null && conversation.serversChanged;
  }

  boolean busy() {
    return active != null;
  }

  boolean saving() {
    if (active == null || !isCurrent(active.conversation())) return false;
    return switch (active.phase) {
      case SAVING, CHECKING_SERVERS, CHECKPOINT, INVENTORY -> true;
      case PROMPT, CANCELLING, WAITING_FOR_EXIT, FINISHING -> false;
    };
  }

  boolean running() {
    return isCurrent(active, Phase.PROMPT) || cancelling();
  }

  boolean cancelling() {
    return isCurrent(active, Phase.CANCELLING);
  }

  @Nullable Session permissionSession() {
    var turn = active;
    if (turn == null || !isCurrent(turn, Phase.PROMPT)) return null;
    var origin = turn.conversation();
    return origin.client.isOpen() ? origin.session : null;
  }

  void send(String text, List<Attachment> attachments) {
    admit(text, attachments, null);
  }

  boolean enqueueReview(@Nullable Conversation origin, long checkpoint, List<Annotation> comments) {
    if (origin == null || !isCurrent(origin)) return false;
    origin.reviews.enqueue(
        AgentReviewMessage.text(checkpoint, comments), AgentReviewMessage.shown(comments));
    sendNextReview();
    return true;
  }

  boolean reviewSendFailed() {
    return conversation != null && conversation.reviews.failed();
  }

  /// The two answers to a failed send are only offered while its conversation is open.
  void retryReviewSend() {
    Objects.requireNonNull(conversation).reviews.retry();
    sendNextReview();
  }

  void dismissReviewSend() {
    Objects.requireNonNull(conversation).reviews.dismiss();
    sendNextReview();
  }

  private void sendNextReview() {
    if (conversation == null || busy() || serversChanged()) return;
    var next = conversation.reviews.next();
    if (next != null) admit(next.text(), List.of(), next);
  }

  private void admit(
      String text, List<Attachment> attachments, AgentReviewQueue.@Nullable Message review) {
    if (conversation == null || busy() || serversChanged()) return;
    var turn = new Turn(new Outgoing(conversation, text, attachments), review);
    active = turn;
    // Read the selection at admission. Save and checkpoint callbacks can span later selections.
    try {
      turn.subject = context.get();
    } catch (RuntimeException problem) {
      if (isCurrent(turn, Phase.SAVING)) reject(turn, SendStep.PROMPT, problem);
      return;
    }
    if (!isCurrent(turn, Phase.SAVING)) return;
    publish(new Saving(review != null));
    if (!isCurrent(turn, Phase.SAVING)) return;
    var unchanged = checkServers(knownServers, turn.conversation().excludedServers);
    try {
      saveTabs.save(
          () -> later(() -> saved(turn, unchanged)),
          reason -> later(() -> saveRefused(turn, reason)));
    } catch (RuntimeException problem) {
      later(() -> {
        if (isCurrent(turn, Phase.SAVING)) reject(turn, SendStep.SAVE, problem);
      });
    }
  }

  private static CompletableFuture<Boolean> checkServers(
      Supplier<List<Path>> knownServers, List<Path> excludedServers) {
    // Compare off the EDT while the tabs are saving, using the exclusions given to this agent.
    return CompletableFuture.supplyAsync(
        () ->
            knownServers.get().stream()
                .allMatch(path -> excludedServers.contains(path.toAbsolutePath().normalize())),
        task -> Thread.ofVirtual().name("agent-servers-files").start(task));
  }

  private void saved(Turn turn, CompletableFuture<Boolean> unchanged) {
    if (!isCurrent(turn, Phase.SAVING)) return;
    turn.phase = Phase.CHECKING_SERVERS;
    unchanged.whenComplete((fine, problem) -> later(() -> serversChecked(turn, fine, problem)));
  }

  private void saveRefused(Turn turn, String reason) {
    if (!isCurrent(turn, Phase.SAVING)) return;
    active = null;
    failReview(turn);
    publish(new SaveRefused(turn.review != null, reason));
  }

  private void serversChecked(Turn turn, @Nullable Boolean unchanged, @Nullable Throwable problem) {
    if (!isCurrent(turn, Phase.CHECKING_SERVERS)) return;
    if (problem != null) {
      // Only a successful comparison establishes that this agent excludes every known file.
      reject(turn, SendStep.SERVER_FILES, problem);
    } else if (Boolean.TRUE.equals(unchanged)) {
      prepareCheckpoint(turn);
    } else {
      turn.conversation().serversChanged = true;
      active = null;
      failReview(turn);
      publish(new ServersChanged(turn.review != null));
    }
  }

  private void prepareCheckpoint(Turn turn) {
    publish(Progress.CHECKPOINTING);
    if (!isCurrent(turn, Phase.CHECKING_SERVERS)) return;
    turn.phase = Phase.CHECKPOINT;
    try {
      var prepared =
          proposals == null
              ? CompletableFuture.<ProposalController.@Nullable AgentTurn>completedFuture(null)
              : proposals.prepareAgentTurn();
      prepared.whenComplete(
          (checkpoint, problem) -> later(() -> checkpointReady(turn, checkpoint, problem)));
    } catch (RuntimeException problem) {
      checkpointReady(turn, null, problem);
    }
  }

  private void checkpointReady(
      Turn turn, ProposalController.@Nullable AgentTurn checkpoint, @Nullable Throwable problem) {
    // Disconnect can revoke admission while checkpoint I/O is pending. Keep the reservation
    // with the original turn until its checkpoint can be inspected and released.
    turn.checkpoint = checkpoint;
    if (!isCurrent(turn, Phase.CHECKPOINT)) {
      finish(turn, null);
    } else if (problem != null) {
      reject(turn, SendStep.CHECKPOINT, problem);
    } else {
      turn.phase = Phase.INVENTORY;
      CompletableFuture.supplyAsync(this::inventoryReceipts, receiptWorker)
          .whenComplete(
              (receipts, failure) -> later(() -> inventoryReady(turn, receipts, failure)));
    }
  }

  private AgentReceipts inventoryReceipts() {
    try {
      return AgentReceipts.begin(site);
    } catch (IOException problem) {
      throw new CompletionException(problem);
    }
  }

  private void inventoryReady(
      Turn turn, @Nullable AgentReceipts receipts, @Nullable Throwable problem) {
    if (active != turn || turn.phase != Phase.INVENTORY) return;
    if (!isCurrent(turn.conversation())) {
      finish(turn, null);
    } else if (problem != null) {
      finish(turn, failedToSend(turn, SendStep.INVENTORY, problem));
    } else {
      var inventory = Objects.requireNonNull(receipts);
      turn.receipts = new ReceiptObservation(turn.conversation().connection, inventory);
      prompt(turn);
    }
  }

  private void prompt(Turn turn) {
    var origin = turn.conversation();
    CompletableFuture<PromptResult> result;
    // Admission reads the subject before it asks for the save that leads here.
    var blocks = turn.outgoing.blocks(Objects.requireNonNull(turn.subject));
    if (turn.checkpoint != null && !turn.checkpoint.leftAlone().isEmpty())
      blocks.addFirst(cannotRestore(turn.checkpoint.leftAlone()));
    // A prompt that never reached the client leaves the instructions owed to the next one.
    boolean instructing = !origin.instructed;
    if (instructing) blocks.addFirst(origin.instructions);
    try {
      result = origin.client.prompt(origin.session, blocks);
    } catch (RuntimeException problem) {
      finish(turn, failedToSend(turn, SendStep.PROMPT, problem));
      return;
    }
    origin.instructed = true;
    turn.phase = Phase.PROMPT;
    // Once handed to the client, an interrupted prompt may have been seen. Keep the review head
    // through preparation and remove it here so a retry cannot deliver the same comments twice.
    if (turn.review != null) origin.reviews.sent(turn.review);
    result.whenComplete((reply, problem) -> later(() -> promptEnded(turn, reply, problem)));
    receiptTimer.start();
    var shown = turn.review != null ? turn.review.shown() : turn.outgoing.text();
    publish(new Sent(turn.outgoing, shown, turn.review != null, instructing));
  }

  private static String cannotRestore(List<LeftAlone> files) {
    return "Assembly Studio can’t restore these files if you change them. Leave them as they are:\n"
        + LeftAlone.list(files, 50, "\n");
  }

  private void promptEnded(Turn turn, @Nullable PromptResult result, @Nullable Throwable problem) {
    boolean cancelling = isCurrent(turn, Phase.CANCELLING);
    if (!cancelling && !isCurrent(turn, Phase.PROMPT)) return;
    boolean stopped =
        cancelling && problem == null && result != null && "cancelled".equals(result.stopReason());
    var outcome = new PromptEnded(problem, stopped);
    if (problem != null && !turn.conversation().client.isOpen()) {
      // Losing the connection expires permissions. Keep the checkpoint reserved through
      // confirmed exit and the review of the process's final writes.
      turn.phase = Phase.WAITING_FOR_EXIT;
      announceFinishing(outcome);
    } else {
      finish(turn, outcome);
    }
  }

  void cancel() {
    var turn = active;
    if (turn == null || !isCurrent(turn, Phase.PROMPT)) return;
    var origin = turn.conversation();
    try {
      origin.client.cancel(origin.session);
    } catch (RuntimeException problem) {
      publish(new CancelFailed(problem));
      return;
    }
    turn.phase = Phase.CANCELLING;
    publish(Progress.CANCELLING);
  }

  boolean disconnect() {
    var ended = conversation;
    conversation = null;
    receiptTimer.stop();
    if (active != null && (active.phase == Phase.SAVING || active.phase == Phase.CHECKING_SERVERS))
      active = null;
    return ended != null && !ended.reviews.isEmpty();
  }

  void processExited(long connection) {
    var turn = active;
    if (turn == null || turn.conversation().connection != connection) return;
    // A stopped process may still have been writing. Inspect after exit, or after the pending
    // checkpoint arrives if the process stopped before it received a prompt.
    if (turn.phase != Phase.CHECKPOINT) finish(turn, null);
  }

  private void reject(Turn turn, SendStep step, Throwable problem) {
    active = null;
    publish(failedToSend(turn, step, problem));
  }

  private static void failReview(Turn turn) {
    if (turn.review != null) turn.conversation().reviews.fail(turn.review);
  }

  private static SendFailed failedToSend(Turn turn, SendStep step, Throwable problem) {
    failReview(turn);
    return new SendFailed(turn.conversation(), turn.review != null, step, problem);
  }

  ReceiptRetry receiptRetry() {
    if (receiptRetry == null) return ReceiptRetry.NONE;
    return receiptRetry.scanning ? ReceiptRetry.CHECKING : ReceiptRetry.READY;
  }

  void retryReceipts() {
    if (receiptRetry() == ReceiptRetry.READY) observeReceipts(Objects.requireNonNull(receiptRetry));
  }

  private void pollReceipts() {
    var turn = active;
    if (turn == null || !running()) return;
    // A prompt is only sent once the inventory of receipts is taken.
    var receipts = Objects.requireNonNull(turn.receipts);
    if (receipts.scanning || receipts.failed) return;
    observeReceipts(receipts);
  }

  private void observeReceipts(ReceiptObservation receipts) {
    receipts.scanning = true;
    scan(receipts)
        .whenComplete((ids, problem) ->
            later(() -> {
              receipts.scanning = false;
              receiptsChecked(receipts, ids, problem);
            }));
  }

  private CompletableFuture<List<String>> scan(ReceiptObservation receipts) {
    // The worker serializes updates to the inventory, including the last scan after a prompt.
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            return receipts.inventory.poll();
          } catch (IOException problem) {
            throw new CompletionException(problem);
          }
        },
        receiptWorker);
  }

  private void receiptsChecked(
      ReceiptObservation receipts, @Nullable List<String> ids, @Nullable Throwable problem) {
    if (closed) return;
    receipts.failed = problem != null;
    boolean resolved = problem == null && receiptRetry == receipts;
    if (problem != null) receiptRetry = receipts;
    else if (resolved) receiptRetry = null;
    publish(
        new ReceiptsChecked(
            problem == null ? Objects.requireNonNull(ids) : List.of(),
            problem,
            resolved,
            receipts.connection == latestConnection));
  }

  private void finish(Turn turn, @Nullable Event outcome) {
    if (active != turn || turn.phase == Phase.FINISHING) return;
    boolean wasWaitingForExit = turn.phase == Phase.WAITING_FOR_EXIT;
    turn.phase = Phase.FINISHING;
    if (!wasWaitingForExit) announceFinishing(outcome);
    var receipts = turn.receipts;
    if (closed || receipts == null) finishCheckpoint(turn);
    else
      scan(receipts)
          .whenComplete((ids, problem) ->
              later(() -> {
                receiptsChecked(receipts, ids, problem);
                finishCheckpoint(turn);
              }));
  }

  private void announceFinishing(@Nullable Event outcome) {
    // Retire the prompt in the pane even if the final scan is still waiting for exit.
    receiptTimer.stop();
    if (outcome != null) publish(outcome);
    publish(Progress.FINISHING);
  }

  private void finishCheckpoint(Turn turn) {
    var checkpoint = turn.checkpoint;
    if (checkpoint == null) {
      complete(turn, "", null);
      return;
    }
    try {
      // Only a review can have reserved a checkpoint.
      Objects.requireNonNull(proposals)
          .finishAgentTurn(checkpoint, () -> !closed && isLatest(turn) && openReview.getAsBoolean())
          .whenComplete((message, problem) -> later(() -> complete(turn, message, problem)));
    } catch (RuntimeException problem) {
      complete(turn, null, problem);
    }
  }

  private void complete(Turn turn, @Nullable String message, @Nullable Throwable problem) {
    publish(new Completed(message, problem, isLatest(turn)));
    active = null;
    sendNextReview();
    if (!busy()) publish(Progress.IDLE);
  }

  private boolean isLatest(Turn turn) {
    return turn.conversation().connection == latestConnection;
  }

  private boolean isCurrent(@Nullable Turn turn, Phase phase) {
    return turn != null && active == turn && turn.phase == phase && isCurrent(turn.conversation());
  }

  private void publish(Event notice) {
    if (!closed) event.accept(notice);
  }

  private static void later(Runnable continuation) {
    SwingUtilities.invokeLater(continuation);
  }

  @Override
  public void close() {
    disconnect();
    closed = true;
    receiptRetry = null;
    // A queued final scan can still release its checkpoint after the pane closes.
    receiptWorker.shutdown();
  }
}
