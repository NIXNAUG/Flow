# Hotspot Sharing

English | [中文](zh/hotspot.md) | [Back to README](../README.md)

Lets computers, tablets, and other devices on the phone's hotspot use Flow's proxy chain, without root. Android only.

| | Auto | Manual |
|---|---|---|
| Setup on the phone | Pair once | None |
| Setup on each device | None | Set an HTTP proxy in Wi-Fi settings |
| Devices without a proxy set | Use the chain | Use the phone's own connection |
| Requirements | Generally Android 13 or later; depends on the device | No extra requirement |

Auto mode has so far been tested on Android 17 only.

## Auto Mode

Android does not let regular apps route hotspot traffic. Flow uses the system's **Wireless debugging** to start a helper process with shell privileges. Each phone needs to be paired once:

1. Turn on **Phone Hotspot**, choose **Auto**, and complete the steps listed in the app.
2. In Developer options, turn on **Wireless debugging**, tap its text to open the details page, then tap **Pair device with pairing code**.
3. Keep that dialog open, pull down the notification shade, and enter the 6-digit code in the Flow notification.

Notes:

- Wireless debugging can only be turned on while connected to Wi-Fi. This is a system restriction. You can disconnect after pairing.
- After a reboot, the phone needs to connect to any Wi-Fi network once before the helper can start again.
- When the helper starts, it grants Flow permission to change secure system settings (`WRITE_SECURE_SETTINGS`). Flow uses it to turn on **Wireless debugging** and **USB debugging** when needed; the helper relies on USB debugging to keep running.
- USB debugging stays on after pairing. You can turn it off when you are not using the hotspot.
- When the proxy is stopped, the hotspot is turned off first.

## Manual Mode

In the Wi-Fi settings of each device, set an HTTP proxy with the address `flow.local` and port `7890`, or use the hotspot IP shown in the app. Devices without a proxy set use the phone's own connection.

## Troubleshooting

**No notification for the pairing code**

Make sure Flow is allowed to post notifications and the pairing dialog is still open. Closing the dialog invalidates the code, and a new one is needed.

**The hotspot could not route through the proxy**

Some devices do not hand hotspot traffic to a test network, and auto mode cannot work on them. Flow turns the hotspot off so that traffic does not go out directly. Use manual mode instead.
