<picture>
  <source media="(prefers-color-scheme: dark)" srcset="https://gist.githubusercontent.com/anpaiss/78cf5eb76ad50594402b9778008a00a8/raw/NotifyBridge-card-dark.svg">
  <img alt="Downloads and latest release" src="https://gist.githubusercontent.com/anpaiss/78cf5eb76ad50594402b9778008a00a8/raw/NotifyBridge-card-light.svg">
</picture>

![NotifyBridge for Hammerhead Karoo](docs/banner.png)

# NotifyBridge

Your phone's messages and calls on the Hammerhead Karoo, in large type at the bottom of the ride screen, and only the ones you choose: app by app, and on WhatsApp and Slack person by person, group by group and channel by channel.

Two small apps, one on the phone and one on the Karoo, talking over Bluetooth. No account, no internet, no server in between. Paired once with a code, so every message travels encrypted and only your Karoo can read it.

![The message popup in its three text sizes, on the Karoo](docs/text-sizes.png)

## What you get

**On the ride screen.** Each message arrives as a popup at the bottom of the screen, where it does not cover the numbers at the top: the sender and the text in large bold type, up to eight lines, the app's name below. It takes the app's colour (green WhatsApp, blue Telegram, orange for the others), plays two short beeps, and goes away after 10 seconds or with a tap. A call has a ring of its own, three rounds of two alternating tones, unlike any Karoo sound.

**Your choice of text size.** Small, Medium or Large, in the Karoo app. **Test popup** shows a sample message in the size you chose, without waiting for a real one.

**One popup at a time.** If a popup of my other extensions is on screen, the message waits for it, 30 seconds at most.

**Only what you choose**, on the phone:

- apps: each app appears in the list the first time it posts a notification, switched off. WhatsApp, SMS and calls are on from the start;
- WhatsApp: each person and each group appears under it after their first message, switched off. Switch on your family, leave the busy groups off;
- Slack: the same, with each direct message and each channel; a channel's threads go with the channel. Slack decides what makes a notification (its own settings: all messages, mentions only, keywords), NotifyBridge then picks among them;
- calls: a switch of their own, whatever app rings.

**Encrypted, paired once.** Bluetooth reaches anyone nearby. The first time, phone and Karoo pair with a six-digit code you compare on the two screens; from then on every message is encrypted with a key only the two of them hold, and a Karoo that is not paired receives nothing it can read.

**Read them again.** Every message also goes to the Karoo's notification centre, during a ride too: a popup you closed, or one that waited too long behind another, is still there. Not riding, that is the only place it goes, as the Karoo's own notifications do.

**A Messages field**, to put on any ride page: how many messages came in this ride and who sent the last one, at what time. Tap it and the last 10 open over the ride screen, newest first, each in its app's colour; a tap closes them, or 30 seconds. They are kept in memory only and cleared when the ride ends. Its look is chosen in the Karoo app: Panels (the default, the look of the other extensions, light by day and dark at night as the Karoo) or Classic.

![The Messages field under two switches, and the list a tap opens](docs/messages.png)

**Quick replies** (optional, off until you switch them on in the phone app). Answer a message from the Karoo with one of four short texts: three fixed ones ("Riding, I'll call you later", "All good", "On my way") and one of your own, all written on the phone. Hold the message popup for a second, choose a text, then hold **Hold to send** until the bar fills: a bump on the trail or a tap by mistake sends nothing. The messaging app sends the reply from your phone, as if you had answered from its notification: to the person, or to the whole group (the Karoo says "(group)"). It works while the message's notification is still on the phone; once you have read it there or on a computer, the Karoo says the reply could not be sent. Tried with WhatsApp; Telegram, SMS and Slack show the same reply button on the phone.

**Silence a chat until the end of the ride** (on by default; a switch in the phone app turns it off). The same panel has a red **Silence** button: hold **Hold to silence** until the red bar fills, and that person or group stops reaching the Karoo. On the phone its switch goes off; when the ride ends it comes back on by itself, and the phone app asks whether to keep it off. It works with quick replies off too, for any app that tells which conversation a message belongs to: tried with WhatsApp and SMS.

