# Synthetic Windows TTS stimuli only. No microphone recording or system audio changes.
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$out = Join-Path $root 'android\app\src\androidTest\assets\wake-fixtures'
New-Item -ItemType Directory -Force $out | Out-Null
$voice = New-Object -ComObject SAPI.SpVoice
try {
    foreach($item in @(@('v-sense','V sense'), @('vee-sense','Vee sense'), @('rubix','Rubix'), @('rubiks','Rubiks'), @('robix','Robix'),
        @('hey-v-sense','Hey V sense'), @('hey-rubix','Hey Rubix'),
        @('negative','The room is quiet and the weather is clear'), @('negative-robot','The robot is beside a chair'),
        @('negative-ruby','Ruby is a bright red gemstone'), @('negative-sense','We sense a change in the room'),
        @('negative-message','Please do not send any message'), @('negative-six','We have six boxes on the shelf'))) {
        if (Test-Path (Join-Path $out "$($item[0]).wav")) { continue }
        $stream = New-Object -ComObject SAPI.SpFileStream
        try {
            $stream.Format.Type = 18 # SAFT16kHz16BitMono, validated below.
            $stream.Open((Join-Path $out "$($item[0]).wav"), 3, $false)
            $voice.AudioOutputStream = $stream
            [void]$voice.Speak($item[1])
            $stream.Close()
        } finally { [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($stream) }
    }
} finally { [void][Runtime.InteropServices.Marshal]::FinalReleaseComObject($voice) }
python -c "import pathlib,wave,sys; ps=list(pathlib.Path(sys.argv[1]).glob('*.wav')); print('Synthetic fixtures:',len(ps)); [(print(p.name,wave.open(str(p)).getparams())) for p in ps]; assert all(wave.open(str(p)).getframerate()==16000 and wave.open(str(p)).getnchannels()==1 and wave.open(str(p)).getsampwidth()==2 for p in ps)" $out
if ($LASTEXITCODE -ne 0) { throw 'Synthetic WAV format validation failed.' }
