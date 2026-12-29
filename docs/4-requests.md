# Requests

Users can request movies and shows that aren't in your library yet. You approve the requests, or let AnyStream download them right
away.

## Set It Up

Everybody who can watch can request titles, as soon as [a download client and a site](4-searching-for-releases.md#set-it-up) are on and
there is a library for movies or shows that they can use. This also applies to
[household profiles](3-clients-and-mobile.md#household-profiles).

Under **New requests** in **Settings > Downloads**, choose what happens with a new request. This requires the
**Configure the server** permission.

| New requests         | What happens                                                                       |
|----------------------|------------------------------------------------------------------------------------|
| **Approve requests** | A request waits until somebody with the **Manage downloads** permission approves it. |
| **Auto download**    | AnyStream approves the request, picks a release, and downloads it.                 |

**Approve requests** is selected at first. A change only applies to new requests. If some are still waiting when you select
**Auto download**, you can approve all of them at the top of the list.

With **Auto download**, requests for titles that were deleted earlier still wait for an approval. This also applies if only one episode
of a requested season was deleted.

Requests don't depend on [automatic downloads](4-automatic-downloads.md), so they also work when those are off. If you pause automatic
downloads, nothing new is downloaded for requests either.

## Request a Title

1. Open **Search** and enter the name. Below the results of your library, **Not in your library** shows what else there is.
2. Open a title to read about it, and choose **Request**.
3. For a show, select what you want:
    - **Latest season**: The newest season of which at least one episode has aired, including its episodes that air later. A season
      after that has to be requested again.
    - **All episodes**: All seasons, including new ones. Specials aren't included.

If something of a show in your library is missing, choose **Request episodes** in its **More** menu.

You can request 20 titles a day, together with the profiles of your household. If you have an age limit or can only use some of the libraries, you only find what you're allowed to
see.

Users with the **Manage downloads** permission don't need an approval. In the apps, the button is called **Download**, and AnyStream
looks for a release right away. In the web client, they [add the title to a library](4-searching-for-releases.md#add-a-title) instead.

### Follow Your Request

The page of the title shows how far it is, for example **Waiting for approval**, **Looking for a download**, or how much is downloaded.
**Play** works as soon as the title is in your library. You can watch a show from its first episode on, while the others are still being
downloaded.

Choose **Play when ready** to start a title as soon as it's here. For a show, AnyStream waits for the next episode you haven't seen. If
another one is ready before that, you can start it with a button, for example **Play S1 E3 now**.

**Requests** lists everything you've requested, with the reason if a request was denied. You find it in the menu of the web client
and under **Library** in the apps. A number shows how many requests have news. To take a request back, choose **Withdraw request** in
its menu. On a TV, press and hold **OK** on its poster. This isn't possible once a download has started.

AnyStream tells you when a request is approved or denied, and when you can start watching. You see the message while you use the app, or
the next time you open it. The Android app also checks the server about every four hours and shows a notification if you allow it. On
TVs and iPhones, the messages only appear in the app.

## Approve Requests

Open **Downloads > Requests**. This requires the **Manage downloads** permission. The number next to it shows how many requests need you.
Several users who want the same are one entry, and you answer all of them at once.

- **Approve** looks for a release and downloads the best one, in the library that has the title already or the oldest one that the user
  can use. For **All episodes**, AnyStream first shows how many there are, about how much space they need, and how much is free.
- **Choose a release** shows [all releases](4-searching-for-releases.md#choose-a-release), so that you pick one yourself. For several
  seasons, choose one after the other, or let AnyStream **Find the rest automatically**.
- **Library and quality…** in the menu changes where the title goes, and in which quality.
- **Deny** can have a reason, which the user sees. The title can be requested again, and you then see when and why it was denied.

A request only counts as approved, and the user is only told, once a download has started. If AnyStream doesn't find a suitable release,
the request stays in **In progress**, and AnyStream keeps looking until it finds one or you deny the request. A title that isn't
released yet is downloaded when it's available.

**In progress** also shows why a request doesn't go on, for example because a disk is full, and what you can do about it.
**Stop looking** ends it as soon as something new is there, but keeps that and what is being downloaded. **Done** lists the other requests.

If the user loses access to the title or the account is disabled, AnyStream stops looking until the access is back.

On a TV, you can approve and deny requests, but not choose a release or give a reason.

To hear about new requests elsewhere, add a [webhook](8-api-and-webhooks.md#webhooks) with the event `request.created`.

## What Happens to Your Files

- A request only downloads what is missing. It never replaces, renames, or deletes a file that you have.
- Requested titles aren't [monitored](4-automatic-downloads.md#monitor-movies), so AnyStream doesn't look for a better file later. You
  can turn that on for each title.
- Titles that were deleted earlier only come back after an approval. AnyStream shows how many deleted episodes come back.
- Downloads wait if a disk would have less free space than **Settings > Downloads** allows. The size of a request isn't limited.
