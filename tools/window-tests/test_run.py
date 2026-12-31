"""Exercise the interrupt filter against a synthetic process list, without a VM."""

import subprocess
import unittest

from run import RUN_PROCESSES


class InterruptTest(unittest.TestCase):
    def test_only_our_client_and_workers(self):
        processes = """10 /jdk/bin/java -jar /studio/gradle/wrapper/gradle-wrapper.jar -PstudioWindowRun=abc :app:test
11 java -Dstudio.windowRun=abc worker.org.gradle.process.internal.worker.GradleWorkerMain
12 java -Dstudio.windowRun=abc org.assemblyengine.studio.capture.WorkspaceCapture
13 java -Dstudio.windowRun=abc org.assemblyengine.studio.capture.Walkthroughs
14 java -jar /studio/gradle/wrapper/gradle-wrapper.jar -PstudioWindowRun=abcd :app:test
15 java -jar /studio/gradle/wrapper/gradle-wrapper.jar :app:test
16 java -Dstudio.windowRun=abcd worker.org.gradle.process.internal.worker.GradleWorkerMain
17 java -Dstudio.windowRun=abc org.gradle.launcher.daemon.bootstrap.GradleDaemon
18 java -jar unrelated.jar -PstudioWindowRun=abc
19 sh -c java -jar gradle-wrapper.jar -PstudioWindowRun=abc
20 java -jar gradle-wrapper.jar -Dstudio.windowRun=abc
21 java -PstudioWindowRun=abc worker.org.gradle.process.internal.worker.GradleWorkerMain
"""
        result = subprocess.run(
            ["awk", "-v", "token=abc", RUN_PROCESSES],
            input=processes,
            capture_output=True,
            text=True,
            check=True,
        )
        self.assertEqual(["10", "11", "12", "13"], result.stdout.splitlines())


if __name__ == "__main__":
    unittest.main()
