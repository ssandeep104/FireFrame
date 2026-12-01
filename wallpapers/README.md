# Remote wallpapers

Wallpapers here reach FireFrame without a rebuild. A TV checks this folder every six hours, or right
away from **Settings > Check for new wallpapers**, downloads what's new, and adds it to the picture
button's cycle after the built-in ones.

## Add one

1. Put a 1920x1080 JPEG in this folder, named with lowercase letters, digits and dashes, like `blue-hour.jpg` (6 MB at most).
2. Add a line to `list.tsv`: the name without `.jpg`, a tab, and the name to show:

   ```
   blue-hour	Blue Hour
   ```

3. Commit and push to `main`.

## Replace or remove one

- **Replace:** overwrite the JPEG and add a version after another tab, then bump it each time (`blue-hour	Blue Hour	2`). Without a new version, TVs keep the copy they have.
- **Remove:** delete its line (and the JPEG). TVs delete their copy on the next check. If it was the wallpaper on screen, they switch to the first one.

Up to 40 wallpapers are read from the list. Keep the image dark where the clock and weather sit (top corners) so white text stays readable.
