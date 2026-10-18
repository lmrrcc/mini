#!/bin/sh
set -eu

language=${1:-}
if [ "$language" != c ] && [ "$language" != cxx ]; then
  echo "usage: mutate-native.sh c|cxx" >&2
  exit 2
fi

find_executable() {
  name=$1
  saved_ifs=$IFS
  IFS=:
  paths=$PATH:/usr/bin:/usr/local/bin:/opt/homebrew/bin
  for dir in $paths; do
    if [ -n "$dir" ] && [ -x "$dir/$name" ]; then
      IFS=$saved_ifs
      printf '%s\n' "$dir/$name"
      return 0
    fi
  done
  IFS=$saved_ifs
  return 1
}

find_plugin() {
  version=$1
  if [ -n "$version" ]; then
    names="mull-ir-frontend-$version"
  else
    names="mull-ir-frontend"
  fi
  for name in $names; do
    for dir in /usr/lib /usr/local/lib /opt/homebrew/lib /usr/lib/llvm-$version/lib /usr/lib/llvm$version/lib; do
      if [ -f "$dir/$name" ]; then
        printf '%s\n' "$dir/$name"
        return 0
      fi
    done
    if [ -n "$version" ]; then
      for file in /opt/homebrew/opt/mull@"$version"/lib/"$name" /usr/local/opt/mull@"$version"/lib/"$name" /opt/homebrew/Cellar/mull@"$version"/*/lib/"$name"; do
        if [ -f "$file" ]; then
          printf '%s\n' "$file"
          return 0
        fi
      done
    fi
  done
  if [ -z "$version" ]; then
    for file in /usr/lib/mull-ir-frontend* /usr/local/lib/mull-ir-frontend* /opt/homebrew/lib/mull-ir-frontend*; do
      if [ -f "$file" ]; then
        printf '%s\n' "$file"
        return 0
      fi
    done
  fi
  return 1
}

runner=
version=
n=23
while [ "$n" -ge 15 ]; do
  if found=$(find_executable "mull-runner-$n"); then
    runner=$found
    version=$n
    break
  fi
  n=$((n - 1))
done
if [ -z "$runner" ]; then
  if found=$(find_executable mull-runner); then
    runner=$found
  fi
fi
if [ -z "$runner" ]; then
  echo "mull-runner is not installed" >&2
  exit 1
fi
plugin=$(find_plugin "$version" || true)
if [ -z "$plugin" ]; then
  echo "mull-ir-frontend pass plugin is not installed" >&2
  exit 1
fi
if [ "$language" = c ]; then
  tool=clang
  compiler_flag=CMAKE_C_COMPILER
else
  tool=clang++
  compiler_flag=CMAKE_CXX_COMPILER
fi
compiler=
if [ -n "$version" ]; then
  compiler=$(find_executable "$tool-$version" || true)
fi
if [ -z "$compiler" ]; then
  compiler=$(find_executable "$tool" || true)
fi
if [ -z "$compiler" ]; then
  echo "clang matching Mull is not installed" >&2
  exit 1
fi
cmake -S . -B build/mutation -DCMAKE_BUILD_TYPE=Debug -D"$compiler_flag=$compiler" -DCHERRY_TEST_MUTATION=ON -DCHERRY_TEST_MULL_PLUGIN="$plugin"
cmake --build build/mutation --target native-tests
exec "$runner" ./build/mutation/native-tests
