# Approved Loom Next blue woven-network brand

Static artwork refresh against exact aa1e15353dd8a6f9c6893c45f46e07202ddaa2c6. Only Loom-owned brand asset paths and two generator/verification scripts. No original Telegram resources or native application source changed by this handoff. The separately coordinated genuine launch/onboarding motion owns its own native source.

## Frozen approved concept

- Background #2493DD (RGB 36,147,221), white woven mark; 512-unit tile, rounded corners radius112.
- For each wave t in [0,1], x=(t-.5)*250, y=±47*cos(2πt), rotate -28 degrees around tile center (256,256).
- White round strokes width25, all four node dots radius17. At t=.25 wave A passes over B, at t=.75 B passes over A. Exact approved blue cut width41 over t±.06, white overstroke redraw extending t±.095. The vector silhouette subtracts cut geometry instead of painting blue into the foreground (transparent gaps survive monochrome tint).
- The approved static PNG and GIF are byte-identical to the reviewed original: SHA256 950f311eb22988ed92e4831703e8196f38fe54656edc2656963100f7cf817ef0 and 1005a9f354dc412477bfae9b820db503578d39e8b222ec9cf4c5f990cfcd7d2e. Original approved renderer source SHA256 840265f475d97f336a0582f113f35ca49d423a3221e02d93bdacbfdc46a08010. The README PNG remains at the existing assets/brand/loom-next-readme-512.png path; motion concept GIF is assets/brand/loom-next-motion-concept.gif, **brand artwork only**, not a screenshot or observed app animation.

## Native resource mapping

Existing genuine TMessagesProj_AppStandalone/src/loom/AndroidManifest.xml uses @mipmap/loom_next_launcher and @mipmap/loom_next_launcher_round; genuine build.gradle maps Loom-only shared resources from loom-android/app/src/main/res. Historical regression manifest uses same launcher IDs. Existing adaptive v26/v33 XMLs are unchanged and refer to @color/loom_next_launcher_background, @drawable/loom_next_foreground, and API33 @drawable/loom_next_monochrome. They automatically select updated resources in the genuine Loom variant; original non-Loom mode and Telegram launcher assets remain unchanged.

- Adaptive foreground and monochrome are same exact transparent silhouette in 108dp layer, viewport768 with central translation128. The visible central72dp corresponds to approved 512-unit tile, preserving optical ratio. All four dots and both cutouts remain transparent where appropriate; monochrome uses black alpha only for platform tint.
- Static splash @drawable/loom_next_splash is same exact white silhouette in 512 viewport and 192dp. Maximum radial extent 150.54px from center, within central-two-thirds safe radius 170.67px. Old genuine manifest theme is Theme.TMessages rather than historical LoomNextTheme, so static splash alone is not evidence genuine system splash selects it. Separately coordinated genuine theme/motion source sets this resource; verify actual runtime in that combined candidate.
- Notification glyph @drawable/loom_next_notification is alpha-only white, same geometry in tighter 352-unit viewport at 24dp. Five legacy density normal/round PNG pairs remain 48,72,96,144,192 px respectively. Normal uses exact approved rounded-square concept, round uses the same center geometry on blue circular mask. Alternate SVGs preserve existing path names: blue mark on transparent master, white mark on transparent white, solid tile, rounded-square launcher and round.
- All existing Loom-only resource IDs retained; no adaptive XML edits, no original Telegram asset overrides, no manifest edit in this static handoff.

## Reproduction and verification

Generator is an offline source-artwork regeneration tool, not a build-time dependency. In a separate local Python environment use Pillow 13.0.0 and Shapely 2.1.2, then:

    python3 scripts/generate-loom-next-brand.py --root .
    python3 scripts/verify-loom-next-brand.py --root .

The generator checks the exact approved PNG/GIF SHA256 and refuses output if byte reproduction differs. Native vector path is the same exact silhouette across all four resource variants; geometric polyline approximation tolerance <0.025 of 512 units. Optional independent SVG render via Inkscape followed by --svg-render validates actual SVG PNGs against approved raster. This run: independent white-pixel geometry IoU 98.5728%, transparent silhouette IoU 98.3654%, both crossing cutout points verified, exact source artwork hashes, all native XML/path/color and density dimensions validated. Visually inspected actual rendered SVG. No Android APK compile, OEM launcher mask, notification, splash or actual onboarding runtime result is claimed here; retain genuine build/emulator gates and screenshot rules. No remote writes.
