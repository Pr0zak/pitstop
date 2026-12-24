# Honda Pilot 2019 Elite — PID set

Standard OBD-II Mode 01 + Honda/ZF Mode 22 PIDs.

**Everything under "Measured" was probed against the real vehicle on 2026-08-04** via
the WiCAN's `POST /autopid/test_pid` with the engine running, and cross-checked against
a second independent signal wherever possible. Rows marked *forum-sourced* remain
unverified on this car. Sources at the bottom.

---

## Measured: what this ECU actually supports

`GET /scan_available_pids?protocol=0` is the authority — this car advertises **72**
standard PIDs. Two results overturned standing assumptions:

| PID | Status | Consequence |
|---|---|---|
| `0x10` MAFAirFlowRate | **NOT supported** | Was enabled in the dongle's poll list *and* the phone's, burning a slot per cycle for a guaranteed non-answer. Removed from both. |
| `0x66` MAFSensorA | **supported** | The real MAF source. Every historical `maf_air_flow` row came from here. |

Always diff `scan_available_pids` against the enabled `std_pids` before adding or
removing anything.

## Measured: firmware decoder bugs — PIDs reporting 0 while carrying real data

The dongle firmware ships a static parameter table (`main/obd2_standard_pids.h`) in
which **54 of 205 parameters are zero-length stubs** (`bit_length = 0`) and a further
**16 are clamped by `max = 0.0f`**. The decoder computes `bytes_needed = (bit_length+7)/8`
→ 0, never reads the frame, then clamps to `max`. Real CAN data on the wire is discarded
before it is read.

**A PID that "always answers 0" is therefore more likely a firmware table bug than a
vehicle limitation.** Four PIDs previously recorded as "dead on the Pilot" are firmware
bugs:

| PID | What | Raw frame observed | Recovery expression | Independent cross-check |
|---|---|---|---|---|
| `0x9D` | Engine fuel rate | `41 9D 00 14 00 14` | `(B3*256+B4)*0.02` → g/s | MAF ÷ 14.7 = 0.349 vs 0.360 → **3.2%** |
| `0x9E` | Exhaust mass flow | `41 9E 00 67` | `(B3*256+B4)/5` → kg/h | (air+fuel)×3.6 = 19.8 vs 20.6 → **4%** |
| `0x9F` | Fuel system % use | `41 9F 05 FF 00 FF` | not yet derived | — |
| `0x6C` | Cmd throttle actuator | `41 6C 03 0A 09 00 00` | not yet derived | — |
| `0x51` | Fuel type | `41 51 01` | `max=0` clamp, not a stub | `01` = gasoline |

`0x9D` is the most valuable recovery: it is the ECU's **own** fuel calculation, so it
already accounts for power enrichment and deceleration fuel cut-off. Integrating MAF
instead assumes stoichiometric 14.7:1 forever — under-reporting at wide-open throttle
and over-reporting on every lift-off.

`0x68` (intake air temp) is **not** a stub: it has `bit_start = 39` → start_byte 4,
landing on the supported-sensors bitmap and yielding a constant −39 °C. That is the bug
ADR-018 works around, still unfixed as of firmware tag `v4.51p_beta-01`.

## Measured: the Test-button vs MQTT byte-offset trap

**The most dangerous gotcha on this device.** `POST /autopid/test_pid` returns the raw
frame *including* the 4-byte CAN header; the **MQTT publish path strips it**. An
expression validated with the Test button is wrong by exactly 4 byte-positions in
production, and fails silently.

```
Test-button : B0..B3 = CAN header, B4 = ISO-TP PCI, B5 = mode echo, B6 = PID echo, B7 = A, B8 = B
MQTT        : B0 = ISO-TP PCI, B1 = mode echo, B2 = PID echo, B3 = A, B4 = B
              => MQTT B(n) == Test B(n+4)
```

Corroborated by ADR-018's independently-bisected IAT offset: `B5` on MQTT, `B9` on Test.
**Write production expressions in MQTT indexing, then verify by subscribing to the PID
topic — never by the Test button alone.**

Firmware tag `v4.51p_beta-01` contains a commit *"Align ELM327 header parsing across
paths."* If that ships, every expression here may need re-deriving.

## Measured: Mode 22 IS reachable — the earlier "gateway-blocked" finding was wrong

