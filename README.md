# Rag House for Google TV (Onn 4K stick)

This app replaces the regular home screen on your stick with one styled like the Apple TV home screen. Your family photos fill the top half, like Apple's "Top Shelf", with a greeting and the date. Below them is a grid of big rounded app icons, five across. The highlighted icon lifts up with a soft shine and shows its name, and moving down slides the grid up over a frosted backdrop. The time and weather sit small in the top-right corner. Pressing Home, or turning on the TV, brings you here.

**What it does**
- Shows a slideshow of your family photos with a slow zoom. Tall phone photos are shown whole, on a soft blurred background, so nobody's head gets cut off.
- Shows every app on the stick as an icon in the grid. Netflix, YouTube, Prime Video, Disney+ and Hulu come first.
- **Hold OK** on a tile to move it to the front.
- **Back** switches to photos only. Any button brings the menu back. The menu also hides by itself after a minute.
- Lets you add or remove photos from your phone's browser. There's no cable and no extra app, and a 4-digit PIN keeps strangers out.
- **Messages from your phone** pop up big on the TV.
- **Kids math lock:** locked apps ask math questions first. A parent PIN skips them.
- **Weather** in the corner, with **storm warnings** for your area in a red bar.
- **Night mode** dims the screen on a schedule and shows a big clock.
- **Phone remote:** the phone page opens straight to a remote with arrows, OK, Back, Home, play/pause, volume and one-tap app buttons. Settings are one tap below it.
- **Network check** finds the devices on your Wi-Fi, flags risky settings and new devices, and checks itself nightly.
- **Locked down:** the phone page needs a 6-digit PIN with lockouts after wrong tries. See SECURITY.md for the full audit.
- Scrolls your **Google Calendar** events and your own reminders across the top of the screen, with a pop-up 15 minutes before each event.
- Has tiles for the TV's Settings and for the regular Google TV home screen, so you're never locked out.

---

## 1. Get the app file (RagHouse.apk)

The app gets built on GitHub automatically:
1. On github.com, signed in as **rcgsvcs-sketch**, create a new repository named **RagHouseTV**. It can be private.
2. Upload everything in this folder to it, or ask Claude to push it for you.
3. Open the **Actions** tab. About 5 minutes later, the "Build Rag House APK" run turns green.
4. The app file is then at
   `https://github.com/rcgsvcs-sketch/RaghouseTV/releases/latest/download/RagHouse.apk`

   If the repository is private, download RagHouse.apk from the **Releases** page and use a short link or "Send Files to TV" instead (see step 2).

## 2. Put it on the Onn stick

1. **Turn on developer options:** go to Settings → System → About, then click **Android TV OS build** 7 times until it says you're a developer.
2. From the Google Play Store on the TV, install **Downloader** (by AFTVnews).
3. Allow it to install apps: go to Settings → Apps → Security & restrictions → **Unknown sources**, and turn on **Downloader**.
4. Open Downloader, type the app link from step 1, and press **Go**. When asked, choose **Install**, then **Open**.

   *Other way:* install **Send Files to TV** on the TV and on your phone, then send RagHouse.apk from the phone.

## 3. Make the Home button open Rag House (and turn on the kids lock)

1. In Rag House, open the **Photos & setup** tile.
2. Under "Open Rag House with the Home button", press **Turn it on**.
3. Find **Rag House: Home button and kids lock** in the list and turn it on. Confirm.
4. Press Home. You land on your family photos.

If that switch is grayed out and says "restricted setting", run this once from a computer with ADB:
```
adb connect <stick-IP>
adb shell appops set com.raghouse.tv ACCESS_RESTRICTED_SETTINGS allow
```

## 4. Add your family photos from your phone

1. Make sure the phone is on the same Wi‑Fi as the TV.
2. Open the **Photos & setup** tile on the TV. Scan the QR code with the phone camera, or type the address shown, for example `http://192.168.1.23:8080`.
3. Enter the **PIN** shown on the TV. You only need it once per phone.
4. Tap **Choose photos** and pick as many as you like. They show up on the TV right away.

On that same page you can remove photos, change the name in the greeting, set how long each photo stays on screen, and choose when the menu hides.

## 5. Show your Google Calendar across the top

1. On a **computer**, open **calendar.google.com**. On a phone, use the browser in "Desktop site" mode, because the Calendar app doesn't show this.
2. Click the gear ⚙ → **Settings**. On the left, click your calendar under **Settings for my calendars**.
3. Scroll to **Integrate calendar** and copy **Secret address in iCal format**.
4. On the Rag House phone page, under **Google Calendar**, paste the address and tap **Add calendar**. Add a family or shared calendar the same way.

What you get:
- An **UP NEXT** bar along the top of the TV that scrolls today's and the next couple of days' events. For example: *Today 5:00 PM Dentist • Tomorrow 9:00 AM Job walk • Sat Kids' game*.
- Events turn **gold** when they're less than an hour away.
- A **pop-up** about 15 minutes before each timed event.
- The bar stays visible in photos-only mode.
- **Reminders** you type on the phone page, like "Trash goes out tonight". They can have a time and repeat every day or week, or have no time and stay up until you remove them.
- The TV checks your calendars every 15 minutes. "Check now" on the phone page checks right away. Under Settings, choose how many days ahead to show (default 3).

