# 随心控（FreeControl）隐私政策

_Last updated: 18 December 2026_

随心控（FreeControl）is a free, open-source app (GPL-3.0) that lets you use your Android phone as a microphone, speaker, mouse and keyboard for your own computer, and lets the phone and the computer show and control each other's screens. It has no accounts, no ads, no analytics and no trackers. The developer does not collect, receive or store any of your data.

## Microphone audio

- The phone app records the microphone only while you are streaming. Android shows its microphone indicator and a "Streaming to …" notification the whole time.
- The audio goes **directly from your phone to the computer you connected to**, over your own Wi-Fi network, a USB cable or Bluetooth. It is not sent to the developer or to any server.
- The audio is not recorded or saved on the phone or the computer. The computer app passes it to a virtual microphone as it arrives.
- If you turn on "Play computer audio here", your computer's sound is streamed back to the phone the same way, directly over your own connection, and is not saved.

## Mouse and keyboard

- Allowing input control also lets the phone run quick actions, including programs and commands, on the computer. Use only your own phone on a trusted network. The computer remembers this choice until you stop control in the window or tray.
- Edited quick actions, including any text or commands, are saved on the phone. When tapped, the action is signed and sent over the normal input connection. The computer returns a result, not the command output. Wi-Fi input is not encrypted. Avoid putting sensitive information in these actions.
- While you use the Mouse or Keyboard screens, the phone sends your touches, pointer movements, button and key presses, and the text you type **directly to the computer you connected to**, over the same connection as the audio. Nothing is sent to the developer or to any server.
- The computer applies them as they arrive (Windows: SendInput; Linux: uinput). Typed text and key presses are not recorded or saved on the phone or the computer, and they are not written to the log file.
- The air mouse reads the phone's gyroscope only while the air mouse is in use, to move the pointer. The readings are turned into pointer movement on the phone and are not saved.
- The Copy, Paste and similar shortcuts send key presses (such as Ctrl+C) to the computer. These shortcuts do not read either device's clipboard. The one place FreeControl reads a clipboard is Ctrl+V in the phone window, described under Screen sharing.

## Screen sharing and control

Screen sharing is off until you start it, and you can stop it at any time from either device.

- **Phone screen on the computer.** The phone asks you before its screen is shown, unless you chose "Don't ask again" for that computer. To be asked again, open *Screen* in the phone app while connected to that computer and tap *Ask again*. While it is shown, the computer sees everything on the phone's screen, including notifications. FreeControl shows a notification on the phone while it is sharing.
  - With **USB or Wireless debugging**, the computer starts FreeControl's screen helper on the phone through Android's debugging connection.
  - In **Basic mode**, Android's own screen recording prompt appears each time.
- **Computer screen on the phone.** Compare the codes before clicking **Allow** the first time. The computer remembers the verified phone and whether you allowed control. **Stop** ends the current share. **Revoke trust** under **Trusted screen viewers** ends sharing and requires a new approval. Phones without a signing identity need approval each time. Screen access is separate from quick actions. A bar stays on the screen during sharing.
- The picture goes **directly between your phone and your computer**. It is not sent to the developer or to any server, and FreeControl does not record or save it. The screenshot button in the phone window makes the phone take an ordinary screenshot, which Android saves on the phone.
- **Clicks, touches and typed text** sent through a shared screen are applied as they arrive. They are not saved and not written to the log file.
- **Clipboard.** If you press Ctrl+V in the phone window, FreeControl reads the text on the computer's clipboard and types it on the phone. It does not read the computer's clipboard at any other time, and it never reads the phone's clipboard.
- **Phone sound on the computer.** If you turn this on, the sound of the phone's videos, music and games is sent to the computer and played there. It is not saved. Android asks for screen recording permission, because that permission also covers playing sound.
- **Encryption.** Screen pictures and the control that goes with them are encrypted between the two devices when they connect directly, and a 6-digit code lets you check that you are connected to the right device. With USB or Wireless debugging they travel over Android's debugging connection instead. Sound, and the separate Mouse and Keyboard screens, use FreeControl's normal connection, which is not encrypted by FreeControl on Wi-Fi. Use a network you trust.

## Accessibility service (version from GitHub only)

Basic mode can use an Android Accessibility service called **随心控控制** (FreeControl control), so the computer can tap, swipe, press Back or Home, and type on the phone without USB debugging. It is off until you turn it on in Android's Accessibility settings, and you can turn it off there at any time.

- It acts only on what your computer sends during a screen-sharing session you allowed.
- To type or delete text, it reads the text in the field you are typing in and puts the changed text back. This happens on the phone. The service does not save that text or send it anywhere.
- It does not collect anything else from your screen or your apps.

The **Google Play version does not include this service**.

## Camera (QR code)

The "Scan QR" button uses the Google Play services code scanner. Google Play services shows the camera view and returns only the text of the QR code to FreeControl. FreeControl never receives camera images. The QR code holds your computer's name, local network address and port.

## Data kept on your devices

- **Phone:** your settings and the list of computers you have connected to (the name and local network address of each). FreeControl also creates a random install ID, not linked to your device or to you, so a computer can recognise a phone you allowed to use its mouse and keyboard. It also keeps the names of computers you chose not to be asked about again when they show the phone's screen. To connect to the right computer automatically, the phone keeps a local fingerprint of each Wi-Fi network (a hash derived from the network name/ID, subnet and gateway, not sent anywhere) and the computer that last connected successfully on that network. This stays on the phone, apart from the install ID and the phone's name, which are sent to computers you connect to. If Android's own backup is turned on for your Google account, Android may include these settings in your device backup. You can remove saved computers in the app, or clear everything by uninstalling it.
- **Phone identity:** the phone uses a signing key in Android Keystore. It sends the public key and signatures for quick actions and desktop viewing. The private key stays on the phone.
- **Computer:** the app's settings, approved input devices, trusted viewers (public key fingerprint, phone name, display and control permission), and a local troubleshooting log. You can revoke viewer trust even when the phone is offline.

## Network connections

- Between your phone and your computer, as described above.
- **Version from GitHub only:** the phone app downloaded from GitHub checks `api.github.com` for new releases and downloads updates from GitHub. GitHub receives the usual request information, such as your IP address, under [GitHub's privacy statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement). The **Google Play version does not do this**: Google Play delivers its updates.
- **Computer app:** the version downloaded from GitHub checks GitHub for updates; the **Microsoft Store version** gets its updates from the Microsoft Store instead. When you choose to install a helper, it downloads the VB-Audio virtual cable from vb-audio.com or Google's Android platform-tools (for USB) from Google.

## Children

FreeControl is not directed at children and collects no personal information from anyone.

## Changes

Changes to this policy are published in this file. Its full history is visible in the repository.

## Contact

Questions or concerns: open an issue at <https://github.com/OuO1107/Phone-Input/issues>.