ADR-018 concluded Mode 22 was gateway-blocked on this trim. **It is not.** The earlier
attempts used the wrong DID on the wrong module:

- `22 2201` → `NO DATA`. `2201` is the **Honda-built transaxle** PID (6AT/10AT).
- This car (Elite) has the **ZF 9HP**, which uses a different DID block, `30xx`.
- Addressed to module **`0x1E`** (the ZF TCM), an unknown DID returns `7F 22 31` —
  negative response code `0x31` *requestOutOfRange*, **not** `0x11` serviceNotSupported.
  The service works; only that DID was absent.

Two modules answer on this bus: `0x10` (PCM) and `0x1E` (TCM). `0x1E` also answers Mode
01 (coolant read 85 °C from it vs 86 °C from the PCM).

### Verified Mode 22 PIDs

| Signal | Request | Header | Decode | Verification |
|---|---|---|---|---|
| **ATF temperature** | `22 3083` | `18DA1EF1` | `payload[17] − 40` °C | Read 61 °C; value **moved** 0x64→0x65 while idling as the transmission warmed |
| **Gear position** | `22 3086` | `18DA1EF1` | `payload[23]` | **4/4 shifts matched** a blind D→R→N→D sequence: `2 → 15 → 0 → 2` |

Gear: `0` = Park **or** Neutral (indistinguishable), `1–9` = forward, `15` = Reverse.
Stopped in D reads **`2`, not `1`** — the ZF 9HP launches in 2nd, which is itself
confirmation the correct register was found. `payload[24]` tracked identically (likely
target gear; divergence mid-shift would give shift-in-progress detection for free).

Bytes 7, 8 and 17–19 swing hard with gear state (D `1/244` → R `33/52`) — probably input
and output shaft speeds, i.e. torque-converter slip if decoded.

**"payload" = the reassembled ISO-TP data starting at the `0x62` positive-response
byte**: the first frame contributes bytes after its 2-byte PCI, each consecutive frame
after its 1-byte PCI. `payload[0] = 0x62`, `[1..2]` = DID echo.

### The historical false positive, explained

ADR-018 records a previously "verified" ATF reading of 136.4 °F that turned out to be
static. Now fully explained: `payload[0]` is the `0x62` response echo, and
`0x62 = 98 → 98 × 9/5 − 40 = 136.4`. Reading offset 0 yields that constant on **every**
successful Mode 22 response. This also pins the offset conversion rule:

```
WiCAN_offset = Torque_letter_index + 2      (A=1, B=2, … Z=26, AA=27 …)
```

### The 34-byte ISO-TP truncation cliff

**The dongle reassembles at most ~34 payload bytes (6 frames).** The ATF response
*declares* `0x27 = 39` bytes; only 34 arrive.

| Signal | Byte needed | Reachable? |
|---|---|---|
| ATF temp | 17 | yes |
| Gear | 23 | yes |
| TPMS pressures / temps | 11–30 | yes (untested) |
| **VCM cylinders active** | **53** | **NO — past the cliff** |

`22 2615` answers positively (`62 26 15 …`) but the cylinder-count byte is truncated
away. Cylinder-deactivation state is **not obtainable through this dongle** without
firmware that raises the reassembly limit.

### Why ATF/gear are not in the dongle's poll list

Adding a header-changing PID to `auto_pid` **collapsed the published payload from 62
keys to 19**, and was rolled back. `Init` runs *before* a request and ELM headers are
sticky, so a header set for ATF persists into whatever standard PID polls next — those
then get answered by the wrong module. There is no "after" hook, and `_hdr_reset` is
just another entry competing in the same round-robin.

---

## Standard OBD-II (Mode 01) — polled set

