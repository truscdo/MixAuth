#!/usr/bin/env bash
# ============================================================
# MixAuth 登录链集成测试聚合脚本（matrix-it.bat 的 POSIX 版本，行为一致）
#   默认同时运行离线注册/登录链与在线预检两层（全 7 个版本）；--offline /
#   --online 只跑其中一层；支持 -j N / --parallel [N] 并发跑多版本
#
# 用法：
#   ./matrix-it.sh                 两层全跑，全 7 个版本
#   ./matrix-it.sh --offline       仅离线注册/登录链
#   ./matrix-it.sh --online        仅在线预检（需要本地 mock sessionserver）
#   ./matrix-it.sh 1.21.5          仅指定版本
#   ./matrix-it.sh -j 2            以 2 并发跑完所有版本
#   ./matrix-it.sh 1.21.5 --offline --tests "*OfflineChainIT*"   额外参数透传 gradlew integrationTest
#
# 环境变量：RCON_PW、RCON_PORT、SPORT、MOCK_PORT、
# JDK25_HOME / JDK21_HOME、JAVA_HOME、GRADLE_EXTRA_ARGS。
# 机器特定配置可放项目根 .env（KEY=VALUE，# 注释），脚本启动时自动加载。
# ============================================================
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
SCRIPT_PATH="${SCRIPT_DIR}/$(basename "$0")"
cd "$SCRIPT_DIR"

usage() {
  cat <<'EOF'
用法:
  ./matrix-it.sh [MC_VERSION] [选项 / --] [Gradle 参数...]

选项:
  --offline            仅运行离线注册/登录链
  --online             仅运行在线预检与在线握手
  -j N, --jobs N       并发执行 version-matrix.txt 中的多个 MC 版本（默认 1）
  --parallel [N]       等同于 --jobs N（省略 N 时默认 2）
  --                   停止解析脚本选项，剩余参数原样透传给 Gradle
  -h, --help           显示此帮助信息

示例:
  ./matrix-it.sh                      串行运行全部版本（保留按版本隔离的增量缓存）
  ./matrix-it.sh 26.3                 仅运行 26.3
  ./matrix-it.sh 26.3 --offline       仅运行 26.3 离线链
  ./matrix-it.sh -j 2                 以 2 并发跑完所有 7 个版本
EOF
}

is_pos_int() {
  [[ "${1:-}" =~ ^[1-9][0-9]{0,8}$ ]]
}

