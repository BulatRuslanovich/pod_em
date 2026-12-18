#!/usr/bin/env python3
"""Synthesize three original loopable alarms without samples. Requires FFmpeg."""
from array import array
from math import cos, exp, log10, pi, sin, sqrt, tanh, tau
from pathlib import Path
from random import Random
from subprocess import run
from sys import argv, byteorder

RATE = 32000


def hz(note):
    return 440 * 2 ** ((note - 69) / 12)


class Loop:
    def __init__(self, seconds, seed):
        self.samples = [0.] * round(seconds * RATE)
        self.rng = Random(seed)

    def mix(self, start, duration, signal):
        position = round(start * RATE)
        n = len(self.samples)
        for i in range(round(duration * RATE)):
            self.samples[(position + i) % n] += signal(i / RATE)

    def tine(self, start, note, volume, length=1.6):
        w = tau * hz(note)
        # A soft fundamental, a detuned overtone, and a short metallic attack.
        def tone(t):
            env = (1 - exp(-t * 450)) * exp(-4.2 * t / length) * min(1., (length - t) * 55)
            strike = .36 * exp(-9*t) * sin(2.013*w*t) + .21 * exp(-22*t) * sin(5.43*w*t)
            return volume * env * (sin(w*t + .13 * exp(-30*t)) + strike)
        self.mix(start, length, tone)

    def swell(self, start, note, volume, duration):
        w = tau * hz(note)
        def chord(t):
            return volume * sin(pi * t / duration) ** 2 * (
                sin(w*t) + .6*sin(.996*w*t) + .24*sin(2.002*w*t))
        self.mix(start, duration, chord)

    def air(self, volume, waves):
        # Difference of two low-pass filters gives the surf some body on a phone.
        low, high = 0., 0.
        for i in range(len(self.samples)):
            noise = self.rng.uniform(-1, 1)
            low += .015 * (noise-low)
            high += .19 * (noise-high)
            x = i / len(self.samples) * tau
            env = .5 + .31 * cos(waves*x) - .16 * sin((waves+1)*x)
            self.samples[i] += volume * env * (high - low)

    def echoes(self, taps):
        dry = self.samples.copy()
        for seconds, gain in taps:
            delay = round(seconds * RATE)
            for i in range(len(dry)):
                self.samples[i] += dry[i-delay] * gain

    def render(self, path, level):
        # Smooth the seam. Wrap all note tails and echoes across the loop first.
        for n in range(160):
            ramp = sin(pi * n / 320) ** 2
            self.samples[n] *= ramp
            self.samples[-n-1] *= ramp
        peak = max(map(abs, self.samples))
        gain = 1 / peak
        for _ in range(12):
            values = [tanh(x * gain) for x in self.samples]
            normalized = .80 / max(map(abs, values))
            average = 20 * log10(normalized * sqrt(sum(x*x for x in values) / len(values)))
            if abs(average - level) < .15 or gain * peak > 3.8 or average > level:
                break
            gain *= 1.18
        # A dense tone can reach its target without pushing peaks to the limit.
        if average > level:
            normalized *= 10 ** ((level - average) / 20)
            average = level
        pcm = array('f', (x * normalized for x in values))
        if byteorder != 'little':
            pcm.byteswap()
        run(['ffmpeg', '-nostdin', '-loglevel', 'error', '-f', 'f32le', '-ar', str(RATE),
             '-ac', '1', '-i', 'pipe:0', '-map_metadata', '-1', '-c:a', 'libvorbis',
             '-q:a', '4', '-fflags', '+bitexact', '-flags:a', '+bitexact', '-y', str(path)],
            input=pcm.tobytes(), check=True)
        print(f'{path.name}  {len(pcm)/RATE:.2f} s  {average:.1f} dB RMS')


