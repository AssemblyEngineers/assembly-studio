package org.assemblyengine.studio.workspace;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;

/// Keeps the real world inspection and language session, delaying only solver catalog replies.
final class HeldSolverCatalog {
  private final Path directory;

  HeldSolverCatalog(Path directory) throws IOException {
    this.directory = Files.createDirectory(directory);
  }

  Path launcher(Path engine) throws IOException {
    var path = directory.resolve("ae");
    Files.writeString(
        path,
        """
        #!/usr/bin/env python3
        import base64, json, os, pathlib, subprocess, sys, threading, time

        engine = base64.b64decode('%s').decode()
        args = sys.argv[1:]
        if args != ['serve']:
            os.execv(engine, [engine, *args])
        release = pathlib.Path(__file__).with_name('release')
        child = subprocess.Popen([engine, *args], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        pending = set()
        output = threading.Lock()

        def messages(stream):
            while True:
                headers = {}
                for line in iter(stream.readline, b''):
                    if not line.strip():
                        break
                    key, value = line.split(b':', 1)
                    headers[key.lower()] = value.strip()
                if not headers:
                    return
                yield json.loads(stream.read(int(headers[b'content-length'])))

        def write(stream, message):
            payload = json.dumps(message).encode()
            stream.write(b'Content-Length: %%d\\r\\n\\r\\n' %% len(payload) + payload)
            stream.flush()

        def publish(reply):
            with output:
                write(sys.stdout.buffer, reply)

        def hold(reply):
            while not release.exists():
                time.sleep(.025)
            outcome = release.read_text()
            if outcome == 'FAILED':
                reply.pop('result', None)
                reply['error'] = {'code': -32603, 'message': 'Solve catalog unavailable'}
            elif outcome == 'NO_SOLVER':
                reply.pop('error', None)
                reply['result'] = {'jobs': [{'component': 'other', 'name': 'grade', 'kinds': ['earthwork']}]}
            publish(reply)

        def requests():
            try:
                # A blocked reader must not hold Python's standard input lock at shutdown.
                with os.fdopen(os.dup(sys.stdin.fileno()), 'rb') as source:
                    for request in messages(source):
                        if request.get('method') == 'ae/job/list':
                            pending.add(request['id'])
                        write(child.stdin, request)
            except BrokenPipeError:
                pass
            finally:
                child.terminate()

        # ServeTransport can keep its input pipe open after the Engine closes its output.
        threading.Thread(target=requests, daemon=True).start()
        try:
            for reply in messages(child.stdout):
                if reply.get('id') in pending and 'method' not in reply:
                    threading.Thread(target=hold, args=(reply,), daemon=True).start()
                else:
                    publish(reply)
        finally:
            child.wait()
        sys.exit(child.returncode)
        """
            .formatted(Base64.getEncoder().encodeToString(engine.toString().getBytes(UTF_8))));
    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"));
    return path;
  }

  void release(String outcome) throws IOException {
    var ready = Files.writeString(directory.resolve("ready"), outcome);
    Files.move(ready, directory.resolve("release"));
  }
}
