// Run with Node.js and sharp installed: node branding/firetv/render.cjs
const path = require('path');
const fs = require('fs');
const sharp = require('sharp');
const root = path.resolve(__dirname, '../..');
async function render() {
  const source = path.join(__dirname, 'signagex-tv-banner.svg');
  const targets = [
    [path.join(__dirname, 'signagex-firetv-1280x720.png'), 1280, 720],
    ...[['mdpi',160,90], ['hdpi',240,135], ['xhdpi',320,180],
        ['xxhdpi',480,270], ['xxxhdpi',640,360]].map(([density,w,h]) =>
      [path.join(root, `app/src/main/res/drawable-${density}/tv_banner.png`), w, h]),
  ];
  for (const [file, width, height] of targets) {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    await sharp(source).resize(width, height).flatten({background:'#000000'})
      .removeAlpha().png().toFile(file);
  }
}
render().catch(error => { console.error(error); process.exitCode = 1; });
