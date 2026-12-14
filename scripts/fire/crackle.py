"""Prototype of the fireplace sound synth (mirrors FireSound.kt sample for sample)."""
import numpy as np, sys, wave, math, random

SR = 22050

class Synth:
    def __init__(self, seed=1):
        self.r = random.Random(seed)
        self.brown = 0.0; self.lp = 0.0; self.prev = 0.0; self.hp_prev = 0.0
        self.voices = []      # [amp, decay, kind, phase, freq, thump_amp]
        self.burst = 0.0      # extra crackle rate while a cluster is going
        self.lfo = 0.0; self.gust = 0.6; self.gust_target = 0.6

    def sample(self):
        r = self.r
        w = r.random() * 2 - 1
        # Roar: leaky brown noise, low-passed, slowly breathing.
        self.brown = self.brown * 0.996 + w * 0.03
        self.lp += (self.brown - self.lp) * 0.08
        self.lfo += 1.0 / SR
        if r.random() < 1.0 / SR:            # about once a second, a new gust level
            self.gust_target = 0.45 + r.random() * 0.5
        self.gust += (self.gust_target - self.gust) * 0.00004
        roar = self.lp * 0.32 * self.gust * (0.85 + 0.15 * math.sin(self.lfo * 2.1))
        hiss = (w - self.prev) * 0.012; self.prev = w
        # Spawn crackles: ~7/s baseline, much more during a burst.
        rate = 7.0 + self.burst * 90.0
        self.burst *= 0.9996
        if r.random() < rate / SR:
            a = 0.04 + 0.55 * r.random() ** 3.2
            self.voices.append([a, math.exp(-1.0 / (SR * (0.0008 + 0.004 * r.random()))), 0, 0.0, 0.0, 0.0])
            if r.random() < 0.08: self.burst = 1.0
        if r.random() < 0.35 / SR:          # a loud pop now and then
            self.voices.append([0.5 + 0.4 * r.random(), math.exp(-1.0 / (SR * 0.003)), 1, 0.0,
                                90 + 80 * r.random(), 0.35])
        out = roar + hiss
        alive = []
        for v in self.voices:
            n = r.random() * 2 - 1
            hp = n - self.hp_prev
            s = v[0] * hp * 0.5
            if v[2] == 1:   # pop: click plus a short low thump
                v[3] += 2 * math.pi * v[4] / SR
                s += v[5] * math.sin(v[3])
                v[5] *= math.exp(-1.0 / (SR * 0.04))
            out += s
            v[0] *= v[1]
            if v[0] > 0.002 or (v[2] == 1 and v[5] > 0.002): alive.append(v)
        self.hp_prev = r.random() * 2 - 1
        self.voices = alive[-12:]
        return math.tanh(out * 1.4) * 0.8

if __name__ == '__main__':
    secs = float(sys.argv[2]); s = Synth()
    data = np.array([s.sample() for _ in range(int(SR * secs))], np.float32)
    data /= max(1e-6, np.abs(data).max()) / 0.9
    with wave.open(sys.argv[1], 'wb') as f:
        f.setnchannels(1); f.setsampwidth(2); f.setframerate(SR)
        f.writeframes((data * 32767).astype('<i2').tobytes())
    print('peak ok, rms', float(np.sqrt((data ** 2).mean())))
