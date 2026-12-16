# Motion and haptics audit: claude/motion-haptics

16 December 2026

**Status:** Motion fixes and onboarding are on the branch. The audit follow-ups (48 dp calendar toggle, rubber-banding on the main lists) are in a separate commit. Nothing here has been built or run on a phone.

## Scope and constraints

Which of the 20 interaction patterns and the animation principles are in the code, and which are worth building. Animations stay under 300 ms. Onboarding timing and animation stay as they are.

## What changed

| Change | File | State |
| --- | --- | --- |
| Bottom-bar bubble 420 ms to 250 ms | GlassBar.kt | On branch |
| File details fade in and grow from the tapped spot (250 ms) | TouchFeedback.kt, FileDetailActivity.kt | On branch |
| Rolling digits 300 ms to 280 ms | RollingNumberTextView.kt | On branch |
| Screen cut-outs in the shared inset helper | SystemBarInsets.kt | On branch |
| Tab screens follow the back swipe (Android 14+) | BottomNav.kt | On branch |
| Native first-launch onboarding (shown once; skipped when API credentials already exist) | ui/onboarding/, LoginActivity.kt | On branch |
| Calendar mode toggle 40 dp to 48 dp tall | activity_calendar.xml | Follow-up commit |
| Overscroll (rubber band) back on the files grid and day list | activity_calendar.xml | Follow-up commit |
| Dialogs grow out of the tapped spot (250 ms) instead of the screen centre; with no recent tap they keep the normal fade | DialogOrigin.kt, dialogs.xml, 12 screens | Follow-up commit |
| Login start-up shows a shimmering form skeleton instead of a spinner; the spinner stays for button presses | FormSkeletonView.kt, SkeletonView.kt, LoginActivity.kt, activity_login.xml | Follow-up commit |
| Upload queue rows and summary become liquid glass pills: fill glides to the percent (about 270 ms), ripple on the leading edge (linear loop), squash on finish, haptic ticks at 25/50/75% for a single upload, success and error buzz when a file finishes or fails, glass sheet with blur behind (Android 12+) | LiquidPillView.kt, LiquidPillMath.kt, item_upload_row.xml, sheet_uploads.xml, UploadsAdapter.kt, UploadProgressSheet.kt, bg_sheet_glass.xml | On branch, not built or run |
| Picker sheet 300 ms | PickerSheet.kt | No change: it delays the blur, it is not an animation |

## Deliberately not done

- Safe triangle (no hover submenus), anticipation outside onboarding, extra stagger, curved travel, stretch effects, a touch button for the command menu.
- Preview of the screen behind on tab back swipes: each tab is its own screen, kept alive and reordered to the front, so the screen under the current tab can be any other tab, not Home. The system only previews the screen below when Back is a plain finish, which would send Back to the wrong place. Making it work means finishing the other tabs when one opens (dropping the kept scroll positions and state) or moving the tabs into one screen. Neither is a small change, so tabs keep the in-app shrink that follows the swipe.
- Continuous corners in XML shapes: not possible in XML; glass surfaces already have them.
- Overscroll stays off on the recent-files list (it does not scroll by itself) and the filter chips row.

## Known interaction

New installs see onboarding, which then opens the login screen without the launcher action, so the older welcome overlay on the login screen is skipped for them. Existing users who have not saved credentials also see onboarding once.

## Patterns (20)

| # | Pattern | In code? | Note |
| --- | --- | --- | --- |
| 1 | Skeleton loaders | Mostly | Category grid and login start-up; button presses keep a spinner |
| 2 | Optimistic updates | Yes | Trash changes the local list first |
| 4 | Shortcut hints | Yes | Command menu and system shortcut panel |
| 5 | Undo toasts | Yes | Trash; permanent deletes keep dialogs |
| 6 | Stale-while-revalidate | Yes | Local database first, channel sync behind |
| 7 | Pre-rendering | Partly | Tabs stay alive after first visit |
| 8 | Blurred placeholders | Yes | Tiny inline thumbnails |
| 9 | View transitions | Partly | Screen and tab fades; file details grow from the tap |
| 10 | Swipe-to-dismiss sheets | Yes | Standard bottom sheets |
| 11 | Interruptible animations | Yes | Press and bubble retarget mid-way |
| 12 | Predictive back | Partly | Tabs follow the swipe; no preview of the screen behind |
| 13 | Big tap targets | Mostly | Calendar toggle fixed; a layout scan found no other clickable view under 48 dp (views sized in code not covered) |
| 14 | Safe area insets | Mostly | Cut-outs in the shared helper |
| 15 | One-time code autofill | Yes | SMS hint; none for codes sent inside Telegram |
| 16 | Tabular numbers | Yes | Including rolling digits |
| 17 | Balanced headlines | Yes | breakStrategy balanced |
| 18 | Continuous corners | Partly | Glass surfaces only |
| 19 | Idempotency | Yes | Upload queue, login and upload buttons |
| 20 | Safe triangle | No | Not needed |

## Animation principles

| Principle | In code? | Note |
| --- | --- | --- |
| Exaggeration | Yes | Press squash, celebrating mascot |
| Origin awareness | Mostly | Upload fan, file details and dialogs; bottom sheets and popup menus keep the system motion |
| Staggering | Partly | Upload fan only |
| Squash and stretch | Partly | Shrinks on press; no stretch |
| Rubber banding | Mostly | System default; off only on non-scrolling or chip lists |
| Doherty threshold | Likely | Press feedback starts well under 400 ms; not measured |
| Anticipation | No | Not needed outside onboarding |
| Fitts's law | Mostly | See pattern 13 |
| Slow in, slow out | Yes | Linear only on loops |
| Hick's law | Yes | Upload fan stops at 6 choices |
| Follow-through | Yes | Overshoot on release |
| Arcs | Partly | Buttons land on an arc but travel straight |
| Von Restorff | Yes | Centre upload button |
| Under 300 ms | Yes | All non-onboarding animations are 280 ms or less (loops excepted) |
| Interruptible motion | Yes | Dragging off a button cancels the press |
| Secondary action | Yes | Tab icon lifts into the bubble; haptics |
| Solid drawing | Yes | Glass blur and frosted folder |
| Frequency of use | Partly | Tab bubble 250 ms |
| Peak-end | Yes | Mascot celebrates a finished upload |

## To test on a phone

1. Fresh install: onboarding once, then login. Second launch: no onboarding.
2. Phone with saved credentials: onboarding skipped.
3. Android 14+: tab screens follow the back swipe.
4. File details grow from the tapped file in about 250 ms.
5. Landscape with a notch: bar and headers clear of the cut-out.
6. Calendar toggle looks right at 48 dp; files grid and day list stretch at the ends (Android 12+).
7. Login start-up (cold start, and after log out) shows the skeleton, then the form; a button press shows the spinner.
8. Tap a button that opens a dialog (e.g. Settings, Trash, Release hub): it grows from that spot. Open one from the command menu or a keyboard shortcut: normal fade, no glitch. Check no dialog flashes at full size first.
9. Run `./gradlew testDebugUnitTest assembleDebug`.
