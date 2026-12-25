#!/bin/sh
# Removes the memory disk of a run of queuedTest: remove-disk.sh FOLDER [DEVICE]
# FOLDER is where the disk is mounted, and its name is the volume's, so no other disk answers to it.
# The system gives a device number to another disk once this one is ejected. DEVICE is therefore only
# for a disk that has no volume yet, and is used only while nothing is on it.
folder=$1 device=$2
blank() {
  about=$(diskutil info "$1") || return 1
  case $about in *"APFS Container"*) return 1 ;; esac
  echo "$about" | grep -q 'Content (IOContent): *None' &&
    echo "$about" | grep -q 'Volume Name: *Not applicable (no file system)'
}
detach() {
  hdiutil detach "$folder" -force && return
  hdiutil detach "/Volumes/$(basename "$folder")" -force && return
  [ -n "$device" ] && blank "$device" && hdiutil detach "$device"
}
detach
detached=$?
# The command that was making the volume may still be at work.
tries=0
while [ $detached -ne 0 ] && [ -n "$device" ] && [ $tries -lt 10 ]; do
  sleep 1
  tries=$((tries + 1))
  detach
  detached=$?
done
rmdir "$folder"
exit $detached
