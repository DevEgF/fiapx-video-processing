# Amostra do fluxo completo

`amostra-3s.mp4` tem 3 segundos, 320x240, 10 quadros por segundo (cerca de 20 KB), e rende 3 frames.
Fica versionada para o teste não depender do ffmpeg da máquina. Para gerar de novo:

```bash
ffmpeg -f lavfi -i testsrc=duration=3:size=320x240:rate=10 -pix_fmt yuv420p e2e/amostras/amostra-3s.mp4
```
