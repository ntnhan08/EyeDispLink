#!/usr/bin/env bash
# =============================================================================
# EyeDispLink — build.sh
# Builds and tests both Android and Windows projects.
# Usage:
#   ./scripts/build.sh               # build + test both
#   ./scripts/build.sh android       # Android only
#   ./scripts/build.sh windows       # Windows only
#   ./scripts/build.sh android test  # Android test only
# =============================================================================

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
ANDROID_DIR="$ROOT/android-app"
WINDOWS_DIR="$ROOT/windows-app"

# ANSI colours
GREEN='\033[0;32m'
RED='\033[0;31m'
YELLOW='\033[1;33m'
CYAN='\033[0;36m'
NC='\033[0m'

log_step() { echo -e "${CYAN}▶ $1${NC}"; }
log_ok()   { echo -e "${GREEN}✓ $1${NC}"; }
log_err()  { echo -e "${RED}✗ $1${NC}"; exit 1; }
log_warn() { echo -e "${YELLOW}⚠ $1${NC}"; }

TARGET="${1:-all}"
ACTION="${2:-all}"

# ─── Android ──────────────────────────────────────────────────────────────────

build_android() {
    log_step "Android: building..."
    cd "$ANDROID_DIR"

    if [[ ! -f "gradlew" ]]; then
        log_warn "gradlew not found — run gradle wrapper setup first"
        return 0
    fi

    chmod +x gradlew

    if [[ "$ACTION" == "test" ]]; then
        ./gradlew test --stacktrace || log_err "Android tests failed"
        log_ok "Android tests passed"
    else
        ./gradlew build --stacktrace || log_err "Android build failed"
        log_ok "Android build passed"
        ./gradlew test --stacktrace || log_err "Android tests failed"
        log_ok "Android tests passed"
        ./gradlew lint || log_warn "Android lint warnings (non-blocking)"
    fi
}

# ─── Windows ──────────────────────────────────────────────────────────────────

build_windows() {
    log_step "Windows: building..."
    cd "$WINDOWS_DIR"

    if ! command -v dotnet &> /dev/null; then
        log_warn "dotnet not found — skipping Windows build"
        return 0
    fi

    if [[ "$ACTION" == "test" ]]; then
        dotnet test --configuration Release --no-build \
            --logger "trx;LogFileName=test-results.trx" \
            || log_err "Windows tests failed"
        log_ok "Windows tests passed"
    else
        dotnet build EyeDispLink.sln --configuration Release \
            || log_err "Windows build failed"
        log_ok "Windows build passed"

        dotnet test EyeDispLink.sln --configuration Release \
            --logger "trx;LogFileName=test-results.trx" \
            || log_err "Windows tests failed"
        log_ok "Windows tests passed"
    fi
}

# ─── Proto validation ─────────────────────────────────────────────────────────

validate_proto() {
    log_step "Validating proto definition..."
    PROTO="$ROOT/shared/proto/eyelink.proto"
    if [[ ! -f "$PROTO" ]]; then
        log_err "Proto file missing: $PROTO"
    fi

    if command -v protoc &> /dev/null; then
        protoc --proto_path="$ROOT/shared/proto" \
               --descriptor_set_out=/dev/null \
               "$PROTO" \
               && log_ok "Proto syntax valid" \
               || log_err "Proto validation failed"
    else
        log_warn "protoc not found — skipping proto validation"
    fi
}

# ─── Main ─────────────────────────────────────────────────────────────────────

echo ""
echo "════════════════════════════════════════"
echo "  EyeDispLink Build Script"
echo "  Target: $TARGET | Action: $ACTION"
echo "════════════════════════════════════════"
echo ""

validate_proto

case "$TARGET" in
    android) build_android ;;
    windows) build_windows ;;
    all)
        build_android
        build_windows
        ;;
    *) echo "Unknown target: $TARGET"; exit 1 ;;
esac

echo ""
echo -e "${GREEN}════════════════════════════════════════${NC}"
echo -e "${GREEN}  All builds complete ✓${NC}"
echo -e "${GREEN}════════════════════════════════════════${NC}"
