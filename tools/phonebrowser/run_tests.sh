#!/usr/bin/env bash
# Phone browser tests, run by build.sh before every bundle build
# and standalone from the repo root. Fails loud, no silent skip.
set -euo pipefail
cd "$(dirname "$0")/../.."

echo "=== phone browser regression guard ==="
python3 tools/phonebrowser/regression_check.py

echo "=== phone browser session logic unit tests ==="
rm -rf build/phonebrowser-tests
mkdir -p build/phonebrowser-tests
javac --release 11 -d build/phonebrowser-tests \
  tools/phonebrowser/src/luvztroy/muse/phonebrowser/PhoneBrowserSessionLogic.java \
  tools/phonebrowser/tests/PhoneBrowserSessionLogicTest.java
java -cp build/phonebrowser-tests \
  luvztroy.muse.phonebrowser.PhoneBrowserSessionLogicTest

echo "=== phone browser recovery logic unit tests ==="
javac --release 11 -d build/phonebrowser-tests \
  tools/phonebrowser/src/luvztroy/muse/phonebrowser/PhoneBrowserRecoveryLogic.java \
  tools/phonebrowser/tests/PhoneBrowserRecoveryLogicTest.java
java -cp build/phonebrowser-tests \
  luvztroy.muse.phonebrowser.PhoneBrowserRecoveryLogicTest

echo "=== phone browser identity logic unit tests ==="
javac --release 11 -d build/phonebrowser-tests \
  tools/phonebrowser/src/luvztroy/muse/phonebrowser/PhoneBrowserIdentityLogic.java \
  tools/phonebrowser/tests/PhoneBrowserIdentityLogicTest.java
java -cp build/phonebrowser-tests \
  luvztroy.muse.phonebrowser.PhoneBrowserIdentityLogicTest

echo "=== phone browser challenge logic unit tests ==="
javac --release 11 -d build/phonebrowser-tests \
  tools/phonebrowser/src/luvztroy/muse/phonebrowser/PhoneBrowserChallengeLogic.java \
  tools/phonebrowser/tests/PhoneBrowserChallengeLogicTest.java
java -cp build/phonebrowser-tests \
  luvztroy.muse.phonebrowser.PhoneBrowserChallengeLogicTest

echo "all phone browser tests pass"
