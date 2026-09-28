# Overlapping-zone transparency test

Two web apps for checking that a transparent web app stacked over another zone lets the
zone underneath show through (SGX-062).

| File | Role |
|---|---|
| `zone1-content-top.html` | Zone 1, underneath. Opaque black, content pinned to the **top**. |
| `zone2-transparent-bottom.html` | Zone 2, fully overlapping zone 1. **Transparent** background, content pinned to the **bottom**. |

## How to run it

Publish both as web app instances and build one campaign with two zones:

- Zone 1 — full canvas — `zone1-content-top.html`
- Zone 2 — same x/y/width/height as zone 1 — `zone2-transparent-bottom.html`

Zone order matters: zone 1 must come first so zone 2 renders over it.

## What a pass looks like

Both labels visible at once — zone 1's green box at the top, zone 2's orange box at the
bottom, with zone 1's black background showing through everywhere zone 2 does not paint.
Zone 2's own box is deliberately translucent (`rgba(0,0,0,.35)`), so you should see zone 1
faintly through it rather than a hard black rectangle.

A fail looks like zone 1 disappearing entirely behind a solid white sheet — that was the
original bug.

## What was actually wrong

Two opaque layers in `fragment_webview.xml`, both leftovers from the initial commit and used
nowhere else: the root `ConstraintLayout` was `@color/blue` and the `WebView` was
`@color/green`.

Clearing those in XML is **not sufficient on its own**. `android:background` only sets the
View's drawable, and `WebView` does not forward that to Chromium, which keeps painting its
own opaque white base over the top. The base colour is only reachable from code, so
`WebViewFragment.setupWebView()` also calls:

```kotlin
setBackgroundColor(Color.TRANSPARENT)
```

That is the line that actually makes the zone underneath visible. The white you used to see
was Chromium's default base, which is why the green from the layout never appeared either.

## Scope

Every web app in the player is now transparent by default, not just overlay ones. Web apps
that set their own background are unaffected. A web app that relied on the implicit white
base will now show whatever is behind it, and should set `background:#fff` in its own CSS.
