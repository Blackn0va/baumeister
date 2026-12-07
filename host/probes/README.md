# Messproben

Kleine Programme, die eine Frage durch Messen klären statt durch Vermuten. Laufen gegen Piper aus
`%USERPROFILE%\.local\opt\piper-messung` (Piper 2023.11.14-2, Thorsten medium, SHA-256 wie in `deps.lock.json`).

| Frage | Ergebnis (Datum) | Verwendet in |
|---|---|---|
| Wie spricht Piper Minecraft-Wörter aus? (`piper_aussprache_probe.py`) | „Creeper“ schon „Krieper“ (kɾˈiːpɜ); Nether → „Näther“, Hardcore → „Haadkohr“, Enderauge → „Ender-Auge“ treffen besser (2026-11-04) | `src/voice/speech_text.cpp` |
| Wie hoch klingt Vera, wenn Piper um r langsamer spricht und um r schneller abgespielt wird? (`piper_cartoon_probe.py`) | Grundton 108 / 128 / 143 / 146 Hz bei r = 1,0 / 1,2 / 1,3 / 1,4; Dauer 5,4 / 5,0 / 4,7 / 5,0 s – über 1,4 kaum mehr Höhe (2026-11-06) | `src/voice/voice_style.hpp`, `voice_out.cpp` (`with_pitch`) |
| Was tut WinHTTP bei einer beidseitig gepinnten wss://-Verbindung – Pin vor dem ersten Byte, TPM-Schlüssel, Rahmen, Keepalive, TLS 1.2? (`winhttp_pin/`, Gegenstelle JSSE wie das Relay) | Serverzertifikat im Rückruf SENDING_REQUEST lesbar, Abbruch dort → 0 HTTP-Bytes beim Server; TPM-Schlüssel mit CRYPT_KEY_PROV_INFO geht (ohne: 12186); jede Nachricht ein Rahmen, Empfang in ~16-KiB-Stücken; keine Empfangsfrist am WebSocket; Einzelheiten in `winhttp_pin/README.md` (2026-11-08) | `src/win/pinned_ws.cpp`, `src/win/client_cert.cpp`, `src/relay/relay_link.cpp` |
| Zeigt die Plan-Vorschau, was das Plugin baut? (`plan_preview/`, PreviewCellsProbe.java gegen swbh_probe_plan_preview) | 50 echte Pläne: zellgenau vorher 16 von 41, nachher 35 von 46; Rest bewusst (Ersatzblöcke, Module, Burg), Einzelheiten in `plan_preview/README.md` (2026-11-21) | `src/gui/plan_view.cpp` |
| Wie viel von Qwen4 35B-A3B sind Experten, Eingabe-Tabellen und Rest – was muss auf die GPU? (`gguf_anteile.py`, nur der GGUF-Kopf) | IQ2_M: Experten 10,63 GiB, PLE-Tabelle 10,73 GiB, token_embd 0,50 GiB, Rest 1,87 GiB; Q3_K_M: Experten 14,16 GiB, Rest 2,24 GiB (2026-12-07) | `deps.lock.json` → `expert_bytes`/`host_bytes`, `src/llm/models.cpp` (`moe_cpu_layers_for_budget`) |
