# Going live with SOSync

This is the checklist for running SOSync so that real people can get real help. The code is ready. Most of what's left is accounts, agreements and testing, and those need a person.

## 1. Put it online (about 15 minutes)

SOSync is one Docker container plus one small persistent disk. **Run exactly one instance:** the database is a single file on that disk.

### Option A: Fly.io (recommended; the region closest to Bangladesh is Singapore)

```bash
fly launch --no-deploy --copy-config      # uses fly.toml in this repo; pick a unique app name
fly volumes create sosync_data --region sin --size 1
fly secrets set ADMIN_PASSWORD='choose-a-long-password' PUBLIC_BASE_URL='https://<your-app>.fly.dev' PUSH_CONTACT='mailto:you@example.com'
fly deploy
```

Then open `https://<your-app>.fly.dev/admin` and sign in as `admin`.

`fly.toml` keeps one machine running at all times (`auto_stop_machines = "off"`). An emergency service must never be asleep when someone taps SOS.

### Option B: Render.com

1. Create a **Blueprint** from this repo. It reads `render.yaml`.
2. Fill in the secret values when Render asks for them.
3. The persistent disk needs a paid Starter instance.

### Your own domain

Point a domain (for example `sosync.com.bd`) at the app, then set `PUBLIC_BASE_URL` to that address. Tracking links sent by SMS use it.

## 2. Turn on real SMS and calls (Twilio)

1. Create a Twilio account and buy a number that can send SMS and make voice calls. Check Twilio's Bangladesh delivery rules: local sender registration may be needed.
2. Set the secrets:
   ```bash
   fly secrets set TWILIO_ACCOUNT_SID=AC… TWILIO_AUTH_TOKEN=… TWILIO_FROM_NUMBER=+1…
   ```
3. These now go out for real:
   - verification codes;
   - contact SMS and voice calls;
   - station alert texts.

   Numbers starting `010…` are never dialled, even with Twilio configured.

A local SMS gateway (SSL Wireless, BulkSMSBD, etc.) would be cheaper and more reliable in Bangladesh. Swapping it in only touches `NotificationService.twilio()`.

## 3. Onboard real stations, then switch off demo data

- Production **must** run with `SEED_DEMO=false`. The Dockerfile and `fly.toml` already set this. Otherwise alerts would go to the 9 fake demo stations.
- Contact the hospitals, fire stations and police stations you want to cover, and agree how they'll use it: who keeps the dashboard open, and on which phone they get alerts.
- Each station registers at `/login` → **Responder** → **Create an account**. You check that it's genuine, then approve it in **Control room → Stations**.
- At each station:
  - open the dashboard on a device that stays on;
  - press **Enable alert sound** and **Alert my phone too**;
  - set the station's location on the **Fleet & station** page.

## 4. Test it before announcing it

Do a full drill with each station:

- [ ] A citizen on a real Android phone and an iPhone (installed to the Home Screen) sends each emergency type.
- [ ] GPS position on the responder map matches where the phone actually is.
- [ ] The station gets the siren, a push notification with the dashboard closed, and an SMS.
- [ ] Leave an alert unanswered for 60 s: it moves to the next station; after the last one it appears under **Needs attention** in the control room.
- [ ] Contacts receive the SMS, call and tracking link.
- [ ] "Call 999" opens the dialer on both phones.
- [ ] Turn the phone's data off and send SOS: the offline screen offers 999 and SMS.

## 5. Legal and operations

- Have `privacy.html` and `terms.html` reviewed. They're templates. You're handling location and medical data.
- Decide who staffs the control room (`/admin`) and when. Escalations need a human to answer them.
- Back up the `/data` volume. The app also keeps 14 daily copies in `/data/backups`.
- Monitor `GET /api/health` with an uptime checker (UptimeRobot, Better Stack) that alerts you by SMS.

## 6. Play Store app (optional)

SOSync is an installable web app (PWA). To publish it on Google Play without writing a separate Android app:

1. Deploy it on your HTTPS domain (step 1).
2. Go to https://www.pwabuilder.com, enter your URL, and choose **Android → Generate package**.
3. PWABuilder gives you a signed package plus an `assetlinks.json` file. Put that file at `web/.well-known/assetlinks.json` and redeploy.
4. Upload the package in the Google Play Console. You need a one-time developer account.

On iPhone, people use **Share → Add to Home Screen**. Push notifications then work on iOS 16.4+.

## Scaling note

One instance with the JSON database comfortably handles a city-sized pilot: thousands of users and hundreds of alerts a day. Beyond that, move `Store` onto PostgreSQL. It's the only class that touches storage.
