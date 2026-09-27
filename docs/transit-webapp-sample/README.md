# Transit web app integration

How a web app running in the SignageX player reads live transit data published by
demoTDM (`signage.transit.demo`).

`transitdemo.html` in this folder is a working sample — a next-stops board laid out for the
1920x540 strip these players drive. It is a reference, not production content.

## Reading the data

The player exposes `window.SignageXTransit` to any web app in its WebView. Poll it:

```js
setInterval(function () {
  var raw = window.SignageXTransit && window.SignageXTransit.getTransitObject();
  if (raw) render(JSON.parse(raw));
}, 1000);
```

`getTransitObject()` returns the transit object as a **raw JSON string**, or `null` before
demoTDM's first publish. `hasTransitObject()` returns a boolean if you want to show a
placeholder.

Polling is cheap: the player keeps the latest payload in memory and refreshes it from a
`ContentObserver`, so a call is a memory read rather than a cross-process lookup. Poll as
often as you like.

To be driven by updates instead of polling, listen for the event the player dispatches on
every change:

```js
window.addEventListener('signagex-transit', function (e) {
  render(JSON.parse(e.detail));
});
```

## Payload shape

The player passes demoTDM's JSON through untouched, so these are demoTDM's own wire keys.
Note they do **not** match demoTDM's internal Java field names, and the casing is
inconsistent — take them exactly as written here.

```jsonc
{
  "API_Ver": 1,
  "Last_Update": 1790259125532,      // epoch ms
  "Provider_ID": "Babel_TDM",
  "TDO_Ver": "2.0.9",
  "webViewVersion": "...",
  "trip": {
    "route_id": "1",
    "route_short_name": "1",          // the route badge
    "route_long_name": "Glenn/Swan",
    "trip_label": "Aurora",
    "current_trip_id": "Trip 3",
    "block_id": 1132,
    "deviation": 65,                  // seconds off schedule
    "stops": [
      {
        "stop_id": "8",
        "stop_name": "Glenn Alvernon (NW)",
        "stop_lat": 32.257891,
        "stop_lon": -110.91001,
        "stop_rank": 0,
        "eta": 1790259149276,         // estimated arrival, epoch ms
        "sta": 1790259149276,         // scheduled arrival, epoch ms
        "transfer_route_id": "14",
        "transfer_route_short": "14",
        "cancelled_call": false,
        "diverted_call": false
      }
    ]
  },
  "vehicle": {
    "vehicle_ID": "bus_322",
    "operator_id": "Jones",
    "latitude": 32.715746,
    "longitude": 117.1611234,
    "heading": 45,
    "speed": 80,
    "run_state": "RunPattern",
    "apc_count": 12,
    "stop_request": false,
    "lift_request": false,
    "bicycleRequest": false
  }
}
```

`trip.stops` is the **upcoming** stops only — `stops[0]` is the next one, and stops drop off
the front as the vehicle passes them. Don't assume a fixed length.

`eta` and `sta` are the estimated and scheduled arrival times. The sample prefers `eta` and
falls back to `sta`.

The live payload can carry fields not listed here (demoTDM sends `trip.view`, for example).
The player never strips them, so read defensively and ignore what you don't need.

## Trying the sample

The player loads web apps from its own content cache, so the normal route is to publish this
file as a web app instance from the CMS and assign it to the player.

For a local run without the CMS, serve the file over the LAN and point a web-app-instance
media item at it — the player downloads it, caches it as `<instance-id>.html`, and loads it
from disk. demoTDM needs to be installed and running; it simulates a trip from its own
bundled feed and needs no network.
