package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/// Holds the real engine’s first Inspector print and first grip print without blocking other RPCs.
final class DelayedWorkspacePrint {
  // File markers let the test release each held reply while the Engine handles other requests.
  private static final String RELAY =
      """
      import json, os, pathlib, subprocess, sys, threading, time

      engine, directory, *args = sys.argv[1:]
      if args != ['serve']:
          os.execv(engine, [engine, *args])
      directory = pathlib.Path(directory)
      process = subprocess.Popen([engine, *args], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
      requests = {}
      count = 0
      output_lock = threading.Lock()

      def flag(name, number):
          return directory / (name + '-' + str(number))

      def read(stream):
          headers = {}
          for line in iter(stream.readline, b''):
              if line in (b'\\r\\n', b'\\n'):
                  return json.loads(stream.read(int(headers[b'content-length'])))
              name, value = line.split(b':', 1)
              headers[name.lower()] = value.strip()
          return None

      def write(stream, payload):
          body = json.dumps(payload).encode()
          stream.write(b'Content-Length: %d\\r\\n\\r\\n' % len(body) + body)
          stream.flush()

      def publish(reply):
          with output_lock:
              write(sys.stdout.buffer, reply)

      def hold(reply, number):
          if not reply.get('result', {}).get('edit', {}).get('documentChanges'):
              flag('unexpected', number).write_text(str(reply))
              publish(reply)
              return
          flag('ready', number).touch()
          failed = False
          while not flag('release', number).exists():
              if not failed and flag('fail', number).exists():
                  publish({'jsonrpc': '2.0', 'id': reply['id'],
                           'error': {'code': -32012, 'message': 'Print interrupted by test'}})
                  failed = True
              time.sleep(.025)
          publish(reply)
          flag('published', number).touch()

      def forward_replies():
          while (reply := read(process.stdout)) is not None:
              number = requests.get(reply.get('id'))
              if number in (1, 3):
                  threading.Thread(target=hold, args=(reply, number), daemon=True).start()
              else:
                  publish(reply)

      threading.Thread(target=forward_replies, daemon=True).start()
      try:
          while (request := read(sys.stdin.buffer)) is not None:
              if request.get('method') == 'ae/workspace/print':
                  count += 1
                  requests[request['id']] = count
                  flag('request', count).touch()
              elif request.get('method') == '$/cancelRequest':
                  number = requests.get(request['params']['id'])
                  if number is not None:
                      flag('cancelled', number).touch()
              write(process.stdin, request)
      finally:
          process.terminate()
          process.wait()
      """;

  private final Path directory;

  DelayedWorkspacePrint(Path directory) {
    this.directory = directory;
  }

  Path launcher(Path engine) throws IOException {
    var script = directory.resolve("hold-print.py");
    Files.writeString(script, RELAY);
    var launcher = directory.resolve("ae");
    Files.writeString(
        launcher,
        "#!/bin/sh\nexec python3 "
            + quote(script)
            + " "
            + quote(engine)
            + " "
            + quote(directory)
            + " \"$@\"\n");
    if (!launcher.toFile().setExecutable(true, true))
      throw new IOException("Can't run " + launcher);
    return launcher;
  }

  boolean ready(int number) throws IOException {
    var unexpected = flag("unexpected", number);
    if (Files.exists(unexpected))
      throw new AssertionError("Expected a real workspace edit: " + Files.readString(unexpected));
    return Files.exists(flag("ready", number));
  }

  boolean cancelled(int number) {
    return Files.exists(flag("cancelled", number));
  }

  boolean published(int number) {
    return Files.exists(flag("published", number));
  }

  void fail(int number) throws IOException {
    Files.createFile(flag("fail", number));
  }

  void release(int number) throws IOException {
    Files.createFile(flag("release", number));
  }

  long requests() throws IOException {
    try (var entries = Files.list(directory)) {
      return entries.filter(path -> path.getFileName().toString().startsWith("request-")).count();
    }
  }

  private Path flag(String name, int number) {
    return directory.resolve(name + "-" + number);
  }

  private static String quote(Path path) {
    return "'" + path.toString().replace("'", "'\"'\"'") + "'";
  }
}
