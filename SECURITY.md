# Rag House security audit

Date: December 3, 2026 · Scope: the Google TV app, its phone page (the TV's built-in web server), the kids lock, and stored data.

## What was checked

| Area | What we looked for |
|---|---|
| Phone page sign-in | PIN strength, guessing, where the PIN is stored |
| Phone page requests | Other websites using your browser to reach the TV (cross-site requests, DNS rebinding), clickjacking, script injection |
| Uploads | Oversized or booby-trapped image files, file-name tricks |
| Calendar links | Secret link exposure, the TV being pointed at other devices |
| Kids lock | Ways a child could get around it |
| Stored data | Secrets saved on the TV, backups |
| Errors | Internal details leaking to the browser |
| Server load | Too many connections at once |

## Findings and fixes

| # | Problem found | Risk | Fixed by |
|---|---|---|---|
| 1 | The TV PIN was only 4 digits and could be guessed with unlimited tries (10,000 guesses take minutes). | **High** | The PIN is now 6 digits from a secure random source. After 5 wrong tries a phone is locked out for 5 minutes, doubling each time up to 1 hour. 20 wrong tries from anywhere pauses all sign-ins for 10 minutes. Every wrong try is logged. |
| 2 | The PIN was saved in the phone's browser storage and sent with every request, including in photo links. | **Medium** | Phones now sign in once and get a random 64-character token in a cookie that page scripts can't read (`HttpOnly`, `SameSite=Strict`). The PIN is never stored on the phone. The TV keeps only a fingerprint (SHA-256) of each token, and tokens expire after 30 days. |
| 3 | Another website open on a phone could have tried to reach the TV through the browser (cross-site requests or DNS rebinding). | **Medium** | The server only answers requests addressed to the TV's own IP address. Every change must carry a special header that other websites can't add without the TV's permission, and the TV never gives that permission. Requests from other origins are refused. |
| 4 | The parent PIN could be guessed with unlimited tries on the phone page and the TV keypad. | **Medium** | The same lockout applies to the parent PIN on the phone and on the TV. The parent PIN can't be set to the TV PIN. Comparisons take the same time whether a guess is close or not. |
| 5 | Kids could ask Google Assistant to open Settings and turn off the lock, or uninstall Rag House. | **Medium** | While any app is locked, Settings, the Play Store and the app installer need the parent PIN, wherever they're opened from. A parent's PIN unlocks them for 10 minutes. |
| 6 | A booby-trapped image claiming to be enormous could crash the TV. | **Low** | Images over 16,000 pixels on a side or 150 megapixels are refused before decoding. |
| 7 | Calendar links could be plain `http`, sending the secret link unencrypted, or point at devices inside your home. | **Low** | Only `https` calendar links are accepted. |
| 8 | Error messages could show internal details. | **Low** | Unexpected errors now return a generic message. Only our own friendly messages are shown. |
| 9 | Lots of connections at once could tie up the TV. | **Low** | At most 4 requests are handled at a time, with 32 waiting. Extra connections are closed, and slow connections time out after 30 seconds. |
| 10 | The phone page could be framed or loaded with outside scripts. | **Low** | Added a strict Content-Security-Policy, `X-Frame-Options: DENY`, `nosniff` and `no-referrer`. All text shown on the page is escaped. |

## Checked and fine

- Photo names are checked against a strict pattern, so `../` and other path tricks can't read or delete other files.
- App backups are off (`allowBackup=false`), so your calendar links and settings aren't copied to the cloud.
- Only the home screen activity is exported. The math lock, setup and network screens can't be opened by other apps, and the accessibility service can only be started by the system.
- The accessibility service only reads which app opened. It never reads anything on the screen.
- Messages are shown as plain text on the TV, so nothing in a message can run as code.

## Known limits (accepted)

- **The phone page uses plain HTTP on your home Wi-Fi.** Someone already on your Wi-Fi could watch the traffic. HTTPS would need a certificate that phones would warn about every time. Keep your Wi-Fi password strong, and the Network Check will tell you if it isn't.
- **The app's signing key is in the GitHub repository.** It only lets someone build an app that installs over Rag House, and installing anything on your stick already takes the stick in hand or ADB access. To change this, move `raghouse.jks` into GitHub Secrets.
- **Device identity in the Network Check uses names and addresses**, not hardware (MAC) addresses, because Android doesn't allow apps to read them. A device that changes address may show up as "new".

## Network Check (new feature)

The TV can now check your home network: Photos & setup grid → **Network check** tile, or the phone page. It:
- Finds devices on your Wi-Fi by knocking on common ports. It only looks at the TV's own network (`/24`) and changes nothing.
- Flags risky open services, like Telnet, ADB over Wi-Fi, Remote Desktop, VNC, FTP, file sharing and camera streams.
- Flags UPnP on the router, an open or WEP Wi-Fi network, and developer debugging left on the TV.
- Remembers known devices and alerts you on the TV when a **new device** joins.
- Runs by itself every night around 3 AM, and logs PIN failures, sign-ins and lockouts.

Only run it on networks you own or have permission to test.