![Hold the popup, choose a quick reply or Silence, then hold to confirm](docs/quick-replies.png)

![The Karoo confirms the silence; after the ride the phone app asks whether to keep it off](docs/silence.png)

**inReach check** (optional). If you carry a Garmin inReach paired with the phone, the Karoo can warn you 1–2 minutes after the start when the inReach is neither connected to the phone nor seen nearby: off, or with its Bluetooth off. The warning turns the screen red, all but the radar bar on the screen's edges, with a siren every 10 seconds, until you tap it (the siren stops by itself after 10 minutes).

## Why it exists

My work groups kept buzzing on my rides, to be closed one by one in the woods. NotifyBridge is built around one idea: let through only the people I want to hear from while I ride, in type I can read at speed, with a reply I can send without stopping.

## Install

You need both apps: the phone app sends, the Karoo extension shows.

**On the Karoo**

1. Download `NotifyBridge.apk` from the latest release and sideload it, for example from the Hammerhead companion app, or with `adb install -r NotifyBridge.apk`.
2. Open **NotifyBridge** from the Karoo's extensions and tap **Allow popups over the ride screen**. Without it, messages use the Karoo's own alert at the top of the screen.
3. Choose the text size and tap **Test popup** to see it.

Once installed it appears in the Karoo **Extensions** library, and the Karoo checks there for a newer release.

**On the phone** (Android 12 or newer)

