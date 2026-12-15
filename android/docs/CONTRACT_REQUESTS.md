# Android contract requests

## CR-001 Database bootstrap and degraded mode

### Frozen files

- `app/src/main/kotlin/com/sakshammittal/tidybyte/core/data/db/TidyDatabase.kt`
- `app/src/main/kotlin/com/sakshammittal/tidybyte/app/AppContainer.kt`

### Requested contract

Expose a database bootstrap result with three states.

- `Disk` uses the persistent `tidybyte.db` Room database.
- `Memory` uses the same Room schema through `Room.inMemoryDatabaseBuilder`.
- `Unavailable` carries the disk and memory failures for the app error state.

The container must expose the state before database-dependent routes render. The app may browse
and scan in `Memory` mode, but must disable trash, restore, move, and compression because those
operations require durable journal and ledger state. `Unavailable` renders a retryable database
error state and does not create feature repositories.

Open Room on an I/O thread. Register the activity result launcher before Android starts the
activity. Keep one database per process, including during rotation and repeated retry taps.
If disk storage is unavailable, read the last saved lifetime totals without replacing them with
an empty in-memory ledger.

### Reason

The Android PRD requires a persistent database fallback and a database error state. The current
lazy disk-only builder can throw when the first repository query opens the database and can crash
the app after launch.

### Acceptance

- Disk open succeeds and all existing repositories use the disk database.
- Disk open failure renders the degraded warning and keeps read-only routes usable.
- Memory open failure renders the database error state without a process crash.
- Destructive actions are unavailable in `Memory` and `Unavailable` states.
- Unit tests cover all three states, repeated retry taps and recovery after a failed open.
- A read-only session preserves the last saved cleanup count and bytes.

## CR-002 Per-asset cleanup credits

**Pending approval.** Keep Room at version 1 and keep the aggregate floor in production.
The contract tests exercise the proposed table in a fresh in-memory test database only.

### Frozen files

- `app/src/main/kotlin/com/sakshammittal/tidybyte/core/data/api/CleanupLedger.kt`
- `app/src/main/kotlin/com/sakshammittal/tidybyte/core/data/db/Entities.kt`
- `app/src/main/kotlin/com/sakshammittal/tidybyte/core/data/db/TidyDatabase.kt`

### Requested contract

1. Add a `cleanup_credit` table. Store the cleanup activity ID, asset key, MediaStore version
   for the volume, generation after trash, cleanup kind, credited bytes, credit time, and
   nullable restore time. Identify a credit by the asset key, version, and trash generation.
   Keep unknown sizes at zero bytes. The item still counts.
2. Have `LedgerDao` insert the cleanup row and the confirmed credits in one transaction.
   Do not create a restorable credit without a confirmed trash snapshot.
3. Add `CleanupLedger.recordRestoration`. Pass only the confirmed, pre-restore snapshots
   from `CleanupDeleteFlow.restore`, including restores from Recently Deleted.
   In one transaction, consume matching open credits once and append a negative activity
   for their count and stored bytes. A batch with no matching credits writes no activity.
4. Refresh the widget cache from committed totals. Keep compression savings separate.
   Migrate version 1 without fabricating keys for historical aggregate rows.
5. Replace the test-only SQL in `CleanupLedgerTest` with the approved DAO and verify the
   migration from the exported version 1 schema before enabling the new accounting.

### Reason

`RoomCleanupLedger` currently floors aggregate totals at zero because it cannot distinguish an app
credit from another app's trashed item.

### Acceptance

- Restoring a credited item subtracts its exact count and bytes.
- Restoring an uncredited item leaves the totals unchanged.
- Existing Room rows migrate without data loss.
- A repeated restore, a changed volume version, or a reused key cannot debit another cleanup.
- Ledger and Recently Deleted tests cover mixed credited and uncredited restores.
