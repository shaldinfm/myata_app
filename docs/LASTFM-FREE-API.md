# Last.fm without Pro

From **1 December 2026** Last.fm answers every API method outside a small free set
with **error 33** unless the account that owns the api key has Last.fm Pro.
Myata Radio does not use Pro. Scrobbling runs entirely on the free set.

Sources: [API keys will require Pro from 1st December](https://support.last.fm/t/api-keys-will-require-pro-from-1st-december/121030),
[Pro will not be required to use scrobbling methods](https://support.last.fm/t/api-update-pro-will-not-be-required-to-use-scrobbling-methods/121188).

## Methods the app calls

| Method | Used for | Free without Pro |
|---|---|---|
| `auth.getToken` | start of the browser authorisation | yes |
| `auth.getSession` | exchange the authorised token for the session key and username | yes |
| `track.updateNowPlaying` | Now Playing, once per airing, never retried | yes |
| `track.scrobble` | the Room queue, batches of up to 50 | yes |

Nothing else. `track.removeNowPlaying` and `auth.getMobileSession` are free too
but are not used. All four go through `LastfmRequestFactory`, the only builder of
a `LastfmRequest`; `LastfmFreeMethodsTest` pins that the factory can build these
four and no other.

## What was removed

`user.getInfo` needs Pro. It was used for one thing: the account's lifetime
Last.fm total on the connected card (`Всего в Last.fm: N скробблов`). It is gone,
with everything that existed only for it: `LastfmRequestFactory.userGetInfo`,
`LastfmResponses.userInfo`, `LastfmAccount`, `LastfmAuth.fetchPlaycount`, the
ViewModel's count state, `LastfmCountText` and its strings.

The connected card now shows the username as its one body line. The second line
is `GONE`, so the card closes up to **150dp** (was 172) with its button at 90 -
no empty row where the count was. The other three cards are unchanged.

Opening the Last.fm screen, resuming it, recreating it and restoring a linked
account from disk make **no request**. The only requests the screen can cause are
`auth.getToken` (a tap on `Подключить`) and `auth.getSession` (resume with a
pending token). `LastfmAuthFlowTest` checks after every test that nothing outside
the free set was asked for. `LastfmCaptureTest` (opt-in, `captureLastfm=true`)
shoots the disconnected and connected cards in both themes over a recording
transport and fails if the screen made any request.

## Error 33

Named as `LastfmError.PRO_REQUIRED`. The app should never see it - it calls only
free methods - so meeting it means Last.fm has moved one of them behind Pro.

| Where | What happens |
|---|---|
| `track.scrobble` | `ScrobblePolicy.forGlobalError(33)` -> `StopUntilRestart`: one request, no retry loop, **every row kept**, session kept. Logged as `SCROBBLE_SEND_ERROR code=33 error=PRO_REQUIRED`, then `SCROBBLE_SEND_BLOCKED`. A new process tries once more. |
| `track.updateNowPlaying` | logged as `NOW_PLAYING_RESULT outcome=error:33`, dropped (Now Playing is never retried). Session kept. |
| `auth.*` | the pending authorisation is refused and the listener sees the existing "could not reach Last.fm" message. A linked account is untouched. |

It never re-authenticates, never disconnects and never deletes a queued scrobble:
only error 9 clears a session, and only an explicit `Отключить` purges the queue.

## Unchanged

Api key and shared secret, the browser authorisation, session storage, Now
Playing, the scrobble eligibility rules, the Room queue and its schema, the retry
and backoff policy, WorkManager scheduling, and every already linked account.
