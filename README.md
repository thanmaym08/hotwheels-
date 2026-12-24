# hotwheels-

Blinkit Hot Wheels stock & lowest-price alert bot for Telegram.

Watches Blinkit for Hot Wheels die-cast cars at one or more delivery coordinates (`lat`, `lon`) and sends instant Telegram alerts when items **newly arrive**, **come back in stock**, or **drop in price**.

## Features
- **Zero-browser fast polling:** Uses `primp` TLS impersonation against Blinkit's `/v1/layout/search` endpoint.
- **No duplicate spam:** Tracks seen items, stock status, and historical lowest prices in SQLite (`state.db`).
- **Price & keyword filters:** Filter by `max_price` (INR) or `include_keywords` (e.g., `rx-7`, `porsche`, `skyline`), and ignore non-Hot Wheels knockoffs via `brand_filter`.
- **Cloud or Phone ready:** Includes `Dockerfile`, `Procfile`, `render.yaml`, optional `PROXY_URL` support, and `--once` / `--dry-run` CLI flags.

---

## Quick Setup (Local / Testing)

1. **Create a Telegram Bot:**
   - Message `@BotFather` on Telegram -> `/newbot` -> copy your **Bot Token**.
   - Message `@userinfobot` (or `@getidsbot`) to get your **Chat ID**, and send `/start` to your new bot.

2. **Configure environment & addresses:**
   ```bash
   cp .env.example .env
   cp config.example.yaml config.yaml
   ```
   - Put `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID` in `.env`.
   - Edit `config.yaml` with your `lat` and `lon` (on Google Maps, right-click your building and copy the coordinates).

3. **Install & Test:**
   ```bash
   pip install -r requirements.txt
   python bot.py --once --dry-run
   ```
   Once dry-run looks good, run live:
   ```bash
   python bot.py
   ```

---

## Hosting Options (Which Method is Best?)

> **Important Note on Blinkit IP Blocking:** Blinkit frequently blocks foreign and datacenter IPs (AWS/GCP/Render/Railway) with HTTP `403`.

1. **Lightweight Android App (`android-app/`, Recommended for Phone):**
   - Uses Android `WorkManager` so it uses **0 MB RAM** between checks and wakes up only for a few seconds every **15 / 30 / 60+ minutes** (configurable in the app).
   - Sends **local Android notifications** (tap to open Blinkit) and optional **Telegram alerts**.
   - **Download APK from GitHub:** Go to the **Actions** tab -> **Build Android APK** -> download the `hotwheels-alert-debug-apk` artifact and install it on your Android phone.
   - **Information you enter in the app:**
     - **Address Name** (e.g., `Home`)
     - **Latitude & Longitude** (Google Maps -> right-click or long-press your building -> copy coordinates)
     - **Refresh Interval (minutes)** (15m minimum, 30m, 60m, or any custom number >= 15)
     - **Active Hours** (optional, e.g., `7` to `23` to sleep overnight)
     - **Max Price / Keywords** (optional filters)
     - **Telegram Bot Token & Chat ID** (optional; leave blank if you only want local phone notifications)

2. **Termux on Android (Python CLI):**
   - Install **Termux** (from F-Droid), then:
     ```bash
     pkg update && pkg install python git
     git clone https://github.com/thanmaym08/hotwheels-.git
     cd hotwheels-
     pip install -r requirements.txt
     ```
   - Uses ~30–50 MB RAM, runs on your Indian Wi-Fi/4G IP (no proxy needed), and doesn't require building/maintaining an Android APK.

2. **Cloud Hosting (Render / Railway):**
   - Push to GitHub and connect the repo on **Railway** (uses `Procfile` / `Dockerfile`) or **Render** (uses `render.yaml` background worker).
   - Set `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID`, and **`PROXY_URL`** (an Indian residential/HTTP proxy) in environment variables if Blinkit blocks the cloud datacenter IP.
   - Make sure `config.yaml` (or a `CONFIG_PATH`) is present in the repo or mounted.
