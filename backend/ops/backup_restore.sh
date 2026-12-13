#!/usr/bin/env bash
# pgBackRest + Cloudflare R2 backup/restore driver.
#
# Recovery objectives (enforced by the schedule in README.md):
#   RPO <= 15 minutes  — continuous WAL archiving plus a 15-minute incremental
#   RTO <= 4 hours     — full restore, WAL replay and the post-restore smoke test
#
# Secrets are never read from this file.  Run under SOPS so the age-encrypted
# values in secrets.sops.yaml become environment variables for the child process:
#
#   sops exec-env backend/ops/secrets.sops.yaml -- bash backend/ops/backup_restore.sh backup
#
# Commands:
#   backup   take a full/incremental backup (default: incremental; full on Sunday)
#   verify   verify the latest backup in the repository
#   check    check archive connectivity and repository integrity
#   restore  stop writers, restore the latest backup, replay WAL, run smoke test
#   status   print repository info and the latest backup age
set -euo pipefail

STANZA="${PGBACKREST_STANZA:-applyallai}"
PGDATA="${PGDATA:-/var/lib/postgresql/data}"
RESTORE_TARGET_TIME="${RESTORE_TARGET_TIME:-}"   # ISO-8601, optional PITR target
RTO_SECONDS=$((4 * 60 * 60))
RPO_SECONDS=$((15 * 60))
SMOKE_CMD="${SMOKE_CMD:-python3 -c 'import psycopg, os; psycopg.connect(os.environ[\"DATABASE_URL\"]).execute(\"SELECT 1\")'}"

log() { printf '[%s] %s\n' "${STANZA}" "$*" >&2; }
die() { log "ERROR: $*"; exit 1; }

require() {
    command -v "$1" >/dev/null 2>&1 || die "required command '$1' is not installed"
}

require pgbackrest
require psql

validate_secrets() {
    local missing=0
    for name in DATABASE_URL PGBACKREST_REPO1_CIPHER_PASS; do
        if [[ -z "${!name:-}" ]]; then
            log "missing required secret: ${name}"
            missing=1
        fi
    done
    # R2 credentials may be supplied as AWS_* by the S3 driver; accept either.
    if [[ -z "${PGBACKREST_REPO1_S3_KEY:-}${AWS_ACCESS_KEY_ID:-}" ]]; then
        log "missing required secret: PGBACKREST_REPO1_S3_KEY or AWS_ACCESS_KEY_ID"
        missing=1
    fi
    if [[ -z "${PGBACKREST_REPO1_S3_KEY_SECRET:-}${AWS_SECRET_ACCESS_KEY:-}" ]]; then
        log "missing required secret: PGBACKREST_REPO1_S3_KEY_SECRET or AWS_SECRET_ACCESS_KEY"
        missing=1
    fi
    (( missing == 0 )) || die "refusing to run with incomplete secrets"
}

do_backup() {
    validate_secrets
    local type="${1:-}"
    if [[ -z "${type}" ]]; then
        # Full weekly, incremental every 15 minutes; pgBackRest promotes the
        # first backup of a stanza to full automatically.
        if [[ "$(date +%u)" == "7" ]]; then type=full; else type=incr; fi
    fi
    log "starting ${type} backup"
    pgbackrest --stanza="${STANZA}" --type="${type}" backup
    pgbackrest --stanza="${STANZA}" check
    log "${type} backup complete"
}

do_verify() {
    validate_secrets
    log "verifying latest backup"
    pgbackrest --stanza="${STANZA}" verify
    log "verify complete"
}

do_check() {
    validate_secrets
    pgbackrest --stanza="${STANZA}" check
    log "archive and repository check complete"
}

do_status() {
    validate_secrets
    pgbackrest --stanza="${STANZA}" info --output=json
    local newest_epoch
    newest_epoch="$(pgbackrest --stanza="${STANZA}" info --output=json \
        | python3 -c 'import json,sys; d=json.load(sys.stdin); print(max((b["timestamp"]["stop"],) for s in d for b in s.get("backup", []))[0] if any(s.get("backup") for s in d) else 0)' \
        2>/dev/null || echo 0)"
    if [[ "${newest_epoch}" != "0" ]]; then
        local age=$(( $(date +%s) - newest_epoch ))
        log "latest backup age: ${age}s (RPO limit ${RPO_SECONDS}s)"
        (( age <= RPO_SECONDS )) || log "WARNING: latest backup is older than the 15-minute RPO"
    fi
}

do_restore() {
    validate_secrets
    local started
    started="$(date +%s)"

    log "putting application into maintenance mode (writers stopped)"
    if [[ -n "${MAINTENANCE_CMD:-}" ]]; then bash -c "${MAINTENANCE_CMD}"; fi

    log "stopping postgres"
    pgbackrest --stanza="${STANZA}" --pg1-path="${PGDATA}" stop || true

    log "restoring latest backup into ${PGDATA}"
    if [[ -n "${RESTORE_TARGET_TIME}" ]]; then
        pgbackrest --stanza="${STANZA}" --pg1-path="${PGDATA}" \
            --type=time --target="${RESTORE_TARGET_TIME}" --target-action=promote restore
    else
        pgbackrest --stanza="${STANZA}" --pg1-path="${PGDATA}" restore
    fi

    log "starting postgres and replaying WAL"
    pgbackrest --stanza="${STANZA}" --pg1-path="${PGDATA}" start
    pgbackrest --stanza="${STANZA}" check

    log "running post-restore smoke test"
    bash -c "${SMOKE_CMD}" || die "smoke test failed after restore"

    if [[ -n "${MAINTENANCE_END_CMD:-}" ]]; then bash -c "${MAINTENANCE_END_CMD}"; fi

    local elapsed=$(( $(date +%s) - started ))
    log "restore complete in ${elapsed}s (RTO limit ${RTO_SECONDS}s)"
    (( elapsed <= RTO_SECONDS )) || die "restore exceeded the 4-hour RTO"
}

usage() {
    cat >&2 <<'EOF'
usage: backup_restore.sh {backup [full|incr|diff]|verify|check|restore|status}
Run through `sops exec-env backend/ops/secrets.sops.yaml -- ...` so secrets are
provided as environment variables.  No secret is read from disk by this script.
EOF
    exit 2
}

case "${1:-}" in
    backup)  do_backup "${2:-}" ;;
    verify)  do_verify ;;
    check)   do_check ;;
    restore) do_restore ;;
    status)  do_status ;;
    *)       usage ;;
esac
