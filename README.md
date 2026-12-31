# TwinklyTree Binding

This binding controls Twinkly lights through their local xled API and provides experimental support for the separate Twinkly Music dongle through its xmusic API.

## Supported Things

| Thing type | Device | API |
|------------|--------|-----|
| `twinkly` | A Twinkly light controller | `/xled/v1/` |
| `music` | A Twinkly Music dongle | `/xmusic/v1/` |

The original light controls were tested upstream with a 250 LED Twinkly Gen II controller. [Hardware reports](https://github.com/Pavion/org.openhab.binding.twinklytree/pull/3#issuecomment-8233466099) on firmware 2.11.0 cover automatic recovery and token renewal on Strings (TWS250STP), and [Music participation and activity readback](https://github.com/Pavion/org.openhab.binding.twinklytree/pull/3#issuecomment-8238637306) on a Spritzer (TWB200STP).

A [hardware test on openHAB 5.3.0](https://github.com/Pavion/org.openhab.binding.twinklytree/pull/6#issuecomment-8243948471) confirmed Mood staging while off, a Mood change during playback and Shuffle on a Twinkly Music dongle (TMD01USB, firmware 2.1.2). Compatibility can vary by device and firmware, including HD Strings. Music writes require an explicit `enableMusicControl=true` setting on each participating Thing.

The binding does not discover devices, map LEDs, create app effects, configure Twinkly groups, or upload movies. Complete those steps in the Twinkly app and give each controller a stable address on the local network.

## Local network security

Both light controllers and Music dongles use **unencrypted HTTP** in this binding. Login data and the reusable `X-Auth-Token` travel in cleartext, even with Music writes disabled. Anyone able to read that traffic could control the device while the token is valid.

Use a trusted network or a dedicated IoT segment. Restrict local API access to openHAB and trusted controllers, keep guest clients separate and avoid forwarding device ports to the internet. Allow the local communication needed by the Twinkly app and participating lights.

[Twinkly's network guide](https://help.twinkly.com/hc/en-gb/articles/18277823033373-what-are-the-best-settings-for-my-router) lists TCP port 80 for general communication. The [xled API reference](https://xled-docs.readthedocs.io/en/latest/rest_api.html) describes HTTP on that port. Neither documents a local HTTPS endpoint for these APIs. Changing the port alone does not enable TLS.

## Thing Configuration

| Parameter | Type | Default | Description |
|-----------|------|---------|-------------|
| `host` | String | Required | Controller or dongle hostname/IP; an optional port is accepted. Do not include `http://` or a path. |
| `refresh` | Integer | Lights: `0`; Music: `60` | Poll interval in seconds. Zero disables periodic polling; initialization still performs a read. |
| `timeout` | Integer | `5` | Connection and read timeout, in seconds, from 1 to 60. |
| `enableMusicControl` | Boolean | `false` | Opt in to experimental Music writes. Music status can be read while this is false. |

Requests have bounded connection/read timeouts and a maximum response size. The binding validates HTTP status, the API success code, and required response fields. Only HTTP 401 triggers one reauthentication and retry; a timeout, server error, or API argument rejection does not replay a command. Tokens and response bodies are not logged.

Commands run asynchronously in arrival order for each Thing. The binding accepts up to 64 waiting commands per Thing and logs a warning if it drops a new command at that limit. When a command overlaps a poll, the binding ignores late results from that poll. Removing or reconfiguring a Thing discards its queued commands.

## Light Channels

| Channel | Item type | Access | Description |
|---------|-----------|--------|-------------|
| `switch` | Switch | Read/write | Turn the lights on in movie mode or turn them off. |
| `dimmer` | Dimmer | Read/write | Send a percentage to set brightness. Some controllers resume playback when sent a nonzero value while off. |
| `mode` | String | Read/write | `off`, `color`, `demo`, `effect`, `movie`, `playlist`, `rt`, or firmware-dependent `musicreactive`. |
| `currenteffect` | Number | Read/write | Select the effect index used in effect mode. |
| `currentmovie` | Number | Read/write | Select a stored movie ID. ID zero is valid. |
| `color` | Color | Read/write | Set HSB color without selecting a mode. |
| `musicenabled` | Switch | Read/write | Enable or disable this controller's participation in Twinkly Music. Requires Music opt-in. |
| `musicactive` | Switch | Read only | Whether the controller currently reports active Music reception. |

On a Spritzer (TWB200STP, firmware 2.11.0), selecting movie 0 while off left the lights off. Sending 20% brightness then resumed movie playback. If the lights must stay off, defer brightness changes until you want them on.

`musicenabled=ON` does not mean that the lights are illuminated or receiving audio. Keep `musicactive` and `mode` as separate observations. Unsupported Music endpoints yield `UNDEF` for the optional Music channels without taking a working light Thing offline.

On the TWB200STP (firmware 2.11.0), selecting `musicreactive` during a broadcast produced `musicenabled=ON` and `musicactive=ON`. In a separate test, both flags read `OFF` after selecting `movie`. Check both channels after a mode change. It is not a universal replacement for enabling Music participation; commands to this mode also require Music opt-in. There is no invented `music` LED mode.

When returning to a stored movie, disable the light's Music participation before selecting its movie and setting `mode` to `movie`. Movie IDs are local to each controller and must be verified after app uploads or remapping.

## Music Dongle Channels

| Channel | Item type | Access | Description |
|---------|-----------|--------|-------------|
| `switch` | Switch | Read/write | ON selects v2 Music Moods; OFF stops the dongle. Requires Music opt-in. |
| `mode` | String | Read only | The actual mode reported by the dongle, such as `off`, `v2`, or a legacy mode. |
| `mood` | Number | Read/write | Select a Mood using Shuffle. Requires Music opt-in. |
| `currenteffect` | Number | Read only | The effect index reported by the dongle. `-1` means Shuffle; other indices depend on Mood and firmware. |

| Mood index | Name |
|------------|------|
| `0` | Dance |
| `1` | Classic |
| `2` | Ambient |
| `3` | Fluo |
| `4` | Chillout |
| `5` | Pop |

A Mood command always selects Shuffle (`effect_index=-1`) to avoid carrying an incompatible effect slot across Moods. While the dongle is already in v2 mode, the new Mood is applied and read back. While it is off or in a legacy/unknown mode, the selection is staged only in binding memory. An explicit ON command applies that staged selection. A binding restart discards staged selections.

The Mood and effect channel states continue to report actual device readback. Some dongles omit their configuration while off, so these channels may be `UNDEF` even after a Mood has been staged. An automation can send its desired Mood followed by ON, then verify fresh `mode=v2` and the observed Mood before enabling its participating lights. Sending ON without a staged Mood leaves the dongle's previous selection to the device.

The binding does not control microphone gain, choose legacy Drivers, or automatically start Music when a Thing initializes. Use the app for features not exposed here. Other powered Music dongles or concurrent app changes can affect the installation; verify the intended participants and firmware before relying on automation.

## Textual Configuration

### Things

```DSL
Thing twinklytree:twinkly:tree "Twinkly Tree" [ host="192.168.0.2", refresh=30, timeout=5, enableMusicControl=false ]
Thing twinklytree:music:music "Twinkly Music" [ host="192.168.0.3", refresh=30, timeout=5, enableMusicControl=false ]
```

Set `enableMusicControl=true` on the relevant Things when commissioning experimental Music controls.

### Items

```DSL
Switch TreePower "Tree Power" { channel="twinklytree:twinkly:tree:switch", alexa="PowerController.powerState" [friendlyNames="Twinkly Tree"] }
Dimmer TreeBrightness "Tree Brightness" { channel="twinklytree:twinkly:tree:dimmer" }
Switch TreeMusicEnabled "Tree Music Participation" { channel="twinklytree:twinkly:tree:musicenabled", autoupdate="false" }
Switch TreeMusicActive "Tree Music Active" { channel="twinklytree:twinkly:tree:musicactive" }
Switch MusicPower "Music Power" { channel="twinklytree:music:music:switch", autoupdate="false" }
String MusicMode "Music Mode [%s]" { channel="twinklytree:music:music:mode" }
Number MusicMood "Music Mood [%d]" { channel="twinklytree:music:music:mood", autoupdate="false" }
Number MusicEffect "Music Effect [%d]" { channel="twinklytree:music:music:currenteffect" }
```

## Build and Tests

The upstream Maven POM follows the openHAB add-ons reactor. To produce a standalone compatibility build using Java 21, openHAB 5.3.0.M1 APIs, and Gson 2.13.2, run:

```shell
python3 tools/build-standalone.py
```

The script downloads pinned build dependencies from Maven Central and the official openHAB artifact repository, compiles with Eclipse's Java compiler and null annotation checks, runs the local HTTP and handler tests, and packages the OSGi bundle using bnd. It does not contact a device. Outputs are under `target/standalone`, including the JAR, JUnit reports, and a dependency/bundle checksum record. Build tools and test dependencies are not embedded in the binding.

Tests cover authentication, one bounded 401 retry, no replay after other failures, malformed responses, timeouts, optional Music APIs, opt-in gating, zero-valued legacy commands, OFF-state Mood staging, Shuffle selection, and actual readback after writes.

For a separate openHAB runtime smoke test, the Python fixture can be run on that same host:

```shell
python3 src/test/resources/twinkly-loopback-fixture.py --port 18765
```

It always binds to `127.0.0.1` and never contacts an external device. Temporary light and Music Things may both use `host="127.0.0.1:18765"`, `refresh=0`, and `enableMusicControl=true`. `GET http://127.0.0.1:18765/test/state` exposes fixture state and non-secret request history. Remove temporary Things/Items and stop the fixture when finished. This checks runtime registration and transport, not physical Music behavior.

## Protocol References

Music remains an experimental, reverse-engineered API. Implementation decisions are based on these pinned source references:

- [xled authentication and application response documentation](https://xled-docs.readthedocs.io/en/latest/rest_api.html): HTTP 401 indicates invalid authentication; API code 1101 is an argument error, not an authentication error.
- [TTLS light-controller client](https://github.com/jschlyter/ttls/blob/aa9aab5db231f5a891355db8ae637ba74d200653/ttls/client.py): per-light `POST music/enabled` with numeric `enabled`.
- [Kotlin XMusic implementation](https://github.com/sknull/twinkly-kt/blob/f9eeebe0e9b8091a3dcc8c7815c5a9cb1a893977/twinkly-api/src/main/kotlin/de/visualdigits/kotlin/twinkly/model/device/xmusic/XMusic.kt): separate `/xmusic/v1` API and v2 Mood payloads.
- [Kotlin protocol examples](https://github.com/sknull/twinkly-kt/blob/f9eeebe0e9b8091a3dcc8c7815c5a9cb1a893977/docs/hardware/twinkly/rest_api.adoc): enabled/active light state and dongle mode/config readback.
- [Jeedom Music implementation](https://github.com/kimagurefr/jeedom_kTwinkly/blob/b407cfe00c007d5fce8954476aa6364281a84942/core/class/TwinklyMusic.class.php): dongle login/verify and bare v2/off mode commands.
- [TTLS Music discussion](https://github.com/jschlyter/ttls/issues/36#issuecomment-7261508122) and [proposed Music-reactive mode change](https://github.com/jschlyter/ttls/pull/55): firmware-specific observations of `musicreactive`; these are not a blanket compatibility claim for all Twinkly products.
