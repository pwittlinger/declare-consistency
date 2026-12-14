#!/usr/bin/env bash
# Builds MightyPPL (https://github.com/hsimho/MightyPPL), an MITL-with-past to timed automata
# translator with a built-in emptiness check, on Linux (also WSL). No root needed.
#
# Needs: g++ (C++20), make, git, curl, tar, perl, Java >= 11 (for the ANTLR tool).
# CMake >= 3.17, the Boost headers and the ANTLR jar are downloaded if not found.
#
#   MITL_HOME   work/install directory (default ~/mitl)
#   BOOST_ROOT  Boost headers to use (default: /usr/include if boost is installed, else downloaded)
#   JOBS        parallel build jobs (default nproc)
#
# Result: $MITL_HOME/MightyPPL/build/mitppl
set -euo pipefail

MITL_HOME=${MITL_HOME:-$HOME/mitl}
JOBS=${JOBS:-$(nproc)}
TOOLS=$MITL_HOME/tools

# Pinned versions (MightyPPL paper, Sec. 5.1, plus the repository head this was tested with)
MIGHTYPPL_COMMIT=6cc1631020551d9cb05317b539cfadbebd0a99cf
BUDDY_COMMIT=5aca063a4b2e90352480f3dd24daeb6dbefa2d33
MONITAAL_COMMIT=4bbf3cc1b199c881e99e0d7f71dffefd969c13a2
PARDIBAAL_COMMIT=1c8f7c2f64cd2febe0d7874862c768d627998d31
PUGIXML_TAG=v1.14
ANTLR_VERSION=4.13.1
CMAKE_VERSION=3.31.6
BOOST_VERSION=1.86.0

mkdir -p "$TOOLS"
cd "$MITL_HOME"

# --- tools -----------------------------------------------------------------------------------
if command -v cmake >/dev/null && cmake --version | head -1 | awk '{split($3,v,"."); exit !(v[1]>3 || (v[1]==3 && v[2]>=17))}'; then
  CMAKE=$(command -v cmake)
else
  if [ ! -x "$TOOLS/cmake/bin/cmake" ]; then
    echo ">> downloading CMake $CMAKE_VERSION"
    curl -4 -fsSL -o "$TOOLS/cmake.tgz" "https://github.com/Kitware/CMake/releases/download/v$CMAKE_VERSION/cmake-$CMAKE_VERSION-linux-x86_64.tar.gz"
    mkdir -p "$TOOLS/cmake" && tar -xzf "$TOOLS/cmake.tgz" -C "$TOOLS/cmake" --strip-components=1 && rm "$TOOLS/cmake.tgz"
  fi
  CMAKE=$TOOLS/cmake/bin/cmake
fi
echo ">> using $($CMAKE --version | head -1)"

if [ -z "${BOOST_ROOT:-}" ]; then
  if [ -f /usr/include/boost/version.hpp ]; then
    BOOST_ROOT=/usr
  else
    if [ ! -f "$TOOLS/boost/boost/version.hpp" ]; then
      echo ">> downloading Boost $BOOST_VERSION headers"
      curl -4 -fsSL -o "$TOOLS/boost.tgz" "https://archives.boost.io/release/$BOOST_VERSION/source/boost_${BOOST_VERSION//./_}.tar.gz"
      mkdir -p "$TOOLS/boost" && tar -xzf "$TOOLS/boost.tgz" -C "$TOOLS/boost" --strip-components=1 "boost_${BOOST_VERSION//./_}/boost" && rm "$TOOLS/boost.tgz"
    fi
    BOOST_ROOT=$TOOLS/boost
  fi
fi
BOOST_INCLUDE=$BOOST_ROOT
[ -d "$BOOST_ROOT/include/boost" ] && BOOST_INCLUDE=$BOOST_ROOT/include
echo ">> using Boost headers in $BOOST_INCLUDE"

ANTLR_JAR=$TOOLS/antlr-$ANTLR_VERSION-complete.jar
if [ ! -f "$ANTLR_JAR" ]; then
  echo ">> downloading ANTLR $ANTLR_VERSION"
  curl -4 -fsSL -o "$ANTLR_JAR" "https://repo1.maven.org/maven2/org/antlr/antlr4/$ANTLR_VERSION/antlr4-$ANTLR_VERSION-complete.jar"
fi
java -version 2>&1 | head -1

# The dependencies' CMake files use git@github.com: URLs; rewrite them to https for this build only.
export GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=url.https://github.com/.insteadOf GIT_CONFIG_VALUE_0=git@github.com:

