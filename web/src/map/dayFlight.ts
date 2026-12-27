// Distances are fractions of a Mercator world. Match Android's DayFlight.
function smooth(t: number) {
  const u = Math.max(0, Math.min(1, t));
  return u * u * (3 - 2 * u);
}

export function dayFlight(distance: number, from: number, to: number, viewport: number) {
  const start = viewport / (512 * 2 ** from);
  const end = viewport / (512 * 2 ** to);
  const travel = distance * viewport / Math.max(start, end);
  const strength = smooth(Math.max(travel / 160, Math.abs(to - from)));
  // Hyperbolic interpolation of center and visible width zooms out on long trips.
  const length = Math.acosh(Math.max(1, (start ** 2 + end ** 2 + 4 * distance ** 2) / (2 * start * end)));
  const weight = (t: number) => length < 1e-6 ? t : Math.sinh(t * length) / Math.sinh(length);
  return {
    negligible: travel < 1 && Math.abs(to - from) < 0.005,
    sample(ms: number) {
      const p = smooth((ms - 80) / 540);
      const a = weight(1 - p) / start;
      const b = weight(p) / end;
      const pull = smooth(ms / 110) - smooth((ms - 110) / 150);
      const settle = smooth((ms - 535) / 155) - smooth((ms - 690) / 130);
      const zoom = Math.log2(viewport * (a + b) / 512) + strength * (0.045 * settle - 0.07 * pull);
      const offset = (9 * settle - 6 * pull) * smooth(travel / 160);
      return { progress: b / (a + b) + (distance ? offset / (distance * 512 * 2 ** zoom) : 0), zoom, p };
    },
  };
}