1. Download `NotifyBridge-phone.apk` from the same release and open it to install it.

   Google Play Protect may warn about it, or block the install. This is normal for an app installed from a file that asks for notification access: NotifyBridge needs it to read the messages it sends to the Karoo, and harmful apps ask for the same permission, so Play Protect is wary of all of them. The warning is about that permission, not about anything found in the app: no antivirus engine on VirusTotal flags it, and the code is open here (see [Is it safe?](#is-it-safe)).
2. Open **NotifyBridge**, tap **Start bridge** and allow **Nearby devices** (Bluetooth) and notifications.
3. Tap **Notification access** and switch NotifyBridge on.

   On Android 13 and newer the switch is greyed out at first, with "Restricted setting": Android does this for every app installed from a file rather than from the Play Store. Tap **App info**, then the **⋮** menu at the top right, then **Allow restricted settings**, and go back to **Notification access**. The app's first line says when access is granted.

**Pair them, once**

1. On the phone tap **Pair a Karoo**. You then have 2 minutes.
2. On the Karoo open **NotifyBridge** and tap **Pair with phone**.
3. Both screens show a six-digit code. If it is the same, tap **Same code: pair** on both. The phone then says "Paired with a Karoo", the Karoo "Messages encrypted".
4. Tap **Send test** on the phone: during a ride it appears as the popup, otherwise in the Karoo's notification centre.

Until they are paired, no message reaches the Karoo. Pairing again (a new phone, a reinstalled app) asks first and replaces the key only when the new pairing succeeds. **Forget paired Karoos** on the phone deletes the keys, after a red warning.

If another app on the phone also sends its notifications to the Karoo, the same message can show twice: keep one of the two for messages.

## How it works

The phone app reads the notifications Android shows, through the notification access you grant, and keeps only those of the apps, people and groups you switched on. It sends each one as a short Bluetooth Low Energy message to the Karoo: the app's name, the title (the sender, or the group) and the text, shortened to fit one message. Besides the messages it only tells the Karoo, when asked, whether it is still subscribed, whether a Garmin inReach paired with the phone is connected and, if quick replies are on, their texts. It acts on a notification in one case only: a quick reply you sent from the Karoo, with quick replies switched on. Then it uses the notification's own reply button, as you would from the notification shade, with one of the texts you wrote on the phone. The Karoo sends only the number of the message and of the text, never words of its own: even someone holding your Karoo can send nothing but your texts, and only to a message that just arrived. With quick replies off, the phone ignores any request. A silence from the Karoo does not touch the notification: the phone switches that chat off in its own list, and back on when the Karoo says the ride is over (or after 12 hours, if the Karoo cannot tell it).

Everything after pairing is encrypted: the messages, and the answer about the link and the inReach. In clear there is only whether the Karoo is subscribed and paired.

The Karoo extension looks for the phone by the Bluetooth service it advertises, connects, and checks the link every minute; when the phone goes out of range it looks again, at full speed for 2 minutes and then in low-power mode, and reconnects by itself. Every message becomes a Karoo notification, and during a ride also our popup.

## Pairing and encryption, in detail

- Pairing is an ECDH key exchange on P-256. The Karoo first sends only a hash of its public key and reveals the key after it has the phone's, so someone in between cannot try key after key until the codes match: one chance in a million. The six-digit code comes from the two public keys; comparing it is what proves no one is in between, so do compare it.
- The shared key is derived from the ECDH secret and the two public keys. Each message is sealed with AES-256-GCM and a random nonce: a message altered on the way, or sealed with another key, is refused.
- Each message carries its time, and the Karoo drops one older than 5 minutes: a message recorded on the air cannot be shown again later.
- A quick reply goes from the Karoo to the phone sealed the same way, with its time: the phone refuses one that is not sealed with the paired Karoo's key, older than 5 minutes, or for a message already answered. Each message has a number of its own, usable once. A silence, and the end of the ride, are sealed the same way.
- The keys stay in each app's private storage. A device nearby can still connect to the phone and see that something is sent, and when, but not what.

## Privacy

No internet permission in either app, no account, no analytics. Your notifications go from the phone to the Karoo over Bluetooth and nowhere else, encrypted. The choices you make and your quick reply texts stay on the phone. Both apps keep a short log of their own in their private storage, for troubleshooting: times, app names, link events, never the text of a message, nor which reply went to whom, nor which chat was silenced.

## Sibling extensions

- [BetterETA](https://github.com/anpaiss/BetterETA): arrival time that learns how you ride
- [PoiAhead](https://github.com/anpaiss/PoiAhead), [BigFields](https://github.com/anpaiss/BigFields), [AutoLoopKaroo](https://github.com/anpaiss/AutoLoopKaroo), [KarooAxsRatio](https://github.com/anpaiss/KarooAxsRatio), [BoschData](https://github.com/anpaiss/BoschData), [BatteryUsage](https://github.com/anpaiss/BatteryUsage)

All of them on [lagorai.bike/extensions](https://lagorai.bike/extensions/).

## Is it safe?

- The code is all here, open source.
- Both APKs of each release are checked on VirusTotal, and the release notes link the reports. Version 1.3.0: none of the 66 engines flag [NotifyBridge.apk](https://www.virustotal.com/gui/file/cd8531895b801e217c5f642a9e0cb1b4e25854f4c0530e1155b3b9ae97f864fe), none of the 60 flag [NotifyBridge-phone.apk](https://www.virustotal.com/gui/file/d53c9e3deb2c5e1f3f05ae3210f86d66f526849c73f9048208ce346218e945ab).
- Compare the SHA-256 in the release notes with the files you downloaded (`certutil -hashfile NotifyBridge.apk SHA256` on Windows, `sha256sum NotifyBridge.apk` elsewhere). Version 1.2.0:
  - `NotifyBridge.apk`: `548a5d1c0e34021d99f4e9c5abd9233e438cccf88ce39dbdbe7878f3d1f62cc7`
  - `NotifyBridge-phone.apk`: `308df9ad18071d124975a7d78888aef6522213363db8a030cb85974bb5fa9919`
- The APKs are built by GitHub Actions from the tagged source, with a signed provenance. Check it with `gh attestation verify NotifyBridge.apk -R anpaiss/NotifyBridge` (and the same for `NotifyBridge-phone.apk`).

## Changelog

- **1.4.0** (19/12/2026)
  - Messages field in the panels' look of the other extensions, light by day and dark at night as the Karoo; Classic, the look before, can be chosen in the Karoo app.
  - Message popup: up to 8 lines, so a long WhatsApp no longer stops at the 4th.
  - Popups keep clear of the radar bar on both edges of the screen.
  - An urgent warning from another extension (ice, mechanical alert, alarm) no longer waits behind a message popup: the message closes and stays in the Messages field. The inReach alarm never gives way.
  - New icon: a speech bubble, on the Karoo and on the phone.
  - Pairing after a fresh install: the Karoo looks for the phone as soon as the Bluetooth permission is given, and waits for it, instead of "No phone found" at once.
  - HOLD TO SEND: a reply can no longer be sent from a popup that has already closed.
  - inReach check: no more false "inReach not found" alarm when the phone connects shortly after the start of the ride.
  - Silences: a chat switched back on by hand no longer makes the next ride's silence end at the first message.
- **1.3.0**
  - Quick replies: all four can now be written in your own words and your own language, any alphabet, up to 30 characters each.
  - Phones with Android 12: the bridge no longer stops at the first message.
  - A long message is shortened to fit, text first and then title, and an emoji is never cut in half.
  - Privacy: the phone's log of a blocked message names only the app, no longer the contact's name or WhatsApp number.
  - Karoo: when the phone reconnects, the old link going down no longer drops the new one; the same message is never shown twice; the sound plays when the popup appears, not before.
  - Silences: a chat you switch back on during the ride stays on, and the end-of-ride question covers chats silenced on earlier rides too.
- **1.2.0** (29/11/2026)
  - Silence a chat from the Karoo until the end of the ride: Silence in the quick reply panel, hold the red bar. The phone switches the chat off, back on when the ride ends, then asks in the app whether to keep it off. On by default, with a switch in the phone app to turn it off. Tried on 29/11/2026 with WhatsApp and SMS during test rides, not yet on a real ride.
  - Phone: WhatsApp group names in the list without the unread count ("Family (2 messages)") and in alphabetical order.
  - Phone: each section in a framed card, Replies and silence together, and the app list in alternate stripes, each app with its people and groups in one block.
  - Phone: the first line shows the bridge's live state (Karoos connected and paired).
  - Quick replies from the Karoo, off until you switch them on in the phone app: hold the message popup, choose one of four texts (three fixed, one of your own), hold to send. The messaging app sends it from the phone. Tried on 27/11/2026 with WhatsApp during a test ride, not yet on a real ride.
  - Phone: says "Paired with a Karoo" instead of a count, which grew with every new pairing of the same Karoo ("Paired Karoo: 3" with one Karoo).
- **1.1.0** (26/11/2026)
  - Slack, like WhatsApp: each direct message and each channel is switched on or off on its own in the phone app. A new one appears after its first message, switched off. A channel's threads go with the channel and keep its name.
    Checked on 24/11/2026 with a Samsung Galaxy S25 Ultra and a Karoo 3, during a test ride: Slack direct messages came through as popups on the ride screen and in the Karoo's notification centre. Channels and threads not tried yet. While Slack's notifications are paused (Do Not Disturb, or a notification schedule), Slack posts no notification on the phone and nothing reaches the Karoo.
  - Karoo: the app asks for the Bluetooth permission (Nearby devices) when it is missing, and says so on its first line; without it the Karoo cannot find the phone.
  - Karoo: when a pairing does not complete (for example the phone was not on **Pair a Karoo**), the reason stays on screen until you tap OK.
  - Both apps in the extensions' colours: dark page, NotifyBridge orange for the main button and the switches, one font throughout.

    These two checked on 26/11/2026 on the same Karoo 3 and S25 Ultra: a pairing tried with the phone not ready showed its reason until OK, then pairing and a test message went through.
- **1.0.1** (24/11/2026): the phone starts the bridge only once the Bluetooth permissions are granted.
- **1.0.0** (21/11/2026): first release.

## Support

NotifyBridge is free and open source, and will stay that way. If it helped, you can [buy me a coffee on Ko-fi](https://ko-fi.com/anpaiss): it pays for the small things, a development board, a 3D-printed case, a few hours of testing on the trails.

## License

MIT, see [LICENSE](LICENSE).

Built with [karoo-ext](https://github.com/hammerheadnav/karoo-ext) by Hammerhead, licensed under the Apache License 2.0.

NotifyBridge is an independent project, not affiliated with or endorsed by SRAM or Hammerhead. Hammerhead and Karoo are trademarks of SRAM, LLC.

If you build on this code, or on its ideas, a mention is much appreciated: a link to this repository is enough.
