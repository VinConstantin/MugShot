# Mugshot

**Your real face, live, on your Minecraft head.**

Mugshot reads your webcam, finds your face and puts it on the front of your player's head as you play. Laugh, talk, pull a face: your friends see it as it happens. It follows your head when you look around, sneak or swim, and goes back to your normal skin when the camera is off.

It's made for playing with friends on a server where everyone has the mod.

## Features

- **Live webcam face** on your player's head, about 10 updates per second by default
- **Automatic face tracking**: the picture stays centered on your face when you move in your chair
- **Toggle with one key**: press **K** to turn your camera on or off (you can rebind it)
- **Settings screen with a live preview** through Mod Menu: pick your camera, zoom, pan, rotate, mirror, and choose between *Follow face* and a *Fixed area*
- **Helmet preview**: show a helmet in the settings menu to line up your face with its opening
- **Rotate with face** (optional): your face stays upright on your character when you tilt your head
- **Status messages** above your hotbar tell you if the camera opened and your face was found
- **See yourself** with F5 or in your inventory
- **Face detection runs on your own computer.** Nothing is sent to an outside service

## Requirements

- Minecraft **26.4.1** with Fabric Loader **0.20.1** or newer
- [Fabric API](https://modrinth.com/mod/fabric-api)
- [Mod Menu](https://modrinth.com/mod/modmenu) (optional, for the in-game settings screen)
- **64-bit Windows** for the webcam. On other systems the mod loads, but you can't use a camera
- A webcam

**Install Mugshot on every player's game and on the server.** Players without the mod (or on a server without it) won't see faces.

## How to use

1. Join a server that has Mugshot.
2. Press **K**. A message above your hotbar says when your face is found.
3. Press F5 to check how you look.

The camera stays off until you turn it on. If it was on when you quit, it turns on again the next time you start the game.

## Privacy

- While your camera is on, a small cropped image of your face is sent to the server, which passes it on to nearby players with the mod.
- No images are saved, on the server or on anyone's computer. Other players can still take screenshots, as with anything on screen.
- When the camera is off, nothing is sent.

## Camera not working?

On Windows, a webcam usually works in **only one app at a time**. If Mugshot says the picture is black or it can't open the camera:

- **Turn off your video in Discord** (or close any other app using the camera). Mugshot keeps retrying and picks it up on its own.
- Check that the lens isn't covered.
- Have more than one camera? Pick another one in the settings.

## Network use

Each face image is about 5–8 KB. At the default 10 per second, every player on camera uploads about 50–80 KB/s, and the server sends the same to each player near them. Server owners with many players can ask players to lower the frame rate or image quality in the settings file.

## Credits

Uses [OpenCV](https://opencv.org) (Apache-2.0) and the [YuNet](https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet) face detection model (MIT). Mugshot is MIT licensed.
