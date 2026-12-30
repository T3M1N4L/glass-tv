#!/bin/sh
# Puts back everything install.sh or phone.py changed. The TV itself remembers what that was.
set -eu
cd "$(dirname "$0")"
. tools/connect.sh
tv "sh $DIR/run.sh undo"
