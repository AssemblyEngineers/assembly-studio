package org.assemblyengine.studio.workspace.setup;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import org.assemblyengine.studio.contracts.ServerConfiguration;
import org.assemblyengine.studio.contracts.ServersFile;
import org.assemblyengine.studio.contracts.SiteFile;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.workspace.command.DetailSlot;
import org.assemblyengine.studio.workspace.command.ServerFileLocation;
import org.jspecify.annotations.Nullable;

/// Choose where the new site goes and what it is called, list it under the server, and make it.
///
/// The Engine has no command that makes a site, and `ae fetch` refuses a site its server does not
/// list. So this step does the two things Studio may do: it has the person confirm the change to
/// `servers.json`, which lists the folder under the server, and then it makes the folder with a
/// `site.ae` in it. Studio makes the folder only after the file is written, so a cancel anywhere
/// before the confirmation leaves nothing behind, and a site that is already listed is not listed
/// twice.
final class SiteStep implements WizardStep {
  private final Journey journey;
  private final JPanel panel;
  private final JTextField parent =
      WizardStep.field("startSiteParent", 36, "Folder to put the site in");
  private final JTextField name = WizardStep.field("startSiteName", 24, "Site name");
  private final JButton choose = Buttons.secondary("Choose folder…");
  private final JTextArea summary = WizardStep.text("startSiteSummary", "text-secondary");
  private final JTextArea problem = WizardStep.text("startSiteProblem", "danger-text");
  private final JPanel problemDetails = DetailSlot.create();
  private final JTextArea outcome = WizardStep.text("startSiteOutcome", "text-primary");
  private final Timer validation = new Timer(0, event -> checkLocation());
  private long validationSequence;
  private @Nullable Path validatedSite;
  private boolean checking;
  private boolean busy;
  private boolean siteCreationFailed;

  SiteStep(Journey journey) {
    this.journey = journey;
    validation.setRepeats(false);
    choose.setName("startSiteChoose");
    var listener =
        new DocumentListener() {
          public void insertUpdate(DocumentEvent e) {
            refresh();
          }

          public void removeUpdate(DocumentEvent e) {
            refresh();
          }

          public void changedUpdate(DocumentEvent e) {
            refresh();
          }
        };
    parent.getDocument().addDocumentListener(listener);
    name.getDocument().addDocumentListener(listener);
    panel =
        WizardStep.page(
            FormLayout.form()
                .field("Put the site in this folder", FormLayout.inline(parent, choose))
                .field("Name of the site", name),
            summary,
            problem,
            outcome,
            problemDetails);
    choose.addActionListener(e ->
        journey
            .browser
            .folder(panel, "Choose the folder to put the site in", "Use folder", currentParent())
            .ifPresent(folder -> parent.setText(folder.toString())));
  }

  private @Nullable Path currentParent() {
    try {
      var text = parent.getText().strip();
      return text.isEmpty() ? null : Path.of(text);
    } catch (InvalidPathException unreadable) {
      return null;
    }
  }

  @Override
  public String title() {
    return "Name your site";
  }

  @Override
  public String explanation() {
    return "A site is a folder of design files. Studio makes it with a first site.ae, and lists it"
        + " under the server in servers.json, because the Engine fetches only into a site its"
        + " server lists.";
  }

  @Override
  public JComponent panel() {
    return panel;
  }

  @Override
  public void enter() {
    if (parent.getText().isEmpty()) {
      parent.setText(
          journey.parent != null
              ? journey.parent.toString()
              : System.getProperty("user.home", "/"));
    }
    if (name.getText().isEmpty())
      name.setText(journey.siteName != null ? journey.siteName : "my-world");
    updateFields();
    refresh();
  }

  private void updateFields() {
    boolean editable = !journey.siteCreated && !busy && !journey.checkingServer();
    parent.setEnabled(editable);
    name.setEnabled(editable);
    choose.setEnabled(editable);
  }

