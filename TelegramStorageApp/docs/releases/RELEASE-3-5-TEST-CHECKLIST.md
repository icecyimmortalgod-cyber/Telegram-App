# Device test checklist — Releases 3–5

## Release 3
- [ ] Wrong passphrase: delay increases and persists after app restart.
- [ ] Saved Messages alert contains only attempt count and timestamp.
- [ ] Pair two phones with the same remote-lock code; send command; verify both lock and temporary files are wiped.
- [ ] Force-stop one paired phone, send command, reopen it; record the expected delivery delay limitation.
- [ ] Export recovery bundle on phone A; import on clean phone B using passphrase + recovery code; open several Vault file types.
- [ ] Hard panic, then restore using a previously exported bundle.
- [ ] Test tampered/truncated ciphertext is refused.
- [ ] Check root/accessibility/casting warnings on test devices.

## Release 4
- [ ] Move a normal file to recycle bin; confirm it disappears from the active list but remains in Telegram.
- [ ] Restore it before 30 days; verify it reappears and opens.
- [ ] Expire an item; verify permanent deletion only after Telegram confirms.
- [ ] Verify a hash-bearing document/video; verify altered bytes fail; confirm recompressed media photos are marked not comparable.
- [ ] Run restore drill while Vault is unlocked.
- [ ] Export/import recovery bundle; verify it does not contain plaintext files.
- [ ] Split and reassemble a multi-part file; compare SHA-256 before/after.
- [ ] Test Wi-Fi-only + charging-only; unplug during upload and verify it retries when constraints return.

## Release 5
- [ ] Add/remove favorites, tags and albums; restart app and verify local metadata persists.
- [ ] Search filenames/tags/albums locally.
- [ ] Review duplicate groups and move extras to recycle bin.
- [ ] Clear preview cache; confirm saved Downloads are untouched.
- [ ] Open images, videos and PDFs using the existing in-app viewers.