LOG=$MITL_HOME/build.log
: > "$LOG"
quiet() { # run a command, keep its output in $LOG, show the end of it on failure
  if ! "$@" >>"$LOG" 2>&1; then
    echo "!! failed: $*" >&2
    # in a parallel build the first error is more useful than the last lines
    grep -m 3 -A 6 -E "error:|Error at|Unknown CMake command" "$LOG" >&2 || tail -n 40 "$LOG" >&2
    echo "!! full log: $LOG" >&2
    exit 1
  fi
}

checkout() { # repo dir commit
  [ -d "$2/.git" ] || git clone -q "$1" "$2"
  git -C "$2" fetch -q origin || true
  git -C "$2" checkout -q -f "$3"
}

# --- MoniTAal (with PARDIBAAL and pugixml) ---------------------------------------------------
checkout https://github.com/DEIS-Tools/MoniTAal.git "$MITL_HOME/MoniTAal" "$MONITAAL_COMMIT"
cd "$MITL_HOME/MoniTAal"
perl -0pi -e "s#(GIT_REPOSITORY [^\n]*PARDIBAAL\.git\s*\n\s*GIT_TAG )main#\${1}$PARDIBAAL_COMMIT#" CMakeLists.txt
grep -q "GIT_TAG $PUGIXML_TAG" CMakeLists.txt || perl -0pi -e "s#(GIT_REPOSITORY [^\n]*pugixml\.git)#\${1}\n    GIT_TAG $PUGIXML_TAG#" CMakeLists.txt
echo ">> building MoniTAal"
quiet "$CMAKE" -Wno-dev -S . -B build -DCMAKE_BUILD_TYPE=Release -DBOOST_ROOT="$BOOST_ROOT" -DBoost_INCLUDE_DIR="$BOOST_INCLUDE" \
  -DCMAKE_INSTALL_PREFIX="$MITL_HOME/MightyPPL-deps/monitaal" -DCMAKE_CXX_FLAGS="-I$BOOST_INCLUDE"
# (MoniTAal finds Boost but never adds its include directory, so it only works with Boost in /usr/include.)
# MoniTAal's library only declares a dependency on pardibaal, not on pugixml, so a parallel build
# can compile Parser.cpp before pugixml.hpp is installed. Build both external projects first.
quiet "$CMAKE" --build build -j "$JOBS" --target pugixml pardibaal
quiet "$CMAKE" --build build -j "$JOBS"
quiet "$CMAKE" --install build
MONITAAL_EXTERNAL=$MITL_HOME/MoniTAal/build/external

# --- MightyPPL -------------------------------------------------------------------------------
checkout https://github.com/hsimho/MightyPPL.git "$MITL_HOME/MightyPPL" "$MIGHTYPPL_COMMIT"
checkout https://github.com/SSoelvsten/buddy "$MITL_HOME/MightyPPL/external/buddy" "$BUDDY_COMMIT"
cd "$MITL_HOME/MightyPPL"
# Use the MoniTAal built above instead of fetching it, a fixed ANTLR runtime matching the jar, and our jar.
perl -0pi -e 's#ExternalProject_add\(monitaal.*?\n\)\n##s' CMakeLists.txt
perl -pi -e "s#^set\(ANTLR_EXECUTABLE .*#set(ANTLR_EXECUTABLE $ANTLR_JAR)#" CMakeLists.txt
perl -pi -e "s/^# set\(ANTLR4_TAG .*/set(ANTLR4_TAG $ANTLR_VERSION)/" CMakeLists.txt
perl -pi -e "s#\\$\\{EXTERNAL_INSTALL_LOCATION\\}/monitaal#$MITL_HOME/MightyPPL-deps/monitaal#g" CMakeLists.txt
perl -pi -e "s#\\$\\{CMAKE_CURRENT_SOURCE_DIR\\}/build/monitaal-prefix/src/monitaal-build/external#$MONITAAL_EXTERNAL#g" CMakeLists.txt
echo ">> building MightyPPL (first build also compiles the ANTLR C++ runtime)"
# BUDDY_EXAMPLES=OFF: BuDDy's example programs need flex and bison, mitppl does not.
quiet "$CMAKE" -Wno-dev -S . -B build -DCMAKE_BUILD_TYPE=Release -DBUDDY_EXAMPLES=OFF \
  -DCMAKE_CXX_FLAGS="-I$BOOST_INCLUDE -I$MITL_HOME/MoniTAal/include"
# The ANTLR runtime first (same reason as above: its headers must exist before the parser compiles).
quiet "$CMAKE" --build build -j "$JOBS" --target antlr4_runtime-build_static
quiet "$CMAKE" --build build -j "$JOBS" --target mitppl
echo ">> built $MITL_HOME/MightyPPL/build/mitppl"
