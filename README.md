# Samipya · सामीप्य

Samipya is an Android host for offline event chat. One phone runs a local-only Wi-Fi hotspot and serves the guest chat page. Guests on iPhone and Android use their existing browser.

## Build the Android APK

The [GitHub setup guide](detail-design/GITHUB-ACTIONS-APK-SETUP.md) explains the private repository and download flow. Push the project to GitHub and run **Actions → Build Android APK**. A successful run publishes `samipya-debug` containing `app-debug.apk`.

With JDK 17 and Android SDK 35 available, the equivalent local command on Windows is:

```powershell
.\gradlew.bat --no-daemon :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

The APK output is `app/build/outputs/apk/debug/app-debug.apk`.

## Try the offline flow

1. Install the debug APK on the Android host. Turn off mobile data on the test phones and use no venue network.
2. Tap **Start hosting**, grant the requested permission, and create a room. Keep the host app open.
3. On an iPhone and another Android phone, scan **Show Wi-Fi QR** and confirm the join. Stay connected if the network reports no internet. Scan **Show room QR** and open it in Safari or Chrome. A guest already on the hotspot skips the Wi-Fi QR.
4. Tap another guest in **People**, exchange messages, and check the pinned meetup card. Add another room, confirm guests can switch, and close just one room. Verify the other room keeps serving.
5. Step out of range and return. Check that an accepted message appears once and the guest sees messages they missed. Repeat after refreshing a browser tab.

The pilot runs in memory and uses local HTTP. Treat room chats as non-sensitive. Host restart or **Stop hosting** ends the run and clears its history. Hotspot address discovery, client capacity, screen-lock behavior, and QR handling vary by device and need physical verification before use at an event.

Guest polling returns a fresh participant-scoped snapshot only when its contents change. The browser retains unread positions locally and retries pending sends with stable message IDs while the tab remains open.

Implementation documents: [product plan](detail-design/OFFLINE-EVENT-CHAT-PLAN.md), [technical flow](detail-design/OFFLINE-EVENT-CHAT-TECHNICAL-FLOW.md), and [execution plan](detail-design/OFFLINE-EVENT-CHAT-EXECUTION-PLAN.md).
