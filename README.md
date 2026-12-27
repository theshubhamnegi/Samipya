# Samipya · सामीप्य

Samipya sends notes, contacts, and links over Bluetooth LE and hosts offline event chat. An Android host phone can run a local-only Wi-Fi hotspot and serve the chat page to guests in their browsers.

## Build the Android APK

The [GitHub setup guide](detail-design/GITHUB-ACTIONS-APK-SETUP.md) explains the private repository and download flow. Push the project to GitHub and run **Actions → Build Android APK**. A successful run publishes `samipya-debug` containing `app-debug.apk`.

With JDK 17 and Android SDK 35 available, the equivalent local command on Windows is:

```powershell
.\gradlew.bat --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The APK output is `app/build/outputs/apk/debug/app-debug.apk`.

GitHub Actions caches Gradle dependencies. If Maven Central returns HTTP 429, the workflow retries the same checks once through the Google-hosted Maven Central mirror. [Maven Central rate-limit guidance](https://central.sonatype.org/faq/429-error/)

## Send a note or contact nearby

1. Install Samipya on two Android phones and turn on Bluetooth. In **Send nearby**, choose a type, enter an item, and tap **Broadcast**. Keep Samipya open during the 60-second offer.
2. On the receiving phone, open **Receive nearby → Scan**, grant the requested Bluetooth and location access, and tap the offer code shown on the sender’s screen. Samipya uses these permissions to discover beacon frames and does not record location. [Android Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)
3. Preview the received item. Copy a note, open the dialer or save a contact, open the browser, or compose an email. The app only opens another app after the recipient taps the relevant action.

Samipya uses an **Eddystone-UID beacon** to advertise its namespace and a fresh offer code. After the recipient selects it, Samipya reads the message over a Bluetooth GATT characteristic, with a 480-byte UTF-8 limit. Anyone nearby who can read that service can receive a broadcast. Use it for items you intend to share publicly. Browse offers in the Android app’s **Receive nearby** screen. [Eddystone-UID format](https://github.com/google/eddystone/tree/master/eddystone-uid)

**Show QR** puts a single item on screen without starting a hotspot or joining a room. Phone, link, and email QRs point to the dialer, browser, or email composer where the scanning app supports those actions. A plain note needs a scanner that can display text. Web links still need network access if their destination is remote.

## Join a chat room

1. Install the debug APK on the Android host. Turn off mobile data on the test phones and use no venue network.
2. Tap **Start hosting** and grant the requested permission. Samipya opens a default room. Keep the host app open.
3. On the guest phone, scan **1. Wi-Fi QR** and confirm the join. Stay connected if the network reports no internet. On the host tap **Next: chat QR**. The guest scans that second QR and opens its link in Safari or Chrome. A guest already on the hotspot starts with **2. Open chat QR**.
4. The guest's browser opens a chat with **Host**. On the Android app tap **Chat with Guest 1** and send a reply. Then join with another guest and tap them under **People** to test guest-to-guest chat. Add another room, confirm guests can switch, and close one room while the other keeps serving.
5. Step out of range and return. Check that an accepted message appears once and the guest sees messages they missed. Repeat after refreshing a browser tab.

The pilot runs in memory and uses local HTTP. Treat room chats as non-sensitive. Host restart or **Stop hosting** ends the run and clears its history. Hotspot address discovery, client capacity, screen-lock behavior, and QR handling vary by device and need physical verification before use at an event.

Guest polling returns a fresh participant-scoped snapshot only when its contents change. The browser retains unread positions locally and retries pending sends with stable message IDs while the tab remains open.

Implementation documents: [product plan](detail-design/OFFLINE-EVENT-CHAT-PLAN.md), [technical flow](detail-design/OFFLINE-EVENT-CHAT-TECHNICAL-FLOW.md), and [execution plan](detail-design/OFFLINE-EVENT-CHAT-EXECUTION-PLAN.md).
