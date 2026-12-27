# Genuine Telegram drawer restoration

Base: Loom-Next exact current upstream application at `acc881624ac97aded905d7d5579e8bb959307cc0`. Current upstream `DrawerLayoutContainer` is a real inset-aware root but has removed historical drawer interactions and the old adapter/cell files; the old paths return 404 on this commit. This patch restores the narrowly supported drawer in that original root, rather than inserting another application shell.

Historical reference: original GPL DrKLO/Telegram tag `release-11.4.2-5469`, commit `fb2e545101f41303f1e2712de2e7611a9335f1c3`. Exact reference source in original repository:
- `TMessagesProj/src/main/java/org/telegram/ui/ActionBar/DrawerLayoutContainer.java` SHA256 `0685c40a4d5e545c156f0fa73de373a8f9b66844360399a2ed3c56f414dd2f9b`: original drawer offset, scrim and 250ms decelerating transition.
- `TMessagesProj/src/main/java/org/telegram/ui/Adapters/DrawerLayoutAdapter.java` SHA256 `0c1edc108d59fd1dd5268955a5460c3c8751e2549ad8a60ca86520104f3390c4`: original SelectionAdapter, header/spacer/divider/action row types and opaque action IDs.
- `TMessagesProj/src/main/java/org/telegram/ui/Cells/DrawerActionCell.java` SHA256 `a190927b69cf038332d814a0f213781b93335505712a23e5fe44b95cf8b3f6d4`: original 48dp item, 24dp icon, 15sp typography and theme keys.
- `TMessagesProj/src/main/java/org/telegram/ui/Cells/DrawerProfileCell.java` SHA256 `22fdea430270d5ba5d5c8a000c33a9a8ffa7c29a42e38a618a8b1be259adba07`: original 64dp avatar and bottom-aligned name/secondary row geometry.

The restored source retains copyright/GPL notices and uses actual current RecyclerListView, current AvatarDrawable, LayoutHelper and existing Theme color keys. It removes all original account-switching, premium/animated-emoji, Telegram phone formatting, bot/menu metadata, remote ImageReceiver, ImageUpdater, and native RLottie dependencies. The header accepts real public display name/address strings only, without synthetic Telegram IDs or accounts. Menu actions are supplied by the actual Loom host; unsupported features must not be shown. No permanent photo or phone permissions.

Integration:
```java
WindowCompat.setDecorFitsSystemWindows(activity.getWindow(), false);
DrawerLayoutContainer root = new DrawerLayoutContainer(activity);
root.setParentActionBarLayout(layout);
root.setActionBarLayout(layout);
layout.setDrawerLayoutContainer(root);
activity.drawerLayoutContainer = root;
root.addView(layout, new FrameLayout.LayoutParams(-1,-1));
activity.frameLayout = root;
activity.setContentView(root);
ViewCompat.requestApplyInsets(root);
```
For real enrolled account only, make a RecyclerListView, LinearLayoutManager and DrawerLayoutAdapter(context, displayName, address, supportedItems). Install a click listener that routes adapter.getId(position) >= 0 after root.closeLoomDrawerImmediately(); all callbacks must check current enrolled session/controller. Set root.setLoomDrawer(list). The actual DialogsActivity menu opens root.openLoomDrawer(). For Back close it first (including when stack size is one). On signout root.setLoomDrawer(null) and clear adapter/profile references to prevent stale-account header access. Actual current root listener updates window insets and sends them to ActionBarLayout; do not replace it or pad top twice. Drawer panel handles its own status/nav insets and suppresses accessibility of obscured content.

Scope: hamburger/button opens actual restored drawer, tap outside and Back close it, animation and measured adaptive width. No legacy drawer edge-swipe gesture, account switching or dark-theme toggle in this slice. These are explicit limitations, not fake inactive rows. Actual E2E should verify the real menu ActionBar button, DrawerActionCell rows, confirmed account name/address, correct system inset geometry, Back and routing to genuine SettingsActivity. No full Android compile/emulator performed in this isolated overlay; exact patch reverse-check passed.
