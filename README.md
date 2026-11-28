# SOSync: one-tap emergency help

SOSync is a web app and installable phone app (PWA) that gets the right help to you with one tap. It started as a JavaFX desktop project and has been rebuilt as a website, a mobile app and a live responder dashboard. It is still **pure Java on the server**, with no frameworks and no database server to install.

- **Citizens** tap SOS, or choose Medical, Accident, Fire, Crime or Earthquake. SOSync works out which services the emergency needs, reads your GPS, alerts the nearest station that has a free unit, texts and calls your emergency contacts, opens the 999 dialer and talks you through what to do while you wait.
- **Responders** (hospitals, fire and police stations) get the alert on a live dashboard with a siren. They can accept it, see the caller's live location and medical ID on a map, mark arrival and close the case. The citizen sees each of these steps as it happens.
- **Family members** get an SMS with a private live-tracking link.

## Run it

Needs **Java 21+** (tested on Java 25). There is nothing else to install.

```bash
run.bat          # Windows
./run.sh         # macOS / Linux / Git Bash
```

Then open:

| Page | URL |
|---|---|
| Website | http://localhost:8080/ |
| Citizen app | http://localhost:8080/app |
| Responder dashboard | http://localhost:8080/dashboard |
| Control room (admin) | http://localhost:8080/admin |

The control-room login is `admin`. Its password comes from `ADMIN_PASSWORD`, or, if that isn't set, it is generated and printed once in the console on first start.

**To put it online for real people, follow [DEPLOY.md](DEPLOY.md).**

On first run the app creates demo data. All demo accounts use the password **`demo123`**:

| Username | Role |
|---|---|
| `demo` | Citizen (Nazifah, with 2 emergency contacts) |
| `square`, `dmch`, `kurmitola` | Hospitals / ambulance |
| `fire.hq`, `fire.tejgaon`, `fire.mirpur` | Fire Service |
| `police.ramna`, `police.gulshan`, `police.dhanmondi` | Police |

**Try the full flow.** Sign in as `demo` in one browser. In a private window, or at `http://127.0.0.1:8080` so the sessions stay separate, sign in as `square`. Tap **Accident** on the citizen app and watch the alert arrive on the dashboard. Then press **Accept & dispatch**.

## Which services each emergency type alerts

| Emergency | Services dispatched |
|---|---|
| SOS (big red button) | Police + Ambulance + Fire |
| Medical | Ambulance |
| Accident | Ambulance + Police |
| Fire | Fire Service + Ambulance |
| Crime | Police |
| Earthquake | Fire Service + Ambulance |

For each service, SOSync picks the **nearest station with a free unit**:

- If the alert went out before GPS locked, the first GPS fix re-routes it to the nearest station.
- If a station declines, the next nearest one is alerted automatically.
- If no station is registered nearby, the app tells the citizen to call 999.

## Safety: making sure help is real and arrives

| Safeguard | What it does |
|---|---|
| **Station approval** | New hospitals/stations start "waiting for approval" and get no emergencies until the control room checks they're real. |
| **Phone verification** | Citizens confirm their number with a 6-digit SMS code. Unverified callers can still get help, but responders see a flag. |
| **No alert left waiting** | A station has 60 s to accept (`ACCEPT_TIMEOUT_SEC`). After that the alert moves to the next nearest station. When none are left, the control room is alerted to dispatch by hand. |
| **Online stations first** | Stations whose dashboard is open right now are preferred, then ones with free units, then the nearest. |
| **Push notifications** | Responders' phones are woken by new alerts even with the dashboard closed. Citizens are told when help is on the way. (Standard Web Push, tested against RFC 8291's test vector.) |
| **Station texts** | With SMS configured, each assigned station also gets a text with the location. |
| **Abuse limits** | 8 wrong passwords → 15 min lockout. 5 sign-ups per hour per network. 8 alerts per citizen per day. Responders can mark false alarms. The control room can suspend repeat offenders, who are then told to call 999. |
| **Durability** | Atomic writes, daily backups (last 14 kept), and a save on shutdown. |
| **Security headers** | Content Security Policy, HSTS on HTTPS, no framing, HttpOnly session cookies, JSON-only API writes. |

