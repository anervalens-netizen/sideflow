# Pixel modernization — 0.3.1

## Purpose

Restore useful editing controls and make the existing tap handle easier to reach with a protective case. Keep the sidebar small, native, and responsive. No new activation gesture or accessibility permission is required.

## Implementation

| Area | Behavior |
| --- | --- |
| Activation | Single tap on the existing handle; the existing inward swipe remains available. The visible stripe is flush against the selected edge, with flat outer corners and a 28 dp touch area extending inward. Existing height and vertical offset are retained. |
| Handle controls | Left/right edge, touch width, height, vertical position, keyboard avoidance, and transparency from 0% to 90% (default 50%). Transparency changes only the visible stripe, not its touch area or the panel. The old inset field remains readable in backups but no longer moves the handle away from the edge. |
| Keyboard | With avoidance enabled, the handle keeps its normal position until it would overlap the keyboard, then moves above it. The open panel uses the available space above the keyboard. Opening while typing preserves input focus in the underlying app; the panel has an explicit close action and outside-tap dismissal. |
| Editor | Permanent Apps, Appearance, and Handle pages. Search installed launchable apps, add/remove/rename shortcuts, move shortcuts between groups, reorder shortcuts, and create/rename/reorder/delete groups. Destructive removals have a local confirmation. |
| Panel controls | Add, Edit, Settings, explicit Close, and long-press an app to edit it. |
| Appearance | System/light/dark/OLED modes, Android 12+ system tonal colors, older-device fallback, adjustable panel/icon size, compact layout, and optional haptics. App icons retain their identity. |
| Persistence | The existing shelf version 2, IDs, item order, and legacy migration stay compatible. Load errors and ordinary edit errors remain separate. |
| Backup | Explicit system document-picker export/import of a versioned configuration with strict bounds and types. Restore previews counts, writes a durable journal before any changes, and retains a previous configuration. First-run raw and usable configuration copies stay in app-private storage. |
| Rendering | Reuse the overlay and RecyclerView; keep icon loading off the main thread; retain the bounded bitmap cache; skip unchanged shelf rebinding; invalidate changed packages and icon-size changes. Respect the system animation-disable setting. |

## Scope and limits

No Internet permission, analytics, screen-reading service, global double-tap detector, floating button, or launcher replacement is added. The app uses the same overlay and foreground-service permissions. Backup files can contain private app selections and labels; export is an explicit action, and personal exports must not be committed.

An overlay has different input-focus requirements while a keyboard is open. In that state, Back first belongs to the underlying app/keyboard. Use Close or tap outside the panel to dismiss immediately. Once the keyboard closes, normal panel Back handling resumes. A floating keyboard can report no reserved inset; Android's keyboard layer remains above the non-focusable overlay.

## Verification gates

- Unit tests cover shelf CRUD/reordering, strict backup decoding and validation, preserved IDs, hostile dimensions, both edges, cutouts, keyboard movement, and tiny viewports.
- Android instrumentation covers preference migration, fallback reads, shelf serialization and recovery, configuration restore, and live overlay interactions.
- CI compiles debug and R8 release, runs unit tests, release/debug lint, and instrumentation on an Android 35 emulator.
- Physical validation must confirm an in-place signed update, preserved groups/items, activation away from the glass edge, editor changes, theme changes, app launches, and keyboard behavior.
- Performance claims require measurements on the deployed device; code structure alone is not evidence of faster frames.

## Delivery and recovery

[SideFlow 0.3.1](https://github.com/anervalens-netizen/sideflow/releases/tag/v0.3.1), version code **17**, package `eu.astancu.sideflow`, was published on **2026-11-29** and verified on a Pixel 9 Pro XL as an in-place update. The release follows the physical review of code 15: keep the visible stripe flush to the edge and expose transparency. It uses the existing installation certificate. Do not uninstall or clear app data.

The release tag points to `3d7f2fc5d1a12763a54b6b91d00cf7b6f2c27e89`. [Candidate CI](https://github.com/anervalens-netizen/sideflow/actions/runs/46272088912) and [main CI](https://github.com/anervalens-netizen/sideflow/actions/runs/46272801763) each passed **31 unit tests and 27 Android instrumentation tests**, with zero failures, errors, or skipped tests. The signed candidate and main rebuild share the same source tree and runtime/resource payloads; only their embedded Git-revision metadata differs.

Physical checks confirmed preserved app/group data, activation within the expanded touch area, an app launch, right-edge alignment, immediate transparency changes at 0% and 90%, a retained 50% setting after reopening, and typing while the panel remained above the keyboard. Close dismissed the panel while leaving the keyboard available. Editor add/search/reorder/remove and configuration export were also checked during the modernization rollout. Frame timing and battery changes have not been benchmarked.

The private recovery artifact is version **0.2.4-recovery18**, version code **18**, built from exact baseline `fe8d70ffc3effd134c24e0a0656751f8a8f32a90` with only version changes and signed with the same certificate. Its CI passed 23 tests. It reads the preserved shelf v2 format. Installing recovery code 18 requires any later feature build to use a code greater than 18.

The retained recovery APKs with codes 14 and 16 cannot replace code 17 through a normal update. Recovery code 18 remains available privately. Recover configuration through the exported backup or preserved private copies when needed; the compatibility APK does not implement the new configuration-import journal.

The public release contains the signed APK, checksum, and qualification summary. Keep detailed device evidence, signing provenance, and personal configuration backups in the private delivery record.