  /// What is wrong with the choices so far, one sentence each.
  private static List<String> problems(@Nullable Path folder, String text) {
    var found = new ArrayList<String>();
    if (folder == null || !folder.isAbsolute()) {
      found.add("Choose a folder, as an absolute path, to put the site in.");
    } else if (!Files.isDirectory(folder)) {
      found.add(folder + " is not a folder. Choose one that exists.");
    }
    if (!SiteFile.validFolderName(text)) {
      found.add(
          "A site name is one folder name: no slashes or colons, nothing before or after it that is"
              + " a space, and not starting with a dot.");
    } else if (found.isEmpty()) {
      // Nothing found yet means the folder passed the first test.
      var target = Objects.requireNonNull(folder).resolve(text);
      if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)
          && !(Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS) && isEmpty(target))) {
        found.add(target + " already exists and is not an empty folder.");
      }
    }
    return found;
  }

  private static boolean isEmpty(Path folder) {
    try (var entries = Files.list(folder)) {
      return entries.findAny().isEmpty();
    } catch (IOException unreadable) {
      return false;
    }
  }

  private void refresh() {
    if (journey.closed()) return;
    validationSequence++;
    validatedSite = null;
    siteCreationFailed = false;
    outcome.setText("");
    DetailSlot.show(problemDetails, "startSiteDetails", null);
    if (journey.siteCreated) {
      stopValidation();
      summary.setText("");
      problem.setText("");
      outcome.setText(
          "Studio made " + journey.siteFolder + " and listed it under " + journey.serverName + ".");
      journey.changed.run();
      return;
    }
    checking = true;
    validation.restart();
    summary.setText("");
    problem.setText("");
    journey.changed.run();
  }

  private void checkLocation() {
    long sequence = validationSequence;
    Path folder = currentParent();
    String siteName = name.getText();
    var servers = journey.serversPath;
    journey.work(
        "studio-check-site-location",
        () -> {
          var errors = problems(folder, siteName);
          // The servers file was chosen first, so the site is what has to go elsewhere.
          // Without errors there is a folder.
          if (errors.isEmpty()
              && ServerFileLocation.inSite(
                  target(Objects.requireNonNull(folder), siteName), servers)) {
            errors.add(
                "The servers file "
                    + servers
                    + " would be in this site’s folder. A servers file holds a key and must"
                    + " not be in a site folder. Choose another folder or name for the site.");
          }
          var site = errors.isEmpty() ? target(Objects.requireNonNull(folder), siteName) : null;
          journey.postIfOpen(() -> {
            if (sequence != validationSequence) return;
            checking = false;
            validatedSite = site;
            problem.setText(String.join("\n", errors));
            summary.setText(site == null ? "" : summary(site, siteName));
            journey.changed.run();
          });
        });
  }

  boolean checking() {
    return checking;
  }

  void stopValidation() {
    validation.stop();
    checking = false;
  }

  private String summary(Path target, String siteName) {
    var server = journey.newServer ? "the new server" : "the server " + journey.serverName;
    return "Studio will make "
        + target
        + " with a site.ae in it, and list the folder under "
        + server
        + " in "
        + journey.serversPath
        + ". The block in site.ae is called "
        + SiteFile.blockName(siteName)
        + ".";
  }

  /// The folder the site goes in, by its real path, which is how the Engine compares sites.
  private static Path target(Path folder, String siteName) {
    try {
      return folder.toRealPath().resolve(siteName);
    } catch (IOException unresolved) {
      return folder.toAbsolutePath().normalize().resolve(siteName);
    }
  }

  @Override
  public @Nullable String blocker() {
    if (busy) return "Finish the changes to the servers file first.";
    if (journey.running()) return StartFromServer.WAIT_FOR_COMMAND;
    if (journey.siteCreated) return null;
    if (journey.serversFile == null) return "Go back and choose the server again.";
    if (validatedSite != null) return null;
    if (checking) return "Checking the folder and the name…";
    // The first problem is the one shown first under the fields.
    var shown = problem.getText().lines().findFirst().orElse("");
    return shown.isBlank() ? "Choose a folder and a name for the site." : shown;
  }

  @Override
  public String nextLabel() {
    if (journey.siteCreated) return "Use this site";
    if (siteCreationFailed) return "Retry";
    return alreadyListed() ? "Create site" : "Show changes to servers file";
  }

  private boolean alreadyListed() {
    var server = journey.server();
    return !journey.newServer
        && server != null
        && validatedSite != null
        && ReviewedDestination.listsSite(validatedSite, server);
  }

  @Override
  public void next() {
    if (journey.closed() || !ready()) return;
    if (journey.siteCreated) {
      // Making the site set both.
      if (!Objects.requireNonNull(journey.siteIdentity)
          .matches(Objects.requireNonNull(journey.siteFolder))) {
        problem.setText("The site folder changed. Restore the original folder before continuing.");
        return;
      }
      problem.setText("");
      journey.advance.run();
      return;
    }
    journey.parent = currentParent();
    journey.siteName = name.getText();
    // A step that is ready with no site made yet has a checked folder.
    var site = Objects.requireNonNull(validatedSite);
    outcome.setText("");
    DetailSlot.show(problemDetails, "startSiteDetails", null);
    var chosen = journey.server();
    readServers(site, false, file -> useSelection(site, chosen, file));
  }

  private void useSelection(
      Path site, ServerConfiguration.@Nullable Server chosen, ServersFile file) {
    var selected =
        journey.newServer
            ? null
            : ReviewedDestination.named(file.configuration(), journey.serverName);
    if (!journey.newServer && selected == null) {
      selectionChanged("The server " + journey.serverName + " is no longer in the file.");
      return;
    }
    if (selected != null) {
      var destination = ReviewedDestination.of(file.path(), selected);
      // A server that is not new was in the file this step read before.
      var before = ReviewedDestination.of(file.path(), Objects.requireNonNull(chosen));
      if (!destination.equals(before)) {
        selectionChanged(ReviewedDestination.changed(selected.name()).message());
        return;
      }
      if (ReviewedDestination.listsSite(site, selected)) {
        useServer(site, file, destination);
        return;
      }
    }
    journey.serversFile = file;
    edit(site, file, selected);
  }

  private void edit(Path site, ServersFile file, ServerConfiguration.@Nullable Server selected) {
    busy = true;
    updateFields();
    journey.changed.run();
    try {
      journey.editor.edit(
          panel,
          file,
          journey.newServer ? ServerEditPanel.Mode.ADD_SERVER : ServerEditPanel.Mode.ADD_SITE,
          selected,
          site.toString(),
          plan -> written(site, new ReviewedDestination(file.path(), plan.serverIdentity())));
    } finally {
      busy = false;
      updateFields();
      journey.changed.run();
    }
  }

  private void selectionChanged(String reason) {
    // Back must reload the server choices if the selected or confirmed entry cannot be used.
    journey.serversFile = null;
    outcome.setText(reason + " Go back and choose the server again.");
  }

  private void written(Path site, ReviewedDestination confirmed) {
    if (journey.closed()) return;
    readServers(site, true, file -> useConfirmed(site, file, confirmed));
  }

  /// The edit may have been replaced before its callback. Read back the confirmed entry, even if
  /// another server in the file also lists this site.
  private void useConfirmed(Path site, ServersFile file, ReviewedDestination confirmed) {
    var name = confirmed.name();
    var server = ReviewedDestination.named(file.configuration(), name);
    if (server == null) {
      selectionChanged("The server " + name + " is no longer in the file.");
    } else if (!ReviewedDestination.listsSite(site, server)) {
      selectionChanged("The server " + name + " no longer lists this site.");
    } else if (!confirmed.equals(ReviewedDestination.of(file.path(), server))) {
      selectionChanged(ReviewedDestination.changed(name).message());
    } else {
      useServer(site, file, confirmed);
    }
  }

  private void readServers(Path site, boolean afterWrite, Consumer<ServersFile> accept) {
    // The server step set the path before this step could be reached.
    var path = Objects.requireNonNull(journey.serversPath);
    journey.checkServer(
        () -> readServers(site, path, afterWrite),
        result -> {
          updateFields();
          if (result.problem() == null) {
            // A read without a problem has the file.
            accept.accept(Objects.requireNonNull(result.file()));
          } else {
            selectionChanged(result.problem());
            DetailSlot.show(problemDetails, "startSiteDetails", result.detail());
          }
        });
    updateFields();
  }

  private record ServersRead(
      @Nullable ServersFile file, @Nullable String problem, @Nullable String detail) {}

  private static ServersRead readServers(Path site, Path path, boolean afterWrite) {
    var refusal = ServerFileLocation.refusal(site, path, false);
    if (refusal != null) return new ServersRead(null, refusal, null);
    var file = path.toAbsolutePath().normalize();
    try {
      return new ServersRead(
          afterWrite ? ServersFile.open(file) : ServersFile.openOrNew(file), null, null);
    } catch (ServerConfiguration.ReadException unreadable) {
      var message =
          afterWrite
              ? "Studio updated the servers file but couldn’t read it back."
              : "Studio can no longer read " + path + ".";
      return new ServersRead(null, message, unreadable.toString());
    }
  }

  private void useServer(Path site, ServersFile file, ReviewedDestination destination) {
    journey.serversFile = file;
    journey.serverName = destination.name();
    journey.newServer = false;
    make(site, destination);
  }

  private void make(Path site, ReviewedDestination destination) {
    var block = SiteFile.blockName(site.getFileName().toString());
    var text = SiteFile.starter(block);
    SiteFile.Made made;
    try {
      made = SiteFile.make(site, text, journey.beforeSiteFolder);
    } catch (SiteFile.UnverifiableFolderException failure) {
      siteCreationFailed = true;
      outcome.setText(
          "Studio couldn’t verify the site folder on this drive, so it did not write site.ae."
              + " Choose a folder on another local drive.");
      DetailSlot.show(problemDetails, "startSiteDetails", failure.toString());
      journey.changed.run();
      return;
    } catch (IOException failure) {
      siteCreationFailed = true;
      outcome.setText(
          "Studio couldn’t create "
              + site
              + ". The servers file already lists this folder. Check that Studio can create it.");
      DetailSlot.show(problemDetails, "startSiteDetails", failure.toString());
      journey.changed.run();
      return;
    }
    journey.siteFolder = site;
    journey.siteText = text;
    journey.siteFolderMade = made.made();
    journey.siteIdentity = made.identity();
    journey.siteCreated = true;
    journey.destination = destination;
    // The remaining steps only need the reviewed identity.
    journey.serversFile = null;
    enter();
    journey.advance.run();
  }

  @Override
  public boolean mayGoBack() {
    return !busy && !journey.siteCreated;
  }
}
