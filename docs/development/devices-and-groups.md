# Devices and groups

Every open app and browser tab keeps one WebSocket to `/api/ws/devices`. It carries remote control and watching together.
The messages are `DeviceRequest` and `DeviceEvent` in `client/data-models`. The first frame is the session token, the
second `Hello` with an id that the app keeps while it runs. Both sides ignore messages that they don't know. Apps only
show the features once the server has answered, so nothing appears for a server without this address.

On the server, `DeviceHub` knows the connected devices and groups, and who was in a group with whom. Nothing is stored.
It passes commands only between devices of the same user, and looks up the files of a title for each member with their
own content access. The access of members is checked again every 10 seconds.

A member gets the version of the file that the others have, or the one they would play when they can't see it. Extras can
be sent to another device, but a group can't watch them. Music isn't shown on other devices. Every household profile has
its own devices, and changing the profile leaves the group.

`GroupTimeline` decides which moment a group sees. It has no clock and no coroutines, every function takes the time:

- The position only moves while the group plays, a connected member is ready, and nobody is waited for.
- It waits for members who were ready before, at most `MAX_WAIT`. Those who have just joined catch up instead.
- Seeking and another title increase the revision, and reports for an older one are ignored.

In the clients, `TogetherClient` holds the connection and its state. `connectPlayer` attaches a `ConnectedPlayer`, which
the shared player of the apps and the player of the web client implement. Every 250 ms it compares the player with the
group:

- `ClockSync` estimates the difference to the clock of the server from pings. The fastest answer counts.
- `GroupSync` decides what the player has to do: play, pause, seek when it is far off, or play up to 8 % faster or slower.

What the user does in the player becomes a command for the group, unless the player only followed the group.
