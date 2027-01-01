import { flare, inclination, randomSequence, span, sunX, sunY, tilt } from './system';

const stars = document.querySelector<SVGSVGElement>('.starlight')!;
const scene = document.querySelector<HTMLElement>('.sky')!;
const sky = scene.querySelector<HTMLCanvasElement>('.planet')!;
const particles = scene.querySelector<HTMLCanvasElement>('.orbits')!;
const pause = document.querySelector<HTMLButtonElement>('.motion')!;
const reduced = matchMedia('(prefers-reduced-motion: reduce)');
const random = randomSequence(1337);
const backdrop = sky.getContext('bitmaprenderer')!;
const canvas = particles.getContext('2d')!;
const report = document.querySelector<HTMLDialogElement>('#report')!;
let rendering: Worker | undefined;
let renderWidth = 0;

// 首次布局完成后再分配画布。已有纹理可直接缩小，放大时保留原图直到新图就绪。
function render(width: number) {
  rendering?.terminate();
  renderWidth = width;
  const worker = new Worker(new URL('./planet.worker.ts', import.meta.url), { type: 'module' });
  rendering = worker;
  worker.onmessage = ({ data }: MessageEvent<ImageBitmap>) => {
    sky.width = width;
    sky.height = width / 2;
    backdrop.transferFromImageBitmap(data);
    particles.width = Math.min(1640, width);
    particles.height = particles.width / 2;
    const ratio = particles.width / span;
    canvas.translate(particles.width / 2, particles.height / 2);
    canvas.scale(ratio, ratio);
    canvas.rotate(-tilt);
    draw(elapsed);
    scene.classList.add('ready');
    worker.terminate();
    rendering = undefined;
    update();
  };
  worker.postMessage(width);
}

let resizeTimer: number;
function resize() {
  const width = Math.min(2304, Math.ceil((sky.clientWidth * Math.min(devicePixelRatio, 2)) / 4) * 4);
  clearTimeout(resizeTimer);
  if (!renderWidth && width) render(width);
  else if (width > renderWidth * 1.1) resizeTimer = window.setTimeout(() => render(width), 160);
}
new ResizeObserver(resize).observe(scene);
window.addEventListener('resize', resize);

const dust = Array.from({ length: 360 }, () => ({
  r: 1.34 + random() * 2.21,
  phase: Math.PI * 2 * random(),
  size: 0.0025 + random() ** 5 * 0.009,
  seed: random(),
  offset: (random() - 0.5) * 0.09,
}));
const radii = [1.4, 1.71, 1.97, 2.51, 2.86, 3.16];
const cosine = Math.cos(tilt),
  sine = Math.sin(tilt);
const behindPlanet = new Path2D();
behindPlanet.rect(-4, -4, 8, 8);
behindPlanet.moveTo(1, 0);
behindPlanet.arc(0, 0, 1, 0, Math.PI * 2);

