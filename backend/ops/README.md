# Backup, restore and encryption operations

`pgBackRest` writes encrypted backups to Cloudflare R2. Encryption happens on
the client (AES-256-CBC) before any byte leaves the host; R2 only stores
ciphertext.

## Recovery objectives

| Objective | Target | Mechanism |
| --- | --- | --- |
| RPO | **<= 15 minutes** | Continuous WAL archiving + incremental backup every 15 minutes |
| RTO | **<= 4 hours** | Full restore + WAL replay + post-restore smoke test |

## Schedule (systemd timers or cron)

```cron
# WAL is archived continuously by the archive_command; this is the incremental floor.
*/15 * * * *  sops exec-env /etc/applyallai/secrets.sops.yaml -- /opt/applyallai/backend/ops/backup_restore.sh backup incr
# Weekly full backup (Sunday 02:00 UTC).
0 2 * * 0     sops exec-env /etc/applyallai/secrets.sops.yaml -- /opt/applyallai/backend/ops/backup_restore.sh backup full
# Daily integrity verification.
30 3 * * *    sops exec-env /etc/applyallai/secrets.sops.yaml -- /opt/applyallai/backend/ops/backup_restore.sh verify
```

`postgresql.conf` must point `archive_command` at pgBackRest:

```
archive_command = 'pgbackrest --stanza=applyallai archive-push %p'
archive_mode = on
wal_level = replica
```

## Secrets

* `secrets.sops.yaml` is the only committed secrets file. Every value is an
  `ENC[age:...]` placeholder — **no plaintext secret is committed**.
* The age private key is provided by the operator/CI (`SOPS_AGE_KEY` or
  `SOPS_AGE_KEY_FILE`) and is never committed.
* `pgbackrest.conf.template` is rendered at deploy time with `envsubst` while
  the SOPS environment is active; the rendered file lives under `/etc` and is
  mode `0600`.

```bash
# One-time: encrypt the template with the team's age recipients.
sops --encrypt --age "$SOPS_AGE_RECIPIENT" \
  --input-type yaml --output-type yaml secrets.plain.yaml > secrets.sops.yaml

# Run any operation.
sops exec-env secrets.sops.yaml -- bash backup_restore.sh status
```

## Restore drill

```bash
sops exec-env secrets.sops.yaml -- bash backup_restore.sh restore
```

Set `RESTORE_TARGET_TIME` for point-in-time recovery, `MAINTENANCE_CMD` /
`MAINTENANCE_END_CMD` to drain and resume writers, and `SMOKE_CMD` to override
the default `SELECT 1` check. The script fails if the restore exceeds the
four-hour RTO.

## R2 bucket policy

* Private bucket, no public access, object lock optional.
* Lifecycle: keep 14 daily fulls and 96 incrementals (matching `retention-*`).
* Access keys are scoped to the single prefix pgBackRest writes.
