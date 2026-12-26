# Light Car: easy guide

Light Car lets your Light Phone III show a simple screen on your car's
Android Auto display. You can open apps made for Light Car, play music through
the car speakers, and follow navigation on the car screen. Your phone is not
mirrored, so other phone apps stay off the car display.

> Set up Light Car while parked. Do not enter settings or troubleshoot while
> driving.

## What you need

- A Light Phone III and a car with Android Auto.
- A USB cable for your phone, **or** a wireless Android Auto connection.
- Light Car installed on the phone.
- At least one app that works with Light Car, such as **Amp** for music or
  **CompactCast** for podcasts.

Light Car finds compatible apps by itself. You do not need to add apps inside
Light Car.

## Install the apps

1. Install **Light Car** on the phone. If it is in the Light Tool Library, it
   installs like any other Light tool.
2. Install a compatible app such as **Amp** the same way.
3. If someone sent you APK files instead, ask them to help install them, or
   follow the steps in [Installing Light Car](INSTALLING.md).

## First launch

The first time you open Light Car, a short **Setup** screen appears. It shows
three things:

- **Apps**: which compatible apps Light Car found.
- **Connection**: whether you are connected to a car.
- **Audio**: whether car audio is on.

At the bottom, choose **Wi-Fi** or **USB** to set up a connection. You can also
press Back to look around first. To open Setup again later, go to
**Settings → Setup**.

## Connect with a USB cable

Use this for most cars with wired Android Auto.

1. Start the car and make sure the car screen is on.
2. Plug the phone into the car's **Android Auto USB port**. Use the car's
   built-in port, not a charging-only port.
3. If the phone asks to allow USB accessory access, tap **Allow** or **OK**.
4. Light Car should open by itself and start connecting. If it does not, open
   Light Car, tap the **USB** icon at the bottom, then tap **CONNECT**.
5. Keep the phone connected while you drive.

When the car screen shows the Light Car launcher, you are connected.

## Connect over Wi-Fi

Use this if your car supports wireless Android Auto or you use a wireless
Android Auto adapter.

1. Turn on the car or adapter and start its wireless Android Auto connection.
2. On the phone, open **Wi-Fi settings** and join the Wi-Fi network the car or
   adapter provides. If your car or adapter does not provide one, connect both
   the phone and the adapter to the same Wi-Fi network.
3. Open Light Car and tap the **Wi-Fi** icon at the bottom.
4. Tap **Find head unit** and wait a few seconds. Light Car will fill in the
   address if it finds the car.
   - If more than one address appears, tap the one for your car or adapter.
   - If nothing is found, type the head unit address in **HEAD UNIT ADDRESS**.
     The usual port is **5277**; you can leave it as it is.
5. Tap **CONNECT** at the bottom.

Light Car saves the certificate the head unit presents the first time you
connect. Later connections to the same address must present the same
certificate. If you replace the head unit or it changes certificate, open
**Settings → Certificate** and tap **Forget saved Wi-Fi head units**, then
connect again. The first connection is not verified before it is saved, and a
head unit that presents no certificate is connected without pinning its
identity.

If your car only has wired Android Auto, a wireless adapter can let the phone
connect over Wi-Fi while the adapter plugs into the car's USB port.

## Allow audio in the car

The first time you connect, Android asks for two permissions:

1. **Microphone access:** choose **Allow**. Light Car needs this to capture
   media audio for the car.
2. **Screen capture:** accept the prompt. It may say something like "Start
   recording or casting." Light Car uses this to copy media audio to the car;
   it does not save or share your screen.

While projecting, the phone's media volume is turned down to silent so sound
comes out of the car speakers only. When you disconnect, your phone volume
returns to what it was.

If you miss the prompts, open the **Drive** screen, swipe up to the **Session**
page, and tap **Turn on car audio**.

For phone calls, Android Auto does not send call audio over the projection
channel. While Light Car is projecting, an active call is switched to the
phone's loudspeaker if no Bluetooth or headset is connected, so you can hear it
in the car. If your phone is paired with your car's Bluetooth, calls continue
to use the car's hands-free audio instead.

## Use the car screen

The car screen shows a simple launcher with your compatible apps. Tap an app
to open it.

- **Music and podcast apps:** use **BACK**, **PREV**, **PLAY/PAUSE**,
  **NEXT**, and **LIBRARY**. Tap an item in the library to play it.
- **Navigation apps:** use the map, **SEARCH** to type a destination, and the
  **START/STOP** button to start or stop guidance.
- Many steering-wheel buttons also work for play/pause and skipping tracks.

## Use the phone screen

The Light Car home screen shows one thing in the middle: whether you are
connected. At the bottom are three icons:

- **Wi-Fi** opens the Wi-Fi connection settings.
- **USB** opens the USB connection screen.
- **Settings** opens Setup, Connection log, Certificate, and About.

When you are connected, the middle of the home screen changes to **Projecting**
with a small arrow. Tap it to open the **Drive** screen.

The Drive screen has two pages. Swipe up or down to move between them:

- **First page:** what is on the car screen now, such as apps, music controls,
  the library, or the navigation preview.
- **Session page:** connection details, car audio status, Test chime,
  Disconnect, and Connection log.

## Stop and disconnect

1. On the phone's Drive screen, tap **END** at the top right, or tap
   **Disconnect** on the Session page.
2. You can also unplug the USB cable. Light Car ends the connection when you
   leave the Drive screen.

When you disconnect:

- navigation projection stops,
- playing music pauses so it does not suddenly play from the phone speaker,
- and the phone's volume is restored.

## If something does not work

**The USB icon says "No accessory"**

- Make sure the cable is plugged into the car's Android Auto data port.
- Try a different USB cable. Some cables only charge.
- Start the car, then reconnect the cable.
- Accept the USB accessory prompt if it appears.

**Wi-Fi does not find the car**

- Make sure the phone is connected to the car's or adapter's Wi-Fi network.
- Turn the car or adapter's wireless mode off and on.
- Try typing the head unit address by hand. The most common address is
  `192.168.43.1`.
- Keep the port set to `5277` unless your adapter uses a different port.

**The car refuses to connect**

Some cars require a special certificate. In Light Car, open
**Settings → Certificate** and tap **Download certificate**. Then try
connecting again. You can also check **Settings → Connection log** for details.

**No sound from the car**

- Check that you allowed the microphone and screen-capture prompts.
- On the Drive screen's Session page, check that car audio is on. If it says
  **Turn on car audio**, tap it.
- Make sure music is playing in the app, not paused.
- Try **Test chime** on the Session page to check that sound reaches the car.

**Sound is still coming from the phone**

- Check that the Session page says **Car audio on**. If it does not, tap
  **Turn on car audio**.
- Turn the phone's media volume down if the app does not allow audio capture.

**No apps appear**

Install a compatible app such as Amp. Light Car looks for apps while it is
running and adds new ones within a few seconds. You can check what it found on
**Settings → Setup**.

**The car screen is frozen**

On the phone, leave the Drive screen or tap **END** to disconnect, then
connect again. If it keeps happening, open **Settings → Connection log** and
share that log with the person who gave you the build.

## Privacy and safety

- Light Car does not include ads, analytics, or tracking.
- Light Car is not made by Google or Light. Android Auto is a Google
  trademark. Light Phone is a Light trademark.
- Only use Light Car in a way that is legal and safe where you drive. Set up
  connections before you start moving.
