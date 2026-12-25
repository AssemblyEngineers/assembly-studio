#!/bin/sh
# Ends what a run of queuedTest started when Gradle goes away without doing so, as it does after
# `gradlew --stop`. Gradle writes what it starts to this script's input, and "done" when it has
# cleaned up itself. The input ends without a "done" only when Gradle is gone.
trap '' HUP INT TERM
processes= folders= disk=
while read -r what which; do
  case $what in
    done) exit ;;
    process) processes="$processes $which" ;;
    ended)
      # The system can give the number to another program.
      left=
      for process in $processes; do [ "$process" = "$which" ] || left="$left $process"; done
      processes=$left ;;
    folder) folders="$folders $which" ;;
    disk) disk=$which ;;
  esac
done
for process in $processes; do
  pkill -KILL -P "$process"
  kill -KILL "$process"
done
[ -z "$disk" ] || hdiutil detach "$disk" -force
for folder in $folders; do rm -rf "$folder"; done
