# Two-phone checklist

Manual checks on two real phones, A and B. Record the phone model, Android version and
commit for each run. Tick a box only when you saw the expected result.

Use test profiles and throwaway PINs. This is a debug build with an insecure stand-in for
private set intersection: never use it with real personal data. Release builds cannot run
disclosure yet.

**Order matters.** A wipe deletes the invite identity. Run the wipe section last, and on
B first. Wiping A (the founder) changes the founder key, so both builds must be made again.

## 1. Build and install

Both phones need Bluetooth LE and a camera. Build from the same machine each time, so that
an update keeps the app data.

- [ ] Build the founder app: `sh scripts/gradle.sh :app:assembleDebug -Pkoocheh.founder=true`
- [ ] Install on A: `adb install -r app/build/outputs/apk/debug/app-debug.apk`
- [ ] Open "Tools" on A, accept the briefing, and copy the founder public key (64 hex digits).
- [ ] Rebuild with `-Pkoocheh.founder=true -Pkoocheh.founderKey=<key>` and install over A.
- [ ] Rebuild with `-Pkoocheh.founderKey=<key>` only and install on B.
- [ ] Finish setup on A and create a PIN of at least 6 digits.
- [ ] On B, accept the briefing. "Continue" stays disabled until the box is ticked.
- [ ] B shows its code. On A: Settings, Invite someone, Scan their code. B: Scan invite.
- [ ] B reaches PIN creation. Create a PIN.
- [ ] The same invite does not activate a different install.

## 2. Permissions

- [ ] After the first unlock, each phone asks for the Bluetooth permissions (location on
      Android 11 and older), and on Android 13 or newer for notifications.
- [ ] Allow them, and turn Bluetooth on when asked.
- [ ] A generic notification ("Running") appears, with no names or counts.
- [ ] On B, deny Bluetooth: the app stays usable and does not crash. Then allow it in system
      settings, force stop the app, open it and unlock.

## 3. Discovery

- [ ] On both phones, fill in the **Social** profile (nickname, age range, a line) with at
      least three identical tags and one different tag each. The default threshold is 3.
- [ ] Keep the phones a few metres apart. Within a few minutes, both show "Someone nearby
      shares N of your interests." with the right number.
- [ ] No nickname, tag or photo is visible yet.
- [ ] With fewer shared tags than the threshold, nobody is shown.

## 4. Tiers

Tap the card on both phones. At each step, confirm on A first and check that nothing new
appears on either phone until B confirms too.

- [ ] Say hello: both see the nickname and the shared tags, not the other tags.
- [ ] Next step: both see the short line and the age range.
- [ ] Blurred photo step: both confirm. **Depends on C-042** for the blurred picture itself.
- [ ] Last step: chat opens. **Depends on C-042**: the clear photo and its blur toggle.
- [ ] Screenshots of these screens are blocked.

## 5. Chat

- [ ] Open chat on both. A message from each side arrives within about 10 seconds.
- [ ] Each message says when it disappears (24 hours at most).
- [ ] Separate the phones until the link drops. Send a message on A. Bring them together:
      it arrives on B.
- [ ] Withdraw on A: A's conversation is deleted at once. B's is deleted at the latest at
      the next contact (move apart, wait 16 minutes, bring together).
- [ ] Meet again, then use Block on A: B is not offered to A again.

## 6. Screen off for 30 minutes

- [ ] Both phones unlocked in the app, then screens off, out of range, unplugged, 30 minutes.
- [ ] Bring them together with the screens still off and wait 5 minutes.
- [ ] Wake them: the notification is still there, and each phone shows the other (or note
      how long it took after waking).
- [ ] Note the battery used and any battery-saver setting of the manufacturer.

## 7. Reboot

- [ ] Reboot B. No notification appears before the app is opened.
- [ ] Opening the app asks for the PIN. Nothing is readable without it.
- [ ] After unlock, the profile is still there and discovery starts again.

## 8. Decoy, PIN limit and disguise

- [ ] Settings, Security: set a decoy PIN and a different wipe PIN.
- [ ] Force stop, open, enter the decoy PIN: only a plain "Notes" screen appears. No
      discovery notification, no real profile, chat or setting.
- [ ] A note added there is still there after the next decoy unlock.
- [ ] Force stop. Enter five wrong PINs: the next try must wait 30 seconds, and the wait
      doubles after each further wrong one. The error gives no hint about other PINs.
- [ ] After the wait, the real PIN works.
- [ ] Choose "Notes" and then "Calculator" under "App icon and name": the launcher shows
      exactly one entry with that name (some launchers need a moment).

## 9. Wipe (last)

- [ ] B: hold the title of the main screen for 3 seconds. All data is gone, the
      notification disappears, and the app starts at setup again.
- [ ] B: set up again with a new invite from A, set a wipe PIN, force stop, and enter it at
      the lock screen: the data is gone.
- [ ] Repeat with five wrong PINs first: the wipe PIN still works during the wait.
- [ ] With "Panic gesture" switched off, holding the title does nothing.
- [ ] After the wipe, B's old profile and chats are not back, and B does not recognise A as
      an earlier match (chat opens only after all steps are confirmed again).