# 加载项目根目录 .env（若存在）：每行 KEY=VALUE，# 开头为注释。
# 已定义的环境变量优先，.env 仅填充缺失项（系统级/命令行设置优先）。
load_env() {
  [[ -f ".env" ]] || return 0
  local key value
  while IFS='=' read -r key value || [[ -n "${key:-}" ]]; do
    # 兼容 CRLF 行尾（Windows 记事本等工具创建的 .env）
    key="${key%$'\r'}"
    value="${value%$'\r'}"
    [[ -z "$key" || "$key" == \#* ]] && continue
    value="${value%\"}"
    value="${value#\"}"
    if [[ -z "${!key:-}" ]]; then
      export "$key=$value"
    fi
  done < .env
}
load_env
ORIG_JAVA_HOME="${JAVA_HOME:-}"

ONLY=""
LAYER=all
JOBS=1
EXTRA=()

while [[ $# -gt 0 ]]; do
  case "$1" in
    --)
      shift
      while [[ $# -gt 0 ]]; do
        EXTRA+=("$1")
        shift
      done
      break
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    --offline)
      LAYER=offline
      shift
      ;;
    --online)
      LAYER=online
      shift
      ;;
    -j|--jobs)
      if [[ $# -lt 2 || -z "${2:-}" ]]; then
        echo "[ERROR] $1 需要一个正整数参数" >&2
        exit 1
      fi
      JOBS="$2"
      shift 2
      ;;
    --jobs=*)
      JOBS="${1#--jobs=}"
      shift
      ;;
    -j*)
      JOBS="${1#-j}"
      shift
      ;;
    --parallel)
      if [[ $# -ge 2 ]] && is_pos_int "${2:-}"; then
        JOBS="$2"
        shift 2
      else
        JOBS=2
        shift
      fi
      ;;
    --parallel=*)
      JOBS="${1#--parallel=}"
      shift
      ;;
    --tests)
      if [[ $# -ge 2 ]]; then
        EXTRA+=("$1" "$2")
        shift 2
      else
        EXTRA+=("$1")
        shift
      fi
      ;;
    -*)
      EXTRA+=("$1")
      shift
      ;;
    *)
      if [[ -z "$ONLY" ]]; then
        ONLY="$1"
      else
        EXTRA+=("$1")
      fi
      shift
      ;;
  esac
done

if ! is_pos_int "$JOBS"; then
  echo "[ERROR] 并发数必须为正整数，当前值: $JOBS" >&2
  exit 1
fi

if [[ "$LAYER" == "offline" ]]; then
  TEST_FILTER=(-Plct.layer=offline)
elif [[ "$LAYER" == "online" ]]; then
  TEST_FILTER=(-Plct.layer=online)
else
  TEST_FILTER=(-Plct.layer=all)
fi

GRADLE_EXTRA=()
if [[ -n "${GRADLE_EXTRA_ARGS:-}" ]]; then
  read -r -a GRADLE_EXTRA <<< "$GRADLE_EXTRA_ARGS"
fi

# 解析 JDK 25 安装路径（不硬编码任何机器特定目录）：
#   1) JDK25_HOME 环境变量（推荐，如 export JDK25_HOME=/path/to/jdk-25）
#   2) JAVA_HOME / 初始 JAVA_HOME（若其 release 文件声明 Java 25）
#   3) 常见安装位置自动探测（/usr/lib/jvm、SDKMAN、/opt 下的 jdk-25*）
#   4) 均未找到 → 报错退出
resolve_jdk25() {
  local d candidate
  if [[ -n "${JDK25_HOME:-}" ]]; then
    if [[ -x "$JDK25_HOME/bin/java" || -x "$JDK25_HOME/bin/java.exe" ]]; then
      JDK25="$JDK25_HOME"
      echo "  使用 JDK 25: $JDK25"
      return 0
    fi
  fi
  for candidate in "${JAVA_HOME:-}" "${ORIG_JAVA_HOME:-}"; do
    if [[ -n "$candidate" && ( -x "$candidate/bin/java" || -x "$candidate/bin/java.exe" ) ]]; then
      if grep -q 'JAVA_VERSION="25' "$candidate/release" 2>/dev/null; then
        JDK25="$candidate"
        echo "  使用 JDK 25: $JDK25"
        return 0
      fi
    fi
  done
  for d in /usr/lib/jvm/jdk-25* "$HOME"/.sdkman/candidates/java/25* /opt/jdk-25*; do
    if [[ -d "$d" && ( -x "$d/bin/java" || -x "$d/bin/java.exe" ) ]]; then
      JDK25="$d"
      echo "  使用 JDK 25: $JDK25"
      return 0
    fi
  done
  echo "[ERROR] 未找到 JDK 25。请设置环境变量 JDK25_HOME 指向 JDK 25 安装目录后重试。" >&2
  exit 1
}

MATCHED=0

it() {
  local mc="$1" neo="$2" pmc="$3" pmap="$4" mrange="$5" java_ver="$6"
  if [[ -n "$ONLY" && "$ONLY" != "$mc" ]]; then return 0; fi
  MATCHED=1

  # 按 version-matrix.txt 的 java 列切换 Gradle 守护进程 JDK（25 需 JDK25_HOME；其余优先 JDK21_HOME，其次初始 JAVA_HOME）。
  if [[ "$java_ver" == "25" ]]; then
    resolve_jdk25
    export JAVA_HOME="$JDK25"
  elif [[ -n "${JDK21_HOME:-}" ]]; then
    export JAVA_HOME="$JDK21_HOME"
  elif [[ -n "$ORIG_JAVA_HOME" ]]; then
    export JAVA_HOME="$ORIG_JAVA_HOME"
  else
    unset JAVA_HOME 2>/dev/null || true
  fi

  echo "=== integrationTest（$LAYER：offline=离线链 / online=在线预检 / all=全部）MC $mc / NeoForge $neo ==="
  local mc_build_dir="build/mc-${mc}"
  local mc_cache_dir=".gradle/project-cache/mc-${mc}"
  rm -rf "$mc_build_dir/reports/integrationTest" "$mc_build_dir/test-results/integrationTest"

  ./gradlew integrationTest --no-configuration-cache \
    --project-cache-dir "$mc_cache_dir" \
    -PversionedBuildDir=true \
    ${TEST_FILTER[@]+"${TEST_FILTER[@]}"} \
    ${EXTRA[@]+"${EXTRA[@]}"} \
    -Pminecraft_version="$mc" \
    -Pneo_version="$neo" \
    -Pparchment_minecraft_version="$pmc" \
    -Pparchment_mappings_version="$pmap" \
    -Pminecraft_version_range="$mrange" \
    ${GRADLE_EXTRA[@]+"${GRADLE_EXTRA[@]}"}
  echo "=== DONE $mc ==="
}

run_parallel() {
  if [[ -n "${SPORT:-}" || -n "${RCON_PORT:-}" || -n "${MOCK_PORT:-}" ]]; then
    echo "[ERROR] 并发模式（-j N）需要动态分配端口，请移除环境变量或 .env 中的 SPORT / RCON_PORT / MOCK_PORT 配置后重试。" >&2
    exit 1
  fi
  export LCT_SERVER_CPUS="${LCT_SERVER_CPUS:-2}"

  local versions=()
  local mc neo pmc pmap mrange java_ver
  while IFS='|' read -r mc neo pmc pmap mrange java_ver || [[ -n "$mc" ]]; do
    mc="${mc%$'\r'}"
    [[ "$mc" == \#* || -z "$mc" ]] && continue
    versions+=("$mc")
  done < version-matrix.txt

  if [[ ${#versions[@]} -eq 0 ]]; then
    echo "[ERROR] version-matrix.txt 未包含任何 MC 版本" >&2
    exit 1
  fi

  local max_jobs=$JOBS
  if [[ $max_jobs -gt ${#versions[@]} ]]; then
    max_jobs=${#versions[@]}
  fi

  local child_args=()
  if [[ "$LAYER" == "offline" ]]; then
    child_args+=(--offline)
  elif [[ "$LAYER" == "online" ]]; then
    child_args+=(--online)
  fi
  child_args+=(--no-daemon)
  if [[ ${#EXTRA[@]} -gt 0 ]]; then
    child_args+=("${EXTRA[@]}")
  fi

  echo "=== 并发执行 integrationTest (并发度: ${max_jobs}, 版本: ${versions[*]}) ==="
  local all_start
  all_start="$(date +%s)"

  local run_pids=()
  local run_vers=()
  local run_logs=()
  local run_starts=()

  local res_vers=()
  local res_codes=()
  local res_secs=()
  local res_logs=()

  cleanup_children() {
    local p
    for p in ${run_pids[@]+"${run_pids[@]}"}; do
      if kill -0 "$p" 2>/dev/null; then
        kill -TERM "$p" 2>/dev/null || true
      fi
    done
    sleep 1
    for p in ${run_pids[@]+"${run_pids[@]}"}; do
      if kill -0 "$p" 2>/dev/null; then
        kill -KILL "$p" 2>/dev/null || true
      fi
    done
  }
  trap 'cleanup_children; exit 130' INT
  trap 'cleanup_children; exit 143' TERM

  local idx=0
  while [[ $idx -lt ${#versions[@]} || ${#run_pids[@]} -gt 0 ]]; do
    while [[ $idx -lt ${#versions[@]} && ${#run_pids[@]} -lt $max_jobs ]]; do
      local ver="${versions[$idx]}"
      idx=$((idx + 1))
      local mc_dir="build/mc-${ver}"
      mkdir -p "$mc_dir"
      local log="${mc_dir}/matrix-it.log"
      local start_ts
      start_ts="$(date +%s)"
      "$SCRIPT_PATH" "$ver" ${child_args[@]+"${child_args[@]}"} > "$log" 2>&1 &
      local pid=$!
      echo "[START] MC ${ver} (pid=${pid}, log=build/mc-${ver}/matrix-it.log)"
      run_pids+=("$pid")
      run_vers+=("$ver")
      run_logs+=("$log")
      run_starts+=("$start_ts")
    done

    sleep 0.25 2>/dev/null || sleep 1

    local next_pids=()
    local next_vers=()
    local next_logs=()
    local next_starts=()
    local i
    for ((i=0; i<${#run_pids[@]}; i++)); do
      local pid="${run_pids[$i]}"
      local ver="${run_vers[$i]}"
      local log="${run_logs[$i]}"
      local st="${run_starts[$i]}"
      if kill -0 "$pid" 2>/dev/null; then
        next_pids+=("$pid")
        next_vers+=("$ver")
        next_logs+=("$log")
        next_starts+=("$st")
      else
        local code=0
        set +e
        wait "$pid"
        code=$?
        set -e
        local now
        now="$(date +%s)"
        local sec=$((now - st))
        if [[ $code -eq 0 ]]; then
          echo "[PASS]  MC ${ver} (${sec}s)"
        else
          echo "[FAIL]  MC ${ver} exit=${code} (${sec}s)"
        fi
        res_vers+=("$ver")
        res_codes+=("$code")
        res_secs+=("$sec")
        res_logs+=("$log")
      fi
    done
    run_pids=(${next_pids[@]+"${next_pids[@]}"})
    run_vers=(${next_vers[@]+"${next_vers[@]}"})
    run_logs=(${next_logs[@]+"${next_logs[@]}"})
    run_starts=(${next_starts[@]+"${next_starts[@]}"})
  done

  trap - INT TERM

  local all_end
  all_end="$(date +%s)"
  local total_sec=$((all_end - all_start))
  echo "=== 并发执行汇总 (总墙钟: ${total_sec}s) ==="
  local any_failed=0
  local i
  for ((i=0; i<${#res_vers[@]}; i++)); do
    local st_text="PASS"
    if [[ ${res_codes[$i]} -ne 0 ]]; then
      st_text="FAIL(${res_codes[$i]})"
      any_failed=1
    fi
    echo "  ${res_vers[$i]} : ${st_text} - ${res_secs[$i]}s (log: build/mc-${res_vers[$i]}/matrix-it.log)"
  done

  if [[ $any_failed -ne 0 ]]; then
    for ((i=0; i<${#res_vers[@]}; i++)); do
      if [[ ${res_codes[$i]} -ne 0 ]]; then
        echo "--- ${res_vers[$i]} 失败日志末尾 40 行 (${res_logs[$i]}) ---"
        if [[ -f "${res_logs[$i]}" ]]; then
          tail -n 40 "${res_logs[$i]}" || true
        fi
      fi
    done
    exit 1
  fi
}

if [[ -z "$ONLY" && $JOBS -gt 1 ]]; then
  run_parallel
  exit 0
fi

# 版本矩阵单一数据源：version-matrix.txt（mc|neo|parchmentMc|parchmentMap|mcRange|java）
while IFS='|' read -r mc neo pmc pmap mrange java_ver || [[ -n "$mc" ]]; do
  mc="${mc%$'\r'}"
  neo="${neo%$'\r'}"
  pmc="${pmc%$'\r'}"
  pmap="${pmap%$'\r'}"
  mrange="${mrange%$'\r'}"
  java_ver="${java_ver%$'\r'}"
  [[ "$mc" == \#* || -z "$mc" ]] && continue
  it "$mc" "$neo" "$pmc" "$pmap" "$mrange" "$java_ver"
done < version-matrix.txt

if [[ -n "$ONLY" && "$MATCHED" -eq 0 ]]; then
  echo "[ERROR] 未在 version-matrix.txt 中找到版本: $ONLY" >&2
  exit 1
fi