Keep the secret address private, because anyone who has it can see that calendar. It's stored only on your TV. If you ever share it by mistake, use **Reset** next to it in Google Calendar settings, then paste the new one.

## 6. Send messages to the TV

On the phone page, under **Send a message to the TV**, type who it's from and the message, then tap **Send to TV**. For example: "Dinner at 7, everybody downstairs".
- On the Rag House screen, it shows as a big card until someone presses a button.
- If someone is watching a show, a short notice pops up over it, and the big card is waiting when they come back home.
- The last 10 messages are listed on the phone page.

## 7. Kids math lock

On the phone page, under **Kids math lock**:
1. Check the apps to lock, like YouTube or Netflix.
2. Choose how many questions (default 5), the level, and how long the app stays open afterward (default 30 minutes).
3. **Set a parent PIN** the kids don't know. The first time, type the TV's PIN in "Parent PIN", put your new one in "New parent PIN", and save.

How it works on the TV:
- A locked tile shows a 🔒. Opening it brings up a question with 4 answers to pick from with the remote. A wrong answer says "Try again".
- After the last right answer, the app opens and stays unlocked for the time you chose.
- **Parent PIN** on that screen skips the questions.
- While any app is locked, the TV settings, Photos & setup and Google TV home tiles need the parent PIN, so the lock can't be switched off from the TV.
- With the Home button switch from step 3 turned on, locked apps also ask when they're opened from search, voice or anywhere else.
- From your phone, you can **Unlock all for 1 hour** or **Lock again now**.

## 8. Weather and storm warnings

Weather for Auburndale, FL shows in the top right: the current temperature, the conditions, and the next few days with the chance of rain. To change the town, use **Weather** on the phone page.

Official National Weather Service warnings for your area, like tornado, severe thunderstorm, flood or hurricane, turn the top bar **red** and go first in it. Serious ones also show a pop-up. The TV checks for warnings every 5 minutes and for weather every 15. Both services are free and need no account.

## 9. Night mode

From 10 PM to 6 AM by default (change it under **Night mode** on the phone page):
- The screen dims.
- The menu hides after 20 seconds, leaving a big clock.
- The photos change 3 times slower.

Press any button to bring the menu back. It stays a little dimmed.

## 10. Network check and security

Open the **Network check** tile (it has a shield on it), or the **Security & network check** section on the phone page.
- **Check now** scans your Wi-Fi in about a minute. It lists every device it finds, with any risky open services. Examples: "Android debugging (ADB) is open over Wi-Fi", "UPnP is on in your router", "Your Wi-Fi has no password".
- Problems are color-coded red, orange, yellow or green, and each one says what to do in plain words.
- **New devices:** the first check learns what's normal. After that, any new device is flagged and you get a pop-up on the TV. Tap **Mark all devices as known** once you recognize them.
- It checks by itself every night around 3 AM. When problems turn up, the tile shows a count, like "Network check (2)".
- **Signing in from phones:** the phone page asks for the TV's PIN once, and then that phone stays signed in. Each visit keeps it signed in for another year, so a phone you use never gets asked again. On the TV's Photos & setup screen, **New PIN** changes the PIN and signs everyone out, and **Sign out all phones** does just that. After 5 wrong PINs a phone is locked out for a while.
- While the kids lock is on, Settings and the Play Store need the parent PIN too, so the lock can't be switched off or Rag House removed.

Only scan networks you own. Full details are in **SECURITY.md**.

---

## Optional: remove the regular Google TV home completely

**Easiest way, no computer:** turn on USB debugging (Settings → System → Developer options; if you don't see Developer options, go to System → About and press OK on "Android TV OS build" 7 times). Then open **Photos & setup** in Rag House and press **Turn off Google TV home** under "3. Skip Google TV completely". On the TV, check "Always allow" and press OK when it asks "Allow USB debugging?". Rag House turns off Google's home screen and then turns USB debugging back off. The same button turns it back on. Turn Google's home back on before you ever uninstall Rag House.

The commands below do the same thing from a computer.

Step 3 is the safe way, and it's all most people need. The regular Google TV screen may flash for a split second before Rag House appears. To get rid of that flash, you can switch off Google's home screen with ADB:
```
adb shell pm disable-user --user 0 com.google.android.apps.tv.launcherx
adb shell pm disable-user --user 0 com.google.android.tungsten.setupwraith
```
To undo it:
```
adb shell pm enable com.google.android.apps.tv.launcherx
adb shell pm enable com.google.android.tungsten.setupwraith
```
This also turns off Google TV's "For you" recommendations. A big Google TV update can sometimes turn the regular home screen back on. If that happens, run the commands again.

## For later

- **Change the app:** edit the code, push to GitHub, and a new RagHouse.apk is built. Install it over the old one with Downloader. It's signed with the same key every time, so your photos and settings stay.
- **Code layout:** `MainActivity.kt` is the home screen, `WebServer.kt` the phone page, `PhotoStore.kt` the photo handling, `HomeWatchService.kt` the Home button takeover, and `SetupActivity.kt` the setup screen.
