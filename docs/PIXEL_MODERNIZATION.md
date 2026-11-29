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

The candidate is version code **17**, version **0.3.1**, package `eu.astancu.sideflow`. It follows the owner's physical review of code 15: keep the visible stripe flush to the edge and expose transparency. Sign outside the repository using the existing installation certificate. Do not uninstall or clear app data.

A separate compatibility branch uses the unchanged CI workflow to build an unsigned recovery from exact baseline `fe8d70ffc3effd134c24e0a0656751f8a8f32a90`, with version code **18** and version **0.2.4-recovery18**. Record source/version/checksum provenance in the private delivery record and sign the artifact with the same certificate. It reads the preserved shelf v2 format. Installing recovery code 18 requires any later feature build to use a code greater than 18.

The retained recovery APKs with codes 14 and 16 cannot replace code 17 through a normal update. Keep the newly signed recovery available before installing the candidate. Recover configuration through the exported backup or preserved private copies when needed; the compatibility APK does not implement the new configuration-import journal.

Keep release-specific evidence, checksums, device details, and private backup paths in the private delivery record. This document describes intended behavior and gates; it is not a claim that every gate has already passed.
