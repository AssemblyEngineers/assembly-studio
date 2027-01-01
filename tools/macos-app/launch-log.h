// The log each launch of the app writes, shared by the two launchers. A bundle opened from Finder
// has no terminal, so what the process prints goes to a file.
//
// Studio masks private details in its own log, and nothing could mask them here. So once that log
// has started, Studio prints there instead (StudioLog.java). This file keeps what comes before,
// which is why a start failed, and the little that macOS and Java's own machine code print.
#pragma once

#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

// The limits of days and bytes are those of Studio's own log.
enum { RETAINED_LOGS = 10, RETAINED_DAYS = 14, RETAINED_BYTES = 50 * 1000 * 1000 };

static int runtime_log(const struct dirent *entry) {
  const char *name = entry->d_name;
  if (strcmp(name, "runtime-legacy.log") == 0) return 1;
  size_t length = strlen(name);
  if (length < 40 || strncmp(name, "runtime-", 8) != 0 ||
      strcmp(name + length - 4, ".log") != 0 ||
      name[16] != 'T' || name[23] != '.' || name[33] != 'Z' || name[34] != '-')
    return 0;
  for (size_t i = 8; i < length - 4; i++) {
    if (i != 16 && i != 23 && i != 33 && i != 34 && !isdigit((unsigned char)name[i])) return 0;
  }
  return 1;
}

// By time, which the names begin with. The legacy log is from before the names had one.
static int oldest_first(const struct dirent **a, const struct dirent **b) {
  int legacy = (strcmp((*b)->d_name, "runtime-legacy.log") == 0) -
      (strcmp((*a)->d_name, "runtime-legacy.log") == 0);
  return legacy != 0 ? legacy : strcmp((*a)->d_name, (*b)->d_name);
}

static int active_launch(const char *name) {
  const char *last_dash = strrchr(name, '-');
  char *end;
  long pid = strtol(last_dash + 1, &end, 10);
  return pid > 0 && pid <= INT_MAX && strcmp(end, ".log") == 0 &&
      (kill((pid_t)pid, 0) == 0 || errno == EPERM);
}

static void record_latest(const char *latest, const char *directory, const char *name) {
  char temp[PATH_MAX];
  int length = snprintf(temp, sizeof(temp), "%s/.runtime-latest-%ld", directory, (long)getpid());
  if (length < 0 || (size_t)length >= sizeof(temp)) return;
  struct stat existing;
  if (lstat(latest, &existing) == 0 && S_ISREG(existing.st_mode)) {
    char previous[PATH_MAX];
    int n = snprintf(previous, sizeof(previous), "%s/runtime-legacy.log", directory);
    if (n < 0 || (size_t)n >= sizeof(previous) || rename(latest, previous) != 0) return;
  }
  unlink(temp);
  if (symlink(name, temp) == 0) {
    if (rename(temp, latest) != 0) unlink(temp);
  }
}

// Whether a finished launch's log is over a limit, given how many newer ones there are and how much
// they take. Adds its own size to `bytes`.
static int over_limit(const char *path, int newer, long long *bytes) {
  struct stat file;
  if (lstat(path, &file) != 0) return 0;
  *bytes += file.st_size;
  return newer >= RETAINED_LOGS || *bytes > RETAINED_BYTES ||
      time(NULL) - file.st_mtime > RETAINED_DAYS * 24L * 60 * 60;
}

static void rotate(const char *latest, const char *directory, const char *current) {
  char lock_path[PATH_MAX];
  int length = snprintf(lock_path, sizeof(lock_path), "%s/.runtime-rotation", directory);
  if (length < 0 || (size_t)length >= sizeof(lock_path)) return;
  int lock = open(lock_path, O_WRONLY | O_CREAT | O_NOFOLLOW | O_CLOEXEC | O_NONBLOCK, 0600);
  if (lock < 0) return;
  if (flock(lock, LOCK_EX) != 0) {
    close(lock);
    return;
  }
  struct dirent **entries = NULL;
  int count = scandir(directory, &entries, runtime_log, oldest_first);
  if (count > 0) {
    // Keep all active launches as well as the latest finished launches.
    const char *newest = entries[count - 1]->d_name;
    if (strcmp(newest, "runtime-legacy.log") == 0) newest = current;
    record_latest(latest, directory, newest);
    int finished = 0;
    long long bytes = 0;
    for (int i = count - 1; i >= 0; i--) {
      const char *name = entries[i]->d_name;
      if (strcmp(name, newest) == 0 || active_launch(name)) continue;
      char old[PATH_MAX];
      int n = snprintf(old, sizeof(old), "%s/%s", directory, name);
      if (n >= 0 && (size_t)n < sizeof(old) && over_limit(old, finished++, &bytes)) unlink(old);
    }
  }
  for (int i = 0; i < count; i++) free(entries[i]);
  free(entries);
  close(lock);
}

// Sends what this process prints to a new log beside `latest`, a link that then points at it.
static void open_launch_log(const char *latest) {
  char directory[PATH_MAX];
  if (strlcpy(directory, latest, sizeof(directory)) >= sizeof(directory)) return;
  char *slash = strrchr(directory, '/');
  if (slash == NULL || slash == directory) return;
  *slash = 0;
  struct timespec now;
  struct tm utc;
  char time[32];
  if (clock_gettime(CLOCK_REALTIME, &now) != 0 || gmtime_r(&now.tv_sec, &utc) == NULL ||
      strftime(time, sizeof(time), "%Y%m%dT%H%M%S", &utc) == 0) return;
  char name[96];
  snprintf(name, sizeof(name), "runtime-%s.%09ldZ-%ld.log", time, now.tv_nsec, (long)getpid());
  char path[PATH_MAX];
  int length = snprintf(path, sizeof(path), "%s/%s", directory, name);
  if (length < 0 || (size_t)length >= sizeof(path)) return;
  int log = open(path, O_WRONLY | O_APPEND | O_CREAT | O_EXCL | O_CLOEXEC, 0600);
  if (log < 0) return;
  dup2(log, STDOUT_FILENO);
  dup2(log, STDERR_FILENO);
  if (log <= STDERR_FILENO) fcntl(log, F_SETFD, 0);
  if (log > STDERR_FILENO) close(log);
  // Tells Studio that its output goes to this file. The programs Studio starts inherit the variable
  // too, and the process id, which Java keeps, tells them that it isn't meant for them.
  char pid[32];
  snprintf(pid, sizeof(pid), "%ld", (long)getpid());
  setenv("STUDIO_LAUNCH_LOG_PID", pid, 1);
  dprintf(STDERR_FILENO, "Studio launcher pid=%ld utc=%sZ stage=native-entry\n", (long)getpid(), time);
  rotate(latest, directory, name);
}
