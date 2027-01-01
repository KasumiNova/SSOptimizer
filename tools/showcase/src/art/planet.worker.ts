import { flare, inclination, randomSequence, span, sunX, sunY, tilt } from './system';

// 重的光照与纹理计算只在工作线程执行一次。主线程只需合成星野、轨道和星体。
const random = randomSequence(271828);
const field = Float32Array.from({ length: 256 * 256 }, random);
const clamp = (x: number) => Math.max(0, Math.min(1, x));
const ease = (x: number) => x * x * (3 - 2 * x);
const smooth = (a: number, b: number, x: number) => ease(clamp((x - a) / (b - a)));
const square = (x: number) => x * x;

function noise(x: number, y: number) {
  const i = Math.floor(x),
    j = Math.floor(y);
  const a = i & 255,
    b = (i + 1) & 255;
  const c = (j & 255) << 8,
    d = ((j + 1) & 255) << 8;
  const f = ease(x - i),
    g = ease(y - j);
  return (
    (field[c | a] * (1 - f) + field[c | b] * f) * (1 - g) +
    (field[d | a] * (1 - f) + field[d | b] * f) * g
  );
}

// 刻意沿经线拉长云层纹理，细节随表面的投影变密。
function clouds(x: number, y: number) {
  return (
    0.48 * noise(x, y) +
    0.26 * noise(x * 2.1, y * 2.1) +
    0.15 * noise(x * 4.3, y * 4.3) +
    0.075 * noise(x * 9.2, y * 9.2) +
    0.035 * noise(x * 18.9, y * 18.9)
  );
}

const cos = Math.cos(tilt),
  sin = Math.sin(tilt);
const depth = Math.sqrt(1 - inclination ** 2);
const rings = new Float32Array(8192);
for (let i = 0; i < rings.length; i++) {
  const r = i / 2048;
  // 不同密度的尘埃带与窄缝。预先沿半径采样，确保同一轨道的亮度连续。
  const band = (a: number, b: number, f = 0.004) => smooth(a - f, a, r) * smooth(b + f, b, r);
  const light =
    band(1.16, 1.32, 0.022) * 0.26 +
    band(1.36, 1.395) * 0.45 +
    band(1.43, 1.93) * (0.48 + 0.65 * (r - 1.43)) +
    band(1.53, 1.575) * 0.46 +
    band(1.85, 1.88) * 0.33 +
    band(1.96, 1.98) * 1.18 +
    band(2.0, 2.48) * 0.62 +
    band(2.05, 2.1) * 0.5 +
    band(2.25, 2.26) * 1.25 +
    band(2.575, 2.61) * 0.6 +
    band(2.64, 2.81) * 0.25 +
    band(2.84, 2.85) * 0.67 +
    band(3.12, 3.13) * 0.35 +
    band(3.32, 3.42, 0.04) * 0.12;
  rings[i] = light * (0.16 + 0.65 * noise(r * 35, 20) + noise(r * 96, 17) * 0.6 + random() * 0.36);
}

// 对环的径向密度做积分。按视线投影后的像素足迹过滤，避免细环在低 DPI 下呈虚线。
const integral = new Float64Array(rings.length + 1);
for (let i = 0; i < rings.length; i++) integral[i + 1] = integral[i] + rings[i];

