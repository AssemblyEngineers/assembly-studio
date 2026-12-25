#!/bin/sh
# Ends what a run of queuedTest started when Gradle goes away without doing so, as it does after
# `gradlew --stop`. Gradle writes what it starts to this script's input, and "done" when it has
# cleaned up itself. The input ends without a "done" only when Gradle is gone.
trap '' HUP INT TERM
processes= sockets= mount= device=
while read -r what which; do
  case $what in
    done) exit ;;
    process) processes="$processes $which" ;;
    ended)
      # The system can give the number to another program.
      left=
      for process in $processes; do [ "$process" = "$which" ] || left="$left $process"; done
      processes=$left ;;
    # Only what a run makes is ever removed.
    folder)
      case $which in
        /tmp/aeh*) sockets=$which ;;
        */studio-tests*) mount=$which ;;
      esac ;;
    disk) device=$which ;;
  esac
done
for process in $processes; do
  pkill -KILL -P "$process"
  kill -KILL "$process"
done
[ -z "$mount" ] || /bin/sh "$(dirname "$0")/remove-disk.sh" "$mount" "$device"
[ -z "$sockets" ] || rm -rf "$sockets"