| PID | Name | Formula | Unit | Notes |
|---|---|---|---|---|
| `010C` | engine_rpm | `((A*256)+B)/4` | rpm | |
| `010D` | vehicle_speed | `A` | km/h | convert to mph in UI |
| `0105` | coolant_temp | `A-40` | °C | |
| `0166` | maf_air_flow | `((B*256)+C)/32` | g/s | **sensor A only**; byte 0 is a support bitmap. `0110` is NOT supported |
| `019D` | engine_fuel_rate | `((A*256)+B)*0.02` | g/s | firmware decoder broken — custom PID required |
| `019E` | engine_exhaust_flow | `((A*256)+B)/5` | kg/h | firmware decoder broken — custom PID required |
| `0111` | throttle_position | `(A*100)/255` | % | |
| `0104` | engine_load | `(A*100)/255` | % | |
| `012F` | fuel_level | `(A*100)/255` | % | reads optimistically at low tank — see the two-point calibration ADR |
| `0142` | control_module_voltage | `((A*256)+B)/1000` | V | proxy for ignition/alternator state |
| `0168` | intake_air_temp | `B5-40` (MQTT indexing) | °C | ADR-018; `010F` returns NO DATA on this PCM |
| `01A6` | odometer | `((A<<24)\|(B<<16)\|(C<<8)\|D) × 0.1` | km | **km, not miles.** Reads ~51 km above the dash cluster |
| `0106`/`0107` | stft/ltft b1 | `(A-128)*100/128` | % | |

## Captured but historically unsurfaced

These answer and are stored, but were long kept under raw hex names and therefore
invisible to both UIs: catalyst temps both banks (~560 °C), commanded AFR equivalence
ratio, O2 sensor voltages and trims, fuel rail pressure, commanded EGR and evap purge,
evap vapour pressure, friction torque %, absolute throttle B/D/E.

`6C-CmdThrottleActRel` is deliberately **not** aliased — it is one of the broken-decoder
PIDs above, so a canonical name would surface a permanently-zero metric that looks real.

## Forum-sourced, unverified on this car

| Signal | Request | Header | Decode | Note |
|---|---|---|---|---|
| TPMS pressure | `22 6001` | `18DA26F1` | FL `p[13]*256+p[14]`, FR `p[11]*256+p[12]`, RL `p[17]*256+p[18]`, RR `p[15]*256+p[16]` kPa | wheel mapping suspect — verify by deflating one tyre |
| TPMS temp | `22 6001` | `18DA26F1` | FL `p[28]`, FR `p[27]`, RL `p[30]`, RR `p[29]` °C | |
| Outside air temp | `22 7028` | `18DA60F1` | `signed16(p[19],p[20])` | would prove a third, non-powertrain module is reachable |
| VCM cylinders | `22 2615` | `18DA10F1` | `p[53]` → 3 or 6 | **blocked by the 34-byte cliff** |

## Probe candidates — OBDb signalset decodes, unverified on this car

Source: the OBDb `Honda-Pilot` signalset (`signalsets/v3/default.json`, read 2026-10-21).
OBDb's `bix` is a bit index into the data **after** the `62 <DID>` echo, so
`payload index = bix / 8 + 3` in the indexing used on this page. Rows whose bytes sit
past the ~34-byte reassembly cliff are listed so nobody re-derives them, but cannot be
read through this dongle on firmware 4.x.

| Signal | Header / DID | Payload bytes | Decode (OBDb) | Under the cliff? |
|---|---|---|---|---|
| Dash odometer | `18DA60F1` / `7022` | 9–11 | 24-bit, **miles** | yes |
| Cluster fuel level | `18DA60F1` / `7029` | 15–16 | 16-bit / 100, litres | yes |
| Outside air temp | `18DA60F1` / `7028` | 19–20 | 12-bit signed; °F for 2019 (°C only for 2020) | yes |
| Maintenance Minder: oil, spark plugs, inspection, tire rotation | `18DA60F1` / `7060` | 17–18, 19–20, 29–30, 31–32 | 16-bit, unit unknown | yes |
| Maintenance Minder: cabin filter, trans fluid, coolant, brake fluid, air cleaner | `18DA60F1` / `7060` | 33–46 | 16-bit, unit unknown | no |
| Engine oil temp | `18DA10F1` / `2666` | 14 or 17 | byte − 40 °C | yes |
| VTEC pressure switch / solenoid | `18DA10F1` / `2612` | 24, bits 6 / 7 | on/off | yes |
| Alternator duty | `18DA10F1` / `2610` | 26 | × 100 / 255 % | yes |
| Brake pressure | `18DA28F1` / `4005` | 10–11 | 16-bit − 25, bar | yes |
| Misfire count per cylinder | `18DA10F1` / `2663` | 37–48 | 16-bit each | no |
| PCM odometer / time since start | `18DA10F1` / `2660` | 46–51 | 24-bit km / 16-bit s | no |