const sunU = cos * sunX - sin * sunY;
const sunV = sin * sunX + cos * sunY;
function shade(pixels: Uint8ClampedArray, width: number) {
  const scale = width / span;
  let offset = 0;
  for (let j = 0; j < width / 2; j++) {
    const y = (j + 0.5 - width / 4) / scale;
    for (let i = 0; i < width; i++) {
      const x = (i + 0.5 - width / 2) / scale;
      const u = x * cos - y * sin,
        v = x * sin + y * cos;
      const r = Math.sqrt(x * x + y * y);
      const disk = Math.sqrt(u * u + square(v / inclination));
      const facing = x * sunX + y * sunY;
      const sunlight = Math.max(0, facing / r);
      const edge = r - 1;
      const grain = random() - 0.5;
      let red = 0,
        green = 0,
        blue = 0;
      if (edge >= 0) {
        const bend = noise(u * 1.45, v * 2) - 0.5;
        const cloud = clouds(1.45 * u + 0.57 * bend, 3.5 * v + 1.3 * bend);
        const dust = clouds(6 * u + cloud, 10 * v + bend * 5);
        const mist = Math.max(0, cloud * 1.6 + dust * 0.55 - 0.7);
        const lane = 1 / (1 + 3.7 * square(v + 0.35 + bend * 0.35));
        const fog = (0.08 + mist * mist * (0.95 + 0.55 * grain)) * lane;
        const halo = (0.18 + 1.13 * sunlight + 0.39 * cloud) / (1 + edge * 6);
        const violet = smooth(-1.6, 1.8, x);
        red = (15 + violet * 66) * fog + 15 * halo;
        green = (52 - violet * 8) * fog + 47 * halo;
        blue = (113 + violet * 54) * fog + 104 * halo;
      } else {
        const z = Math.sqrt(1 - r * r);
        const lat = v * depth - z * inclination;
        const lon = Math.atan2(u, z * depth + v * inclination);
        const swirl = clouds(lon * 4, lat * 9);
        const belt = lat + (swirl - 0.5) * 0.047 + (noise(lon * 2, lat * 4) - 0.5) * 0.075;
        const texture = clouds(lon * 16 + belt * 8, belt * 83);
        const mass = clouds(lon * 2 + texture * 1.9, belt * 24 + texture * 2);
        const stratus = mass * 0.6 + texture * 0.4 + 0.15 * (swirl - 0.5);
        const cloudLight = 0.58 + stratus * 0.7 + smooth(0.49, 0.68, stratus) * 0.32;
        const direct = Math.max(0, 0.82 * facing - 0.59 * z);
        const daylight = direct * direct * cloudLight;
        const soft = smooth(-0.7, 0.55, facing - z * 0.8);
        const scatter = square(1 - z) * (0.16 + sunlight);
        red = 2 + 5 * stratus + (15 + 25 * stratus) * soft + 102 * daylight + 38 * scatter;
        green = 6 + 8 * stratus + (28 + 32 * stratus) * soft + 139 * daylight + 73 * scatter;
        blue = 16 + 12 * stratus + 88 * soft + 155 * daylight + 125 * scatter;
        const shadow = Math.sqrt(u * u + square((v - (z * inclination) / depth) / inclination));
        const shade =
          1 - 0.25 * smooth(1.28, 1.39, shadow) * smooth(2.76, 2.34, shadow) * smooth(-0.3, 0.14, v);
        red *= shade;
        green *= shade;
        blue *= shade;
      }

      const air =
        (0.09 + 1.55 * sunlight ** 2) *
        (1 / (1 + square(edge * 105)) + 0.46 * Math.exp(-Math.abs(edge) * 21));
      red += 110 * air;
      green += 185 * air;
      blue += 250 * air;

      if ((v > 0 || edge >= 0) && disk > 1.1 && disk < 3.8) {
        const z = (v * depth) / inclination;
        const proj = (sunU * u + sunV * v) * 0.82 - z * 0.59;
        const shadow = proj < 0 ? smooth(0.9, 1.1, disk * disk - proj * proj) : 1;
        const footprint =
          (1024 * Math.sqrt(u * u + square(v / (inclination * inclination)))) / (disk * scale);
        const start = Math.floor(disk * 2048 - footprint),
          end = Math.ceil(disk * 2048 + footprint);
        const structure = (integral[end] - integral[start]) / (end - start);
        const rim = 0.5 + square((u / disk) * 0.78) + 0.55 * smooth(0.9, -1.9, u);
        const opacity = structure * (0.89 + grain * 0.24) * rim * (0.18 + 0.82 * shadow);
        const glare = smooth(1.1, 1.49, disk) * smooth(3.54, 2.27, disk) * (0.23 + 0.35 * shadow);
        const tinted = smooth(-1.75, 1.4, u);
        const cover = 1 - clamp(structure) * 0.67;
        red = red * cover + opacity * (87 + 35 * tinted) + glare * 11;
        green = green * cover + opacity * (153 - 31 * tinted) + glare * 23;
        blue = blue * cover + opacity * 212 + glare * 57;
      }

      const distance = Math.sqrt(square(x - sunX * 1.01) + square(y - sunY * 1.01));
      const flare = 1 / (1 + 143 * distance * distance) + 0.25 / (1 + 12 * distance * distance);
      red += flare * 375;
      green += flare * 438;
      blue += flare * 564;
      const dither = grain * (2 + Math.min(12, blue * 0.066));
      pixels[offset++] = red + dither;
      pixels[offset++] = green + dither;
      pixels[offset++] = blue + dither;
      pixels[offset++] = 255;
    }
  }
}

self.onmessage = ({ data: width }: MessageEvent<number>) => {
  const pixels = new Uint8ClampedArray(width * width * 2);
  shade(pixels, width);
  const canvas = new OffscreenCanvas(width, width / 2);
  const ctx = canvas.getContext('2d', { alpha: false })!;
  ctx.putImageData(new ImageData(pixels, width, width / 2), 0, 0);
  ctx.translate(width / 2, width / 4);
  const scale = width / span;
  ctx.scale(scale, scale);
  ctx.globalCompositeOperation = 'lighter';
  for (let i = 0; i < Math.min(width * 3.5, 4900); i++) {
    const x = (random() - 0.5) * span;
    const y = ((random() - 0.5) * span) / 2;
    if (x * x + y * y < 1.004) continue;
    const spark = random() ** 9;
    ctx.fillStyle = 'rgba(195,217,255,' + (0.07 + random() * 0.5) + ')';
    ctx.beginPath();
    ctx.arc(x, y, (0.25 + spark * 0.78) / Math.min(scale, 155), 0, Math.PI * 2);
    ctx.fill();
    if (spark > 0.95) flare(ctx, x, y, 0.018 + random() * 0.025, 0.8);
  }
  flare(ctx, sunX * 1.01, sunY * 1.01, 0.38, 0.78);
  const bitmap = canvas.transferToImageBitmap();
  self.postMessage(bitmap, { transfer: [bitmap] });
};
