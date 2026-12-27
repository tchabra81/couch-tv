# Couch TV

A simple IPTV player for Fire TV and Android TV, built for the remote. It signs in with an
Xtream Codes login (server, username, password) from your IPTV provider.

It doesn't include any channels or content. You need your own subscription.

## What it does

- **Live TV**: channel categories, logos, and a now / up next guide for the highlighted channel.
  While you watch, ▲ / ▼ change the channel and OK shows what's on.
- **Movies and Shows**: poster grids by category, details, seasons and episodes. It remembers
  where you stopped and plays the next episode automatically.
- **Favorites**: press the Menu (≡) button, or hold OK, on any channel, movie or show.
- **Recent**: continue watching, plus the channels you watched last.
- **Search** across every channel, movie and show.
- **Settings**: account status and expiry, stream format (HLS or MPEG-TS), player identity,
  refreshing lists, and signing out.

## Install on Fire TV

1. On the Fire TV, go to **Settings > My Fire TV > About** and click your TV's name 7 times to
   turn on Developer Options.
2. Install the free **Downloader** app from the Amazon Appstore.
3. Go to **Settings > My Fire TV > Developer Options > Install unknown apps** and turn it on
   for **Downloader**.
4. Open Downloader, type the address below and press Go. When it asks, choose **Install**.

   ```
   https://github.com/tchabra81/couch-tv/releases/latest/download/CouchTV.apk
   ```

5. Open **Couch TV** from Your Apps and sign in.

To update, repeat step 4. Your favorites and history stay.

## Building

Every push to `main` builds a signed APK with GitHub Actions and publishes it as the latest
release. To build locally, open the project in Android Studio, or run `./gradlew assembleDebug`.