## Calling 999 and emergency contacts: what it really does

- **999.** After the alert is sent, the phone's dialer opens with 999 ready to call, and a large **Call 999** button stays on screen. Phones and browsers do not let any app place a call to 999 without the user's own tap, and automated calls to emergency numbers are not allowed. SOSync's dispatch goes **alongside** 999, never instead of it.
- **Emergency contacts.** Each contact gets an **SMS** with a Google Maps link, a live-tracking link and the blood group, plus an **automated voice call**. Both go through [Twilio](https://www.twilio.com). Without Twilio keys the app runs in **demo mode**: the whole flow works and each message shows as "demo", but nothing is actually sent. There is also a "Text them from my phone" button that uses the phone's own SMS app.
- **Stations.** Each station gets a dashboard alert with a siren and a browser notification. With `CALL_STATIONS=true` it also gets an automated call to its own direct line.

To send real messages, copy `sosync.example.properties` to `sosync.properties` and fill in:

```properties
TWILIO_ACCOUNT_SID=ACxxxxxxxx
TWILIO_AUTH_TOKEN=xxxxxxxx
TWILIO_FROM_NUMBER=+1xxxxxxxxxx
PUBLIC_BASE_URL=https://your-public-address
```

Numbers starting `010…` (all the demo data uses them) are never dialled, even when Twilio is configured.

## Use it on your phone

Browsers only share GPS with `https://` pages or `localhost`. To test on a phone on the same Wi-Fi:

1. Run `https-setup.bat` once. It creates a self-signed certificate.
2. Restart `run.bat`. It prints `https://<your-PC-IP>:8443/app`.
3. Open that address on the phone and accept the certificate warning.
4. Use **Add to Home screen** (or the **Install SOSync** card) to install it like an app.

For a real deployment, put it behind a proper HTTPS domain or a tunnel such as `cloudflared tunnel --url http://localhost:8080`, and set `PUBLIC_BASE_URL` to that address.

## Project layout

```
src/sosync/
  Main.java                   server start-up (HTTP + optional HTTPS)
  emergency/                  Structure interface + one class per emergency type (from the original project)
  model/                      User, Authority, Incident
  service/
    DispatchService.java      routing: type -> services -> nearest station with free units
    NotificationService.java  SMS + voice calls to contacts (Twilio) / demo mode
    PushService.java          Web Push (VAPID + RFC 8291 encryption), no libraries
    Store.java                embedded JSON database (data/sosync.json)
    Seed.java                 demo stations around Dhaka
  api/Api.java                every /api route
  http/                       tiny router, static files, Server-Sent Events (live updates)
  util/                       JSON, PBKDF2 passwords, validation, geo maths
web/
  index.html                  marketing website
  login.html                  sign in / register (citizen or responder)
  app.html + js/app.js        citizen app (PWA)
  dashboard.html + js/...     responder dashboard
  admin.html + js/admin.js    control room: escalations, station approval, abuse
  privacy.html, terms.html    legal templates (have them reviewed)
  track.html                  live status page for emergency contacts
  sw.js, manifest.webmanifest installable app + offline shell
```

## What changed from the JavaFX version

| Before | Now |
|---|---|
| Desktop-only JavaFX windows | Responsive website + installable phone app + dashboard |
| MySQL with a hard-coded root password | Embedded JSON store, works anywhere with `java` |
| No passwords for citizens; plain-text for authorities | PBKDF2-hashed passwords, HttpOnly session cookies |
| Location = home district | Live GPS streamed while the emergency is open |
| Every authority saw every emergency | Each emergency routed to the right services and the nearest station with free units |
| Dashboard polled the DB every 3 s | Real-time push (Server-Sent Events) both ways |
| No contact alerts | SMS + automated calls + live tracking link |
| One emergency contact | Up to 5 contacts, plus a medical ID (blood group, allergies, conditions) |

The emergency types still use the original `Structure` interface (runtime polymorphism). The do / don't guide text, the voice recordings and the 10-second accidental-tap cancel all come from the original app.
