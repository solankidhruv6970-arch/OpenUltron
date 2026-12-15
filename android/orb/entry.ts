// Runs the real Ultron neural orb (frontend/src/lib/neuralOrb.ts) inside the phone app's WebView.
import { NeuralOrb } from '../../frontend/src/lib/neuralOrb';
import { OrbParams, resolveOrbState, type OrbState, type Effort } from '../../frontend/src/lib/orbStates';

type Phase = 'idle' | 'listening' | 'thinking' | 'speaking';
const canvas = document.getElementById('c') as HTMLCanvasElement;
const orb = NeuralOrb.create(canvas, 24000);
const g2 = orb ? null : canvas.getContext('2d');
const params = new OrbParams();
let phase: Phase = 'idle';
let effort: Effort = 'normal';
let tools = 0;
let wakeAt = -1e9, doneAt = -1e9, errorAt = -1e9;
let level = 0, target = 0, state: OrbState = 'idle', since = 0, last = 0;

(window as any).U = {
  phase(p: Phase) { if (phase === 'speaking' && p === 'idle') doneAt = performance.now(); phase = p; },
  effort(e: Effort) { effort = e; },
  tools(n: number) { tools = n; },
  wake() { wakeAt = performance.now(); },
  err() { errorAt = performance.now(); },
  level(x: number) { target = x; },
};

function frame(t: number) {
  requestAnimationFrame(frame);
  const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
  const size = canvas.clientWidth;
  if (canvas.width !== Math.round(size * dpr)) canvas.width = canvas.height = Math.round(size * dpr);
  level += (Math.min(target, 1) - level) * 0.25;
  const lv = phase === 'speaking' ? Math.max(level, 0.35 + 0.25 * Math.sin(t / 90) * Math.sin(t / 233)) : level;
  const s = resolveOrbState({ phase, effort, tools, wakeAt, doneAt, errorAt, now: t });
  if (s !== state) { state = s; since = t; }
  const dt = last ? (t - last) / 1000 : 0;
  last = t;
  if (orb && !orb.contextLost) {
    orb.render({
      t: t / 1000, dt, params: params.step(state, dt), stateAge: (t - since) / 1000,
      amp: phase === 'speaking' ? lv : 0, listen: phase === 'listening' ? lv : 0,
      sinceWake: (t - wakeAt) / 1000, sinceDone: (t - doneAt) / 1000, accent: '#ff2a1f',
    });
  } else if (g2) {
    const c = canvas.width / 2, r = c * (0.45 + 0.05 * Math.sin(t / 400) + lv * 0.2);
    g2.clearRect(0, 0, canvas.width, canvas.height);
    const gr = g2.createRadialGradient(c, c, 0, c, c, r * 2);
    gr.addColorStop(0, 'rgba(255,42,31,0.9)'); gr.addColorStop(1, 'rgba(255,42,31,0)');
    g2.fillStyle = gr; g2.beginPath(); g2.arc(c, c, r * 2, 0, 6.283); g2.fill();
  }
}
requestAnimationFrame(frame);