### First reads on firmware 6.0.0-beta.2 (2026-10-21, engine idling in Park)

Read through `POST /api/autopid/test` with `init: "ATSH18DA<mm>F1;ATCRA18DAF1<mm>"`.
Firmware 6 returns the **whole** response — 39 bytes from the TCM, 57 from the PCM and
cluster, 59 from TPMS and VSA — so the 34-byte cliff is gone. `/api/uds/request`
refused most of the same reads with `ESP_ERR_INVALID_RESPONSE` on the OBD-chip
transport; use the test endpoint. Before any read worked the dongle needed vehicle
detection (`POST /api/autopid/vehicles/detect`): it found ISO 15765-4 29-bit 500 kbps
(protocol 7) and 51 supported standard PIDs; until then the chip answered `STOPPED`.

| Probe | Result | Plausibility |
|---|---|---|
| ATF `3083` | 37 °C | warming, below coolant |
| Gear `3086` | 0 / 0 | **verified**: dash shows P |
| Dash odometer `7022` | miles, 24-bit | **verified**: equals the dash odometer exactly; 53 km below PCM `2660` — the same gap as `01A6` vs the dash |
| Cluster fuel `7029` | 47.05 L | not yet checked against the gauge |
| Outside temp `7028` | 76 °F | **verified** against the dash |
| VTEC `2612` | 0 / 0 | idle |
| Alternator / A/C `2610` | 0 % / clutch 1 | duty 0 at idle is suspect |
| Active cylinders `2615` | 6 | idle; **reachable now** (byte 53) |
| Misfires `2663` | 0 × 6 | **reachable now** |
| PCM runtime `2660` | 1247 s | matches ~21 min running |
| TPMS `6001` | FR 196 / FL 213 / RR 205 / RL 209 kPa | **verified**, mapping included: dash 28 / 31 / 30 / 30 psi, the low FR matches |
| Brake pressure `4005` | 0 bar | foot off the pedal |
| Maintenance `7060` | `7F 22 31` | **not supported** by this cluster |
| Oil temp `2666` on `0x10` | `7F 22 31` | **not supported** on the PCM; OBDb's `0x11` variant untried |

### Byte numbering changed after beta.2 (found 2026-12-23)

The offsets in this document index the bare payload (`payload[0]` = `62`), which is what a
WiCAN AutoPID expression addressed on 6.0.0-beta.2. Later betas (seen on beta.15, meatpi
issue #1014) index the reply as the chip prints it: every frame's bytes after the CAN id,
ISO-TP framing included. To write a WiCAN expression for payload byte `i`:

- one-frame reply: `B(i + 1)`
- longer reply: `B(i + 2)` for `i` below 6, otherwise `B(9 + 8 * ((i - 6) / 7) + (i - 6) % 7)`
  with integer division. A 16-bit value can straddle a frame counter: misfires on cylinder 6
  (payload 47-48) are `B55*256+B57`.

The device renumbers its standard rows by itself but not custom ones. The phone's own poll
reassembles the frames and keeps using the payload offsets.

### Discovery pass on firmware 6 (2026-10-22, idling in Park)

Every DID in OBDb's Pilot signalset (254 module/DID pairs) was read once at idle, then
101 answering DIDs were re-read in a loop while the driver revved, ran the A/C, held
the brake and turned the wheel. **Reads must be taken with the phone bridge
disconnected** (phone Bluetooth off): while the phone polls the dongle over BLE, its
requests cut the test endpoint's multi-frame replies short ("STOPPED" after the first
frame, ~1 in 3 reads). Pausing AutoPID alone did not help. Indexing as above
(`payload[0] = 0x62`).

