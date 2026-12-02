// JOB-469: draws public/og-image.png, the 1200x630 link preview image every public page uses.
// Run `node scripts/og-image.mjs` after changing the text or the brand, and commit the PNG.
// The wordmark's "O" is the logo's ticked checkbox (src/components/Logo.tsx).

import { fileURLToPath } from 'node:url';
import sharp from 'sharp';

const WIDTH = 1200;
const HEIGHT = 630;
const BRAND = '#059669';
const FONT = "Inter, 'Helvetica Neue', Helvetica, Arial, sans-serif";

const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${WIDTH}" height="${HEIGHT}" viewBox="0 0 ${WIDTH} ${HEIGHT}">
  <rect width="${WIDTH}" height="${HEIGHT}" fill="#ffffff"/>
  <rect width="${WIDTH}" height="16" fill="${BRAND}"/>
  <circle cx="1080" cy="560" r="260" fill="#d1fae5" opacity="0.6"/>
  <g transform="translate(96 150)">
    <svg width="102" height="111" viewBox="0 0 176 191" fill="none" stroke="${BRAND}" stroke-linecap="round" stroke-linejoin="round">
      <rect x="18" y="18" width="140" height="155" rx="52" stroke-width="36"/>
      <path d="M58 101 L84 127 L122 83" stroke-width="24"/>
    </svg>
    <text x="112" y="104" font-family="${FONT}" font-size="128" font-weight="700" letter-spacing="-3" fill="#111827">psClear</text>
  </g>
  <text x="96" y="370" font-family="${FONT}" font-size="54" font-weight="700" fill="#111827">What's actually happening</text>
  <text x="96" y="436" font-family="${FONT}" font-size="54" font-weight="700" fill="${BRAND}">with your work today?</text>
  <text x="96" y="530" font-family="${FONT}" font-size="32" font-weight="500" fill="#4b5563">Job status tracking for small teams. 30 days free.</text>
</svg>`;

const target = fileURLToPath(new URL('../public/og-image.png', import.meta.url));
await sharp(Buffer.from(svg)).png({ compressionLevel: 9 }).toFile(target);
console.log(`Wrote ${target}`);