function draw(seconds: number) {
  canvas.clearRect(-5, -5, 10, 10);
  canvas.fillStyle = '#cbe6ff';
  for (const grain of dust) {
    const a = grain.phase - (seconds * 0.18) / grain.r ** 1.5;
    const u = Math.cos(a) * grain.r,
      v = Math.sin(a) * grain.r * inclination + grain.offset;
    if (v < 0 && u * u + v * v < 1) continue;
    canvas.globalAlpha = (0.43 + 0.27 * Math.sin(seconds * 1.1 + grain.seed * 60)) * grain.seed;
    canvas.fillRect(u - grain.size, v - grain.size, 2 * grain.size, 2 * grain.size);
  }
  canvas.globalAlpha = 1;
  for (let i = 0; i < radii.length; i++) {
    const r = radii[i];
    const angle = (-seconds * 0.3) / r ** 1.5 + i * 2.4 + 0.48;
    const x = r * Math.cos(angle),
      y = inclination * r * Math.sin(angle);
    if (y < 0 && x * x + y * y < 1) continue;
    const glint = 0.5 + 0.5 * Math.sin(seconds * 1.4 + 2 * i);
    flare(canvas, x, y, 0.057 + 0.056 * glint, 0.71 + 0.27 * glint);
    canvas.beginPath();
    canvas.ellipse(0, 0, r, inclination * r, 0, angle, angle + 0.075);
    canvas.lineWidth = 0.004;
    canvas.strokeStyle = 'rgba(214,245,255,' + (0.1 + 0.32 * glint) + ')';
    canvas.stroke();
  }
  // 环缝中的一道航迹随公转呈现近宽远窄的透视，经过背面时由行星遮挡。
  const radius = 2.975,
    head = 2.36 - seconds * 0.14,
    tail = head + 0.17;
  const x = radius * Math.cos(head),
    y = radius * inclination * Math.sin(head);
  canvas.save();
  if (y < 0) {
    canvas.clip(behindPlanet, 'evenodd');
  }
  const trail = canvas.createLinearGradient(
    x,
    y,
    radius * Math.cos(tail),
    radius * inclination * Math.sin(tail),
  );
  trail.addColorStop(0, '#efffff');
  trail.addColorStop(0.25, '#84c9ffc2');
  trail.addColorStop(1, '#5298ff00');
  canvas.lineWidth = 0.009;
  canvas.strokeStyle = trail;
  canvas.beginPath();
  canvas.ellipse(0, 0, radius, radius * inclination, 0, head, tail);
  canvas.stroke();
  flare(canvas, x, y, 0.105, 1);
  canvas.restore();

  // 卫星沿同一个投影平面公转，经过行星背面时被遮挡。
  const a = 5.23 - seconds * 0.047;
  const mx = 3.08 * Math.cos(a),
    my = 3.08 * inclination * Math.sin(a);
  const distance2 = mx * mx + my * my;
  if (my >= 0 || distance2 > (1 - 0.067) ** 2) {
    canvas.save();
    if (my < 0 && distance2 < (1 + 0.067) ** 2) {
      canvas.clip(behindPlanet, 'evenodd');
    }
    canvas.translate(mx, my);
    canvas.rotate(tilt);
    const moon = canvas.createRadialGradient(-0.057, -0.034, 0, -0.023, -0.014, 0.077);
    moon.addColorStop(0, '#e3f7ff');
    moon.addColorStop(0.21, '#849ddf');
    moon.addColorStop(0.34, '#293c76');
    moon.addColorStop(0.65, '#111a33');
    moon.addColorStop(1, '#090e1c');
    canvas.fillStyle = moon;
    canvas.strokeStyle = '#86acfc55';
    canvas.lineWidth = 0.004;
    canvas.beginPath();
    canvas.arc(0, 0, 0.065, 0, 2 * Math.PI);
    canvas.fill();
    canvas.stroke();
    canvas.restore();
  }
  canvas.globalCompositeOperation = 'lighter';
  flare(
    canvas,
    (cosine * sunX - sine * sunY) * 1.01,
    (sine * sunX + cosine * sunY) * 1.01,
    0.39 + 0.08 * Math.sin(seconds * 0.82),
    0.28,
  );
  canvas.globalCompositeOperation = 'source-over';
}

let visible = true,
  playing = !reduced.matches,
  frame = 0,
  elapsed = 0,
  last = 0;
let dx = 0,
  dy = 0,
  tx = 0,
  ty = 0;
function tick(now: number) {
  frame = requestAnimationFrame(tick);
  if (now - last < 32) return;
  elapsed += Math.min((now - last) / 1000, 0.08);
  last = now;
  dx += (tx - dx) * 0.065;
  dy += (ty - dy) * 0.065;
  stars.style.transform = `translate3d(${-dx * 0.38}px,${-dy * 0.38}px,0)`;
  scene.style.transform = `translate3d(${dx + Math.sin(elapsed * 0.22) * 4}px,${dy + Math.cos(elapsed * 0.28) * 4}px,0)`;
  draw(elapsed);
}

function update() {
  cancelAnimationFrame(frame);
  if (playing && visible && !document.hidden && scene.classList.contains('ready') && !report.open)
    frame = requestAnimationFrame(tick);
  pause.setAttribute('aria-label', playing ? '暂停动效' : '播放动效');
  pause.title = pause.getAttribute('aria-label')!;
  pause.dataset.playing = String(playing);
  document.documentElement.classList.toggle('still', !playing);
}
new MutationObserver(update).observe(report, { attributes: true, attributeFilter: ['open'] });
pause.hidden = false;
pause.addEventListener('click', () => {
  playing = !playing;
  update();
});
reduced.addEventListener('change', () => {
  playing = !reduced.matches;
  update();
});
document.addEventListener('visibilitychange', update);
new IntersectionObserver(([entry]) => {
  visible = entry.isIntersecting;
  update();
}).observe(scene.parentElement!);
scene.parentElement!.addEventListener('pointermove', (e) => {
  if (e.pointerType !== 'mouse' || !playing) return;
  const box = scene.parentElement!.getBoundingClientRect();
  tx = (0.5 - e.clientX / box.width) * 22;
  ty = (0.5 - (e.clientY - box.top) / box.height) * 14;
});
scene.parentElement!.addEventListener('pointerleave', () => {
  tx = 0;
  ty = 0;
});
update();
