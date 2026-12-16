import { mkdirSync, writeFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { deflateSync } from 'node:zlib';

// One source world and thirteen reflections. All outputs use this integer pixel grid.
const size = 128;
const pixels = new Uint32Array(size * size);
const ink = 0x111a2aff;
const rgba = (hex) => Number.parseInt(`${hex}ff`, 16);
const earth = {
  top: ['78cb47', '92dc59', '64b83b'],
  grass: ['4a9a32', '34802c'],
  soil: ['95633e', '754c34'],
  stone: ['8b929a', '626e7d'],
  patch: ['a4a9ae', '7b8795'],
};
const reflection = {
  top: ['70eee1', 'a7fff1', '43cfcf'],
  grass: ['299ea3', '197e89'],
  soil: ['267a87', '205e73'],
  stone: ['659bac', '426e89'],
  patch: ['86b5c2', '527f99'],
};

function dot(x, y, color, width = 1) {
  for (let dy = 0; dy < width; dy++)
    for (let dx = 0; dx < width; dx++) {
      const px = Math.round(x) + dx;
      const py = Math.round(y) + dy;
      if (px >= 0 && py >= 0 && px < size && py < size)
        pixels[py * size + px] = color;
    }
}

function line(a, b, color, width = 1) {
  const count = Math.max(Math.abs(b[0] - a[0]), Math.abs(b[1] - a[1]));
  for (let i = 0; i <= count; i++)
    dot(
      a[0] + ((b[0] - a[0]) * i) / count - Math.floor(width / 2),
      a[1] + ((b[1] - a[1]) * i) / count - Math.floor(width / 2),
      color,
      width,
    );
}

function ring(cx, cy, radius, color, width) {
  const inner = (radius - width / 2) ** 2;
  const outer = (radius + width / 2) ** 2;
  for (let y = 0; y < size; y++)
    for (let x = 0; x < size; x++) {
      const distance = (x + 0.5 - cx) ** 2 + (y + 0.5 - cy) ** 2;
      if (distance >= inner && distance <= outer) dot(x, y, color);
    }
}

function polygon(points, color) {
  const xs = points.map(([x]) => x);
  const ys = points.map(([, y]) => y);
  for (
    let y = Math.floor(Math.min(...ys));
    y <= Math.ceil(Math.max(...ys));
    y++
  )
    for (
      let x = Math.floor(Math.min(...xs));
      x <= Math.ceil(Math.max(...xs));
      x++
    ) {
      let inside = false;
      for (let i = 0, j = points.length - 1; i < points.length; j = i++) {
        const [ax, ay] = points[i];
        const [bx, by] = points[j];
        if (
          ay > y + 0.5 !== by > y + 0.5 &&
          x + 0.5 < ((bx - ax) * (y + 0.5 - ay)) / (by - ay) + ax
        )
          inside = !inside;
      }
      if (inside) dot(x, y, color);
    }
}

function tile(face, u0, v0, u1, v1, color) {
  const at = (u, v) => [
    face[0][0] + u * (face[1][0] - face[0][0]) + v * (face[3][0] - face[0][0]),
    face[0][1] + u * (face[1][1] - face[0][1]) + v * (face[3][1] - face[0][1]),
  ];
  polygon([at(u0, v0), at(u1, v0), at(u1, v1), at(u0, v1)], rgba(color));
}

function cube(cx, top, radius, height, palette, textured = true, stroke = 4) {
  const north = [cx, top];
  const west = [cx - radius, top + radius / 2];
  const east = [cx + radius, top + radius / 2];
  const front = [cx, top + radius];
  const foot = [cx, front[1] + height];
  const left = [west, front, foot, [west[0], west[1] + height]];
  const right = [front, east, [east[0], east[1] + height], foot];
  const roof = [north, east, front, west];
  polygon(roof, rgba(palette.top[0]));
  for (const [index, face] of [left, right].entries()) {
    polygon(face, rgba(palette.stone[index]));
    if (textured)
      for (let column = 0; column < 4; column++) {
        const u = column / 4;
        tile(
          face,
          u,
          0,
          u + 0.25,
          column % 2 ? 0.55 : 0.65,
          palette.soil[index],
        );
        tile(
          face,
          u,
          0,
          u + 0.25,
          column % 3 ? 0.18 : 0.3,
          palette.grass[index],
        );
        if (column % 2 === index)
          tile(face, u, 0.72, u + 0.25, 0.92, palette.patch[index]);
      }
  }
  if (textured)
    for (let v = 0; v < 4; v++)
      for (let u = 0; u < 4; u++)
        tile(
          roof,
          u / 4,
          v / 4,
          (u + 1) / 4,
          (v + 1) / 4,
          palette.top[(u * 3 + v * 5 + u * v) % 3],
        );
  const outline = [north, east, right[2], foot, left[3], west];
  for (let i = 0; i < outline.length; i++)
    line(
      outline[i],
      outline[(i + 1) % outline.length],
      ink,
      textured ? stroke : stroke / 2,
    );
  for (const corner of [west, east, foot]) line(front, corner, ink, stroke / 2);
}

const orbitRadius = 52;
const largeReflectionAngle = (40 * Math.PI) / 180;
const largeReflectionGap = (40 * Math.PI) / 180;
const smallReflectionCount = 12;
const smallReflectionStep =
  (Math.PI * 2 - largeReflectionGap * 2) / (smallReflectionCount - 1);
const smallReflections = Array.from(
  { length: smallReflectionCount },
  (_, index) => {
    const angle =
      largeReflectionAngle + largeReflectionGap + index * smallReflectionStep;
    return [
      64 + orbitRadius * Math.cos(angle),
      64 + orbitRadius * Math.sin(angle),
    ];
  },
);
ring(64, 64, orbitRadius, rgba('4f8497'), 4);
for (const [x, y] of smallReflections) cube(x, y - 8, 8, 8, reflection, false);
cube(60, 34, 24, 28, earth);
for (let step = 0; step < 3; step++)
  dot(79 + step * 5, 79 + step * 5, rgba('b8fff1'), 3);
cube(108, 87, 14, 16, reflection);

const crcTable = Uint32Array.from({ length: 256 }, (_, value) => {
  for (let bit = 0; bit < 8; bit++)
    value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1;
  return value >>> 0;
});
function chunk(type, bytes) {
  const name = Buffer.from(type);
  let crc = 0xffffffff;
  for (const byte of Buffer.concat([name, bytes]))
    crc = crcTable[(crc ^ byte) & 255] ^ (crc >>> 8);
  const prefix = Buffer.alloc(4);
  const suffix = Buffer.alloc(4);
  prefix.writeUInt32BE(bytes.length);
  suffix.writeUInt32BE((crc ^ 0xffffffff) >>> 0);
  return Buffer.concat([prefix, name, bytes, suffix]);
}

function png(width, source = pixels, sourceSize = size) {
  const rows = Buffer.alloc((width * 4 + 1) * width);
  for (let y = 0; y < width; y++)
    for (let x = 0; x < width; x++)
      rows.writeUInt32BE(
        source[
          Math.floor((y * sourceSize) / width) * sourceSize +
            Math.floor((x * sourceSize) / width)
        ],
        y * (width * 4 + 1) + 1 + x * 4,
      );
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(width, 4);
  header[8] = 8;
  header[9] = 6;
  return Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk('IHDR', header),
    chunk('IDAT', deflateSync(rows)),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

// Average covered area in linear light, with premultiplied alpha, before encoding.
function areaSample(width) {
  const scale = size / width;
  const result = new Uint32Array(width * width);
  const linear = Array.from({ length: 256 }, (_, value) => {
    const channel = value / 255;
    return channel <= 0.04045
      ? channel / 12.92
      : ((channel + 0.055) / 1.055) ** 2.4;
  });
  const srgb = (value) =>
    Math.round(
      255 *
        (value <= 0.0031308
          ? value * 12.92
          : 1.055 * value ** (1 / 2.4) - 0.055),
    );
  for (let y = 0; y < width; y++)
    for (let x = 0; x < width; x++) {
      let alpha = 0;
      const rgb = [0, 0, 0];
      for (let dy = 0; dy < scale; dy++)
        for (let dx = 0; dx < scale; dx++) {
          const pixel = pixels[(y * scale + dy) * size + x * scale + dx];
          const coverage = (pixel & 255) / 255;
          alpha += coverage;
          rgb[0] += linear[pixel >>> 24] * coverage;
          rgb[1] += linear[(pixel >>> 16) & 255] * coverage;
          rgb[2] += linear[(pixel >>> 8) & 255] * coverage;
        }
      if (alpha)
        result[y * width + x] =
          ((srgb(rgb[0] / alpha) << 24) |
            (srgb(rgb[1] / alpha) << 16) |
            (srgb(rgb[2] / alpha) << 8) |
            Math.round((alpha * 255) / (scale * scale))) >>>
          0;
    }
  return result;
}

const paths = new Map();
for (let y = 0; y < size; y++)
  for (let x = 0; x < size; ) {
    const color = pixels[y * size + x];
    let end = x + 1;
    while (end < size && pixels[y * size + end] === color) end++;
    if (color)
      paths.set(
        color,
        (paths.get(color) ?? '') + `M${x} ${y}h${end - x}v1h${x - end}z`,
      );
    x = end;
  }
const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="768" height="768" viewBox="0 0 128 128" shape-rendering="crispEdges"><title>World Mirror</title>${[...paths].map(([color, path]) => `<path fill="#${color.toString(16).padStart(8, '0').slice(0, 6)}" d="${path}"/>`).join('')}</svg>\n`;
const destination = resolve(process.argv[2] ?? 'build/branding');
mkdirSync(destination, { recursive: true });
writeFileSync(resolve(destination, 'icon.svg'), svg);
writeFileSync(resolve(destination, 'icon.png'), png(768));
writeFileSync(resolve(destination, 'icon_small.png'), png(384));
const sprites = resolve(destination, 'textures/gui/sprites');
mkdirSync(sprites, { recursive: true });
// A separate optical size keeps both worlds legible in the 16px title button.
pixels.fill(0);
cube(48, 4, 36, 42, earth, true, 8);
cube(94, 66, 26, 30, reflection, true, 8);
writeFileSync(
  resolve(sprites, 'world_mirror.png'),
  png(32, areaSample(32), 32),
);
console.log(
  `Rendered one source + ${smallReflections.length + 1} reflections into ${destination}`,
);
