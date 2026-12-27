"""Checks the words that stop Claw while it thinks ("para", "cancela"...) against synthetic speech, with
the thinking tune leaking into the microphone: does it stop on the word alone and ignore it in a sentence?

Needs the same as wake_test.py. Run:  python tools/stop_test.py [model_dir]
Keep the lists and the rule in sync with app/.../StopRule.kt."""
import asyncio, collections, json, math, sys, tempfile, wave
from pathlib import Path
import numpy as np, edge_tts, subprocess, hashlib
from vosk import KaldiRecognizer, Model, SetLogLevel
SetLogLevel(-1)
ROOT = Path(__file__).resolve().parent.parent
MODEL = Path(sys.argv[1] if len(sys.argv) > 1 else ROOT / "app/src/main/assets/model-es")
STOP = {"para", "cancela", "cancelar", "déjalo", "basta", "cállate"}
FILLER = {"clo", "clau", "hey", "oye", "ey", "hay", "hoy", "ya", "vale", "no"}
DECOYS = ["parar", "parada", "parece", "pared", "cara", "pero", "por", "una", "un", "mesa", "dos", "casa", "que", "la", "el", "lo",
          "de", "en", "y", "a", "es", "esto", "mañana", "canela", "deja", "pasta", "sí", "hola", "mira",
          "mí", "qué", "ti", "eso", "todo", "ir", "hacer", "coche", "sirve", "café", "comer"]
HOLD = 5  # frames of 128 ms a partial must stay the same
MIN_CONF = 0.6
def stop(words):
    return any(w in STOP for w in words) and all(w in STOP or w in FILLER for w in words)
def tune():
    s = 11
    def nxt():
        nonlocal s; s = (1664525*s + 1013904223) & 0xffffffff; return s >> 8
    below = lambda n: nxt() % n
    unit = lambda: nxt() / (1 << 24)
    scale = [57,60,62,64,67,69,72,74,76,79,81,84,86,88]; notes = []; t = 0.0; n = 0
    while t < 23.4:
        notes.append((t, 81 if n % 2 == 0 else 76, .22, .08, 60, .6)); t += .42 + .06*unit(); n += 1
    t = 1.0
    while t < 22:
        b = 4 + below(5); m = [b, b+1+below(2), b+3+below(2)][:2+below(2)]
        notes += [(t+j*.16, scale[x], .7, .8, 5, .2) for j, x in enumerate(m)]; t += 2.2 + 1.8*unit()
    mix = np.zeros(24*16000)
    for st, midi, g, ln, dec, br in notes:
        i = int(st*16000); k = np.arange(min(int(ln*16000), len(mix)-i)); x = 2*math.pi*440*2**((midi-69)/12)/16000*k
        mix[i:i+len(k)] += g*np.minimum(k/96, 1)*np.exp(-k/16000*dec)*(np.sin(x)+br*np.sin(2*x)+.04*np.sin(3*x))
    return mix*.10*32767
TUNE = tune()
def run(model, wav, level):
    pcm = np.zeros(0) if wav is None else np.frombuffer(wave.open(str(wav)).readframes(10**9), np.int16).astype(float)
    pcm = np.concatenate([np.zeros(16000), pcm, np.zeros(24000 if wav is not None else 16000*46)])
    pcm = np.clip(pcm + level*np.resize(TUNE, len(pcm)) + np.random.default_rng(1).normal(0, 15, len(pcm)), -32768, 32767).astype(np.int16)
    grammar = sorted(STOP) + sorted(FILLER) + DECOYS + ["[unk]"]
    rec = KaldiRecognizer(model, 16000, json.dumps(grammar, ensure_ascii=False)); rec.SetWords(True)
    last, same, seen = [], 0, []
    for i in range(0, len(pcm), 2048):
        if rec.AcceptWaveform(pcm[i:i+2048].tobytes()):
            r = json.loads(rec.Result()).get("result", []); seen.append(" ".join(f"{x['word']}:{x['conf']:.2f}" for x in r)); last, same = [], 0
            if stop([x["word"] for x in r]) and all(x["conf"] >= MIN_CONF for x in r if x["word"] in STOP): return True, seen, i/16000
        else:
            w = json.loads(rec.PartialResult())["partial"].split()
            same = same + 1 if w == last else 0; last = w
            if same >= HOLD and stop(w): return True, seen + ["partial " + " ".join(w)], i/16000
    seen.append("end " + " ".join(last))
    return False, seen, 0
YES = ["Para.", "¡Para!", "Para, para.", "Oye Claw, para.", "Cancela.", "Déjalo.", "Basta.", "Cállate.", "Para ya."]
NO = ["Una mesa para dos.", "Esto es para mañana.", "¿Para qué sirve?", "Para mí un café.", "Vamos a la parada del autobús.", "Me parece bien.",
      "Hola, ¿qué tal estás?", "Quiero una pizza con canela.", "Déjalo en la mesa.", "La calle está cortada.", "Para el coche en la esquina.", "Es para ti.", "Para comer algo.", "Para eso no.", "¿Y para cenar?", "No sé, mira la carta."]
VOICES = ["es-ES-AlvaroNeural", "es-ES-ElviraNeural", "es-ES-XimenaNeural", "es-MX-JorgeNeural", "es-AR-TomasNeural"]
CACHE = ROOT / "tools/clips"
async def clip(text, voice):
    CACHE.mkdir(exist_ok=True); wav = CACHE / (hashlib.sha1(f"{voice}|{text}".encode()).hexdigest()[:16] + ".wav")
    if not wav.exists():
        with tempfile.TemporaryDirectory() as t:
            await edge_tts.Communicate(text, voice).save(t + "/c.mp3")
            subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-i", t + "/c.mp3", "-ar", "16000", "-ac", "1", str(wav)], check=True)
    return wav
async def main():
    model = Model(str(MODEL))
    for level in (0, 1.0):
        ok = collections.Counter()
        for want, texts in ((True, YES), (False, NO)):
            for t in texts:
                for v in VOICES:
                    got, seen, at = run(model, await clip(t, v), level); ok[want, got == want] += 1
                    if got != want: print(f"FAIL tune={level} want={want} {v[:12]} {t!r}: {' | '.join(seen)}")
        got, seen, _ = run(model, None, level)
        print(f"tune={level}: stops {ok[True,True]}/{ok[True,True]+ok[True,False]}, sentences ignored {ok[False,True]}/{ok[False,True]+ok[False,False]}, tune alone stops: {got}")
if __name__ == "__main__": asyncio.run(main())
