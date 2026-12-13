"""Prepare already-downloaded pinned wake assets. Run on the laptop, never in the app."""
from pathlib import Path
import sys, shutil, hashlib, json, urllib.request
ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / '.tools' / 'wake-deps'))
import sentencepiece as spm
SRC = ROOT / 'artifacts/wake-model-source/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01'
DEST = ROOT / 'android/app/src/main/assets/wake'
DEST.mkdir(parents=True, exist_ok=True)
manifest = {'library': 'sherpa-onnx v2.0.3', 'model': SRC.name, 'files': {}}
for short in ('encoder', 'decoder', 'joiner'):
    source = SRC / f'{short}-epoch-12-avg-2-chunk-16-left-64.int8.onnx'
    shutil.copyfile(source, DEST / f'{short}.int8.onnx')
shutil.copyfile(SRC / 'tokens.txt', DEST / 'tokens.txt')
sp = spm.SentencePieceProcessor(model_file=str(SRC / 'bpe.model'))
scores = {sp.id_to_piece(i): sp.get_score(i) for i in range(sp.get_piece_size())}
(DEST / 'vocab.tsv').write_text(''.join(f'{p}\t{s}\n' for p,s in scores.items()), encoding='utf-8')
raw = [('V SENSE','V_SENSE'), ('HEY V SENSE','V_SENSE'), ('RUBIX','RUBIX'), ('HEY RUBIX','RUBIX'), ('RUBIKS','RUBIX'), ("RUBIK'S",'RUBIX')]
keywords = '\n'.join(' '.join(sp.encode(t, out_type=str)) + ' :1.5 #0.25 @' + label for t,label in raw) + '\n'
(DEST / 'keywords.txt').write_text(keywords, encoding='utf-8')
fixtures = ['V SENSE','HEY V SENSE','RUBIX','HEY RUBIX','RUBIKS',"RUBIK'S",'HELLO WORLD','HEY JARVIS','ALEXA','COMPUTER','TEST PHRASE']
(DEST / 'tokenizer-fixtures.tsv').write_text(''.join(t+'\t'+' '.join(sp.encode(t,out_type=str))+'\n' for t in fixtures), encoding='utf-8')
licenses = ROOT / 'android/app/src/main/assets/third-party'
licenses.mkdir(exist_ok=True)
for name, url in [('sherpa-onnx-LICENSE.txt','https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v2.0.3/LICENSE'),('onnxruntime-LICENSE.txt','https://raw.githubusercontent.com/microsoft/onnxruntime/main/LICENSE')]:
    if not (licenses / name).exists():
        urllib.request.urlretrieve(url, licenses / name)
shutil.copyfile(SRC / 'README.md', licenses / 'wake-model-README.md')
(licenses / 'wake-NOTICE.txt').write_text('V-Sense offline keyword inference uses sherpa-onnx v2.0.3 (https://github.com/k2-fsa/sherpa-onnx), its Apache-2.0 English GigaSpeech 3.3M keyword model, and ONNX Runtime (MIT). Model files are unmodified. V-Sense custom keyword/tokenizer fixtures are generated for this app. Audio is processed on-device only.\n',encoding='utf-8')
for p in sorted(DEST.iterdir()):
    manifest['files'][p.name] = {'bytes':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()}
(DEST / 'manifest.json').write_text(json.dumps(manifest,indent=2),encoding='utf-8')
print('Encoded', len(raw), 'default wake phrase variants')
print('Packaged wake assets:',sum(p.stat().st_size for p in DEST.iterdir()),'bytes')
