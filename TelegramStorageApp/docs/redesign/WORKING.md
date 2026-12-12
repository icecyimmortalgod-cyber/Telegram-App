# Redesign working document (ui-v2)

This is the only working document for the redesign. It is updated after every step. There is no second copy.

## Status

| | |
|---|---|
| Branch | `redesign/ui-v2`, cut from `main` at `6cbaae8` |
| Phase | Viewer built. Gate 2: File detail audit and direction written (unslop) |
| Waiting on | Owner: approve the built viewer; approve the File detail plan (Q1 to Q3); upload-arc branch still undecided |
| Last updated | 2026-12-05, File detail audit |
| App code changed so far | Login, Calendar, folder list and photo grid, Upload screen, Upload sheet, viewer |

Claim labels used in this document: **Confirmed** (I ran it or read it), **Likely** (read from code, not run), **Unknown**, **NOT TESTED**.

## Checklist

### Setup
- [x] 1. Install the Unslop skills and read both SKILL.md files in full
- [x] 2. Read all branches and open pull requests
- [x] 3. Create `redesign/ui-v2` from `main`
- [x] 4. Create this document
- [x] 5. Check what this environment can do

### Gate 1: audit and design system
- [x] A. Audit of every screen, dialog, sheet, menu, notification and flow
- [ ] B. Rulings on the six design tensions (3 of 6 drafted; the brief's text was not available for the other 3)
- [x] C. Design system (grid, type, colour, surfaces, shape, icons, components, motion, haptics, content, implementation map)
- [x] D. Report and one-page visual summary
- [x] Owner approval (2026-12-04, "approve, start Login"; B3, B5, B6 left open)

### Gates 2 and 3, one screen at a time
| Screen | Plan (Gate 2) | Built and checked (Gate 3) | Approved |
|---|---|---|---|
| Login and sign-in steps | Approved 2026-12-04 | Built; XML and references checked by script; CI passed (unit tests, lint, debug APK) on `34fb0f7`; device NOT TESTED | 2026-12-04 |
| Calendar | Approved 2026-12-04 | Built; CI passed on `21d8aec`; device NOT TESTED | 2026-12-04 |
| Search (inside Home) | S1 to S3 accepted; built with Home | | |
| Folder file list and photo grid | F1 to F3 taken as recommended | Built; CI passed on `a80afe4`; device NOT TESTED | 2026-12-05 |
| Upload screen | U1 to U3 taken as accepted | Built; CI passed on `684d0d8`; device NOT TESTED | 2026-12-05 |
| Upload sheet | P1 to P3 accepted | Built; CI passed on `7670583`; device NOT TESTED | 2026-12-05 |
| Preview (viewer) | W1 to W3 accepted | Built; CI passed on `af6438e`; device NOT TESTED | |
| File detail | Written, waiting | | |
| Storage | | | |
| Settings | | | |
| Release hub | | | |
| App lock | | | |
| Vault setup and unlock | | | |
| Vault browser and viewer | | | |
| Notifications | | | |
| Home (after the upload-arc branch is settled) | | | |

List taken from the code (audit A). Order follows D2.

## Setup results

### 1. Skills (Confirmed)

| Skill | Source | Commit | Licence | Installed at |
|---|---|---|---|---|
| unslop-ui 1.0.2 | github.com/felipebasurto/unslop-ui | `78cf65d` | MIT | `.agents/skills/unslop-ui/` |
| unslop | github.com/heydamir/unslop, by Damir Sokolovsky | `620163e` | CC BY 4.0 | `.agents/skills/unslop/` |

Both SKILL.md files were read in full. The reference files (tokens, signs, visuals, rtl, surface, examples) are read when the matching step needs them.

Limits, stated plainly:
- Both skills are written for web code (React, Tailwind, HTML). Their rules carry over to Android XML. Their scripts (`snapshot.mjs`, `story.mjs`) do not.
- unslop-ui says it is "Not for the build itself". It is used as the copy and decoration pass on each screen at Gate 3, and for the content rules in Gate 1.

The five rules that will be applied most:

1. unslop-ui, cut first: "Deleting is the default fix."
2. unslop-ui U4: "Empty states, error messages and confirmations of destructive actions are not deleted, but they are edited: one or two plain sentences that say what happened (or will happen) and what to do next, without "Oops!" or an exclamation mark."
3. unslop-ui U9: "Keep a badge only if it reflects data the app actually tracks".
4. unslop, colour: "In the chrome, one accent, used rarely. It marks the primary action, the selection or the one number that matters."
5. unslop, spacing: "Same thing, same size. All rows in a list share one height and one gap, all cards in a row share one padding."

### 2. Code, branches and pull requests

| Topic | Finding | Label |
|---|---|---|
| Architecture | Single `:app` module. Kotlin, Hilt, Room with SQLCipher, Paging 3, WorkManager, TDLib, Rust vault crypto through JNI. ViewModels per screen | Confirmed |
| UI toolkit | XML layouts with ViewBinding and Material Components. No Compose. 25 layouts, several custom Views (`ProgressRingView`, `DotArcGaugeView`, `UploadArc`, `CloudBuddyView`, `TimelineRailView`) | Confirmed |
| Theme | `AppTheme` on `Theme.MaterialComponents.NoActionBar`. Always dark: wine, red and peach glow over navy and ink. Tokens in `colors.xml`, `dimens.xml`, `type.xml`. No font files, system font only | Confirmed |
| Navigation | 15 activities started with explicit Intents. No Navigation component. `CategoryFragment` inside `CategoryActivity` | Confirmed |
| Strings | 318 string resources. 16 hardcoded strings in layouts. 0 hardcoded hex colours in layouts. Kotlin files not yet checked | Confirmed |
| Tests | 57 JVM test files, 2 instrumented migration tests. No UI or screenshot tests | Confirmed |
| CI | GitHub Actions: JDK 17, Rust, NDK, Gradle 8.9, security preflight script | Confirmed |

In-flight work the redesign must not break:

| Branch or PR | State | Overlap with the redesign |
|---|---|---|
| PR #5 `feature/disguise-and-new-features` | Draft, 68 files, +4322 lines, active today | High. Adds Trash, Safe shares, Smart cleanup, Backup health and Intruder photos screens. Edits File detail, Viewer, Storage, Vault browser, Vault unlock |
| PR #1 `fix/unit-test-failures` | Open, 2 files | None. Logic only |
| `feature/vault-safe-dial` | No PR, 13 files | Medium. Edits Settings layout, Vault unlock layout, adds a dial view |
| `fix/upload-arc-drag-magnify` | No PR, 3 files | Medium. Edits `UploadArc.kt`, which sits in the Home bottom bar |
| `fix/jni-no-mangle-unsafe-lint`, `restore-3d-design-with-rust-security`, `revert-2-...`, `fix/vault-upload-and-channel-picker` | Merged or stale | None found |

### 3. Branch (Confirmed)
`redesign/ui-v2` created from `main` at `6cbaae8`. No merge, rebase or force-push will happen without owner approval.

### 4. Working document (Confirmed)
This file: `TelegramStorageApp/docs/redesign/WORKING.md`.

### 5. What this environment can do

| Capability | State | Detail |
|---|---|---|
| Read and edit code, commit, push a branch | Confirmed | |
| Read pull requests | Confirmed | |
| Build the app (`assembleDebug`) | NOT TESTED | No JDK, Android SDK, NDK or Rust installed. The download servers are reachable, so installing them is possible. See D4 |
| Run the 57 JVM unit tests | NOT TESTED | Same reason. They also need the host Rust library |
| Emulator | Not possible | No hardware virtualisation (`/dev/kvm` missing) |
| Screenshots of the real app | Not possible | Needs an emulator or a device |
| TalkBack, switch access, font scale on device | Not possible | Same |
| Frame time and jank measurement | Not possible | Same |
| Instrumented tests | Not possible | Same |
| Contrast ratios | Possible | Computed from hex values, no device needed |
| Design previews as HTML mock-ups with fake data | Possible | A mock-up is a picture of the plan. It is not proof of how the app renders |
| JVM screenshot tests (render layouts without an emulator) | Possible only with a new test dependency | Needs owner approval. See D4 |

Everything in the "Not possible" rows stays **NOT TESTED** for the whole project unless the owner runs it on a device.

## Gate 1 report (2026-12-04)

Everything here is read from code. Nothing was run on a device.

### A. Audit

#### Surfaces

| Surface | Built in | Findings |
|---|---|---|
| Login | `activity_login.xml` | Two cards, up to 4 stacked buttons below. Placeholder-only hints ("your api hash"). Status text repeats the field step. Hard-coded 26sp bold title |
| Home | `activity_main.xml` | Header, search, banner, storage card, tiles, recent. Bottom bar of 4 icons without labels, raised upload button |
| Search | panel inside Home | Own empty state |
| Folder picker | dialog from "See all" | A list dialog stands in for a screen |
| Folder list and grid | `fragment_category.xml`, `item_file`, `item_photo` | Rows differ from Home rows (`item_file` vs `item_recent`): two row designs for one object |
| Selection mode, long-press | action mode, `selection_menu.xml` | Move, keep, delete |
| Timeline rail | `TimelineRailView` | Hidden from accessibility, invisible until touched |
| Calendar | `activity_calendar.xml`, code | Day cells and chips built in code. Month picker is a dialog with two `NumberPicker`s |
| Upload screen and share target | `activity_upload.xml` | |
| Upload sheet and upload arc | `sheet_uploads.xml`, `UploadArc` | Percent shown at 40sp |
| File detail | `activity_file_detail.xml` | Two decorative rulers under size and resolution |
| Viewer | `activity_viewer.xml` | Errors are toasts only. PDF and unsupported types are handled outside this screen |
| Storage | `activity_storage.xml` | |
| Settings | `activity_settings.xml` | One long scroll of cards, each with title and long description. 4 hard-coded English strings |
| Release hub | code, 1021 lines | Titled "Release 3–5". Default platform buttons, about 70 hard-coded strings, many dialogs. Developer wording shown to users |
| App lock | `LockActivity` (protected) | UI built in code, so D3 cannot restyle its layout without editing `.kt` |
| Vault setup, unlock | 2 XML layouts (protected package for code) | Hard-coded strings in XML |
| Vault browser | code (protected) | Text glyphs used as icons. Delete is long-press only. Padding set in raw pixels |
| Vault viewer | code (protected) | PDF shows first page only |
| Panic button and tile | `vault/panic` | |
| Menus | `recent_item_menu`, `selection_menu` | `main_menu`, `detail_menu` and `item_category.xml`: no references found |
| Notifications | `UploadWorker`, `AutoBackup` | Progress, failed, sign-in needed, auto backup. Auto backup uses the launcher icon as small icon and the same channel ID `uploads` |

#### Flows
Sign in; open a category; search; upload (arc, picker, share sheet); watch and cancel uploads; open, download, share, keep, delete a file; calendar by day; clean up dusty files; change channels and settings; app lock; vault set up, add, view, delete, panic; release hub tools.

#### Cross-cutting findings

| Rank | Finding | Evidence | Label |
|---|---|---|---|
| High | Release hub reads as an internal build screen | `ReleaseHubActivity.kt` lines 90 to 141 | Confirmed |
| High | Lock, vault browser, vault viewer and hub are built in Kotlin, so a theme change alone will not restyle them | code | Confirmed |
| High | Vault delete has no visible control, only long-press | `VaultBrowserActivity.kt` | Confirmed |
| Medium | About 80 hard-coded UI strings in Kotlin, 70 of them in the hub (pattern count, may miss some) | grep | Likely |
| Medium | Success, failure and progress messages rely on toasts, which vanish and offer no retry | toast call sites | Confirmed |
| Medium | Spacing off the 4dp grid: 6, 10, 14 and 18dp are used often | layout scan | Confirmed |
| Medium | Nine text sizes hard-coded in layouts beside the `type.xml` styles; bold used widely | layout scan | Confirmed |
| Medium | Targets under 48dp need checking: 36dp views in file detail; calendar chip and day sizes come from dimens | layout scan | Unknown |
| Medium | Contrast below 4.5:1 for small text: grey on slate 3.93, error on wine 4.35, error on navy 4.32 | computed | Confirmed |
| Low | Card hairline 1.34:1. Fine as decoration, not as the only edge of a control | computed | Confirmed |
| Low | Cloud mascot, sparkle "dust" button and two-tone glow are decoration the design system removes or limits | layouts | Confirmed |

Only `CloudBuddyView` checks the system animation scale. `ProgressRingView` spins without that check (Likely).

### B. Rulings

| # | Tension | Ruling | State |
|---|---|---|---|
| B1 | Gradient | No gradient (D5) | Decided |
| B2 | Bold login headline | 32sp, weight 600 (500 on Android 8.1 and older if 600 is unavailable) | Accepted (D1) |
| B4 | Glass | None on Android 11 and older. At most the bottom bar, solid by default; blur is not built unless asked, because XML Views give no simple backdrop blur | Accepted (D1), narrowed |
| B3, B5, B6 | Unknown | The brief's text was not available in this session. Not guessed | Open |

### C. Design system (proposal)

**Direction.** Product: a private file store on the owner's own Telegram account. Character: calm, exact, private. World: a paper archive box with labelled folders. Moment: the storage card on Home. Signature: the dust arc, only there.

**Grid.** 4dp. Screen edge 16, card padding 16, gap inside a group 8, between sections 24. Rows 64, buttons 48, touch target 48 minimum.

**Type.** System Roboto. Weights 400, 500, 600 (headline only).

| Role | sp |
|---|---|
| Display (login) | 32 |
| Figure (storage total) | 28 |
| Screen title | 22 |
| Section | 16, weight 500 |
| Body and row name | 15 |
| Meta | 13 |
| Smallest | 12 |

**Colour.** Neutral surfaces, one accent. Contrast is the lowest across the three surfaces.

| Role | Light | Min | Dark | Min |
|---|---|---|---|---|
| Background / card / sunken | `#F7F7F4` / `#FFFFFF` / `#EEEEEA` | | `#121310` / `#1B1D19` / `#252722` | |
| Text | `#1A1C17` | 14.77 | `#EDEEE8` | 12.93 |
| Secondary | `#4E5248` | 6.88 | `#C0C3B8` | 8.43 |
| Muted | `#656A5E` | 4.78 | `#999E91` | 5.50 |
| Accent | `#4A6200` | 5.94 | `#C4E456` | 10.47 |
| On accent | `#FFFFFF` | 6.91 | `#1A1C17` | 11.93 |
| Error | `#B3261E` | 5.62 | `#FFB4AB` | 8.89 |
| Control outline | `#7E8376` | 3.35 | `#777C70` | 3.52 |

**Surfaces and shape.** Flat. Depth from surface steps and hairlines. Radius: controls 12, cards 16, sheets 20 (top). No pill buttons except chips.

**Icons.** The existing `ic_line_*` family, 24dp box, one stroke. Text glyphs and the launcher-as-small-icon are replaced.

**Components.** One file row for Home, search, folders and vault. Primary, secondary, text and destructive buttons. Outlined field with a visible label. Chip. List section for Settings. One dialog style. Bottom sheet. Inline error with retry. Empty state: one sentence and one action. Bottom bar with labels.

**Motion.** 120ms feedback, 200ms enter, one standard curve. Nothing loops unless something is uploading. Respect animation scale 0.

**Haptics.** Keep the ones in the upload arc and timeline rail. Add none.

**Content.** Sentence case. No exclamation marks or em dashes. Short strings take no full stop. Errors say what happened and what to do. Destructive confirmations name the file and the result.

**Implementation map.**

| Step | Files |
|---|---|
| 1. New tokens beside the old (R3) | `values/colors_v2.xml`, `values-night/colors_v2.xml`, `attrs.xml` |
| 2. Theme and styles | `themes.xml` (`AppTheme.V2` on a DayNight parent), `type.xml`, `dimens.xml` |
| 3. Per screen | its layout, drawables, strings; switch its manifest theme |
| 4. Custom Views | read theme attributes in `DotArcGaugeView`, `ProgressRingView`, `UploadArc`, `TimelineRailView`, `CloudBuddyView` |
| 5. Last | delete `pal_*`, old night file, unused layouts and menus |

**D4(2), screenshot tests.** Options: Roborazzi (runs on Robolectric), Paparazzi (own renderer), or none. Recommendation: none for now. Package installs are blocked here, so neither can be tried. Revisit when they are allowed.

## Gate 2 plan: Login

**Goal.** One column, one task per step, one primary button. No change to sign-in logic, `FLAG_SECURE`, validation or view IDs.

**Layout, top to bottom.** Logo 64dp, 32sp headline "Log in to Telegram" (weight 600), the existing subtitle, status line, fields with visible labels, full-width primary button, text buttons. Left aligned, 16dp edge. No cards, no two-tone glow.

| Step | Fields | Primary | Quiet actions |
|---|---|---|---|
| Connecting, logging out | spinner and status line | none | none |
| API credentials | API ID, API hash | Save credentials | none |
| Phone | Phone number | Send code | Change API credentials |
| Code | Login code | Sign in | Resend code, Change phone number, Change API credentials |
| Password | Password with show/hide, Telegram hint below | Submit password | Change phone number, Change API credentials |
| Failed | status line | Retry | Reset and sign in again (when allowed, destructive style), Change API credentials |
| Signed in | passes straight to Home | none | Log out (as now) |

**Copy.** New labels: "API ID", "API hash", "Phone number", "Login code", "Password". The current hints stay only as format examples (`e.g. 123456`, `+919876543210`); "your api hash" and "your cloud password" go. Status line is hidden on steps where it only repeats the field label (phone, password, credentials). It stays for code (it names the number), loading and errors.

**Files.** `activity_login.xml`, `strings.xml`, new v2 colour and style resources, `themes.xml` (`AuthTheme` moves to the DayNight parent), a new `ic_logo_v2` (the lock screen keeps `ic_logo` for now). `LoginActivity.kt` only for L1.

**States to check by hand (NOT TESTED here).** Each row above in light and dark; keyboard open; font scale 200%; TalkBack order and error reading; rotation; right-to-left.

**Risk.** Until Home is redone, a phone in light mode shows a light login and then a dark Home.

**Questions**
- **L1.** Errors show twice today, in the field and as a toast (`showInlineOrToastError`). Hide the status line and drop that toast when a field shows the error? Needs a small `LoginActivity.kt` edit. Recommendation: yes. The status-line hiding above needs the same file.
- **L2.** Logo: recolour the existing cloud shape in the accent, or keep its navy and peach? Recommendation: recolour.
- **L3.** Add one line on the credentials step, "Get these at my.telegram.org"? Recommendation: yes, as plain text.

## Gate 3: Login (built 2026-12-04)

Changed: `activity_login.xml`, `LoginActivity.kt` (L1 only), `strings.xml`, `themes.xml` (`AuthTheme`). New: `colors_v2.xml` (light and night), `styles_v2.xml`, `ic_logo_v2.xml`. View IDs, sign-in logic, validation and `FLAG_SECURE` are unchanged. The two cards are now plain `LinearLayout`s under the same IDs.

Checked: XML parses, resource references and binding IDs resolve (script). CI on draft PR #6 (run 47257235282, commit `34fb0f7`) passed: Rust tests, security preflight, unit tests, lint, debug APK. Not checked: anything on screen.

Manual check, in light and dark: each sign-in step; a wrong phone, code and password (error appears once, under the field); no network (status and Retry); keyboard open; font scale 200%; TalkBack; rotation.

## Gate 2 plan: Calendar

**Goal.** Same behaviour (month, day selection, type filter, open file) in the new system, light and dark.

**Layout.** Title "Calendar" with the month button; weekday row; month grid; the selected day as a plain section (no glass card) with date, count, filter chips and files.

| Part | Change |
|---|---|
| Day cell | Row height 42dp to 48dp. Selected: accent circle. Has files: number plus a 4dp accent dot (shape, not only colour). Today: outline ring |
| Filter chips | Height 34dp to 48dp touch area (32dp drawn) |
| File rows | 64dp, 40dp icon tile, name, size. One neutral icon colour |
| Thumbnails | 4 columns, 4dp gap, radius 12 |
| Empty and no-selection text | Kept as is, they already say what happened |
| Bottom bar | Labels under icons, v2 colours, as a shared layout Home can reuse later |

**Cost.** Six taller rows add 36dp, leaving less room for the file list on small phones.

**Files.** `activity_calendar.xml`, `item_calendar_file.xml`, `item_calendar_thumb.xml`, `values/calendar.xml`, new `bar_v2` layout and drawables, `CalendarActivity.kt` (day cells, chips and header background are built in code), `DayFilesAdapter.kt` (icon tint), `ProgressRingView.kt` (read colours from the theme, falling back to today's colours so Home does not change), `AndroidManifest.xml` (Calendar theme). No change to `CalendarViewModel` or `CalendarLogic`.

**Manual check (NOT TESTED here).** Empty month; day with many photos and files; filter chips; month picker; light and dark; font scale 200% (day numbers must not clip); TalkBack on a day cell.

**Questions**
- **C1.** Upload button: keep it raised in the middle of the labelled bar? Recommendation: yes, the upload arc depends on it.
- **C2.** Add previous and next month arrows beside the month button? Today every month change goes through a two-wheel dialog. This is a small new control using the existing `setMonth`. Recommendation: yes.
- **C3.** Days with files: dot (above) instead of today's filled circle? Recommendation: dot.

## Gate 3: Calendar (built 2026-12-04)

CI run 47258802342 on `21d8aec` passed (Rust tests, security preflight, unit tests, lint, debug APK). Not checked: anything on screen.

Built as planned. Also: below Android 8.1 the system navigation bar stays black; `ProgressRingView` reads two theme colours and keeps its old ones on Home. Removed `bg_calendar_file.xml` and `bg_btn_pill.xml`.

Manual check, light and dark: empty month; busy day; arrows at both ends of the range; month picker; filter chips; upload button position over the bar, also at font scale 200% (day numbers and the title must not clip); TalkBack on a day cell and the bar (does the selected tab read as selected).

## Gate 2 plan: Folder file list and photo grid

**Goal.** Same behaviour (refresh, filters, selection, move, keep, delete, timeline) in the new system.

| Part | Change |
|---|---|
| Header | Back arrow and category name, flat background |
| Filter chips | "Dusty" and "Biggest first", v2 outline and accent, 48dp touch area |
| File rows | No card. 64dp row, 40dp icon tile, name, size and date. Same row as Calendar. One neutral icon colour |
| Photo grid | 3 columns, 4dp gap, radius 12. Day headers 16sp weight 500 |
| Selection | v2 top bar. Selected rows get an accent tint and check mark |
| Empty states | Title and one sentence, existing wording |
| Timeline rail | Reads theme colours, old ones as fallback. Behaviour and haptics unchanged |
| Dialogs, menus | Take the v2 theme. Wording unchanged |

**Files.** `activity_category.xml`, `fragment_category.xml`, `item_file.xml`, `item_photo.xml`, `item_header.xml`, v2 styles and drawables, `CategoryFragment.kt` (row and selection drawing only), `TimelineRailView.kt` (colours), `AndroidManifest.xml`. No change to `CategoryViewModel` or `SearchViewModel`.

**Manual check (NOT TESTED here).** Each category; empty and dusty-empty; select, move, keep, delete; pull to refresh; timeline drag; light and dark; font scale 200%; TalkBack on a selected item.

**Questions**
- **F1.** Dusty files are drawn faded, which lowers text contrast. Keep the age label ("1y") and stop fading? Recommendation: yes.
- **F2.** A selected photo only shrinks and dims. Add a check mark? Recommendation: yes.
- **F3.** Home rows have a "more" menu, folder rows rely on long-press. Add the menu here? It is new behaviour. Recommendation: no, log it as a later task.

## Gate 3: Folder file list and photo grid (built 2026-12-04)

Commit `a80afe4`. CI run 47349619522 passed. Not checked: anything on screen. The manual check in the Gate 2 plan still applies.

## Gate 2 plan: Search (inside Home)

**Goal.** Same behaviour (search as you type, clear, open, row menu) with the v2 row.

| Part | Change |
|---|---|
| Search field | Outline field, radius 12, 48dp, no glass |
| Results header | "Results" and "Clear", v2 type, 48dp target |
| Result rows | Same 64dp row as folder and Calendar, keeping the more menu and upload progress |
| Empty state | "Nothing matches “query”." The current text says "in this category", but this search covers all categories |

**Constraint.** Search shares `activity_main.xml`, the theme and the row adapter with Home, and Home waits for `fix/upload-arc-drag-magnify`. Restyling only the panel would put a v2 list on the old Home background.

**Questions**
- **S1.** Do Search together with Home, after the upload-arc branch is settled? Recommendation: yes.
- **S2.** Meanwhile, take the Upload screen next? Recommendation: yes.
- **S3.** Fix the empty-state wording with a new string, leaving the folder string as is? Recommendation: yes.

## Gate 2 plan: Upload screen

**Goal.** Same behaviour (pick, share target, Wi-Fi and quality notices, vault switch, start) in the v2 system, light and dark.

| Part | Change |
|---|---|
| Header | "Upload file", flat background, no two-tone glow |
| Notices | Flat sunken surface, radius 12, 13sp |
| Preview | Radius 16, 260dp as now, empty state with the line icon family |
| File name and destination | 15sp weight 500, then 13sp secondary |
| Buttons | "Pick a file" secondary, "Start upload" primary, both 48dp |
| Progress and status | v2 accent. A failure shows in the error colour under the bar |

**Files.** `activity_upload.xml`, v2 styles and drawables, `AndroidManifest.xml` (Upload theme). No change to `UploadSelectionViewModel`.

**Manual check (NOT TESTED here).** Pick one and several files; share from another app; not on Wi-Fi; quality note; vault switch; failure; light and dark; font scale 200%; TalkBack.

**Questions**
- **U1.** A failure shows both as status text and as a toast. Drop the toast, as on Login? Needs a small `UploadActivity.kt` edit. Recommendation: yes.
- **U2.** `VaultProtectSwitch` is built in protected vault code. Restyle it by theme only, with no code edit? Recommendation: yes.
- **U3.** Share target uses the same screen, so it changes too. Recommendation: yes.

## Gate 3: Upload screen (built 2026-12-05)

CI run 47498301482 on `684d0d8` passed. Not checked: anything on screen. The manual check in the Gate 2 plan still applies.

One change from the plan: `VaultProtectSwitch` sets a near-white label in protected code, so a theme change alone would hide it in light mode. It now sits on a dark panel in both modes (`activity_upload.xml` background and theme overlay). No vault code was edited. Check its label and switch in light mode.

## Gate 2 plan: Upload progress sheet

**Goal.** Same behaviour (summary, four sections, cancel, cancel all, retry, clear, waiting notes) in the v2 system.

| Part | Change |
|---|---|
| Sheet | Flat card surface, top radius 20, no two-tone background |
| Summary | No glass card. Percent 28sp weight 500 instead of 40sp bold. Bar 8dp, accent |
| Rows | 64dp, 40dp icon tile, one neutral icon colour, same as folder and Calendar |
| Failed rows | Reason in the error colour |
| Actions | "Cancel all", "Retry", "Clear" as v2 text buttons, 48dp targets |
| Done mark | Check icon instead of the "✓" character |

**Files.** `sheet_uploads.xml`, `item_upload_row.xml`, `item_upload_header.xml`, v2 styles, `UploadProgressSheet.kt` and `UploadsAdapter.kt` (appearance only). The upload arc is not touched.

**Cost.** The sheet opens over Home, which is still dark. In light mode a light sheet will sit on a dark screen until Home is redone.

**Manual check (NOT TESTED here).** Uploading, queued, failed and done together; cancel one and all; retry; waiting for Wi-Fi; light and dark; font scale 200%; TalkBack.

**Questions**
- **P1.** Build now, accepting the light sheet over dark Home for a while? Recommendation: yes.
- **P2.** Replace the "✓" text with an icon that TalkBack reads as "Done"? Recommendation: yes.
- **P3.** "Cancel all" keeps its confirmation, with the confirm button in the error colour? Recommendation: yes.

## Gate 3: Upload progress sheet (built 2026-12-05)

CI run 47499252620 on `7670583` passed. Not checked: anything on screen. The manual check in the Gate 2 plan still applies, including the "Cancel all" dialog in both modes.

## Gate 2 plan: Preview (viewer)

**Goal.** Same behaviour (download, progress, zoom, video playback), clearer states. The screen stays black in both light and dark mode, since it shows photos and video.

| Part | Change |
|---|---|
| Top bar | New: back button and file name over a dark scrim. Today there is neither |
| Progress | Accent bar under the top bar |
| Errors | Message in the middle of the screen with "Try again", replacing the toast |
| Cannot play or decode | Same centred message with "Back", instead of closing or toasting |
| System bars | Black, content kept clear of them |
| Accessibility | Image gets the file name as its description |

**Files.** `activity_viewer.xml`, new strings and drawable, `ViewerActivity.kt` (top bar and error display; retry calls the existing load again), `AndroidManifest.xml` (viewer theme). `ZoomImageView` and the vault viewer are not touched.

**Manual check (NOT TESTED here).** Photo and video; zoom with the bar showing; no network then "Try again"; a corrupt file; rotation; font scale 200%; TalkBack.

**Questions**
- **W1.** Add the back button and file name bar? It is a new visible control. Recommendation: yes.
- **W2.** Keep the bar always visible, with no tap-to-hide? Recommendation: yes, tap-to-hide is new behaviour.
- **W3.** Replace the error toasts with the on-screen message and retry? Recommendation: yes.

## Gate 3: Preview (viewer) (built 2026-12-05)

CI run 47501717208 on `af6438e` passed. Not checked: anything on screen. The manual check in the Gate 2 plan still applies, including that the video controls and top bar do not collide.

## Gate 2 plan: File detail (unslop audit)

**Direction.** Product: one stored file, with what you can do with it. Character: calm, exact, private. World: a labelled folder in an archive box. Moment: the file's own preview. Signature: none here (the dust arc stays on Home).

**Audit (read from code, not seen on screen), highest first**

| Sign | Fix |
|---|---|
| Delete looks the same as Open and Download | Error colour, kept apart |
| Two rulers under size and resolution are decoration | Remove |
| Two unequal stat cards (light and dark) repeat the size already in the chips | One list of detail rows |
| "Backed up" chip shows on every file | Remove |
| "Type" shows a raw MIME string | Show the extension or kind |
| Round crop with a 3dp ring cuts off the preview | Rectangle, radius 16, whole image |
| Actions and details hide in a draggable sheet | Plain scrolling screen |
| Off-grid spacing (2, 3, 6, 10, 14dp), chips 30dp high | 4dp grid |
| Old dark-only colours and type | v2 light and dark |
| Download and delete results are toasts | Status line on screen |

**Questions**
- **Q1.** Replace the draggable sheet with one scrolling screen? This goes beyond restyling. Recommendation: yes.
- **Q2.** Remove the rulers, stat cards and "Backed up" chip, keeping size and resolution as rows? Recommendation: yes.
- **Q3.** Move download and delete messages on screen? Recommendation: yes.

## Decisions needed from the owner

**D5 and D6 answered by the owner, 2026-12-04.** D5: drop the gradient. D6: yes, view-code edits for appearance only, each change shown to the owner before it is made. No logic changes.

**D5. What the gradient colours.** `DotArcGaugeView.fraction` is the dusty share (`MainActivity.kt:538`, "How much of the arc is dust-coloured"), not space used. No ring in the code shows space used. Options: (a) gradient on the dust arc, meaning "share not opened in a while"; (b) gradient on the upload progress ring; (c) no gradient. Recommendation: (c) if yellow to lime is only decoration, else (a). Note for (a) on light: a bright yellow is under 3:1 on white (`#E8B800` 1.86), so use `#8A6D00` to `#5E7D00` (3.81 and 3.69 on the track) or bright colours in dark mode only.

**D6. Screens built in protected Kotlin** (lock, vault browser, vault viewer). D3 covers XML only, and these have none. Options: (a) restyle through theme and resources only; (b) allow view-code edits, no logic changes, each shown to you first. Recommendation: (b).

**Earlier decisions**

**Answered 2026-12-03: the owner accepted all four recommendations ("accept all, start Gate 1").** Notes: `fix/upload-arc-drag-magnify` edits Home's bottom bar, so Home waits until it is merged or dropped (start with Login). Package installs are blocked in this workspace, so D4(1) cannot run: build and tests stay NOT TESTED.

**D1. Three places where the brief and the installed skill disagree.**

| Brief | Skill rule | Recommendation |
|---|---|---|
| Yellow-to-lime gradient | "A gradient is allowed only as a small tone shift inside one neutral... Never from one hue to another." | Keep the gradient in one place only: the fill of the storage ring and arc, where the colour means "space used". Never on surfaces, buttons or text |
| Translucent glass | "do not swap one trend for another like glass, grain, noise, neon or bento grids" | At most one glass surface, the bottom bar, with a solid fallback. Sheets and cards stay solid. Final ruling in Gate 1 B4 |
| Big bold login headline | "No 700 to 900 headings" and "Hierarchy comes from size and color, not from weight" | Make the headline large at weight 600 |

**D2. PR #5 and the redesign will collide.** It is a 4,300-line draft that adds five screens in the old style and edits five screens on the redesign list. Options: (a) finish and merge PR #5 first, then redesign everything once; (b) redesign `main` now, starting with screens PR #5 does not touch (Home, Login, Calendar, Search), and restyle the PR #5 screens after it merges. Recommendation: (b).

**D3. Vault and app lock screens.** The brief lists them for redesign and also forbids touching Vault and security files. Recommendation: layout XML, drawables and strings only for those screens. Any change needed in a `.kt` file under `security/`, `vault/` or `ui/vault/` stops and comes to the owner first.

**D4. Verification.** Two parts. (1) Allow installing JDK 17, the Android SDK, the NDK and Rust in this workspace to attempt the build and unit tests. This adds nothing to the repo. (2) Decide in Gate 1 whether to add a test-only screenshot library, so layouts can be rendered without an emulator. Without it, no screen can be visually checked here. Recommendation: yes to (1) now, decide (2) at Gate 1 with alternatives listed.

## Decision log

| Date | Decision | Reason | By |
|---|---|---|---|
| 2026-12-04 | Design system approved; Login first | Owner reply | Owner |
| 2026-12-04 | L1 to L3 accepted; build Login | Owner reply | Owner |
| 2026-12-04 | Login approved ("approve Login"). No device results were reported, so the manual checks stay NOT TESTED | Owner reply | Owner |
| 2026-12-04 | C1 to C3 accepted; build Calendar | Owner reply | Owner |
| 2026-12-04 | Calendar approved ("approve Calendar"). No device results reported | Owner reply | Owner |
| 2026-12-04 | Folder list before Search; upload-arc branch left as is | Owner did not choose; builder's stated recommendation, reversible at plan review | Builder |
| 2026-12-05 | F1 to F3 taken as recommended | The build was already on the branch; owner said "Continue working" | Builder |
| 2026-12-05 | Folder list approved; S1 to S3 accepted ("approve"). No device results reported | Owner reply | Owner |
| 2026-12-05 | U1 to U3 taken as accepted; build Upload screen | Owner replied "yes to S1–S3" while U1 to U3 were the open questions | Builder |
| 2026-12-05 | Upload screen approved ("approve"). No device results reported | Owner reply | Owner |
| 2026-12-05 | P1 to P3 accepted; build Upload sheet | Owner reply | Owner |
| 2026-12-05 | Upload sheet approved ("Approve start the next plan"). No device results reported | Owner reply | Owner |
| 2026-12-05 | W1 to W3 accepted; build viewer | Owner reply | Owner |
| 2026-12-05 | Picture-in-picture video added on `feature/pip-video` (`9974dd2`, cut from `a3f7c69`), outside the redesign. Off when App lock or Hide preview is on. CI passed (run 47503095633); device NOT TESTED | Owner asked for it | Owner |
| 2026-12-04 | No gradient anywhere (D5) | The arc shows dusty share, not space used | Owner |
| 2026-12-04 | Appearance-only edits to protected view code, each shown first (D6) | These screens have no layout XML | Owner |
| 2026-12-03 | D1 to D4 accepted as recommended | Owner reply | Owner |
| 2026-12-03 | Skills vendored into `.agents/skills/` on the redesign branch | The rules stay with the branch and can be read by anyone reviewing it | Builder |
| 2026-12-03 | Working document lives at `TelegramStorageApp/docs/redesign/WORKING.md` | Versioned with the code it describes | Builder |
| 2026-12-03 | Design tokens will be XML theme attributes, styles and resources | The app is XML Views, not Compose | Builder, from code |

## Bug list (not fixed, outside design scope)

Ranked Critical, High, Medium, Low. Full list comes from the Gate 1 audit.

| # | Severity | File | Impact | Suggested fix | Label |
|---|---|---|---|---|---|
| B1 | Medium | `res/values-night/colors.xml` | `colors.xml` says "always dark; no night variant", yet a night file overrides the palette with lavender and violet values. A phone in system dark mode would show a different palette from the documented one | Delete the night overrides or make them match. The redesign replaces both files with a planned light and dark pair | Likely |

## Flow suggestions (for the owner to decide)

1. Release hub: split into Vault tools, Reliability and Library inside Settings.
2. Add a visible delete control to vault rows.
3. Make the folder picker a screen, or drop it since the tiles already open folders.

| B2 | Low | `backup/AutoBackup.kt`, `upload/UploadWorker.kt` | Both use channel ID `uploads` | Confirm this is intended | Likely |
| B3 | Low | `ui/vault/browser/VaultBrowserActivity.kt` | Padding and margins in raw pixels, so spacing shrinks on dense phones | Convert to dp | Confirmed |

## Risk list

| # | Risk | Effect | Mitigation |
|---|---|---|---|
| R1 | No emulator here | No real screenshots, TalkBack or jank data. Visual quality cannot be proven by the builder | Mock-ups for planning, a manual test checklist per screen, owner runs builds from CI on a device |
| R2 | PR #5 edits screens on the redesign list | Merge conflicts and screens in two styles | D2. Redesign untouched screens first |
| R3 | The current theme is dark only and the brief is a light app with a dark mode | Every screen changes at once when base tokens change | Add new tokens beside the old ones. Move one screen at a time. Remove old tokens at the end |
| R4 | Custom Views draw with paint code (`UploadArc`, rings, gauges) | Colours and sizes may be set in Kotlin, outside the theme | Audit each View in Gate 1. Read colours from theme attributes |
| R5 | Vault and lock UI sits inside protected packages | A visual change may need a protected file | D3. Stop and ask each time |
| R6 | Build not yet run in this workspace | A resource error could reach the branch unnoticed | CI runs only on pushes to main or master, pull requests and manual dispatch, so a branch push is not checked. Open a draft PR or dispatch the workflow before merging |

## NOT TESTED register

| Item | Since | Reason |
|---|---|---|
| Local build and unit tests | Setup | No Android SDK here. CI covers them (PR #6) |
| Redesigned Login renders correctly | 2026-12-04 | Needs a device |
| Anything on a device or emulator | Setup | No emulator possible here |
