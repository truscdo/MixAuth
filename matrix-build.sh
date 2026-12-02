#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

load_env() {
  [[ -f .env ]] || return 0
  while IFS='=' read -r key val || [[ -n "${key:-}" ]]; do
    key="${key%$'\r'}"
    val="${val%$'\r'}"
    [[ -z "${key//[[:space:]]/}" || "$key" =~ ^[[:space:]]*# ]] && continue
    [[ "$key" =~ ^[A-Za-z_][A-Za-z0-9_]*$ ]] || continue
    if [[ "$val" == \"*\" && ${#val} -ge 2 ]]; then
      val="${val:1:${#val}-2}"
    fi
    if [[ -z "${!key+x}" ]]; then
      export "$key=$val"
    fi
  done < .env
}

usage() {
  cat <<'EOF'
Usage: ./matrix-build.sh [OPTIONS] [MC_VERSION]

Build MixAuth jars for all (or a single) Minecraft version in version-matrix.txt
and archive artifacts into the flat dist/ directory.

Options:
  -v, --version <ver>   Override mod_version (-Pmod_version=<ver>)
  --no-daemon           Pass --no-daemon to Gradle
  -h, --help            Show this help message and exit
EOF
}

load_env

MOD_VERSION="${MOD_VERSION:-}"
NO_DAEMON=0
ONLY=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    -v|--version)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "[ERROR] Missing value for $1" >&2
        exit 1
      fi
      MOD_VERSION="$2"
      shift 2
      ;;
    --no-daemon)
      NO_DAEMON=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    -*)
      echo "[ERROR] Unknown option: $1" >&2
      usage >&2
      exit 1
      ;;
    *)
      if [[ -n "$ONLY" ]]; then
        echo "[ERROR] Unexpected extra argument: $1" >&2
        usage >&2
        exit 1
      fi
      ONLY="$1"
      shift
      ;;
  esac
done

ORIG_JAVA_HOME="${JAVA_HOME:-}"

has_java_bin() {
  local dir="$1"
  [[ -n "$dir" ]] && [[ -x "$dir/bin/java" || -x "$dir/bin/java.exe" ]]
}

is_jdk25_dir() {
  local dir="$1"
  has_java_bin "$dir" && [[ -f "$dir/release" ]] && grep -q 'JAVA_VERSION="25' "$dir/release"
}

resolve_jdk25() {
  JDK25=""
  if [[ -n "${JDK25_HOME:-}" ]] && has_java_bin "$JDK25_HOME"; then
    JDK25="$JDK25_HOME"
  elif is_jdk25_dir "${JAVA_HOME:-}"; then
    JDK25="$JAVA_HOME"
  elif is_jdk25_dir "$ORIG_JAVA_HOME"; then
    JDK25="$ORIG_JAVA_HOME"
  else
    local candidate
    for candidate in /usr/lib/jvm/*25* "$HOME"/.sdkman/candidates/java/25* /opt/jdk-25* /Library/Java/JavaVirtualMachines/*25*/Contents/Home; do
      if [[ -d "$candidate" ]] && has_java_bin "$candidate"; then
        JDK25="$candidate"
        break
      fi
    done
  fi

  if [[ -z "$JDK25" ]]; then
    echo "[ERROR] JDK 25 not found. Set JDK25_HOME to a JDK 25 installation." >&2
    return 1
  fi
  echo "  Using JDK 25: $JDK25"
}

chmod +x gradlew

expected_count=0
built_count=0

while IFS='|' read -r mc neo pmc pmap mc_range java_ver || [[ -n "${mc:-}" ]]; do
  mc="${mc%$'\r'}"
  neo="${neo%$'\r'}"
  pmc="${pmc%$'\r'}"
  pmap="${pmap%$'\r'}"
  mc_range="${mc_range%$'\r'}"
  java_ver="${java_ver%$'\r'}"
  [[ -z "$mc" || "$mc" == \#* ]] && continue
  if [[ -n "$ONLY" && "$ONLY" != "$mc" ]]; then
    continue
  fi

  expected_count=$((expected_count + 1))

  if [[ "$java_ver" == "25" ]]; then
    resolve_jdk25
    export JAVA_HOME="$JDK25"
  elif [[ -n "${JDK21_HOME:-}" ]]; then
    export JAVA_HOME="$JDK21_HOME"
  elif [[ -n "$ORIG_JAVA_HOME" ]]; then
    export JAVA_HOME="$ORIG_JAVA_HOME"
  else
    unset JAVA_HOME
  fi

  echo "=== Building MixAuth${MOD_VERSION:+ $MOD_VERSION} for MC $mc / NeoForge $neo (Java $java_ver) ==="

  mc_build_dir="build/mc-${mc}"
  mc_cache_dir=".gradle/project-cache/mc-${mc}"

  gradle_args=(
    assemble
    --no-configuration-cache
    --project-cache-dir "$mc_cache_dir"
    -PversionedBuildDir=true
    "-Pminecraft_version=$mc"
    "-Pneo_version=$neo"
    "-Pparchment_minecraft_version=$pmc"
    "-Pparchment_mappings_version=$pmap"
    "-Pminecraft_version_range=$mc_range"
  )
  if [[ "$NO_DAEMON" -eq 1 ]]; then
    gradle_args+=(--no-daemon)
  fi
  if [[ -n "$MOD_VERSION" ]]; then
    gradle_args+=("-Pmod_version=$MOD_VERSION")
  fi
  if [[ -n "${GRADLE_EXTRA_ARGS:-}" ]]; then
    read -r -a extra_args <<< "$GRADLE_EXTRA_ARGS"
    gradle_args+=("${extra_args[@]}")
  fi

  ./gradlew "${gradle_args[@]}"

  mkdir -p dist
  rm -f dist/mixauth-"${mc}"-*.jar

  if [[ -n "$MOD_VERSION" ]]; then
    jar="${mc_build_dir}/libs/mixauth-${mc}-${MOD_VERSION}.jar"
    if [[ ! -f "$jar" ]]; then
      echo "[ERROR] Expected jar not found: $jar" >&2
      exit 1
    fi
    cp -f "$jar" "dist/"
    ls -lh "dist/mixauth-${mc}-${MOD_VERSION}.jar"
  else
    shopt -s nullglob
    jars=("${mc_build_dir}/libs/mixauth-${mc}"-*.jar)
    shopt -u nullglob
    if [[ ${#jars[@]} -eq 0 ]]; then
      echo "[ERROR] No jars matching ${mc_build_dir}/libs/mixauth-${mc}-*.jar" >&2
      exit 1
    fi
    for jar in "${jars[@]}"; do
      cp -f "$jar" "dist/"
      ls -lh "dist/$(basename "$jar")"
    done
  fi

  built_count=$((built_count + 1))
done < version-matrix.txt

if [[ -n "$ONLY" && "$built_count" -eq 0 ]]; then
  echo "[ERROR] Version '$ONLY' not found in version-matrix.txt" >&2
  exit 1
fi

if [[ "$expected_count" -le 0 || "$built_count" -ne "$expected_count" ]]; then
  echo "[ERROR] Matrix build count mismatch: built=$built_count expected=$expected_count" >&2
  exit 1
fi