| Finding | Where | Evidence | Confidence |
|---|---|---|---|
| Modules absent | `0x0E`, `0x11`, `0x1D`, `0x2A`, `0x30` never answer | no reply to any DID | high — so no oil level / second oil temp (OBDb `0x11` `2666`) and no brake-pedal stroke (`0x2A` `4201`) |
| A/C high-side pressure | `0x10` `2613`, `[18:19]` kPa | 1196 idle, 1229 with A/C on, falling to 1111 after A/C off | medium |
| A/C clutch | `0x10` `2610`, `payload[35]` bit 1 | 3 while A/C on, 0 after it was switched off (OBDb bix 262) | medium |
| Climate module | `0x53` `8010`, bytes 6–19 and 40 | whole block flips while A/C was switched | medium — `0x53` looks like HVAC |
| Brake switch (PCM) | `0x10` `2664` `payload[41]` (4 → 1), `0x10` `268B` `payload[16]` (224 → 192) | both changed only while the brake was held | medium — one sample each |
| Brake (VSA) | `0x28` `4007` `payload[12]` 0 → 4; `0x28` `4004` `payload[40]` 0 → 64 (first pass) | only while braking | medium |
| Load/rev bytes | `0x10` `2610` `payload[9]`, `[12]`, `[24]`, `[48]` | rose only while revving | low — not decoded |
| Generator duty | `0x10` `2610` `payload[26]` (OBDb bix 184) | 0 throughout, revving included | OBDb's offset reads nothing on this car |
| Steering | `0x28` `4002` `payload[48]` 0 → 240 | one sample while turning | low — needs repeating |
| **Oil life %** | `0x60` `7068` `payload[14]` | 30 on 2026-10-21 (dash "Oil Life 30 %, B12"), 15 on 2026-11-08 (dash 15 %, "B12 due soon") | **verified** — polled as `oil_life_pct`. Bytes 15 and 17 moved 36→34 and 30→29 over the same span; likely other Minder items, undecoded |
| Counters (ignore) | `0x10` `2662` `[18]`/`[20]`, `2665` `[12]`, `2678` `[10]`, `2683` `[20]` | rise steadily and wrap | — |

Raw captures: `data/probes/` (gitignored).

Points of disagreement with OBDb:

- **Neutral.** OBDb maps `3086` raw `14` to N; this car reads `0` in N (the D→R→N→D
  sequence above). Worth reporting upstream.
- **Modules.** OBDb also lists module `0x11` (oil level on `2666`). Only `0x10` and
  `0x1E` have been seen to answer here; `0x26`, `0x28` and `0x60` are untested, not absent.

Other sources checked and found to add names but no byte layouts: NinePfive (2016–17
Accord HDS extraction) names cluster `702A`/`702B` (range, instantaneous economy) and
PCM `E402` (battery current history at key-off). Pelican's Pilot page shows the cluster
maintenance group as unconfirmed by any driver.

**Probe safety.** `test_pid` with a custom header leaves the header set on firmware 4.x.
Every probe must be followed by a restore (`ATSH7DF` then `ATCRA`, two separate lines)
and a check that `wican/<slug>/pid` still carries its full key count.

## Polling priorities

**Priority 1 (≤1 Hz):** engine_rpm, vehicle_speed, throttle_position, engine_load,
manifold_pressure, engine_fuel_rate
**Priority 2 (≤0.2 Hz):** coolant_temp, intake_air_temp, maf_air_flow, fuel_level,
exhaust_flow, catalyst temps
**Priority 3 (≤0.05 Hz):** fuel trims, odometer, ATF temp
**Event-rate:** gear position (only useful at ~0.5 Hz or better to catch shifts)

## Sources

- Live probing of the vehicle, 2026-08-04 (`/autopid/test_pid`, `/scan_available_pids`,
  MQTT topic subscription) — everything under "Measured".
- meatpiHQ/wican-fw firmware source: `main/obd2_standard_pids.h`,
  `components/autopid/autopid.c`.
- [Ridgeline Owners Club — custom PIDs for Torque/CarScanner](https://www.ridgelineownersclub.com/threads/custom-pids-for-odb-scantool-app-like-torque-or-carscanner.229500/) — ZF 9HP DIDs
- [Ridgeline Owners Club — Torque Pro and the 9-speed](https://www.ridgelineownersclub.com/threads/torque-pro-app-and-9-speed-trans.227156/)
- [OdyClub — 10AT ATF temperature with OBD2 and Torque Pro](https://www.odyclub.com/threads/10at-atf-temperature-measurement-with-obd2-and-torque-pro.378369/) — Honda transaxle `2201` byte layout
- [Piloteers — custom OBD2 PIDs](https://www.piloteers.org/threads/monitor-honda-custom-obd2-pids-transmission-temp-etc.137202/) (paywalled via tollbit redirect at time of writing; HTTP 402)
