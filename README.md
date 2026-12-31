# Mugshot

A Fabric mod that puts your live webcam face on your Minecraft head. Everyone else on the server who has the mod sees it.

## Install

You need Minecraft 26.4.1, Fabric Loader 0.20.1 or newer, and Java 25.

Put these two files in the `mods/` folder of **every player and the server**:

- `mugshot-1.2.0.jar`
- Fabric API `0.170.1+26.4.1`

To change settings in game, players also need [Mod Menu](https://modrinth.com/mod/modmenu) 22.0.0 or newer.

**Updating from FaceCam 1.0.0?** Mugshot is the new name. Delete `facecam-1.0.0.jar` everywhere, because the game won't start
with both. Players and the server must all update together. Your settings carry over, but a changed toggle key goes back to K.

The standard build includes camera support for 64-bit Windows only. See [Building](#building) for other platforms.

## Use

Press **K** to turn your camera on or off. You can rebind it under Controls, in the Multiplayer category.
Messages above the hotbar tell you whether the camera opened and your face was found. Press F5 to see yourself.

The camera is off until you turn it on. After that, the mod remembers your choice: **if it was on when you quit, it
starts again the next time you launch the game.**

When the camera is off, your normal skin shows. With the default **Follow face** crop, it also shows when no face is found.

## Privacy

- While the camera is on, a cropped image of your face goes to the server, which passes it to nearby players.
- The mod does not save images, on the server or on other players' computers. Other players can still take screenshots.
- Face detection runs on your own computer.

## Camera problems

On Windows, a webcam often works in only one app at a time. If the mod says the image is black or it can't open the camera:

1. Check that the lens isn't covered.
2. Turn off video in Discord, or close any other app that uses the camera. The mod keeps retrying.
3. If you have several cameras, pick another one in the settings.
4. If the preview shows noise instead of a picture, restart the game. If it keeps happening, set `cameraBackend=msmf` in
   the settings file. The camera then takes a few seconds longer to start.

To use one camera in Discord and the mod together, a virtual camera such as OBS Virtual Camera may work: select it in
Discord and in the Mugshot settings. This setup has not been tested yet.

## Settings

Open **Mods**, select Mugshot and click the settings button. Changes apply immediately. The preview shows the whole camera
picture, with a green box around the part that goes on your head. Drag the picture to pan and scroll to zoom. The line
below it says whether other players can see you.

**Position** tab:

- **Follow face** keeps the box on your face. Pan then moves the box relative to your face.
- **Fixed area** always shows the same part of the picture, **even when you are not in it**.
- **Zoom**, **Rotation**, **Pan X** and **Pan Y** adjust the box. Scroll over a slider for small steps.
- **Rotate with face** turns the box when you tilt your head sideways, so your face stays upright on your character.
  Only with Follow face.

- **Helmet preview** shows an iron helmet over the preview, so you can line up your face with its opening. Only you see it,
  and other helmets can have a different opening.

**Camera** tab: pick the camera and mirror the picture.

If the camera is on while you are on a server, other players see your changes live. To set things up in private, open the
settings from the title screen.

Without Mod Menu, edit `config/mugshot-client.properties` and restart the game.

| Setting | Default | Meaning |
|---|---|---|
| `enabled` | `false` | Camera on or off (same as the K key) |
| `cameraIndex` | `0` | Which camera to use: 0 is the first |
| `cameraBackend` | `auto` | Windows camera system: `auto`, `dshow` or `msmf` |
| `fps` | `10` | Face images sent per second, 1 to 25 |
| `faceCrop` | `true` | `true` follows your face, `false` shows a fixed part of the picture |
| `zoom` | `1.8` | Size of the area to keep, 0.6 (close) to 3.0 (wide). 1.8 is 100% on the settings screen |
| `panX` | `0` | Moves the area left (-1) or right (1) |
| `panY` | `0` | Moves the area up (-1) or down (1) |
| `rotation` | `0` | Turns the picture, in degrees from -180 to 180. Positive is clockwise |
| `followTilt` | `false` | `true` turns the area along when you tilt your head ("Rotate with face") |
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

The jar is written to `build/libs/`. To support other platforms, list them in `mugshot_natives` in `gradle.properties`,
for example `windows/x86_64,osx/ARMv8`. Each one adds 20–65 MB.

### Testing with two clients

Start the server once, accept `run/eula.txt`, and set `online-mode=false` and `server-ip=127.0.0.1` in
`run/server.properties`. Then run each of these in its own terminal:

```
gradlew runServer
gradlew runClient -PmugshotJoin=localhost -PmugshotUser=Alice -PmugshotDebugImage=C:/path/a.png -PmugshotFrontView=1
gradlew runClient -PmugshotJoin=localhost -PmugshotUser=Bob -PmugshotDebugImage=C:/path/b.png -PmugshotFrontView=1 -PmugshotRunDir=run/bob
```

- `mugshotDebugImage` replaces the webcam with an image file. Set `enabled=true` in the settings file, or press K.
- `mugshotFrontView` shows your own face and saves a screenshot every 10 seconds.
- In a new run folder, Minecraft first shows an accessibility screen and does not join the server until you click
  through it. To skip it, set `onboardAccessibility:false` in that folder's `options.txt`.

## Licenses

The mod is MIT licensed. It includes OpenCV (Apache-2.0) and the YuNet face detection model (MIT): see
`THIRD_PARTY_NOTICES.txt`.
