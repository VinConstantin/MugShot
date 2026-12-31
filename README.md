# FaceCam

A Fabric mod that puts your live webcam face on your Minecraft head. Everyone else on the server who has the mod sees it.

## Install

You need Minecraft 26.4.1, Fabric Loader 0.20.1 or newer, and Java 25.

Put these two files in the `mods/` folder of **every player and the server**:

- `facecam-1.0.0.jar`
- Fabric API `0.170.1+26.4.1`

The standard build includes camera support for 64-bit Windows only. See [Building](#building) for other platforms.

## Use

Press **K** to turn your camera on or off. You can rebind it under Controls, in the Multiplayer category.
Messages above the hotbar tell you whether the camera opened and your face was found. Press F5 to see yourself.

The camera is off until you turn it on. After that, the mod remembers your choice: **if it was on when you quit, it
starts again the next time you launch the game.**

When the camera is off or can't see your face, your normal skin shows.

## Privacy

- While the camera is on, a cropped image of your face goes to the server, which passes it to nearby players.
- The mod does not save images, on the server or on other players' computers. Other players can still take screenshots.
- Face detection runs on your own computer.

## Camera problems

On Windows, a webcam often works in only one app at a time. If the mod says the image is black or it can't open the camera:

1. Check that the lens isn't covered.
2. Turn off video in Discord, or close any other app that uses the camera. The mod keeps retrying.
3. If you have several cameras, try another `cameraIndex` in the settings.

To use one camera in Discord and the mod together, a virtual camera such as OBS Virtual Camera may work: select it in
Discord and point `cameraIndex` at it. This setup has not been tested yet.

## Settings

Edit `config/facecam-client.properties`, then restart the game.

| Setting | Default | Meaning |
|---|---|---|
| `enabled` | `false` | Camera on or off (same as the K key) |
| `cameraIndex` | `0` | Which camera to use: 0 is the first |
| `cameraBackend` | `auto` | Windows camera system: `auto`, `dshow` or `msmf` |
| `fps` | `10` | Face images sent per second, 1 to 25 |
| `zoom` | `1.8` | Area around the face: 1.0 is tight, 3.0 is wide |
| `mirror` | `false` | Flip your face left to right |
| `showFaces` | `true` | Show faces on players' heads |
| `jpegQuality` | `80` | Image quality, 30 to 95 |

## Network use

One image is roughly 5–8 KB. At the default 10 per second, each player with a camera on uploads about 50–80 KB/s, and the
server sends the same amount to every player near them. With 5 players together, all on camera, the server sends about
1–1.6 MB/s in total. Lower `fps` or `jpegQuality` to reduce this.

## Building

Needs a Java 25 JDK.

```
gradlew build
```

The jar is written to `build/libs/`. To support other platforms, list them in `facecam_natives` in `gradle.properties`,
for example `windows/x86_64,osx/ARMv8`. Each one adds 20–65 MB.

### Testing with two clients

Start the server once, accept `run/eula.txt`, and set `online-mode=false` and `server-ip=127.0.0.1` in
`run/server.properties`. Then run each of these in its own terminal:

```
gradlew runServer
gradlew runClient -PfacecamJoin=localhost -PfacecamUser=Alice -PfacecamDebugImage=C:/path/a.png -PfacecamFrontView=1
gradlew runClient -PfacecamJoin=localhost -PfacecamUser=Bob -PfacecamDebugImage=C:/path/b.png -PfacecamFrontView=1 -PfacecamRunDir=run/bob
```

- `facecamDebugImage` replaces the webcam with an image file. Set `enabled=true` in the settings file, or press K.
- `facecamFrontView` shows your own face and saves a screenshot every 10 seconds.
- In a new run folder, Minecraft first shows an accessibility screen and does not join the server until you click
  through it. To skip it, set `onboardAccessibility:false` in that folder's `options.txt`.

## Licenses

The mod is MIT licensed. It includes OpenCV (Apache-2.0) and the YuNet face detection model (MIT): see
`THIRD_PARTY_NOTICES.txt`.
