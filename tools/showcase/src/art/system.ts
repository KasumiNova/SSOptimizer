// 坐标以行星半径为单位。环面、卫星和粒子共享同一套倾角与投影。
export const span = 7.6;
export const tilt = 0.39;
export const inclination = 0.208;
export const lightAngle = 0.56;
export const sunX = -Math.cos(lightAngle);
export const sunY = -Math.sin(lightAngle);

export function randomSequence(seed: number) {
  return () => {
    seed = (Math.imul(1664525, seed) + 1013904223) >>> 0;
    return seed / 4294967296;
  };
}

export function flare(
  ctx: CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D,
  x: number,
  y: number,
  size: number,
  alpha: number,
) {
  ctx.save();
  ctx.translate(x, y);
  ctx.globalAlpha = alpha;
  const gradient = ctx.createRadialGradient(0, 0, 0, 0, 0, size);
  gradient.addColorStop(0, '#fafdff');
  gradient.addColorStop(0.14, size > 0.3 ? '#ffffff6b' : '#83c8ff5c');
  gradient.addColorStop(1, size > 0.3 ? '#d4f6ff00' : '#4166fe00');
  ctx.fillStyle = gradient;
  ctx.fillRect(-size, -size, size * 2, size * 2);
  ctx.scale(2, 0.035);
  ctx.fillRect(-size, -size, size * 2, size * 2);
  ctx.scale(0.012, 23);
  ctx.fillRect(-size, -size, size * 2, size * 2);
  ctx.restore();
}