def shore():
    # A twelve-second kalimba phrase over a four-chord pedal in D major.
    loop = Loop(12, 340)
    loop.air(.22, 3)
    for bar, chord in enumerate(((50, 57, 66), (47, 54, 62), (43, 50, 59), (45, 52, 61))):
        for j, note in enumerate(chord):
            loop.swell(bar*3 - .5 + j*.06, note, (.15, .12, .10)[j], 4.1)
    for bar, melody in enumerate(((74, 69, 66, 69, 76, 78), (71, 66, 62, 69, 73, 71),
                                  (67, 74, 71, 74, 78, 76), (69, 76, 73, 69, 76, 73))):
        for beat, note, gain in zip((0, .39, .75, 1.5, 1.89, 2.26), melody, (.8, .45, .35, .63, .42, .51)):
            loop.tine(bar*3 + beat, note, gain, 1.95)
    loop.echoes(((.047, .13), (.083, .08), (.375, .215), (.75, .12), (1.125, .06)))
    return loop


def grove():
    loop = Loop(11.2, 818)
    loop.air(.24, 2)
    for bar, root in enumerate((55, 59, 52, 50)):
        loop.swell(2.8 * bar - .65, root, .18, 3.9)
        loop.swell(2.8 * bar, root + 7, .125, 3.4)
        loop.tine(2.8 * bar, root + 12, .39, 2.)
        loop.tine(2.8 * bar + 1.39, root + 19, .23, 1.65)

    def chirp(at, length, start, end, bend, gain):
        # Integrated pitch glide with a little vibrato and no hard transient.
        def whistle(t):
            x = t / length
            phase = tau * (start * t + (end - start) * x * t / 2 +
                           bend * length * (1 - cos(pi*x)) / pi) + .68 * sin(tau*24*t)
            return gain * sin(pi*x)**1.35 * (sin(phase) + .12*sin(2*phase))
        loop.mix(at, length, whistle)
    for start, pitch, strength in ((.035, 1680, .43), (1.61, 2090, .22), (2.91, 1560, .37),
                                   (4.39, 1970, .20), (5.66, 1830, .40), (7.02, 2180, .21),
                                   (8.55, 1570, .39), (10.13, 1840, .25)):
        chirp(start, .24, pitch, pitch*1.12, 390, strength)
        chirp(start+.27, .15, pitch*1.28, pitch, 275, strength*.83)
        for j in range(loop.rng.randint(2, 4)):
            p = pitch * (1+.075*j)
            chirp(start+.53+.14*j, .110, p, p*1.32, 145, strength*(.61-j*.08))
    loop.echoes(((.07,.15), (.136,.091), (.255,.055)))
    return loop


def beacon():
    loop = Loop(8.0, 713)
    # A distinctive call / response with short rests and a rising final bar.
    for bar, notes in enumerate(((74, 78, 81, 78, 74), (76, 79, 83, 79, 76),
                                 (78, 81, 85, 81, 78), (81, 85, 88, 85, 81))):
        for i, note in enumerate(notes):
            start = bar*2 + (0., .18, .36, .86, 1.105)[i]
            length = (.155, .155, .34, .21, .53)[i]
            w = tau * hz(note)
            def pulse(t):
                env = min(t/.009, 1.) * min((length-t)/.043, 1.)
                return env * (.62*sin(w*t) + .18*sin(2*w*t) + .28*sin(.5*w*t))
            loop.mix(start, length, pulse)
        loop.tine(bar*2+1.69, notes[-1]-12, .55, .44)
    loop.echoes(((.026,.085), (.064,.09), (.25,.1)))
    return loop


if __name__ == '__main__':
    if len(argv) != 2:
        raise SystemExit('Usage: python3 scripts/make-tones.py OUTPUT_DIRECTORY')
    dest = Path(argv[1])
    dest.mkdir(parents=True, exist_ok=True)
    for compose, level in [(shore, -14), (grove, -16), (beacon, -12)]:
        compose().render(dest / (compose.__name__ + '.ogg'), level)
