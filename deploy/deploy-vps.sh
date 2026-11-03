#!/usr/bin/env bash
# Entry point used by Actions and by an explicitly approved operator.
# DEPLOY_CONFIG is a private VPS-local configuration file, never sourced as shell.
set -Eeuo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
exec python3 -B "$SCRIPT_DIR/deploy_backend.py"
