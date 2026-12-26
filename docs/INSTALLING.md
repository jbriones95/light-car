# Installing Light Car

## Download the APK

Download the latest APK from the
[Releases](https://github.com/jbriones95/light-car/releases/latest) page and
copy it to the phone, or install it with one of the methods below.

## Phone certificate

Light Car ships with a self-signed development certificate that works on open
head units and some cars. Most factory cars expect a certificate issued by
Google. If your car rejects the connection, **Settings > Certificate** can
import a PKCS#12 file or download one from the community repository after
checking Google's CA. Using Google's certificate and key may violate Google's
terms; use it only with your own car and at your own risk.

## With adb

This is the simplest option for a development build:

```powershell
adb install -r tool\build\outputs\apk\debug\tool-debug.apk
```

If the phone already has a differently signed copy of Light Car (for example a
locally built debug APK), uninstall it first or sign builds with the same key.
Published release APKs are signed by the GitHub Actions release workflow; local
debug builds use the public SDK development key.

## Through the LightOS Tool Manager

LightOS can also install local APKs without adb:

1. Enable developer mode for the phone on the Light dashboard.
2. Plug the phone into your computer and open **Settings → Developer → Tool
   Manager** on the phone, then open the URL it shows in your browser.
3. Under **Developer → Developer Keys**, upload the SHA-256 fingerprint of the
   key that signed the APK. Development builds in this repo use the SDK debug
   key at `sdk/keys/lightsdk-dev.jks` (password `android`). Only upload keys
   you trust; the Tool Manager treats APKs signed by an uploaded key as
   approved for local installation.
4. Under **Developer → Upload Tools**, upload `tool-debug.apk`. The Tool
   Manager installs it and Light Car appears in the toolbox shortly after.

### Uploading from Gradle

The `:tool:uploadTool` task builds and uploads the debug APK through the Tool
Manager. It authenticates with a 64-character hex key that you generate and
upload under **Authentication** in the Tool Manager:

```powershell
openssl rand -hex 32
```

Then run:

```powershell
.\gradlew.bat :tool:uploadTool -Pdevice.ip=<phone-ip> -Pdevice.token=<hex-key>
```

Add `-Pdevice.port=54449` if the Tool Manager uses another port. The task
assembles the debug APK, uploads it, and waits until the phone reports the
install.
