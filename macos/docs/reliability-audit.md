# Mac reliability audit

Baseline: `4f120d951af0bde814d29b9def15a1d8cf0b7798` (after PR #77).
This is a source audit and regression suite, not a claim that every reported
bug was reproduced. The public repository had no open bug tickets at the
start of this audit. Historical discussions can be found in the
[regression inventory](../../docs/regression-inventory.md); a discussion or
test assertion is not necessarily a separate open defect.

| Workflow | Behavior checked | Regression evidence |
| --- | --- | --- |
| Scan and relaunch | A foreground scan uses the selected folders/settings at click time. Repeated Stop does not lose partial results. Empty newer sessions do not hide older populated results. Restored storage totals must belong to the selected session. A regular file cannot become a scan root. Fallback stores cannot reopen another launch's scan database. | `ScanWorkflowAuditTests.swift` |
| Cleanup confirmation | An explicitly selected set cannot turn into an all-items action. A Photos confirmation applies only to current rows and current resources. A Live Photo batch does not convert ordinary stills or repeat one selection. Cancellation at the delete boundary preserves originals and recovery state. Space arithmetic cannot wrap. | `ReviewExecutionAuditTests.swift` |
| Undo and screenshots | A stale retry does not overwrite a completed restore, identity errors fail safely, and the recorded path is the real collision-resolved destination. Undo preserves independent Finder tag edits. A changed screenshot is not renamed from a stale preview or history row. Partial batch results stay visible. | `RecoveryAuditRegressionTests.swift` |
| Monitoring | Counter resets and probe gaps do not fabricate rates. Decreasing retention takes effect on the next sample. Missing or disabled samples and stale baselines do not feed new alerts. | `MonitorAuditRegressionTests.swift` |
| Cloud connections | Cached metadata alone never represents a connected account. The connection panel serializes user commands while a load or connection change is active. | `CloudConnectionAuditTests.swift` plus a desktop check of Connect/Refresh/Disconnect |
| Maintenance and MCP | Unattended maintenance does not run without its exclusive lock. An empty MCP scope does not become a Home scan, findings must resolve uniquely, and unattempted actions are not marked complete. | `AutoScanTests.swift`, `MCPFindingAuditTests.swift`, and `Scripts/mcp-e2e.py` |

## Release verification still required

- Run the Mac app workflow and verify the native results against the final PR
  commit. Portable localization and script checks are not a macOS build.
- On a disposable Mac/test account, follow the
  [Mac release acceptance checklist](../RELEASE-ACCEPTANCE.md). Include
  permission withdrawal, Photos limited access and a live provider
  connect/refresh/disconnect if those integrations will be shipped. Never use
  real user photos or files for destructive regression tests.
- Screenshot history still cannot reconcile a process crash or storage failure
  between a successful filesystem move and its SQLite history write. This
  needs a durable before-move record and fault-injection tests; do not label
  interrupted operations as fully recoverable on the basis of this audit.
- When both a parent and its child folder are selected as independent roots,
  the crawler can visit the child twice and inflate totals. Fixing this
  requires a traversal policy that preserves explicitly selected coverage
  and rolled-up directory accounting; this PR does not change it.
